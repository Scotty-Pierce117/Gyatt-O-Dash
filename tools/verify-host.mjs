/**
 * Verifies the WebView host's contract against the real engine, headlessly.
 *
 *   node tools/verify-host.mjs [path-to-bundle]
 *
 * Checks what `assembleDebug` cannot: that the shipped `gauge-core.js` exposes
 * the names `host.js` calls, that `GaugeHost` accepts the options it passes,
 * and — the bug this file exists to catch — that **custom painters actually
 * run**. The engine's default painter runner spawns a Worker through
 * `import.meta.url`, which cannot resolve inside a bundled IIFE, so without an
 * injected runner every custom painter silently falls back to a generic
 * renderer. That shipped once; it will not ship silently again.
 */
import { readFileSync } from 'node:fs';
import { createContext, runInContext } from 'node:vm';
import { fileURLToPath } from 'node:url';

const root = new URL('..', import.meta.url);
const bundlePath = process.argv[2] ?? fileURLToPath(new URL('docs/spec/fixtures/format-fixture.gdash', root));
const enginePath = fileURLToPath(new URL('app/src/main/assets/gauge-core.js', root));

// --- a canvas that records that something was drawn -------------------------

function makeCanvas() {
  const canvas = { width: 0, height: 0 };
  let ops = 0;
  const ctx = new Proxy(
    { canvas },
    {
      get(target, prop) {
        if (prop in target) return target[prop];
        if (prop === 'measureText') return () => ({ width: 8 });
        if (prop === 'createLinearGradient' || prop === 'createRadialGradient') {
          return () => ({ addColorStop: () => {} });
        }
        return (...args) => {
          ops += 1;
          return args.length;
        };
      },
      set(target, prop, value) {
        target[prop] = value;
        return true;
      },
    },
  );
  canvas.getContext = () => ctx;
  canvas.ops = () => ops;
  return canvas;
}

// --- load the engine exactly as the APK ships it ----------------------------

/**
 * The engine's AssetCache decodes embedded artwork through `Image`. In the
 * headless harness an image completes synchronously from its data URL, so a
 * pictogram's decoded art is present on the frame that first draws it.
 */
class HarnessImage {
  constructor() {
    this.naturalWidth = 64;
    this.naturalHeight = 64;
    this.onload = null;
    this.onerror = null;
    this._src = '';
  }
  get src() {
    return this._src;
  }
  set src(value) {
    this._src = String(value);
    if (typeof this.onload === 'function') this.onload();
  }
}

const sandbox = {
  console,
  performance: { now: () => Date.now() },
  setTimeout: (fn) => { fn(); return 0; },
  clearTimeout: () => {},
  requestAnimationFrame: () => 0,
  devicePixelRatio: 2,
  Image: HarnessImage,
  document: { createElement: () => makeCanvas() },
};
sandbox.globalThis = sandbox;
const context = createContext(sandbox);
runInContext(readFileSync(enginePath, 'utf8'), context, { filename: 'gauge-core.js' });

const GaugeCore = context.GaugeCore;
if (!GaugeCore) throw new Error('gauge-core.js did not expose a GaugeCore global');
for (const name of ['GaugeHost', 'createTestSignal', 'RecordingSink', 'validatePainterSource']) {
  if (!(name in GaugeCore)) throw new Error(`GaugeCore.${name} is missing — host.js calls it`);
}

/**
 * The curated renderer set the phone's palette offers starters for (issue
 * #65), pinned here against the vendored engine's generated constants. The
 * Kotlin mirror (`GaugeFiles.STARTER_RENDERERS`) is pinned by its JVM test to
 * the same list, so a re-vendor that adds a renderer fails a gate instead of
 * silently leaving the palette one type short.
 */
const CURATED_RENDERERS = [
  'analog-dial',
  'tach',
  'arc-sweep',
  'round',
  'h-bar',
  'v-bar',
  'segmented-bar',
  'digital-readout',
  'trend',
  'histogram',
  'fuel-meter',
  'led',
  'label',
  'pictogram',
];
if (JSON.stringify(GaugeCore.BUILTIN_RENDERERS) !== JSON.stringify(CURATED_RENDERERS)) {
  throw new Error(
    'the vendored engine\'s BUILTIN_RENDERERS drifted from the palette\'s starter list: ' +
      JSON.stringify(GaugeCore.BUILTIN_RENDERERS),
  );
}

// --- the runner host.js injects, mirrored here ------------------------------

let runnerCalls = 0;
let runnerFailures = [];

function createSandboxRunner(source) {
  const check = GaugeCore.validatePainterSource(source);
  if (!check.ok) {
    const first = check.diagnostics?.[0]?.message ?? 'validation failed';
    runnerFailures.push(first);
    throw new Error(`painter rejected: ${first}`);
  }
  runnerCalls += 1;

  const fns = new Function(
    `${source}
;return {
  drawStatic: typeof drawStatic === 'function' ? drawStatic : undefined,
  drawDynamic: typeof drawDynamic === 'function' ? drawDynamic : undefined,
};`,
  )();

  const run = (fn, frame) =>
    new Promise((resolve) => {
      if (!fn) return resolve([]);
      const sink = new GaugeCore.RecordingSink();
      try {
        fn({ ...frame, sink });
        resolve(sink.getOps());
      } catch (e) {
        runnerFailures.push(String(e && e.message ? e.message : e));
        resolve([]);
      }
    });

  return {
    renderStatic: (frame) => run(fns.drawStatic, frame),
    renderDynamic: (frame) => run(fns.drawDynamic, frame),
    dispose: () => {},
  };
}

const tick = () => new Promise((resolve) => setImmediate(resolve));

// --- load host.js itself with a recording GaugeHost -------------------------

const STAGE_WIDTH = 400;
const STAGE_HEIGHT = 300;

/**
 * A tiny layout model: percentages are relative to the parent, so a gauge
 * inside the page frame reports the same screen rect a browser would. The
 * stage is the root, 400x300 (4:3 — a deliberate mismatch with the fixture's
 * 19.5:9 frame, so the always-fit mapping must letterbox).
 */
function rectOf(node) {
  if (!node.parentElement) {
    return { left: 0, top: 0, width: STAGE_WIDTH, height: STAGE_HEIGHT };
  }
  const parent = rectOf(node.parentElement);
  const number = (value) => {
    const parsed = parseFloat(String(value ?? '0'));
    return Number.isFinite(parsed) ? parsed : 0;
  };
  return {
    left: parent.left + (number(node.style.left) / 100) * parent.width,
    top: parent.top + (number(node.style.top) / 100) * parent.height,
    width: (number(node.style.width) / 100) * parent.width,
    height: (number(node.style.height) / 100) * parent.height,
  };
}

/**
 * The part of a node's box that survives its ancestors' `overflow: hidden`.
 * The real browser clips at the page frame; this models the same contract so
 * an off-frame instance can be checked without a layout engine.
 */
function visibleRectOf(node) {
  let rect = rectOf(node);
  let ancestor = node.parentElement;
  while (ancestor) {
    if (ancestor.style && ancestor.style.overflow === 'hidden') {
      const clip = rectOf(ancestor);
      const left = Math.max(rect.left, clip.left);
      const top = Math.max(rect.top, clip.top);
      const right = Math.min(rect.left + rect.width, clip.left + clip.width);
      const bottom = Math.min(rect.top + rect.height, clip.top + clip.height);
      rect = {
        left,
        top,
        width: Math.max(0, right - left),
        height: Math.max(0, bottom - top),
      };
    }
    ancestor = ancestor.parentElement;
  }
  return rect;
}

function makeElement() {
  const listeners = new Map();
  const node = {
    style: {},
    children: [],
    className: '',
    textContent: '',
    parentElement: null,
    get clientWidth() {
      return rectOf(node).width;
    },
    get clientHeight() {
      return rectOf(node).height;
    },
    getBoundingClientRect() {
      return rectOf(node);
    },
    appendChild(child) {
      child.parentElement = node;
      node.children.push(child);
      return child;
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    /** Dispatch a synthetic event to the listeners host.js bound. */
    dispatch(type, event) {
      for (const fn of listeners.get(type) ?? []) fn(event);
    },
    set innerHTML(value) {
      node.children.length = 0;
    },
    get innerHTML() {
      return '';
    },
  };
  return node;
}

async function loadHost(bundle, options = {}) {
  const hosts = [];
  const events = [];
  const reports = [];
  const faces = [];
  const chromeRequests = [];
  const rejectFamilies = new Set(options.rejectFontFamilies ?? []);

  class RecordingHost {
    constructor(options) {
      this.options = options;
      this.gauge = options.gauge;
      this.refreshHz = options.gauge?.motion?.refresh_hz ??
        options.instance?.motion_overrides?.refresh_hz ?? null;
      this.stale = false;
      this.telltaleResets = 0;
      hosts.push(this);
      // The first paint follows host construction: the static layer is drawn
      // through `resize`, and its ops are recorded here in order.
      events.push({ type: 'host', id: this.gauge?.id });
    }
    resize() {
      events.push({ type: 'static', id: this.gauge?.id });
    }
    render() {
      // The frame gate is asserted by counting these against a fake clock.
      events.push({ type: 'render', id: this.gauge?.id });
    }
    setDataStale(stale) {
      this.stale = !!stale;
      events.push({ type: 'stale', id: this.gauge?.id, stale: this.stale });
    }
    resetTelltales() {
      this.telltaleResets += 1;
      events.push({ type: 'reset-telltales', id: this.gauge?.id });
    }
    dispose() {}
    invalidateStatic() {
      events.push({ type: 'invalidate', id: this.gauge?.id });
    }
  }

  // A FontFace that never decodes anything, but resolves or rejects on cue.
  // `load()` is memoized so `document.fonts.ready` does not replay events.
  class FontFaceShim {
    constructor(family, source, descriptors) {
      this.family = family;
      this.source = source;
      this.weight = descriptors?.weight;
      this.style = descriptors?.style;
      this.status = 'unloaded';
    }
    load() {
      if (this.pending) return this.pending;
      this.pending = Promise.resolve().then(() => {
        if (rejectFamilies.has(this.family)) {
          this.status = 'error';
          events.push({ type: 'font', family: this.family, ok: false });
          throw new Error(`no decoder for ${this.family}`);
        }
        this.status = 'loaded';
        events.push({ type: 'font', family: this.family, ok: true });
        return this;
      });
      return this.pending;
    }
  }

  const fontSet = {
    add(face) {
      faces.push(face);
      events.push({ type: 'font:add', family: face.family });
    },
    get ready() {
      return Promise.all(faces.map((face) => face.load().catch(() => undefined))).then(
        () => undefined,
      );
    },
  };

  let frame = null;
  const stage = makeElement();
  const sandbox = {
    console,
    FontFace: FontFaceShim,
    GyattBridge: {
      report(message) {
        reports.push(message);
      },
      showChrome() {
        chromeRequests.push(true);
      },
    },
    document: {
      readyState: 'complete',
      fonts: fontSet,
      createElement: () => makeElement(),
      getElementById: (id) => (id === 'stage' ? stage : null),
      addEventListener() {},
    },
    // The decode guard is the dash's own safety net, not something to wait on.
    setTimeout: () => 0,
    clearTimeout: () => {},
    GaugeCore: {
      GaugeHost: RecordingHost,
      validatePainterSource: () => ({ ok: true, diagnostics: [] }),
      FEEL_PRESETS: GaugeCore.FEEL_PRESETS,
      RecordingSink: class {
        getOps() {
          return [];
        }
      },
    },
    fetch: () => Promise.resolve({ ok: true, json: () => Promise.resolve(bundle) }),
    requestAnimationFrame: (fn) => {
      frame = fn;
      return 1;
    },
    addEventListener() {},
    devicePixelRatio: 2,
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;

  const hostPath = fileURLToPath(new URL('app/src/main/assets/host.js', root));
  runInContext(readFileSync(hostPath, 'utf8'), createContext(sandbox), { filename: 'host.js' });

  for (let i = 0; i < 12; i += 1) await tick();
  if (!sandbox.GyattHost) throw new Error('host.js did not expose window.GyattHost');
  if (!frame) throw new Error('host.js did not start its frame loop');

  return {
    host: sandbox.GyattHost,
    hosts,
    events,
    reports,
    faces,
    chromeRequests,
    /** The stage node: one `.page` wrapper per document page, in order. */
    stage,
    frameAt(ms) {
      // A real rAF timestamp is never 0; host.js uses 0 as "not started yet".
      frame(1000 + ms);
    },
  };
}

// --- the preview window's single-gauge mount (issue #68 re-scope) -----------

const previewHtmlPath = fileURLToPath(new URL('app/src/main/assets/preview.html', root));
const previewHtml = readFileSync(previewHtmlPath, 'utf8');

/**
 * The #gauge box is sized as a percentage of its viewport-filling parent
 * #stage (issue #71): the 0.10.2 phone finding showed a `min(86vw, 58vh)`
 * box computing to 0 on a Samsung WebView while the page was visibly laid
 * out. The Node harness cannot model a device CSS viewport, so it pins the
 * stylesheet contract itself: percentages, never vw/vh, and extracts those
 * percentages to model the gauge box against a real, mutable #stage.
 */
function gaugeBoxPercent() {
  const rule = previewHtml.match(/#gauge\s*\{([^}]*)\}/);
  if (!rule) throw new Error('preview.html has no #gauge CSS rule');
  const body = rule[1];
  if (/\d+(?:\.\d+)?v[wh]\b/.test(body)) {
    throw new Error('preview.html #gauge still sizes with vw/vh; it must use percentages of #stage');
  }
  const width = body.match(/(?:^|;)\s*width\s*:\s*([\d.]+)%/);
  const height = body.match(/(?:^|;)\s*height\s*:\s*([\d.]+)%/);
  if (!width || !height) {
    throw new Error(`preview.html #gauge must size itself with percentages of #stage: ${body.trim()}`);
  }
  if (Number(width[1]) !== 86 || Number(height[1]) !== 58) {
    throw new Error(
      `preview.html #gauge box is ${width[1]}% x ${height[1]}%, expected 86% x 58% of #stage`,
    );
  }
  return { width: Number(width[1]) / 100, height: Number(height[1]) / 100 };
}

/**
 * Loads `app/src/main/assets/preview.js` against the vendored engine contract
 * with one gauge document served from `/preview-gauge.ltgauge`, the way
 * PreviewActivity serves it. Returns the recording GaugeHost options and a
 * frame driver, plus any bridge reports. The page has two real layers: #stage
 * is the viewport-filling parent, #gauge the percentage-sized box inside it
 * that the engine paints.
 */
async function loadPreview(gauge, options = {}) {
  const hosts = [];
  const events = [];
  const reports = [];
  const fetches = [];
  const rejectFamilies = new Set(options.rejectFontFamilies ?? []);
  const groupProtocol = options.group !== undefined || options.groupProtocol === true;

  class RecordingHost {
    constructor(options) {
      this.options = options;
      this.gauge = options.gauge;
      this.refreshHz = options.gauge?.motion?.refresh_hz ?? null;
      hosts.push(this);
      events.push({ type: 'host', id: this.gauge?.id });
    }
    resize(w, h, dpr) {
      events.push({ type: 'resize', id: this.gauge?.id, w, h, dpr });
    }
    render(ms) {
      events.push({ type: 'render', id: this.gauge?.id, ms });
    }
    dispose() {}
  }

  const gaugePercent = gaugeBoxPercent();
  const stage = {
    clientWidth: options.stageWidth ?? 320,
    clientHeight: options.stageHeight ?? 320,
  };
  // A browser's clientWidth/clientHeight are integers, and a percentage box
  // resolves against the parent's content box. `gaugeZero` models the 0.10.2
  // phone finding directly: a real #stage with a zero #gauge.
  const gaugeBox = {
    parentElement: stage,
    get clientWidth() {
      if (options.gaugeZero) return 0;
      return Math.round(stage.clientWidth * gaugePercent.width);
    },
    get clientHeight() {
      if (options.gaugeZero) return 0;
      return Math.round(stage.clientHeight * gaugePercent.height);
    },
  };
  const errorBox = { style: {}, textContent: '' };
  const canvas = makeCanvas();
  const windowListeners = new Map();
  let rafQueue = [];
  let nextRaf = 1;
  const query = [];
  if (options.controls) query.push('controls=1');
  if (groupProtocol) query.push('group=1');
  const sandbox = {
    console,
    location: { search: query.length ? `?${query.join('&')}` : '' },
    PreviewBridge: {
      report(message) {
        reports.push(message);
      },
    },
    document: {
      readyState: 'complete',
      createElement: () => makeCanvas(),
      getElementById: (id) => {
        if (id === 'stage') return stage;
        if (id === 'gauge') return gaugeBox;
        if (id === 'gauge-canvas') return canvas;
        if (id === 'error') return errorBox;
        return null;
      },
      addEventListener() {},
      fonts: {
        add() {},
      },
    },
    setTimeout: (fn) => { fn(); return 0; },
    clearTimeout: () => {},
    GaugeCore: {
      GaugeHost: RecordingHost,
      validatePainterSource: () => ({ ok: true, diagnostics: [] }),
      RecordingSink: class {
        getOps() {
          return [];
        }
      },
    },
    fetch: (url) => {
      const target = String(url);
      fetches.push(target);
      if (target.includes('preview-group.json')) {
        if (!groupProtocol) {
          return Promise.reject(new Error(`unexpected preview group fetch: ${url}`));
        }
        return Promise.resolve({
          ok: true,
          json: () => Promise.resolve(options.group ?? null),
        });
      }
      if (!target.includes('preview-gauge.ltgauge')) {
        return Promise.reject(new Error(`unexpected preview fetch: ${url}`));
      }
      return Promise.resolve({ ok: true, json: () => Promise.resolve(gauge) });
    },
    requestAnimationFrame: (fn) => {
      const id = nextRaf;
      nextRaf += 1;
      rafQueue.push({ id, fn });
      return id;
    },
    addEventListener: (type, fn) => {
      if (!windowListeners.has(type)) windowListeners.set(type, []);
      windowListeners.get(type).push(fn);
    },
    devicePixelRatio: 2,
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;

  // FontFace creates a rejection path in preview.js only when the gauge embeds fonts.
  if (options.FontFace) sandbox.FontFace = options.FontFace;

  const previewPath = fileURLToPath(new URL('app/src/main/assets/preview.js', root));
  runInContext(readFileSync(previewPath, 'utf8'), createContext(sandbox), { filename: 'preview.js' });

  for (let i = 0; i < 12; i += 1) await tick();
  if (rafQueue.length === 0) throw new Error('preview.js did not start its frame loop');
  if (hosts.length !== 1) throw new Error(`preview.js built ${hosts.length} hosts, expected 1`);

  return {
    host: hosts[0],
    events,
    reports,
    canvas,
    stage,
    gaugeBox,
    errorBox,
    controls: sandbox.PreviewControls,
    fetches,
    /** Advance the preview's frame clock to `ms` since the first frame. */
    frameAt(ms) {
      const callbacks = rafQueue;
      rafQueue = [];
      const now = 1000 + ms;
      for (const entry of callbacks) entry.fn(now);
    },
    /** Dispatch a window event (e.g. 'resize') to preview.js's listeners. */
    dispatchWindow(type, event = {}) {
      for (const fn of windowListeners.get(type) ?? []) fn(event);
    },
  };
}

/**
 * Pins the preview mount against the shipped engine API: one gauge document
 * is fetched and mounted once, resized, and its provider sweeps the gauge's
 * range min -> max -> min over the 8 s cycle (a lamp toggles instead).
 */
async function verifyPreview() {
  const fixture = JSON.parse(readFileSync(bundlePath, 'utf8'));
  const sweepGauge = (fixture.gauges ?? []).find(
    (gauge) =>
      gauge.renderer?.id !== 'led' &&
      gauge.data?.channel &&
      typeof gauge.data?.range?.min === 'number' &&
      typeof gauge.data?.range?.max === 'number' &&
      gauge.data.range.max > gauge.data.range.min,
  );
  if (!sweepGauge) throw new Error('fixture has no gauge with a sweepable channel/range');
  const gauge = JSON.parse(JSON.stringify(sweepGauge));

  const harness = await loadPreview(gauge);
  const countReport = (list, needle) =>
    list.filter((message) => message.includes(needle)).length;
  // First paint is reported only after a real frame renders into the sized
  // surface, and only once; before the frame loop the surface is still loading.
  if (countReport(harness.reports, 'info: first-painted') !== 0) {
    throw new Error(`preview reported first-painted before rendering: ${JSON.stringify(harness.reports)}`);
  }
  const options = harness.host.options;
  if (options.gauge?.id !== gauge.id) throw new Error('preview mounted the wrong gauge');
  if (typeof options.valueProvider !== 'function') {
    throw new Error('preview gauge has no synthetic value provider');
  }
  if (!options.createStaticCanvas || !options.createSandboxRunner) {
    throw new Error('preview did not pass the engine canvas/runner hooks');
  }
  const resized = harness.events.find((event) => event.type === 'resize');
  if (!resized || resized.w <= 0 || resized.h <= 0) {
    throw new Error('preview never resized its GaugeHost');
  }
  // The engine paints into #gauge, which is now 86% x 58% of the 320x320
  // #stage: 275x186. The resize path must read the percentage box, not #stage.
  if (resized.w !== 275 || resized.h !== 186) {
    throw new Error(
      `preview resized its GaugeHost to ${resized.w}x${resized.h}, expected the percentage #gauge box 275x186 of the 320x320 #stage`,
    );
  }

  // Mount lifecycle is reported through PreviewBridge: mounted, fetch status,
  // and BOTH measured layers (#stage and #gauge) in one line, so a
  // diagnostics.log names the zeroing layer instead of just "stage 0x0".
  const reportHas = (list, needle) => list.some((message) => message.includes(needle));
  if (!reportHas(harness.reports, 'mounted')) {
    throw new Error(`preview did not report its mount: ${JSON.stringify(harness.reports)}`);
  }
  if (!harness.reports.some((message) => message.includes('gauge fetch') && message.includes('ok'))) {
    throw new Error(`preview did not report a successful gauge fetch: ${JSON.stringify(harness.reports)}`);
  }
  const lifecycleLine = `stage ${harness.stage.clientWidth}x${harness.stage.clientHeight}, gauge ${resized.w}x${resized.h}`;
  if (!reportHas(harness.reports, lifecycleLine)) {
    throw new Error(`preview did not report both sizes (${lifecycleLine}): ${JSON.stringify(harness.reports)}`);
  }

  const readSweep = (ms) => {
    harness.frameAt(ms);
    return options.valueProvider();
  };
  const min = gauge.data.range.min;
  const max = gauge.data.range.max;
  const at0 = readSweep(0);
  if (countReport(harness.reports, 'info: first-painted') !== 1) {
    throw new Error(
      `preview did not report first-painted exactly once after the first frame: ${JSON.stringify(harness.reports)}`,
    );
  }
  const atMid = readSweep(4000);
  const atEnd = readSweep(8000);
  if (countReport(harness.reports, 'info: first-painted') !== 1) {
    throw new Error('preview reported first-painted more than once');
  }
  const close = (a, b) => Math.abs(a - b) < 1e-6;
  if (!close(at0, min) || !close(atMid, max) || !close(atEnd, min)) {
    throw new Error(
      `preview sweep was ${at0}/${atMid}/${atEnd}, expected ${min}/${max}/${min}`,
    );
  }
  if (harness.events.filter((event) => event.type === 'render').length < 3) {
    throw new Error('preview frame loop did not render the gauge');
  }

  // An LED lamp toggles its on_when rule so both lamp states are previewable.
  const lamp = {
    schema_version: 2,
    id: 'preview-lamp',
    name: 'Preview Lamp',
    data: {
      channel: 'rpm',
      range: { min: 0, max: 8000 },
      on_when: { op: 'gte', value: 6500 },
    },
    renderer: { id: 'led' },
  };
  const lampHarness = await loadPreview(lamp);
  const lampRead = (ms) => {
    lampHarness.frameAt(ms);
    return lampHarness.host.options.valueProvider();
  };
  const on = lampRead(0);
  const off = lampRead(1800);
  const onAgain = lampRead(3600);
  if (on === off || onAgain !== on) {
    throw new Error(`preview lamp did not toggle: ${on}/${off}/${onAgain}`);
  }

  // The 0.10.1 phone defect (#71): the WebView can be created mid-layout with
  // a 0x0 stage. The mount must poll on rAF, resize once when the stage gains a
  // real size, and stop polling; the window 'resize' listener stays live.
  const retry = await loadPreview(gauge, { stageWidth: 0, stageHeight: 0 });
  if (retry.events.some((event) => event.type === 'resize')) {
    throw new Error('preview resized its GaugeHost while the stage was 0x0');
  }
  if (!reportHas(retry.reports, 'mounted') || !reportHas(retry.reports, 'gauge fetch')) {
    throw new Error(`preview did not report mount/fetch at a 0x0 stage: ${JSON.stringify(retry.reports)}`);
  }
  // First poll sees 0x0: still no resize, no false stage report, no false
  // first-painted reveal.
  retry.frameAt(0);
  if (retry.events.some((event) => event.type === 'resize')) {
    throw new Error('preview resized on a 0x0 poll');
  }
  if (reportHas(retry.reports, 'info: first-painted')) {
    throw new Error('preview reported first-painted at a 0x0 stage');
  }
  // Second poll sees the real size: one resize to the percentage #gauge box
  // (86% x 58% of the 240x180 #stage = 206x104), then the poll stops.
  retry.stage.clientWidth = 240;
  retry.stage.clientHeight = 180;
  retry.frameAt(16);
  const retryResizes = retry.events.filter((event) => event.type === 'resize');
  if (retryResizes.length !== 1) {
    throw new Error(`the size-poll retry resized ${retryResizes.length} times, expected 1`);
  }
  if (retryResizes[0].w !== 206 || retryResizes[0].h !== 104 || retryResizes[0].dpr !== 2) {
    throw new Error(`the size-poll retry resized to ${JSON.stringify(retryResizes[0])}`);
  }
  if (!reportHas(retry.reports, 'stage 240x180, gauge 206x104')) {
    throw new Error(
      `the size-poll retry did not report stage 240x180, gauge 206x104: ${JSON.stringify(retry.reports)}`,
    );
  }
  if (countReport(retry.reports, 'info: first-painted') !== 1) {
    throw new Error(
      `the size-poll retry did not reveal on its first sized frame: ${JSON.stringify(retry.reports)}`,
    );
  }
  // Later frames with a moved stage must not resize again: polling stopped.
  retry.stage.clientWidth = 500;
  retry.stage.clientHeight = 300;
  retry.frameAt(32);
  retry.frameAt(48);
  if (retry.events.filter((event) => event.type === 'resize').length !== 1) {
    throw new Error('the size poll kept running after its first successful resize');
  }
  // The window 'resize' listener is still wired for later orientation changes:
  // 86% x 58% of 500x300 is 430x174.
  retry.dispatchWindow('resize');
  const afterWindowResize = retry.events.filter((event) => event.type === 'resize');
  if (afterWindowResize.length !== 2 ||
      afterWindowResize[1].w !== 430 || afterWindowResize[1].h !== 174) {
    throw new Error(
      `the window resize listener did not resize to the 430x174 gauge box: ${JSON.stringify(afterWindowResize)}`,
    );
  }

  // A stage that never gains a size reports through the bridge and shows the
  // error overlay naming BOTH layers, instead of staying silently black.
  const stalled = await loadPreview(gauge, { stageWidth: 0, stageHeight: 0 });
  for (const ms of [0, 250, 500, 750, 1000]) stalled.frameAt(ms);
  const stalledError = stalled.reports.find(
    (message) =>
      message.startsWith('error:') &&
      message.includes('stage 0x0, gauge 0x0') &&
      message.includes('nothing can paint'),
  );
  if (!stalledError) {
    throw new Error(
      `a permanently 0x0 stage did not name both layers: ${JSON.stringify(stalled.reports)}`,
    );
  }
  if (stalled.errorBox.style.display !== 'block') {
    throw new Error('a permanently 0x0 stage did not show the error overlay');
  }
  if (reportHas(stalled.reports, 'info: first-painted')) {
    throw new Error('a permanently 0x0 stage reported first-painted');
  }
  if (!String(stalled.errorBox.textContent).includes('stage 0x0, gauge 0x0')) {
    throw new Error(
      `the error overlay did not state both measured sizes: ${stalled.errorBox.textContent}`,
    );
  }

  // The 0.10.2 phone finding (#71): a real, laid-out #stage with a zero #gauge.
  // The mount must not resize, must report the stall, and the one line must name
  // stage 1032x744, gauge 0x0 so the zero names its layer immediately.
  const layerZero = await loadPreview(gauge, {
    stageWidth: 1032,
    stageHeight: 744,
    gaugeZero: true,
  });
  if (layerZero.events.some((event) => event.type === 'resize')) {
    throw new Error('preview resized its GaugeHost into a zero #gauge box');
  }
  for (const ms of [0, 250, 500, 750, 1000]) layerZero.frameAt(ms);
  const layerZeroError = layerZero.reports.find(
    (message) =>
      message.startsWith('error:') &&
      message.includes('stage 1032x744, gauge 0x0') &&
      message.includes('nothing can paint'),
  );
  if (!layerZeroError) {
    throw new Error(
      `a zero #gauge against a real #stage did not name both layers: ${JSON.stringify(layerZero.reports)}`,
    );
  }
  if (layerZero.errorBox.style.display !== 'block' ||
      !String(layerZero.errorBox.textContent).includes('stage 1032x744, gauge 0x0')) {
    throw new Error(
      `the zero-#gauge overlay did not state stage 1032x744, gauge 0x0: ${layerZero.errorBox.textContent}`,
    );
  }

  return {
    gauge: gauge.id,
    range: [min, max],
    sweep: [at0, atMid, atEnd],
    lamp: [on, off, onAgain],
    lifecycle: {
      mounted: true,
      resize: [retryResizes[0].w, retryResizes[0].h],
      stageAndGauge: [harness.stage.clientWidth, harness.stage.clientHeight, resized.w, resized.h],
      stallReported: true,
      layerZeroReported: true,
    },
  };
}

/**
 * The gauge editor's opt-in preview controls (issue #146): the mount loads
 * with `?controls=1` and drives `window.PreviewControls` (play/pause/restart/
 * step). The default palette/preview mount (no query) stays the untouched
 * automatic sweep with no controls object installed.
 */
async function verifyPreviewControls() {
  const fixture = JSON.parse(readFileSync(bundlePath, 'utf8'));
  const sweepGauge = (fixture.gauges ?? []).find(
    (gauge) =>
      gauge.renderer?.id !== 'led' &&
      gauge.data?.channel &&
      typeof gauge.data?.range?.min === 'number' &&
      typeof gauge.data?.range?.max === 'number' &&
      gauge.data.range.max > gauge.data.range.min,
  );
  if (!sweepGauge) throw new Error('fixture has no gauge with a sweepable channel/range');
  const gauge = JSON.parse(JSON.stringify(sweepGauge));
  const min = gauge.data.range.min;
  const max = gauge.data.range.max;
  const close = (a, b) => Math.abs(a - b) < 1e-6;

  // Default mount: no opt-in controls, no group fetch, automatic sweep unchanged.
  const plain = await loadPreview(gauge);
  if (plain.controls !== undefined) {
    throw new Error('opaque default preview mount unexpectedly exposed window.PreviewControls');
  }
  if (plain.reports.includes('controls: ready')) {
    throw new Error('default preview mount unexpectedly reported controls ready');
  }
  if (plain.fetches.some((url) => url.includes('preview-group.json'))) {
    throw new Error('default preview mount requested /preview-group.json without ?group=1');
  }
  if (plain.host.options.groups !== null || plain.host.options.pageId !== 'preview') {
    throw new Error('default preview mount changed its engine groups/pageId contract');
  }

  const harness = await loadPreview(gauge, { controls: true });
  const controls = harness.controls;
  if (!controls) throw new Error('?controls=1 did not expose window.PreviewControls');
  for (const name of ['play', 'pause', 'restart', 'step', 'snapshot']) {
    if (typeof controls[name] !== 'function') {
      throw new Error(`PreviewControls.${name} is missing`);
    }
  }
  const read = () => harness.host.options.valueProvider();
  const snapshot = () => controls.snapshot();
  const renderCount = () => harness.events.filter((event) => event.type === 'render').length;

  harness.frameAt(0);
  if (!close(read(), min)) throw new Error(`controls start was ${read()}, expected ${min}`);
  if (snapshot().playing !== true || snapshot().stepped !== false) {
    throw new Error(`controls did not start playing: ${JSON.stringify(snapshot())}`);
  }
  // Controls-ready handshake: reported exactly once after the page built its
  // host/installed PreviewControls and before the first painted frame; the
  // opaque default mount never reports it.
  const readyReports = harness.reports.filter((message) => message === 'controls: ready');
  if (readyReports.length !== 1) {
    throw new Error(`preview did not report controls: ready exactly once: ${JSON.stringify(harness.reports)}`);
  }
  const fetchOkIndex = harness.reports.findIndex((message) => message.includes('gauge fetch: ok'));
  const readyIndex = harness.reports.indexOf('controls: ready');
  const firstPaintIndex = harness.reports.findIndex((message) => message.endsWith('first-painted'));
  if (!(fetchOkIndex >= 0 && readyIndex > fetchOkIndex && firstPaintIndex > readyIndex)) {
    throw new Error(`controls: ready order was wrong: ${JSON.stringify(harness.reports)}`);
  }

  // Pause freezes the sweep signal while frames keep rendering so motion can settle.
  controls.pause();
  const rendersAtPause = renderCount();
  harness.frameAt(4000);
  if (!close(read(), min)) {
    throw new Error(`paused preview moved to ${read()} from ${min}`);
  }
  const rendersWhilePaused = renderCount();
  if (rendersWhilePaused <= rendersAtPause) {
    throw new Error('paused preview stopped rendering frames');
  }
  if (snapshot().playing !== false) throw new Error('pause did not clear playing');
  if (!(snapshot().renderClock > 0)) {
    throw new Error(`render clock did not advance while paused: ${JSON.stringify(snapshot())}`);
  }

  // Play resumes the sweep from the frozen signal position.
  controls.play();
  harness.frameAt(8000);
  if (!close(read(), max)) {
    throw new Error(`resumed preview was ${read()}, expected ${max}`);
  }
  if (snapshot().playing !== true) throw new Error('play did not set playing');

  // Restart resets the sweep to its start and plays.
  controls.restart();
  if (snapshot().playing !== true || snapshot().signalClock !== 0) {
    throw new Error(`restart did not reset the sweep: ${JSON.stringify(snapshot())}`);
  }
  if (!close(read(), min)) throw new Error(`restart value was ${read()}, expected ${min}`);

  // Step pauses and jumps instantaneously between range-min and range-max;
  // the render clock still advances while the held endpoint settles.
  harness.frameAt(9000);
  controls.step();
  if (!close(read(), max)) throw new Error(`first step was ${read()}, expected ${max}`);
  const stepState = snapshot();
  if (stepState.playing !== false || stepState.stepAtMax !== true || stepState.stepped !== true) {
    throw new Error(`first step state was ${JSON.stringify(stepState)}`);
  }
  harness.frameAt(12000);
  if (!close(read(), max)) throw new Error(`stepped preview drifted to ${read()} from ${max}`);
  if (!(snapshot().renderClock > stepState.renderClock)) {
    throw new Error('render clock did not advance while stepped');
  }
  controls.step();
  if (!close(read(), min)) throw new Error(`second step was ${read()}, expected ${min}`);
  if (snapshot().stepAtMax !== false) throw new Error('second step did not toggle to min');
  controls.step();
  if (!close(read(), max)) throw new Error(`third step was ${read()}, expected ${max}`);

  // Play clears the manual step and resumes the sweep.
  controls.play();
  const cleared = snapshot();
  if (cleared.stepAtMax !== null || cleared.playing !== true) {
    throw new Error(`play did not clear the step: ${JSON.stringify(cleared)}`);
  }

  // A lamp follows the same controls: Step toggles its on/off levels.
  const lamp = {
    schema_version: 2,
    id: 'preview-lamp-controls',
    name: 'Preview Lamp Controls',
    data: {
      channel: 'rpm',
      range: { min: 0, max: 8000 },
      on_when: { op: 'gte', value: 6500 },
    },
    renderer: { id: 'led' },
  };
  const lampHarness = await loadPreview(lamp, { controls: true });
  const lampRead = () => lampHarness.host.options.valueProvider();
  lampHarness.frameAt(0);
  const lampOff = lampRead();
  lampHarness.controls.step();
  const lampOn = lampRead();
  if (lampOff === lampOn) {
    throw new Error(`lamp controls step did not toggle: ${lampOff}/${lampOn}`);
  }
  lampHarness.controls.step();
  if (lampRead() !== lampOff) throw new Error('lamp controls step did not toggle back');

  return { gauge: gauge.id, range: [min, max], pausedRenders: rendersWhilePaused };
}

/**
 * The gauge editor's opt-in group-override payload (issue #146 follow-up):
 * `?group=1` fetches `/preview-group.json` and mounts it for the single
 * preview member, proving the member's thresholds and per-boundary jitter
 * reach the shipped engine (resolved by GaugeCore.groupForInstance /
 * groupMargins) while the default mount keeps `groups: null`.
 */
async function verifyPreviewGroupOverrides() {
  const fixture = JSON.parse(readFileSync(bundlePath, 'utf8'));
  const sweepGauge = (fixture.gauges ?? []).find(
    (gauge) =>
      gauge.renderer?.id !== 'led' &&
      gauge.data?.channel &&
      typeof gauge.data?.range?.min === 'number' &&
      typeof gauge.data?.range?.max === 'number' &&
      gauge.data.range.max > gauge.data.range.min,
  );
  if (!sweepGauge) throw new Error('fixture has no gauge with a sweepable channel/range');
  const gauge = JSON.parse(JSON.stringify(sweepGauge));
  const min = gauge.data.range.min;
  const max = gauge.data.range.max;
  const group = {
    id: 'coolant',
    channel: gauge.data.channel,
    fallbacks: ['clt'],
    range: { min, max },
    low_crit: min + (max - min) * 0.1,
    low_warn: min + (max - min) * 0.3,
    warn: min + (max - min) * 0.7,
    crit: min + (max - min) * 0.9,
    jitter: { low_crit: 5, low_warn: 4, warn: 3 },
    members: [{ page_id: 'preview', gauge_ref: gauge.id }],
  };

  const harness = await loadPreview(gauge, { controls: true, group });
  if (!harness.fetches.some((url) => url.includes('preview-group.json'))) {
    throw new Error('?group=1 did not fetch /preview-group.json');
  }
  const options = harness.host.options;
  if (!Array.isArray(options.groups) || options.groups.length !== 1) {
    throw new Error(`preview did not pass the group to GaugeHost: ${JSON.stringify(options.groups)}`);
  }
  if (options.pageId !== 'preview') {
    throw new Error(`preview group pageId was ${options.pageId}, expected preview`);
  }
  const resolved = GaugeCore.groupForInstance(options.groups, options.pageId, gauge.id);
  if (!resolved || resolved.id !== 'coolant') {
    throw new Error('the shipped engine could not resolve the preview group member');
  }
  const span = max - min;
  const margins = GaugeCore.groupMargins(resolved, span);
  if (margins.low_crit !== 5 || margins.low_warn !== 4 || margins.warn !== 3) {
    throw new Error(`preview group jitter did not reach the engine: ${JSON.stringify(margins)}`);
  }
  if (Math.abs(margins.crit - span * 0.01) > 1e-9) {
    throw new Error(`absent group jitter did not fall back to 1% of range: ${margins.crit}`);
  }
  const thresholds = GaugeCore.groupThresholds(resolved);
  if (thresholds.low_crit !== group.low_crit || thresholds.warn !== group.warn || thresholds.crit !== group.crit) {
    throw new Error(`preview group thresholds did not reach the engine: ${JSON.stringify(thresholds)}`);
  }
  return { gauge: gauge.id, jitter: margins, thresholds };
}

function hostFor(hosts, gaugeId) {
  let matches = hosts.filter((host) => host.gauge?.id === gaugeId);
  if (matches.length === 0) {
    const key = String(gaugeId ?? '').trim();
    matches = hosts.filter((host) => String(host.gauge?.id ?? '').trim() === key);
  }
  if (matches.length === 0) throw new Error(`no host built for gauge ${gaugeId}`);
  return matches[matches.length - 1];
}

/** The fixture may already have a shared-channel pair; add one when it does not. */
function addSharedChannelPair(bundle) {
  const byChannel = new Map();
  for (const gauge of bundle.gauges ?? []) {
    const key = String(gauge.data?.channel ?? '').trim().toLowerCase();
    if (!key) continue;
    if (!byChannel.has(key)) byChannel.set(key, []);
    byChannel.get(key).push(gauge);
  }
  for (const gauges of byChannel.values()) {
    if (gauges.length >= 2) return { a: gauges[0].id, b: gauges[1].id };
  }

  const original = (bundle.gauges ?? []).find(
    (gauge) => gauge.renderer?.id !== 'led' && gauge.data?.channel,
  );
  const page = bundle.dash?.pages?.[0];
  const item = page?.items?.find((entry) => entry.gauge_ref === original?.id);
  if (!original || !item) throw new Error('fixture has no gauge to pair for the shared-channel check');

  const clone = JSON.parse(JSON.stringify(original));
  clone.id = `${original.id}-pair`;
  clone.name = `${original.name} pair`;
  clone.data.range = {
    min: original.data.range.min,
    max: original.data.range.max + 1000,
  };
  bundle.gauges.push(clone);
  page.items.push({ ...item, gauge_ref: clone.id });
  return { a: original.id, b: clone.id };
}

async function verifyTestSignal(bundle) {
  const signalBundle = JSON.parse(JSON.stringify(bundle));
  const pair = addSharedChannelPair(signalBundle);
  const harness = await loadHost(signalBundle);
  const firstPaintReports = () =>
    harness.reports.filter((message) => message.includes('info: first-painted')).length;
  // The host surface is not revealed until its first frame renders, and the
  // token is reported once per mount.
  if (firstPaintReports() !== 0) {
    throw new Error('host.js reported first-painted before its first frame');
  }

  // A cold start is parked: the toggle is session state that begins off, so the
  // first paint's gauges carry no test-signal provider at all.
  const sweeping = harness.hosts.filter(
    (host) => typeof host.options.valueProvider === 'function',
  );
  if (sweeping.length) {
    throw new Error(`${sweeping.length} gauge(s) swept before the toggle was turned on`);
  }

  // The chrome bar's chip turns it on, which rebuilds the surface with the
  // synthetic providers.
  harness.host.setTestSignal(true);

  const providerA = hostFor(harness.hosts, pair.a).options.valueProvider;
  const providerB = hostFor(harness.hosts, pair.b).options.valueProvider;
  if (typeof providerA !== 'function' || typeof providerB !== 'function') {
    throw new Error('shared-channel gauges did not receive test-signal providers');
  }

  const values = [];
  for (const ms of [0, 400, 2000, 4000, 6000, 7999]) {
    harness.frameAt(ms);
    const a = providerA();
    const b = providerB();
    if (a !== b) throw new Error(`gauges sharing a channel disagree at ${ms} ms: ${a} vs ${b}`);
    values.push(a);
  }
  if (new Set(values).size < 2) throw new Error('the shared-channel pair did not sweep');
  if (firstPaintReports() !== 1) {
    throw new Error(
      `host.js did not report first-painted exactly once: ${JSON.stringify(harness.reports)}`,
    );
  }

  const lamps = (signalBundle.gauges ?? []).filter(
    (gauge) => gauge.renderer?.id === 'led' && gauge.data?.channel,
  );
  if (lamps.length === 0) throw new Error('fixture has no lamp channel to verify');

  for (const lamp of lamps) {
    const read = hostFor(harness.hosts, lamp.id).options.valueProvider;
    if (typeof read !== 'function') throw new Error(`lamp ${lamp.id} has no test-signal provider`);

    harness.frameAt(0);
    const first = read();
    harness.frameAt(1800);
    const half = read();
    harness.frameAt(3600);
    const full = read();
    if (first === half) throw new Error(`lamp ${lamp.id} did not toggle after half a switch period`);
    if (full !== first) throw new Error(`lamp ${lamp.id} did not repeat after one switch period`);
  }

  if (firstPaintReports() !== 1) {
    throw new Error('host.js repeated its first-painted report after rebuilds');
  }

  return { pair: [pair.a, pair.b], lamps: lamps.length };
}

// --- the edit seam ----------------------------------------------------------

/**
 * `setDash` must reach the objects GaugeHost is built from: the rect, the
 * effective binding and the motion spec. The pushed dash document is the
 * source of truth (ADR 0004) — a channel or motion change rebuilds the host;
 * geometry alone may not.
 */
async function verifyDashEdits(bundle) {
  const gaugeById = Object.fromEntries((bundle.gauges ?? []).map((g) => [g.id, g]));
  let page = null;
  let item = null;
  for (const candidate of bundle.dash?.pages ?? []) {
    for (const entry of candidate.items ?? []) {
      const gauge = gaugeById[entry.gauge_ref];
      if (candidate.id && gauge?.data?.channel) {
        page = candidate;
        item = entry;
        break;
      }
    }
    if (item) break;
  }
  if (!item) throw new Error('fixture has no placed gauge with an authored channel');

  const authored = gaugeById[item.gauge_ref].data.channel;
  const target = (bundle.channels?.catalogue ?? []).find(
    (entry) =>
      entry.raw &&
      entry.name.toLowerCase() !== String(authored).toLowerCase() &&
      entry.name !== item.gauge_ref,
  );
  if (!target) throw new Error('fixture catalogue has no channel to remap to');

  const preset = 'racing';
  const spec = GaugeCore.FEEL_PRESETS.find((entry) => entry.id === preset)?.spec;
  if (!spec) throw new Error('gauge-core does not expose the racing preset');

  // The document carries the values directly now: a committed edit is baked
  // into it by the store before it is pushed.
  const pushDash = (edit) => {
    const dash = JSON.parse(JSON.stringify(bundle.dash));
    for (const candidate of dash.pages) {
      for (const entry of candidate.items ?? []) {
        if (candidate.id === page.id && entry.gauge_ref === item.gauge_ref) {
          Object.assign(entry, edit);
        }
      }
    }
    return dash;
  };

  const harness = await loadHost(bundle);
  const before = harness.hosts.length;

  // Geometry lands on the laid-out boxes without a rebuild (drag previews).
  const moved = pushDash({ layout: { x: 0.21, y: 0.22, w: 0.23, h: 0.24 } });
  const builtForGeometry = harness.hosts.length;
  harness.host.setDash(JSON.stringify(moved));
  if (harness.hosts.length !== builtForGeometry) {
    throw new Error('a geometry-only document push rebuilt the GaugeHost');
  }
  const movedRect = harness.host.instances().find((rect) => rect.gauge_ref === item.gauge_ref);
  if (movedRect?.layout.x !== 0.21 || movedRect?.layout.y !== 0.22) {
    throw new Error('a geometry push did not reach the laid-out instance');
  }

  // A committed layout lands the same way; a push naming an instance the
  // surface never built falls back to a rebuild.
  const committed = pushDash({ layout: { x: 0.11, y: 0.12, w: 0.33, h: 0.44 } });
  harness.host.setDash(JSON.stringify(committed));
  const committedRect = harness.host.instances().find((rect) => rect.gauge_ref === item.gauge_ref);
  if (committedRect?.layout.x !== 0.11 || committedRect?.layout.y !== 0.12) {
    throw new Error('a committed layout push did not reach the laid-out instance');
  }

  // A binding change rebuilds, and the built instance carries the pushed
  // values: the document is what the engine is constructed from.
  const rebound = pushDash({
    channel_override: target.name,
    motion_overrides: { preset, ...JSON.parse(JSON.stringify(spec)) },
  });
  harness.host.setDash(JSON.stringify(rebound));
  if (harness.hosts.length <= before) {
    throw new Error('a binding change did not rebuild the GaugeHost');
  }
  const host = hostFor(harness.hosts, item.gauge_ref);
  const instance = host.options.instance;
  if (instance.channel_override !== target.name) {
    throw new Error(`setDash left the binding at ${instance.channel_override}, expected ${target.name}`);
  }
  if (instance.motion_overrides?.preset !== preset) {
    throw new Error('setDash did not carry the motion preset');
  }
  for (const [key, value] of Object.entries(spec)) {
    if (instance.motion_overrides[key] !== value) {
      throw new Error(
        `motion ${key} is ${instance.motion_overrides[key]}, expected ${value} from ${preset}`,
      );
    }
  }

  // The document is per instance: another placed gauge keeps its authored state.
  const other = (page.items ?? []).find((entry) => entry.gauge_ref !== item.gauge_ref);
  if (other) {
    const otherInstance = hostFor(harness.hosts, other.gauge_ref).options.instance;
    if (otherInstance.channel_override !== undefined) {
      throw new Error(`a pushed edit leaked to ${other.gauge_ref}`);
    }
    if (otherInstance.motion_overrides?.preset !== undefined) {
      throw new Error(`a motion edit leaked to ${other.gauge_ref}`);
    }
  }

  // Unusable input is reported, not thrown.
  const reportsBefore = harness.reports.length;
  harness.host.setDash('{ this is not a document');
  if (harness.reports.length <= reportsBefore) {
    throw new Error('an unparsable dash push was swallowed');
  }

  return { gauge: item.gauge_ref, channel: target.name, preset };
}

// --- the gauge document seam ------------------------------------------------

/**
 * `setGauges` (issue #60) must reach the objects GaugeHost is built from: the
 * display range and the units are constructor inputs of the static layer and
 * the readout, so an edit rebuilds the host — unless the document pushed is the
 * one already built, which must not.
 */
async function verifyGaugeEdits(bundle) {
  const gaugeById = Object.fromEntries((bundle.gauges ?? []).map((g) => [g.id, g]));
  let item = null;
  for (const page of bundle.dash?.pages ?? []) {
    for (const entry of page.items ?? []) {
      const gauge = gaugeById[entry.gauge_ref];
      if (gauge?.data?.range && gauge.renderer) {
        item = entry;
        break;
      }
    }
    if (item) break;
  }
  if (!item) throw new Error('fixture has no placed gauge with a display range');

  const harness = await loadHost(bundle);
  const before = harness.hosts.length;

  // A range edit: the same gauge document with a wider scale.
  const edited = JSON.parse(JSON.stringify(gaugeById[item.gauge_ref]));
  const authored = edited.data.range;
  edited.data.range = { min: authored.min - 10, max: authored.max + 10 };
  const rebuilt = harness.host.setGauges([edited]);
  if (!rebuilt) throw new Error('a range edit through setGauges reported no rebuild');
  if (harness.hosts.length <= before) {
    throw new Error('a gauge range edit did not rebuild the GaugeHost');
  }
  const host = hostFor(harness.hosts, item.gauge_ref);
  if (host.options.gauge?.data?.range?.max !== edited.data.range.max) {
    throw new Error(
      `the rebuilt host reads max ${host.options.gauge?.data?.range?.max}, ` +
        `expected ${edited.data.range.max}`,
    );
  }

  // The same document again changes no binding fact: no rebuild.
  const settled = harness.hosts.length;
  harness.host.setGauges([edited]);
  if (harness.hosts.length !== settled) {
    throw new Error('an unchanged gauge push rebuilt the GaugeHost');
  }

  // Units are the other half of the same fact.
  const reunit = JSON.parse(JSON.stringify(edited));
  reunit.data.units = 'unit-test';
  harness.host.setGauges(JSON.stringify([reunit]));
  if (harness.hosts.length <= settled) {
    throw new Error('a units edit did not rebuild the GaugeHost');
  }
  if (hostFor(harness.hosts, item.gauge_ref).options.gauge?.data?.units !== 'unit-test') {
    throw new Error('the rebuilt host does not carry the edited units');
  }

  // The standalone thresholds and the zone slot's jitter/fade are binding
  // facts too: the state layer is resolved once, in the constructor.
  const thresholdedBefore = harness.hosts.length;
  const thresholded = JSON.parse(JSON.stringify(reunit));
  thresholded.data.low_crit = 400;
  thresholded.data.low_warn = 900;
  thresholded.data.warn = 6100;
  thresholded.data.crit = 7300;
  thresholded.motion = { elements: { zone: { jitter: 12, fade_ms: 150 } } };
  harness.host.setGauges([thresholded]);
  if (harness.hosts.length <= thresholdedBefore) {
    throw new Error('a threshold edit did not rebuild the GaugeHost');
  }
  const thresholdHost = hostFor(harness.hosts, item.gauge_ref).options.gauge;
  if (thresholdHost.data.warn !== 6100 || thresholdHost.motion?.elements?.zone?.jitter !== 12) {
    throw new Error('the rebuilt host does not carry the edited thresholds and jitter');
  }

  // A base state colour (the standalone gauge's palette layer) is the third
  // binding fact the editor writes to a gauge document.
  const paletteBefore = harness.hosts.length;
  const coloured = JSON.parse(JSON.stringify(thresholded));
  coloured.style = { palette: { warn: '#00ff00', crit: '#ff0000' } };
  harness.host.setGauges([coloured]);
  if (harness.hosts.length <= paletteBefore) {
    throw new Error('a gauge palette edit did not rebuild the GaugeHost');
  }
  if (hostFor(harness.hosts, item.gauge_ref).options.gauge?.style?.palette?.warn !== '#00ff00') {
    throw new Error('the rebuilt host does not carry the edited state colour');
  }

  // Unusable input is reported, not thrown. A gauge document the bundle does
  // not yet carry is appended (the palette adds gauges, issue #65) but changes
  // no binding fact while no instance names it, so it must not rebuild.
  const reportsBefore = harness.reports.length;
  harness.host.setGauges('{ not a list');
  if (harness.reports.length <= reportsBefore) {
    throw new Error('an unparsable gauge push was swallowed');
  }
  const unknown = JSON.parse(JSON.stringify(edited));
  unknown.id = 'not-in-this-bundle';
  const hostsBefore = harness.hosts.length;
  if (harness.host.setGauges([unknown])) {
    throw new Error('an unreferenced new gauge reported a rebuild');
  }
  if (harness.hosts.length !== hostsBefore) {
    throw new Error('an unreferenced new gauge rebuilt the GaugeHost');
  }

  return { gauge: item.gauge_ref, max: edited.data.range.max, units: reunit.data.units };
}

// --- adding a gauge (issue #65) ---------------------------------------------

/**
 * The palette's Add creates a gauge document and an instance in the buffered
 * session, and the host is built from the **bundle's** gauges. This pins both
 * halves of the seam:
 *
 * 1. a new gauge document pushed before its instance is appended without a
 *    rebuild (nothing names it yet), and the dash push after it finds the
 *    gauge and builds a real host;
 * 2. in the reverse order the dash push reports the missing gauge, and the
 *    gauge push **must** rebuild — the signature's `'absent'` fact is what
 *    makes a new gauge's membership a rebuild trigger.
 */
async function verifyGaugeAdd(bundle) {
  const pristine = JSON.parse(JSON.stringify(bundle));
  const page = pristine.dash?.pages?.[0];
  const item = page?.items?.[0];
  const source = (pristine.gauges ?? []).find((gauge) => gauge.id === item?.gauge_ref);
  if (!page || !item || !source) throw new Error('fixture has no placed gauge to copy');

  const added = JSON.parse(JSON.stringify(source));
  added.id = '01J8TESTADDGAUGE0000000000';
  added.name = 'Added gauge';
  added.data = { ...(added.data ?? {}), channel: source.data?.channel ?? '', range: { min: 0, max: 50 } };
  added.style = {};
  added.motion = {};
  added.assets = {};

  const withInstance = JSON.parse(JSON.stringify(pristine.dash));
  const addedItem = {
    gauge_ref: added.id,
    layout: { x: 0.38, y: 0.38, w: 0.24, h: 0.24 },
    z: 99,
  };
  withInstance.pages[0].items.push(addedItem);

  // Document first, instance after: the order the palette's Add uses.
  const harness = await loadHost(JSON.parse(JSON.stringify(pristine)));
  let builds = harness.hosts.length;
  if (harness.host.setGauges([added])) {
    throw new Error('a new gauge document with no instance reported a rebuild');
  }
  if (harness.hosts.length !== builds) {
    throw new Error('a new gauge document with no instance rebuilt the GaugeHost');
  }
  harness.host.setDash(JSON.stringify(withInstance));
  if (harness.hosts.length <= builds) {
    throw new Error('the new gauge instance did not rebuild the GaugeHost');
  }
  const addedHost = hostFor(harness.hosts, added.id);
  if (addedHost.options.gauge?.id !== added.id) {
    throw new Error('the rebuilt host does not carry the added gauge document');
  }
  const placement = harness.host.instances().find((entry) => entry.gauge_ref === added.id);
  if (!placement || placement.layout.x !== addedItem.layout.x) {
    throw new Error('the added instance never reached the laid-out surface');
  }

  // Instance first, document after: the document push must rebuild.
  const reverse = await loadHost(JSON.parse(JSON.stringify(pristine)));
  const beforeDocument = reverse.hosts.length;
  reverse.host.setDash(JSON.stringify(withInstance));
  if (!reverse.host.setGauges([added])) {
    throw new Error('the new gauge document reported no rebuild for the instance that names it');
  }
  if (reverse.hosts.length <= beforeDocument) {
    throw new Error('the new gauge document did not rebuild the instance that names it');
  }
  if (hostFor(reverse.hosts, added.id).options.gauge?.id !== added.id) {
    throw new Error('the rebuilt host does not carry the added gauge after a document push');
  }

  return { gauge: added.id, page: page.id };
}

// --- the readout family's typography (issue #60, stage 3) --------------------

const TYPO_GAUGE = 'fixture-trim'; // the fixture's own digital-readout gauge
const TYPO_STYLE = {
  font: { family: 'IBM Plex Sans', weight: 700, italic: true, tracking: 0.05 },
  size: 0.55,
  align: 'right',
  unit_inline: true,
};
const TYPO_DIGITS = 3;

/**
 * A canvas that records the text it is asked to draw and the font strings it is
 * given, so an authored typography can be checked as *painted*, not merely as
 * stored. Everything else behaves like `makeCanvas`.
 */
function makeTextCanvas() {
  const canvas = { width: 0, height: 0, fonts: [], texts: [] };
  const ctx = new Proxy(
    { canvas },
    {
      get(target, prop) {
        if (prop in target) return target[prop];
        if (prop === 'measureText') return (text) => ({ width: String(text).length * 8 });
        if (prop === 'createLinearGradient' || prop === 'createRadialGradient') {
          return () => ({ addColorStop: () => {} });
        }
        return (...args) => {
          if (prop === 'fillText') {
            canvas.texts.push({ text: String(args[0]), x: args[1], y: args[2] });
          }
          return args.length;
        };
      },
      set(target, prop, value) {
        if (prop === 'font') canvas.fonts.push(String(value));
        target[prop] = value;
        return true;
      },
    },
  );
  canvas.getContext = () => ctx;
  return canvas;
}

/**
 * A typography edit is a binding fact: `style.readout` and `data.digits` are
 * constructor inputs of the readout, so a gauge-document push that moves them
 * must rebuild the host (and an unchanged push must not). The rebuilt host is
 * then drawn for real: the value text carries the authored digit count, inline
 * units, the size, the alignment and the font.
 */
async function verifyTypography() {
  const pristine = JSON.parse(readFileSync(bundlePath, 'utf8'));
  const gauge = (pristine.gauges ?? []).find((entry) => entry.id === TYPO_GAUGE);
  if (!gauge) throw new Error(`fixture has no ${TYPO_GAUGE} to carry typography`);
  if (gauge.renderer?.id !== 'digital-readout') {
    throw new Error(`${TYPO_GAUGE} is ${gauge.renderer?.id}, not the digital readout`);
  }
  if (!gauge.data?.channel || !gauge.data?.range) {
    throw new Error(`${TYPO_GAUGE} has no channel/range, so typography could not be visible`);
  }

  // What the store writes (`GaugeEdits.withTypography`): style.readout merged
  // into the document, and the digit count in data.
  const authored = JSON.parse(JSON.stringify(gauge));
  authored.style = { ...(authored.style ?? {}), readout: TYPO_STYLE };
  authored.data.digits = TYPO_DIGITS;

  const harness = await loadHost(pristine);
  const before = harness.hosts.length;

  if (!harness.host.setGauges([authored])) {
    throw new Error('a typography edit through setGauges reported no rebuild');
  }
  if (harness.hosts.length <= before) {
    throw new Error('a typography edit did not rebuild the GaugeHost');
  }
  const options = hostFor(harness.hosts, TYPO_GAUGE).options;
  if (JSON.stringify(options.gauge?.style?.readout) !== JSON.stringify(TYPO_STYLE)) {
    throw new Error('the rebuilt host does not carry the authored readout style: ' +
      JSON.stringify(options.gauge?.style?.readout));
  }
  if (options.gauge?.data?.digits !== TYPO_DIGITS) {
    throw new Error(`the rebuilt host reads digits ${options.gauge?.data?.digits}`);
  }

  const settled = harness.hosts.length;
  harness.host.setGauges([authored]);
  if (harness.hosts.length !== settled) {
    throw new Error('an unchanged typography push rebuilt the GaugeHost');
  }

  // Draw the authored readout through the shipped engine, with the options the
  // host was built from, and read back what reached the canvas.
  const value = 92.3456;
  const canvas = makeTextCanvas();
  const real = new GaugeCore.GaugeHost({
    canvas,
    gauge: options.gauge,
    dashboardDefaults: options.dashboardDefaults,
    instance: options.instance,
    groups: options.groups,
    pageId: options.pageId,
    valueProvider: () => value,
    inputValueProvider: () => undefined,
    channelSource: { getValue: () => value },
    createSandboxRunner,
    createStaticCanvas: (w, h) => {
      const c = makeCanvas();
      c.width = w;
      c.height = h;
      return c;
    },
  });
  real.resize(240, 120, 1);
  let now = 1000;
  for (let frame = 0; frame < 120; frame += 1) {
    now += 16;
    real.render(now);
  }

  const readout = real.resolvedStyle?.readout;
  if (!readout) throw new Error('the readout resolved no style');
  if (readout.font?.family !== TYPO_STYLE.font.family) {
    throw new Error(`resolved family is ${readout.font?.family}`);
  }
  if (readout.font?.weight !== TYPO_STYLE.font.weight || readout.font?.italic !== true) {
    throw new Error(`resolved weight/italic is ${readout.font?.weight}/${readout.font?.italic}`);
  }
  if (readout.font?.tracking !== TYPO_STYLE.font.tracking) {
    throw new Error(`resolved tracking is ${readout.font?.tracking}`);
  }
  if (readout.size !== TYPO_STYLE.size || readout.align !== TYPO_STYLE.align) {
    throw new Error(`resolved size/align is ${readout.size}/${readout.align}`);
  }
  if (readout.unitInline !== true) throw new Error('resolved unit_inline is not true');

  const expectedText = `${value.toFixed(TYPO_DIGITS)} %`;
  const drawn = canvas.texts.find((entry) => entry.text === expectedText);
  if (!drawn) {
    throw new Error(`the readout did not draw "${expectedText}" (saw ` +
      `${JSON.stringify(canvas.texts.map((entry) => entry.text))})`);
  }
  // Right alignment puts the value at 93 % of the width, not the centre.
  if (Math.abs(drawn.x - 240 * 0.93) > 0.5) {
    throw new Error(`the aligned readout drew at x=${drawn.x}, not 240*0.93`);
  }
  const sizePx = Math.max(10, TYPO_STYLE.size * Math.min(240, 120));
  const valueFont = canvas.fonts.find(
    (font) => font.includes(`italic ${TYPO_STYLE.font.weight} ${sizePx}px`) &&
      font.includes(`"${TYPO_STYLE.font.family}"`),
  );
  if (!valueFont) {
    throw new Error(`the readout's font string carries neither the authored weight/size ` +
      `nor the family (saw ${JSON.stringify(canvas.fonts.slice(-4))})`);
  }

  return { gauge: TYPO_GAUGE, text: expectedText, font: valueFont };
}

// --- embedded fonts ---------------------------------------------------------

const FONT_OK = 'Dash Sans';
const FONT_BAD = 'Broken Mono';
const FONT_BYTES = 'AAECAwQFBgc='; // arbitrary: the sandbox has no font decoder

/**
 * The format fixture is pinned by the decoder tests, so the font-carrying gauge
 * is built here, in memory: one resolving face and one that rejects.
 */
function addEmbeddedFonts(bundle) {
  const copy = JSON.parse(JSON.stringify(bundle));
  const gauge = (copy.gauges ?? [])[0];
  if (!gauge) throw new Error('fixture has no gauge to carry embedded fonts');
  gauge.assets = {
    ...(gauge.assets ?? {}),
    fonts: [
      { family: FONT_OK, weight: 400, italic: false, data: FONT_BYTES },
      { family: FONT_BAD, weight: 700, italic: true, data: FONT_BYTES },
    ],
  };
  return copy;
}

async function verifyFonts(bundle) {
  const fontBundle = addEmbeddedFonts(bundle);
  const harness = await loadHost(fontBundle, { rejectFontFamilies: [FONT_BAD] });

  // (a) The faces are registered and decoded before the first static op.
  const firstHost = harness.events.findIndex((event) => event.type === 'host');
  const firstStatic = harness.events.findIndex((event) => event.type === 'static');
  if (firstHost === -1 || firstStatic === -1) {
    throw new Error('an embedded font stopped the surface being built and painted');
  }

  const settled = harness.events.filter((event) => event.type === 'font');
  if (settled.length !== harness.faces.length) {
    throw new Error(`${harness.faces.length} faces registered but ${settled.length} settled`);
  }
  const lastIndex = (type) =>
    harness.events.reduce((last, event, index) => (event.type === type ? index : last), -1);
  if (lastIndex('font:add') > firstHost) {
    throw new Error('a face was registered after the first host was built');
  }
  if (lastIndex('font') > firstStatic) {
    throw new Error('the static layer painted before the embedded faces settled');
  }

  const good = harness.faces.find((face) => face.family === FONT_OK);
  if (!good) throw new Error(`the resolving face ${FONT_OK} was never registered`);
  const goodSource = String(good.source);
  if (!goodSource.startsWith('url("data:font/ttf;base64,') || !goodSource.endsWith('")')) {
    throw new Error(`the face did not carry its embedded bytes: ${good.source}`);
  }
  if (good.weight !== '400' || good.style !== 'normal') {
    throw new Error(`the resolving face got weight/style ${good.weight}/${good.style}`);
  }
  const bad = harness.faces.find((face) => face.family === FONT_BAD);
  if (!bad || bad.weight !== '700' || bad.style !== 'italic') {
    throw new Error('the italic face did not reach FontFace as weight 700 italic');
  }

  // (b) A face that will not decode still lets the dash paint (fail open).
  if (!harness.host.isReady()) throw new Error('the rejecting face left the surface unready');
  const ids = new Set((fontBundle.gauges ?? []).map((gauge) => gauge.id));
  const expected = (fontBundle.dash?.pages ?? []).reduce(
    (count, page) => count + (page.items ?? []).filter((item) => ids.has(item.gauge_ref)).length,
    0,
  );
  if (harness.hosts.length !== expected) {
    throw new Error(`${expected} gauges expected but ${harness.hosts.length} hosts built`);
  }
  if (harness.host.pageCount() === 0) throw new Error('the rejecting face left the dash empty');

  // (c) The rejection went out through the bridge seam, naming the family.
  const failure = harness.reports.find((message) => message.includes(FONT_BAD));
  if (!failure) throw new Error(`the rejected face ${FONT_BAD} was never reported`);
  if (harness.reports.some((message) => message.includes(FONT_OK))) {
    throw new Error('the resolving face was reported as a failure');
  }

  return { faces: harness.faces.length, rejected: FONT_BAD, hosts: harness.hosts.length };
}

// --- the frame-rate cap -----------------------------------------------------

/**
 * `setFrameRate` must gate the rAF loop through the pure `frameGate` decision:
 * an uncapped host draws every tick, a 30 fps host skips the tick that arrives
 * 16 ms after a draw and draws the one 34 ms later, and clearing the cap draws
 * every tick again.
 */
async function verifyFrameGate(bundle) {
  const harness = await loadHost(bundle);
  const drawn = () => harness.events.filter((event) => event.type === 'render').length;

  const base = drawn();
  harness.frameAt(0);
  const perFrame = drawn() - base;
  if (perFrame <= 0) throw new Error('no gauge drew a frame at all');

  // Uncapped, the very next 16 ms tick draws.
  harness.frameAt(16);
  if (drawn() - base !== perFrame * 2) {
    throw new Error('an uncapped gate skipped a frame');
  }

  // Capped at 30 fps: setFrameRate makes the next tick due, then a tick one
  // display period later (16 ms) is under the 33.3 ms budget and is skipped.
  harness.host.setFrameRate(30);
  const capped = drawn();
  harness.frameAt(40);
  if (drawn() - capped !== perFrame) {
    throw new Error('the first capped frame did not draw');
  }
  harness.frameAt(56);
  if (drawn() - capped !== perFrame) {
    throw new Error('a 30 fps gate drew the frame an uncapped gate renders');
  }
  harness.frameAt(74);
  if (drawn() - capped !== perFrame * 2) {
    throw new Error('the 30 fps gate never drew the next period');
  }

  // Clearing the cap restores the display's own rate.
  harness.host.setFrameRate(null);
  const cleared = drawn();
  harness.frameAt(90);
  harness.frameAt(106);
  if (drawn() - cleared !== perFrame * 2) {
    throw new Error('clearing the frame cap kept the gate closed');
  }

  return { fps: 30, perFrame };
}

// --- dash-level groups (five states, per-state style, fade) ------------------

/**
 * A group-carrying dash: the shape LibreTune's `fixtures/dashboards/groups-demo`
 * authors, hung on this fixture's own coolant gauge so the pin runs against the
 * bundle the harness already ships. `fixture-boost` stays out of the group,
 * which is what proves membership — not merely "a group exists" — decides the
 * gate.
 */
const GROUP_MEMBER = 'fixture-coolant';
const GROUP_NON_MEMBER = 'fixture-boost';
const GROUP_CHANNEL = 'coolant';
/** The member's state colours, all five distinct, so a state is visible. */
const GROUP_STATES = {
  low_crit: '#a78bfa',
  low_warn: '#38bdf8',
  normal: '#0000ff',
  warn: '#ff0000',
  crit: '#ff2d55',
};
const FADE_MS = 200;

function withCoolantGroup(bundle) {
  const pages = bundle.dash?.pages ?? [];
  const page = pages[0];
  if (!page) throw new Error('fixture has no page to hang a group on');
  const item = (page.items ?? []).find((entry) => entry.gauge_ref === GROUP_MEMBER);
  if (!item) throw new Error(`fixture places no ${GROUP_MEMBER} to make a group member`);

  // The group owns the channel binding and all four boundaries, with the
  // per-boundary margins the demo authors (1 % of range where absent).
  const group = {
    id: 'coolant',
    channel: GROUP_CHANNEL,
    fallbacks: ['clt', 'CLT'],
    range: { min: 0, max: 280 },
    low_crit: 32,
    low_warn: 150,
    warn: 230,
    crit: 250,
    jitter: { low_warn: 2, warn: 1.5, crit: 1 },
    members: [{ page_id: page.id, gauge_ref: GROUP_MEMBER }],
  };
  bundle.dash.groups = [group];

  item.group = group.id;
  // A known base palette makes the fade measurable: the warn state's colour is
  // the target, this is where it starts.
  const gauge = (bundle.gauges ?? []).find((g) => g.id === GROUP_MEMBER);
  if (!gauge) throw new Error(`fixture has no gauge ${GROUP_MEMBER}`);
  gauge.style = {
    ...(gauge.style ?? {}),
    palette: { ...(gauge.style?.palette ?? {}), warn: GROUP_STATES.normal },
  };

  item.state_style = {
    low_crit: { style: { palette: { low_crit: GROUP_STATES.low_crit } } },
    low_warn: { style: { palette: { low_warn: GROUP_STATES.low_warn } } },
    warn: {
      style: { palette: { warn: GROUP_STATES.warn } },
      motion: { elements: { zone: { fade_ms: FADE_MS } } },
    },
    crit: { style: { palette: { crit: GROUP_STATES.crit, glow: GROUP_STATES.crit } } },
  };
  return { page, group };
}

/**
 * The shipped engine, driven through the exact options `host.js` built the
 * gauge with. The recording host asserts the **wiring** (groups and page id
 * reach `GaugeHost`); this asserts the **behaviour** those options buy: a
 * member evaluates against the group's thresholds through all five states,
 * shows each state's own colour, blends over the member's `fade_ms`, and a
 * gauge that is not a member keeps its own thresholds.
 */
async function verifyGroups() {
  // A pristine document, not the shared one: earlier checks push edits into
  // it (a channel override on the tach), and this pin is about a group, not
  // about whatever those left behind.
  const grouped = JSON.parse(readFileSync(bundlePath, 'utf8'));
  const { page, group } = withCoolantGroup(grouped);

  const harness = await loadHost(grouped);

  // The wiring pin: a document that carries groups and per-state style must
  // reach the engine, or the whole group model is silently inert on the phone.
  const memberOptions = hostFor(harness.hosts, GROUP_MEMBER).options;
  if (JSON.stringify(memberOptions.groups) !== JSON.stringify(grouped.dash.groups)) {
    throw new Error('host.js did not pass the dash-level groups to GaugeHost: ' +
      `got ${JSON.stringify(memberOptions.groups)}, want ${JSON.stringify(grouped.dash.groups)}`);
  }
  if (memberOptions.pageId !== page.id) {
    throw new Error(`host.js passed pageId ${JSON.stringify(memberOptions.pageId)}, not ${page.id}`);
  }
  if (!memberOptions.instance?.state_style) {
    throw new Error('host.js did not pass the instance (state_style) to GaugeHost');
  }

  const values = { [GROUP_CHANNEL]: 10, MAPValue: 255 };
  const real = new GaugeCore.GaugeHost({
    canvas: makeCanvas(),
    gauge: memberOptions.gauge,
    dashboardDefaults: memberOptions.dashboardDefaults,
    instance: memberOptions.instance,
    groups: memberOptions.groups,
    pageId: memberOptions.pageId,
    valueProvider: null,
    inputValueProvider: null,
    channelSource: { getValue: (name) => values[String(name)] },
    createSandboxRunner,
    createStaticCanvas: (w, h) => {
      const c = makeCanvas();
      c.width = w;
      c.height = h;
      return c;
    },
  });
  real.resize(240, 120, 1);

  if (real.groupBinding?.id !== group.id) {
    throw new Error(`the member resolved no group (groupBinding ${real.groupBinding?.id})`);
  }

  const seen = {};
  let now = 1000;
  const settle = (value, expected, colourKey, colour) => {
    if (value !== undefined) values[GROUP_CHANNEL] = value;
    now += 16;
    real.render(now);
    if (real.zoneLevel !== expected) {
      throw new Error(`group member at ${values[GROUP_CHANNEL]} reports ${real.zoneLevel}, not ${expected}`);
    }
    const palette = real.resolvedStyle.palette;
    if (palette[colourKey] !== colour) {
      throw new Error(`state ${expected} paints ${colourKey} ${palette[colourKey]}, not ${colour}`);
    }
    seen[expected] = palette[colourKey];
  };

  // Five states, in order, at values inside the group's own thresholds.
  settle(10, 'low_crit', 'lowCrit', GROUP_STATES.low_crit);
  settle(100, 'low_warn', 'lowWarn', GROUP_STATES.low_warn);
  settle(200, 'normal', 'warn', GROUP_STATES.normal);

  // Entering warn starts the member's own 200 ms palette fade.
  now += 16;
  values[GROUP_CHANNEL] = 235;
  if (real.render(now) !== true) throw new Error('a fading zone did not keep the frame loop alive');
  const fadeStart = now;
  if (real.zoneLevel !== 'warn') throw new Error(`235 °F reports ${real.zoneLevel}, not warn`);
  if (real.resolvedStyle.palette.warn !== GROUP_STATES.normal) {
    throw new Error(`the fade did not start from the base warn colour: ${real.resolvedStyle.palette.warn}`);
  }
  seen.warn = GROUP_STATES.warn;

  now = fadeStart + FADE_MS / 2;
  real.render(now);
  if (real.resolvedStyle.palette.warn !== '#800080') {
    throw new Error(`halfway through the fade warn is ${real.resolvedStyle.palette.warn}, not #800080`);
  }

  now = fadeStart + FADE_MS;
  real.render(now);
  if (real.resolvedStyle.palette.warn !== GROUP_STATES.warn) {
    throw new Error(`the fade did not finish: warn is ${real.resolvedStyle.palette.warn}`);
  }

  // The group's margins hold the state inside the band: 229 is still within
  // warn's 1.5-unit margin, 227 clears it.
  values[GROUP_CHANNEL] = 229;
  now += 16;
  real.render(now);
  if (real.zoneLevel !== 'warn') throw new Error('the group margin did not hold at 229');

  values[GROUP_CHANNEL] = 227;
  now += 16;
  real.render(now);
  if (real.zoneLevel !== 'normal') throw new Error('the group margin did not release at 227');

  values[GROUP_CHANNEL] = 255;
  now += 16;
  real.render(now);
  if (real.zoneLevel !== 'crit') throw new Error(`255 °F reports ${real.zoneLevel}, not crit`);
  if (real.resolvedStyle.palette.crit !== GROUP_STATES.crit) {
    throw new Error(`crit paints ${real.resolvedStyle.palette.crit}, not ${GROUP_STATES.crit}`);
  }
  seen.crit = GROUP_STATES.crit;

  const distinct = new Set(Object.values(seen));
  if (distinct.size !== 5) {
    throw new Error(`the five states did not paint five distinct colours: ${JSON.stringify(seen)}`);
  }

  // A non-member keeps its own `data` thresholds: 255 kPa is its own *warn*
  // (its `data.warn` is 200 and it carries no `crit`), while the group would
  // have called the same value crit. That difference is membership.
  const otherOptions = hostFor(harness.hosts, GROUP_NON_MEMBER).options;
  const other = new GaugeCore.GaugeHost({
    canvas: makeCanvas(),
    gauge: otherOptions.gauge,
    dashboardDefaults: otherOptions.dashboardDefaults,
    instance: otherOptions.instance,
    groups: otherOptions.groups,
    pageId: otherOptions.pageId,
    valueProvider: null,
    inputValueProvider: null,
    channelSource: { getValue: (name) => values[String(name)] },
    createSandboxRunner,
    createStaticCanvas: (w, h) => {
      const c = makeCanvas();
      c.width = w;
      c.height = h;
      return c;
    },
  });
  other.resize(240, 120, 1);
  if (other.groupBinding !== null) throw new Error(`${GROUP_NON_MEMBER} resolved a group it is not a member of`);
  if (other.zoneLevel !== 'warn') {
    throw new Error(`the non-member read the group's thresholds (${other.zoneLevel} at 255 kPa, its own warn)`);
  }
  values.MAPValue = 150;
  // A non-member is judged on the smoothed needle, so the ramp has to settle.
  for (let frame = 0; frame < 120; frame += 1) {
    now += 16;
    other.render(now);
  }
  if (other.zoneLevel !== 'normal') {
    throw new Error(`the non-member ignored its own warn threshold (${other.zoneLevel} at 150 kPa)`);
  }

  // A pushed document that moves a group threshold (or a member's per-state
  // style) must rebuild the hosts: both are resolved once, in the constructor,
  // so a surviving host would keep judging against the old thresholds and
  // painting the old state colours.
  let pushed = JSON.parse(JSON.stringify(grouped.dash));
  const pushDash = (mutate) => {
    const before = harness.hosts.length;
    const doc = JSON.parse(JSON.stringify(pushed));
    mutate(doc);
    pushed = doc;
    harness.host.setDash(doc);
    return harness.hosts.length > before;
  };

  if (!pushDash((doc) => { doc.groups[0].warn = 225; })) {
    throw new Error('a pushed group threshold did not rebuild the hosts');
  }
  const retuned = hostFor(harness.hosts, GROUP_MEMBER).options;
  if (retuned.groups?.[0]?.warn !== 225) {
    throw new Error(`the rebuilt host still reads warn ${retuned.groups?.[0]?.warn}, not 225`);
  }

  if (!pushDash((doc) => {
    doc.pages[0].items.find((entry) => entry.gauge_ref === GROUP_MEMBER)
      .state_style.warn.style.palette.warn = '#00ff00';
  })) {
    throw new Error('a pushed instance state_style did not rebuild the hosts');
  }
  const restyled = hostFor(harness.hosts, GROUP_MEMBER).options;
  if (restyled.instance?.state_style?.warn?.style?.palette?.warn !== '#00ff00') {
    throw new Error('the rebuilt host did not carry the pushed state_style');
  }

  return { member: GROUP_MEMBER, nonMember: GROUP_NON_MEMBER, states: Object.keys(seen), fadeMs: FADE_MS };
}

// --- a group authored through the store (issue #60, stage 2) -----------------

const STORE_GROUP = 'tach-alarm';
const STORE_MEMBER = 'fixture-tach';
const STORE_FADE = 200;
const STORE_COLOURS = {
  low_crit: '#a78bfa',
  low_warn: '#38bdf8',
  warn: '#ff0000',
  crit: '#ff2d55',
};

/**
 * The document the phone's store writes for "create a group around this
 * gauge": one entry in `dash.groups` with the channel, the four boundaries,
 * per-boundary jitter and the member ref; the instance's `group` hint; the
 * member's zone fade in `motion_overrides`; and the four state colours on the
 * member's `state_style`. This is the authored shape, not a hand-built demo:
 * the decoder's `ThresholdEditorTest` pins the same fields from Kotlin.
 */
function withStoreAuthoredGroup(bundle) {
  const copy = JSON.parse(JSON.stringify(bundle));
  const page = copy.dash?.pages?.[0];
  if (!page) throw new Error('fixture has no page to hang the authored group on');
  const item = (page.items ?? []).find((entry) => entry.gauge_ref === STORE_MEMBER);
  if (!item) throw new Error(`fixture places no ${STORE_MEMBER} to make a group member`);
  const gauge = (copy.gauges ?? []).find((entry) => entry.id === STORE_MEMBER);
  if (!gauge) throw new Error(`fixture has no gauge ${STORE_MEMBER}`);

  // `GroupEdits.create` in the decoder: slugged id, channel binding, the four
  // boundaries, the authored jitter and one member; the instance's hint is set
  // in the same write, and the group fade lands on the member.
  copy.dash.groups = [{
    id: STORE_GROUP,
    channel: gauge.data.channel,
    low_crit: 500,
    low_warn: 1000,
    warn: 6000,
    crit: 7000,
    jitter: { warn: 15, crit: 10 },
    members: [{ page_id: page.id, gauge_ref: STORE_MEMBER }],
  }];
  item.group = STORE_GROUP;
  item.motion_overrides = { elements: { zone: { fade_ms: STORE_FADE } } };

  // `GroupEdits.withStateColour`: one entry per state, each only the colour it
  // changes. The normal look (and the fade's start) comes from the gauge
  // palette, as it does for an untouched gauge.
  item.state_style = {
    low_crit: { style: { palette: { low_crit: STORE_COLOURS.low_crit } } },
    low_warn: { style: { palette: { low_warn: STORE_COLOURS.low_warn } } },
    warn: { style: { palette: { warn: STORE_COLOURS.warn } } },
    crit: { style: { palette: { crit: STORE_COLOURS.crit } } },
  };
  gauge.style = {
    ...(gauge.style ?? {}),
    palette: {
      ...(gauge.style?.palette ?? {}),
      value: '#00ff00',
      warn: '#0000ff',
    },
  };
  return { page, group: copy.dash.groups[0], bundle: copy };
}

/** A store-authored group drives the member through all five states and fades. */
async function verifyStoreAuthoredGroup() {
  const { page, group, bundle: authored } = withStoreAuthoredGroup(
    JSON.parse(readFileSync(bundlePath, 'utf8')),
  );
  const harness = await loadHost(authored);

  // The wiring pin: the authored document reached the host's options intact.
  const options = hostFor(harness.hosts, STORE_MEMBER).options;
  if (JSON.stringify(options.groups) !== JSON.stringify(authored.dash.groups)) {
    throw new Error('host.js did not pass the store-authored groups to GaugeHost: ' +
      `got ${JSON.stringify(options.groups)}, want ${JSON.stringify(authored.dash.groups)}`);
  }
  if (options.instance?.group !== STORE_GROUP) {
    throw new Error(`the member's group hint did not reach the host: ${options.instance?.group}`);
  }
  if (options.pageId !== page.id) {
    throw new Error(`host.js passed pageId ${JSON.stringify(options.pageId)}, not ${page.id}`);
  }

  const values = { [group.channel]: 0 };
  const real = new GaugeCore.GaugeHost({
    canvas: makeCanvas(),
    gauge: options.gauge,
    dashboardDefaults: options.dashboardDefaults,
    instance: options.instance,
    groups: options.groups,
    pageId: options.pageId,
    valueProvider: null,
    inputValueProvider: null,
    channelSource: { getValue: (name) => values[String(name)] },
    createSandboxRunner,
    createStaticCanvas: (w, h) => {
      const c = makeCanvas();
      c.width = w;
      c.height = h;
      return c;
    },
  });
  real.resize(240, 120, 1);

  if (real.groupBinding?.id !== STORE_GROUP) {
    throw new Error(`the authored member resolved no group (${real.groupBinding?.id})`);
  }

  const seen = {};
  let now = 2000;
  const settle = (value, expected, token) => {
    values[group.channel] = value;
    now += 16;
    real.render(now);
    if (real.zoneLevel !== expected) {
      throw new Error(`the authored group at ${value} reports ${real.zoneLevel}, not ${expected}`);
    }
    // The authored base fade runs on every transition; let it finish before
    // reading the target palette.
    now += STORE_FADE + 16;
    real.render(now);
    if (token) {
      const colour = real.resolvedStyle.palette[token.key];
      if (colour !== token.colour) {
        throw new Error(`state ${expected} paints ${token.key} ${colour}, not ${token.colour}`);
      }
      seen[expected] = colour;
    }
  };

  settle(100, 'low_crit', { key: 'lowCrit', colour: STORE_COLOURS.low_crit });
  settle(800, 'low_warn', { key: 'lowWarn', colour: STORE_COLOURS.low_warn });
  settle(3000, 'normal', { key: 'value', colour: '#00ff00' });

  // Entering warn runs the member's authored 200 ms fade from the base colour.
  now += 16;
  values[group.channel] = 6500;
  if (real.render(now) !== true) throw new Error('the authored fade did not keep the frame loop alive');
  const fadeStart = now;
  if (real.zoneLevel !== 'warn') throw new Error(`6500 reports ${real.zoneLevel}, not warn`);
  if (real.resolvedStyle.palette.warn !== '#0000ff') {
    throw new Error(`the fade did not start from the base warn colour: ${real.resolvedStyle.palette.warn}`);
  }
  seen.warn = STORE_COLOURS.warn;

  now = fadeStart + STORE_FADE / 2;
  real.render(now);
  if (real.resolvedStyle.palette.warn !== '#800080') {
    throw new Error(`halfway through the authored fade warn is ${real.resolvedStyle.palette.warn}`);
  }
  now = fadeStart + STORE_FADE;
  real.render(now);
  if (real.resolvedStyle.palette.warn !== STORE_COLOURS.warn) {
    throw new Error(`the authored fade did not finish: ${real.resolvedStyle.palette.warn}`);
  }

  settle(7500, 'crit', { key: 'crit', colour: STORE_COLOURS.crit });

  if (new Set(Object.values(seen)).size !== 5) {
    throw new Error(`the authored group did not paint five distinct states: ${JSON.stringify(seen)}`);
  }
  return { member: STORE_MEMBER, states: Object.keys(seen), fadeMs: STORE_FADE };
}

// --- standalone leftover state_style (B2 residual) --------------------------

/**
 * `state_style` is the group member's own look layer. The vendored engine
 * applies `instance.state_style` in the constructor unconditionally, so host.js
 * must drop it from a standalone placement (one that is not an agreed group
 * member: its `group` hint names a `dash.groups` entry whose `members` list
 * includes this page + gauge). A leftover `state_style` on a placement that
 * left a group must never paint the live dashboard, while a real member's
 * overrides still apply; membership changes ride `setDash` and rebuild hosts.
 */
async function verifyStandaloneStateStyle(bundle) {
  const fixture = JSON.parse(JSON.stringify(bundle));
  const page = fixture.dash?.pages?.[0];
  const item = page?.items?.find((entry) => entry.gauge_ref === GROUP_MEMBER);
  const gauge = (fixture.gauges ?? []).find((entry) => entry.id === GROUP_MEMBER);
  if (!page || !item || !gauge) {
    throw new Error(`fixture has no placed ${GROUP_MEMBER} for the state_style pin`);
  }

  // Standalone base palette + thresholds, and a stale member look on the
  // placement left over from a group it no longer belongs to.
  const baseWarn = '#111111';
  gauge.style = {
    ...(gauge.style ?? {}),
    palette: { ...(gauge.style?.palette ?? {}), warn: baseWarn },
  };
  gauge.data.warn = 50;
  const staleStyle = {
    warn: { style: { palette: { warn: '#ff00ff' } } },
    crit: { style: { palette: { crit: '#00ffff' } } },
  };
  item.state_style = JSON.parse(JSON.stringify(staleStyle));

  const groupId = 'coolant-state';
  const group = {
    id: groupId,
    channel: GROUP_CHANNEL,
    range: { min: -20, max: 120 },
    low_crit: 0,
    low_warn: 20,
    warn: 50,
    crit: 110,
    members: [{ page_id: page.id, gauge_ref: GROUP_MEMBER }],
  };

  const realHostFor = (options, value) => {
    const host = new GaugeCore.GaugeHost({
      canvas: makeCanvas(),
      gauge: options.gauge,
      dashboardDefaults: options.dashboardDefaults,
      instance: options.instance,
      groups: options.groups,
      pageId: options.pageId,
      valueProvider: null,
      inputValueProvider: null,
      channelSource: { getValue: (name) => (name === GROUP_CHANNEL ? value : undefined) },
      createSandboxRunner,
      createStaticCanvas: (w, h) => {
        const c = makeCanvas();
        c.width = w;
        c.height = h;
        return c;
      },
    });
    host.resize(240, 120, 1);
    host.render(1000);
    return host;
  };
  const noStateStyle = (nullable, label) => {
    if (nullable && Object.prototype.hasOwnProperty.call(nullable, 'state_style')) {
      throw new Error(`${label}: host.js passed state_style to GaugeHost`);
    }
  };
  const expectPalette = (options, expectedWarn, label) => {
    const real = realHostFor(options, 60);
    try {
      if (real.zoneLevel !== 'warn') {
        throw new Error(`${label}: zone was ${real.zoneLevel}, expected warn`);
      }
      if (real.resolvedStyle.palette.warn !== expectedWarn) {
        throw new Error(
          `${label}: warn palette was ${real.resolvedStyle.palette.warn}, expected ${expectedWarn}`,
        );
      }
    } finally {
      real.dispose?.();
    }
  };

  // 1. Standalone with a leftover state_style: stripped from the engine
  // instance (document untouched) and the engine paints the base palette.
  const harness = await loadHost(fixture);
  const standalone = hostFor(harness.hosts, GROUP_MEMBER).options;
  noStateStyle(standalone.instance, 'standalone leftover');
  if (JSON.stringify(item.state_style) !== JSON.stringify(staleStyle)) {
    throw new Error('host.js mutated the document item state_style');
  }
  expectPalette(standalone, baseWarn, 'standalone leftover');

  // 2. A dangling group hint (no matching dash.groups entry) is still not a
  // member: the hint change rebuilds, and state_style stays stripped.
  const dangling = JSON.parse(JSON.stringify(fixture));
  dangling.dash.pages[0].items.find((entry) => entry.gauge_ref === GROUP_MEMBER).group = groupId;
  let before = harness.hosts.length;
  harness.host.setDash(JSON.stringify(dangling.dash));
  if (harness.hosts.length <= before) {
    throw new Error('a placement group hint change did not rebuild the GaugeHost');
  }
  const danglingOptions = hostFor(harness.hosts, GROUP_MEMBER).options;
  noStateStyle(danglingOptions.instance, 'dangling group hint');
  expectPalette(danglingOptions, baseWarn, 'dangling group hint');

  // 3. Add the group membership (dash.groups only changes; the hint already
  // matches): the rebuild preserves and applies the legitimate member look.
  const grouped = JSON.parse(JSON.stringify(dangling));
  grouped.dash.groups = [JSON.parse(JSON.stringify(group))];
  before = harness.hosts.length;
  harness.host.setDash(JSON.stringify(grouped.dash));
  if (harness.hosts.length <= before) {
    throw new Error('a dash.groups membership change did not rebuild the GaugeHost');
  }
  const memberOptions = hostFor(harness.hosts, GROUP_MEMBER).options;
  if (JSON.stringify(memberOptions.instance?.state_style) !== JSON.stringify(staleStyle)) {
    throw new Error('host.js dropped an agreed group member state_style');
  }
  expectPalette(memberOptions, '#ff00ff', 'agreed group member');

  // 4. Membership list still names the placement but its group hint is gone:
  // the two halves disagree, so it is not an agreed member; hint change
  // rebuilds and the stale look is stripped again.
  const hintless = JSON.parse(JSON.stringify(grouped));
  delete hintless.dash.pages[0].items.find((entry) => entry.gauge_ref === GROUP_MEMBER).group;
  before = harness.hosts.length;
  harness.host.setDash(JSON.stringify(hintless.dash));
  if (harness.hosts.length <= before) {
    throw new Error('removing a member group hint did not rebuild the GaugeHost');
  }
  const hintlessOptions = hostFor(harness.hosts, GROUP_MEMBER).options;
  noStateStyle(hintlessOptions.instance, 'unagreed member without hint');
  expectPalette(hintlessOptions, baseWarn, 'unagreed member without hint');

  // 5. Restore agreement: the member look applies again.
  before = harness.hosts.length;
  harness.host.setDash(JSON.stringify(grouped.dash));
  if (harness.hosts.length <= before) {
    throw new Error('restoring a member group hint did not rebuild the GaugeHost');
  }
  const restoredOptions = hostFor(harness.hosts, GROUP_MEMBER).options;
  if (JSON.stringify(restoredOptions.instance?.state_style) !== JSON.stringify(staleStyle)) {
    throw new Error('restored member lost its state_style');
  }
  expectPalette(restoredOptions, '#ff00ff', 'restored member');

  // 6. Geometry alone is not a binding fact: a layout push must not rebuild,
  // and the already-built member host keeps its state_style.
  const moved = JSON.parse(JSON.stringify(grouped));
  moved.dash.pages[0].items.find((entry) => entry.gauge_ref === GROUP_MEMBER).layout =
    { x: 0.12, y: 0.13, w: 0.25, h: 0.26 };
  before = harness.hosts.length;
  harness.host.setDash(JSON.stringify(moved.dash));
  if (harness.hosts.length !== before) {
    throw new Error('a geometry-only push rebuilt the GaugeHost');
  }
  const movedOptions = hostFor(harness.hosts, GROUP_MEMBER).options;
  if (JSON.stringify(movedOptions.instance?.state_style) !== JSON.stringify(staleStyle)) {
    throw new Error('a geometry-only push dropped the member state_style');
  }
  const movedRect = harness.host.instances().find((entry) => entry.gauge_ref === GROUP_MEMBER);
  if (movedRect?.layout.x !== 0.12 || movedRect?.layout.y !== 0.13) {
    throw new Error('a geometry-only push did not update the member placement rect');
  }

  // 7. Leaving the group (hint and membership gone, state_style left behind):
  // the rebuild strips the stale look and the engine paints the base palette.
  const left = JSON.parse(JSON.stringify(grouped));
  delete left.dash.pages[0].items.find((entry) => entry.gauge_ref === GROUP_MEMBER).group;
  delete left.dash.groups;
  before = harness.hosts.length;
  harness.host.setDash(JSON.stringify(left.dash));
  if (harness.hosts.length <= before) {
    throw new Error('leaving a group did not rebuild the GaugeHost');
  }
  const leftOptions = hostFor(harness.hosts, GROUP_MEMBER).options;
  noStateStyle(leftOptions.instance, 'left group leftover');
  expectPalette(leftOptions, baseWarn, 'left group leftover');

  const pushVariant = (bundle, label) => {
    const prior = harness.hosts.length;
    harness.host.setDash(JSON.stringify(bundle.dash));
    if (harness.hosts.length <= prior) {
      throw new Error(`${label}: push did not rebuild the GaugeHost`);
    }
    return hostFor(harness.hosts, GROUP_MEMBER).options;
  };
  const expectMemberStyle = (options, label) => {
    if (JSON.stringify(options.instance?.state_style) !== JSON.stringify(staleStyle)) {
      throw new Error(`${label}: host.js dropped an agreed group member state_style`);
    }
    expectPalette(options, '#ff00ff', label);
  };

  // 8. A member entry naming the same gauge_ref on another page is not this
  // placement's membership.
  {
    const wrongPage = JSON.parse(JSON.stringify(grouped));
    wrongPage.dash.groups[0].members = [{ page_id: 'another-page', gauge_ref: GROUP_MEMBER }];
    const label = 'member on another page';
    const options = pushVariant(wrongPage, label);
    noStateStyle(options.instance, label);
    expectPalette(options, baseWarn, label);
  }

  // 9. Duplicate entries for the same page + gauge still agree.
  {
    const duplicate = JSON.parse(JSON.stringify(grouped));
    duplicate.dash.groups[0].members.push({ page_id: page.id, gauge_ref: GROUP_MEMBER });
    expectMemberStyle(pushVariant(duplicate, 'duplicate members'), 'duplicate members');
  }

  // 10. A non-array dash.groups is not a membership list: host treats it as
  // no groups (the engine never sees the malformed value), and strips the look.
  for (const badGroups of [{ id: groupId, members: group.members }, groupId, 42]) {
    const malformed = JSON.parse(JSON.stringify(grouped));
    malformed.dash.groups = badGroups;
    const label = `non-array dash.groups ${JSON.stringify(badGroups)}`;
    const options = pushVariant(malformed, label);
    noStateStyle(options.instance, label);
    if (options.groups !== null) {
      throw new Error(`${label}: reached GaugeHost as ${JSON.stringify(options.groups)}`);
    }
    expectPalette(options, baseWarn, label);
  }

  // 11. Malformed member ids never match: missing/blank fields and a
  // different numeric page id all fail closed.
  const malformedMembers = [
    ['member missing page_id', { gauge_ref: GROUP_MEMBER }],
    ['member missing gauge_ref', { page_id: page.id }],
    ['member blank page_id', { page_id: '   ', gauge_ref: GROUP_MEMBER }],
    ['member blank gauge_ref', { page_id: page.id, gauge_ref: '\t' }],
    ['member numeric page_id', { page_id: 1, gauge_ref: GROUP_MEMBER }],
  ];
  for (const [label, member] of malformedMembers) {
    const malformed = JSON.parse(JSON.stringify(grouped));
    malformed.dash.groups[0].members = [member];
    const options = pushVariant(malformed, label);
    noStateStyle(options.instance, label);
    expectPalette(options, baseWarn, label);
  }

  // 12. Decoder `Thresholds.text` semantics: numeric group hint/id and
  // whitespace-padded member ids still agree and keep the member look.
  {
    const coerced = JSON.parse(JSON.stringify(grouped));
    coerced.dash.pages[0].items.find((entry) => entry.gauge_ref === GROUP_MEMBER).group = 42;
    coerced.dash.groups[0].id = ' 42 ';
    coerced.dash.groups[0].members = [
      { page_id: ` ${page.id} `, gauge_ref: ` ${GROUP_MEMBER} ` },
    ];
    expectMemberStyle(pushVariant(coerced, 'trimmed/numeric group ids'), 'trimmed/numeric group ids');
  }

  // 13. Both sides missing page_id must not agree on undefined.
  {
    const noPage = JSON.parse(JSON.stringify(fixture));
    const noPageItem = noPage.dash.pages[0].items.find((entry) => entry.gauge_ref === GROUP_MEMBER);
    noPageItem.group = groupId;
    noPageItem.state_style = JSON.parse(JSON.stringify(staleStyle));
    delete noPage.dash.pages[0].id;
    noPage.dash.groups = [{
      id: groupId,
      channel: GROUP_CHANNEL,
      members: [{ gauge_ref: GROUP_MEMBER }],
    }];
    const noPageHarness = await loadHost(noPage);
    const options = hostFor(noPageHarness.hosts, GROUP_MEMBER).options;
    noStateStyle(options.instance, 'missing page_id on both sides');
    expectPalette(options, baseWarn, 'missing page_id on both sides');
  }

  // 14. Both sides missing gauge_ref must not agree on undefined. The gauges
  // map resolves a missing item ref through the legacy "undefined" key, so
  // the host does build and the membership rule is exercised.
  {
    const noRef = JSON.parse(JSON.stringify(fixture));
    noRef.gauges.find((entry) => entry.id === GROUP_MEMBER).id = 'undefined';
    const noRefItem = noRef.dash.pages[0].items.find((entry) => entry.gauge_ref === GROUP_MEMBER);
    delete noRefItem.gauge_ref;
    noRefItem.group = groupId;
    noRefItem.state_style = JSON.parse(JSON.stringify(staleStyle));
    noRef.dash.groups = [{
      id: groupId,
      channel: GROUP_CHANNEL,
      members: [{ page_id: page.id }],
    }];
    const noRefHarness = await loadHost(noRef);
    const options = hostFor(noRefHarness.hosts, 'undefined').options;
    noStateStyle(options.instance, 'missing gauge_ref on both sides');
    expectPalette(options, baseWarn, 'missing gauge_ref on both sides');
  }

  // 15. A whitespace-padded item gauge_ref still matches its trimmed member
  // entry (both sides read through Thresholds.text).
  {
    const padded = JSON.parse(JSON.stringify(fixture));
    const paddedId = ` ${GROUP_MEMBER} `;
    padded.gauges.find((entry) => entry.id === GROUP_MEMBER).id = paddedId;
    const paddedItem = padded.dash.pages[0].items.find((entry) => entry.gauge_ref === GROUP_MEMBER);
    paddedItem.gauge_ref = paddedId;
    paddedItem.group = groupId;
    paddedItem.state_style = JSON.parse(JSON.stringify(staleStyle));
    padded.dash.groups = [JSON.parse(JSON.stringify(group))];
    padded.dash.groups[0].members = [{ page_id: page.id, gauge_ref: GROUP_MEMBER }];
    const paddedHarness = await loadHost(padded);
    const options = hostFor(paddedHarness.hosts, paddedId).options;
    expectMemberStyle(options, 'trimmed item gauge_ref');
  }

  return { gauge: GROUP_MEMBER, baseWarn, memberWarn: '#ff00ff' };
}

// --- malformed/legacy group documents (normalized membership) ---------------

/**
 * Legacy/malformed dash groups must not take the dashboard down: member arrays
 * with `null`/primitive entries are sanitized to a safe shape, malformed
 * groups are dropped, and normalized ids (trimmed strings, numeric coercion —
 * the decoder's `Thresholds.text` rule) make the host's `state_style`
 * membership and the engine's exact `===` group lookup agree end-to-end,
 * including the group's threshold zones (not only the member look).
 */
async function verifyGroupSanitization(bundle) {
  const base = JSON.parse(JSON.stringify(bundle));
  const page = base.dash?.pages?.[0];
  const item = page?.items?.find((entry) => entry.gauge_ref === GROUP_MEMBER);
  const gauge = (base.gauges ?? []).find((entry) => entry.id === GROUP_MEMBER);
  if (!page || !item || !gauge) {
    throw new Error(`fixture has no placed ${GROUP_MEMBER} for the group sanitize pin`);
  }

  gauge.style = {
    ...(gauge.style ?? {}),
    palette: { ...(gauge.style?.palette ?? {}), warn: '#111111' },
  };
  gauge.data.warn = 50;
  item.state_style = {
    warn: { style: { palette: { warn: '#ff00ff' } } },
    crit: { style: { palette: { crit: '#00ffff' } } },
  };

  const groupId = 'coolant-sanitize';
  const validMember = { page_id: page.id, gauge_ref: GROUP_MEMBER };
  const makeGroup = (overrides = {}) => ({
    id: groupId,
    channel: GROUP_CHANNEL,
    range: { min: 0, max: 280 },
    low_crit: 32,
    low_warn: 150,
    warn: 230,
    crit: 250,
    jitter: { low_warn: 2, warn: 1.5, crit: 1 },
    members: [validMember],
    ...overrides,
  });
  item.group = groupId;

  const realAt = (options, value) => {
    const real = new GaugeCore.GaugeHost({
      canvas: makeCanvas(),
      gauge: options.gauge,
      dashboardDefaults: options.dashboardDefaults,
      instance: options.instance,
      groups: options.groups,
      pageId: options.pageId,
      valueProvider: null,
      inputValueProvider: null,
      channelSource: { getValue: (name) => (name === GROUP_CHANNEL ? value : undefined) },
      createSandboxRunner,
      createStaticCanvas: (w, h) => {
        const c = makeCanvas();
        c.width = w;
        c.height = h;
        return c;
      },
    });
    real.resize(240, 120, 1);
    real.render(1000);
    const outcome = {
      group: real.groupBinding?.id ?? null,
      zone: real.zoneLevel,
      paletteWarn: real.resolvedStyle?.palette?.warn,
    };
    real.dispose?.();
    return outcome;
  };

  // 1. Malformed member entries never crash the build; other gauges still
  // get their hosts, and only valid member objects survive sanitization.
  for (const [label, members, expectMember] of [
    ['null member', [null], false],
    ['string member', ['x'], false],
    [
      'mixed malformed + valid members',
      [null, 'x', 7, [], null, { page_id: '   ', gauge_ref: GROUP_MEMBER }, validMember],
      true,
    ],
  ]) {
    const doc = JSON.parse(JSON.stringify(base));
    doc.dash.groups = [makeGroup({ members })];
    const before = JSON.stringify(doc.dash);
    const harness = await loadHost(doc);
    if (JSON.stringify(doc.dash) !== before) {
      throw new Error(`${label}: host.js mutated the dash document`);
    }
    if (harness.hosts.length === 0) {
      throw new Error(`${label}: malformed group members left no GaugeHost built`);
    }
    const memberHost = hostFor(harness.hosts, GROUP_MEMBER);
    hostFor(harness.hosts, GROUP_NON_MEMBER);
    const options = memberHost.options;
    const expectedMembers = expectMember ? [validMember] : [];
    if (JSON.stringify(options.groups?.[0]?.members) !== JSON.stringify(expectedMembers)) {
      throw new Error(`${label}: sanitized members were ` +
        `${JSON.stringify(options.groups?.[0]?.members)}, expected ${JSON.stringify(expectedMembers)}`);
    }
    const result = realAt(options, 10);
    if (expectMember) {
      if (!options.instance?.state_style) {
        throw new Error(`${label}: agreed member lost state_style`);
      }
      if (result.group !== groupId || result.zone !== 'low_crit') {
        throw new Error(`${label}: engine did not bind the group thresholds ` +
          `(group ${result.group}, zone ${result.zone})`);
      }
    } else {
      if (options.instance && Object.prototype.hasOwnProperty.call(options.instance, 'state_style')) {
        throw new Error(`${label}: malformed-only membership kept state_style`);
      }
      if (result.group !== null || result.zone !== 'normal') {
        throw new Error(`${label}: malformed-only membership bound a group ` +
          `(group ${result.group}, zone ${result.zone})`);
      }
    }
  }

  // 2. Malformed group objects are dropped; the valid group survives unchanged
  // (valid groups keep their exact shape) and the other gauges still build.
  {
    const valid = makeGroup();
    const doc = JSON.parse(JSON.stringify(base));
    doc.dash.groups = [null, 42, 'x', [], { id: 'broken', members: 'nope' }, 0, valid];
    const harness = await loadHost(doc);
    hostFor(harness.hosts, GROUP_NON_MEMBER);
    const options = hostFor(harness.hosts, GROUP_MEMBER).options;
    if (JSON.stringify(options.groups) !== JSON.stringify([valid])) {
      throw new Error(`malformed groups were not dropped cleanly: ${JSON.stringify(options.groups)}`);
    }
    if (realAt(options, 10).zone !== 'low_crit') {
      throw new Error('the surviving valid group did not bind its thresholds');
    }
  }

  // 3. Decoder `Thresholds.text`/`doubleOrNull` coercion: padded and numeric
  // page/gauge ids, a numeric group hint plus padded id, and text-form
  // thresholds still agree between host membership and the engine's exact
  // lookup — the engine really evaluates the group's thresholds/zones.
  {
    const doc = JSON.parse(JSON.stringify(base));
    const cPage = doc.dash.pages[0];
    const cItem = cPage.items.find((entry) => entry.gauge_ref === GROUP_MEMBER);
    const cGauge = (doc.gauges ?? []).find((entry) => entry.id === GROUP_MEMBER);
    const numericPageId = 123;
    const numericGaugeId = 456;
    cPage.id = numericPageId;
    cItem.gauge_ref = numericGaugeId;
    cItem.group = 42;
    cItem.state_style = { warn: { style: { palette: { warn: '#00ff00' } } } };
    cGauge.id = numericGaugeId;
    doc.dash.groups = [{
      id: ' 42 ',
      channel: ` ${GROUP_CHANNEL} `,
      fallbacks: [' CLT ', 7, '   ', null, 'alt'],
      range: { min: '0', max: '280' },
      low_crit: ' 10 ',
      low_warn: 40,
      warn: 230,
      crit: 250,
      jitter: { low_warn: ' 2 ', crit: 1 },
      members: [{ page_id: ` ${numericPageId} `, gauge_ref: ` ${numericGaugeId} ` }],
    }];
    const harness = await loadHost(doc);
    hostFor(harness.hosts, GROUP_NON_MEMBER);
    const options = hostFor(harness.hosts, numericGaugeId).options;
    const clean = options.groups?.[0];
    if (options.pageId !== String(numericPageId) || options.gauge?.id !== String(numericGaugeId)) {
      throw new Error(`engine keys were not normalized: page ` +
        `${JSON.stringify(options.pageId)}, gauge ${JSON.stringify(options.gauge?.id)}`);
    }
    if (!clean || clean.id !== '42' || clean.channel !== GROUP_CHANNEL ||
        clean.low_crit !== 10 || clean.low_warn !== 40 ||
        JSON.stringify(clean.fallbacks) !== JSON.stringify(['CLT', '7', 'alt']) ||
        clean.range?.min !== 0 || clean.range?.max !== 280 ||
        clean.jitter?.low_warn !== 2 || clean.jitter?.crit !== 1) {
      throw new Error(`padded/numeric group was not normalized: ${JSON.stringify(clean)}`);
    }
    if (!options.instance?.state_style) {
      throw new Error('padded/numeric ids ceased to agree on host state_style membership');
    }
    // 25 is above low_crit=10 and at/below low_warn=40: the group calls it
    // low_warn while the gauge document's own warn=50 calls it normal.
    const result = realAt(options, 25);
    if (result.group !== '42' || result.zone !== 'low_warn') {
      throw new Error(`engine did not bind the normalized group thresholds: ` +
        `group ${result.group}, zone ${result.zone}`);
    }
  }

  // 4. Malformed group fields are normalized or dropped without reaching the
  // engine as NaN/strings/non-iterables.
  {
    const doc = JSON.parse(JSON.stringify(base));
    doc.dash.groups = [makeGroup({
      channel: 42,
      fallbacks: 99,
      range: { min: 'x', max: 10 },
      low_crit: 'bad',
      low_warn: ' 15 ',
      warn: null,
      crit: {},
      jitter: { warn: 'bad', crit: 1 },
    })];
    const harness = await loadHost(doc);
    hostFor(harness.hosts, GROUP_NON_MEMBER);
    const options = hostFor(harness.hosts, GROUP_MEMBER).options;
    const clean = options.groups?.[0];
    if (!clean || clean.channel !== '42' || clean.low_warn !== 15 ||
        Object.prototype.hasOwnProperty.call(clean, 'low_crit') ||
        Object.prototype.hasOwnProperty.call(clean, 'warn') ||
        Object.prototype.hasOwnProperty.call(clean, 'crit') ||
        Object.prototype.hasOwnProperty.call(clean, 'range') ||
        Object.prototype.hasOwnProperty.call(clean, 'fallbacks') ||
        JSON.stringify(clean.jitter) !== JSON.stringify({ crit: 1 })) {
      throw new Error(`malformed group fields were not sanitized: ${JSON.stringify(clean)}`);
    }
  }

  // 5. A placement that does not name the group (missing, blank or different
  // `group` hint) keeps its state_style stripped and must not bind the group's
  // thresholds/zones through the engine's members-only lookup.
  for (const [label, hint] of [
    ['missing hint', undefined],
    ['blank hint', '   '],
    ['mismatched hint', 'another-group'],
  ]) {
    const doc = JSON.parse(JSON.stringify(base));
    const mismatchItem = doc.dash.pages[0].items.find((entry) => entry.gauge_ref === GROUP_MEMBER);
    if (hint === undefined) delete mismatchItem.group;
    else mismatchItem.group = hint;
    doc.dash.groups = [makeGroup()];
    const harness = await loadHost(doc);
    hostFor(harness.hosts, GROUP_NON_MEMBER);
    const options = hostFor(harness.hosts, GROUP_MEMBER).options;
    if (options.groups?.[0]?.members?.length !== 0) {
      throw new Error(`${label}: unagreed placement stayed in engine members: ` +
        `${JSON.stringify(options.groups?.[0]?.members)}`);
    }
    if (options.instance && Object.prototype.hasOwnProperty.call(options.instance, 'state_style')) {
      throw new Error(`${label}: unagreed placement kept state_style`);
    }
    const result = realAt(options, 10);
    if (result.group !== null || result.zone !== 'normal') {
      throw new Error(`${label}: engine bound the group despite the hint mismatch ` +
        `(group ${result.group}, zone ${result.zone})`);
    }
  }

  // 6. Groups without a valid normalized id or channel are dropped entirely.
  for (const [label, mutate] of [
    ['missing id', (group) => { delete group.id; }],
    ['blank id', (group) => { group.id = '   '; }],
    ['object id', (group) => { group.id = {}; }],
    ['invalid id', (group) => { group.id = null; }],
    ['missing channel', (group) => { delete group.channel; }],
    ['blank channel', (group) => { group.channel = '   '; }],
    ['null channel', (group) => { group.channel = null; }],
  ]) {
    const doc = JSON.parse(JSON.stringify(base));
    const group = makeGroup();
    mutate(group);
    doc.dash.groups = [group];
    const harness = await loadHost(doc);
    hostFor(harness.hosts, GROUP_NON_MEMBER);
    const options = hostFor(harness.hosts, GROUP_MEMBER).options;
    if (JSON.stringify(options.groups) !== JSON.stringify([])) {
      throw new Error(`${label}: invalid group was not dropped: ${JSON.stringify(options.groups)}`);
    }
    if (options.instance && Object.prototype.hasOwnProperty.call(options.instance, 'state_style')) {
      throw new Error(`${label}: dropped group still kept state_style`);
    }
    const result = realAt(options, 10);
    if (result.group !== null || result.zone !== 'normal') {
      throw new Error(`${label}: dropped group still bound the engine ` +
        `(group ${result.group}, zone ${result.zone})`);
    }
  }

  // 7. Padded/numeric normalized ids must agree on the hint too: a mismatch
  // stays unbound, while padded matching hints both sides still bind zones.
  {
    const mismatched = JSON.parse(JSON.stringify(base));
    const mPage = mismatched.dash.pages[0];
    const mItem = mPage.items.find((entry) => entry.gauge_ref === GROUP_MEMBER);
    const mGauge = (mismatched.gauges ?? []).find((entry) => entry.id === GROUP_MEMBER);
    mPage.id = 123;
    mItem.gauge_ref = 456;
    mGauge.id = 456;
    mItem.group = ' 43 ';
    mItem.state_style = { warn: { style: { palette: { warn: '#00ff00' } } } };
    mismatched.dash.groups = [{
      id: ' 42 ',
      channel: ` ${GROUP_CHANNEL} `,
      low_crit: 10,
      low_warn: 40,
      warn: 230,
      crit: 250,
      members: [{ page_id: ' 123 ', gauge_ref: ' 456 ' }],
    }];
    const mismatchHarness = await loadHost(mismatched);
    hostFor(mismatchHarness.hosts, GROUP_NON_MEMBER);
    const mismatchOptions = hostFor(mismatchHarness.hosts, 456).options;
    if (mismatchOptions.groups?.[0]?.members?.length !== 0) {
      throw new Error('padded/numeric hint mismatch kept an engine member: ' +
        JSON.stringify(mismatchOptions.groups?.[0]?.members));
    }
    if (mismatchOptions.instance &&
        Object.prototype.hasOwnProperty.call(mismatchOptions.instance, 'state_style')) {
      throw new Error('padded/numeric hint mismatch kept state_style');
    }
    const mismatchResult = realAt(mismatchOptions, 25);
    if (mismatchResult.group !== null || mismatchResult.zone !== 'normal') {
      throw new Error('padded/numeric hint mismatch bound a group: ' +
        `group ${mismatchResult.group}, zone ${mismatchResult.zone}`);
    }

    const agreeing = JSON.parse(JSON.stringify(base));
    const aPage = agreeing.dash.pages[0];
    const aItem = aPage.items.find((entry) => entry.gauge_ref === GROUP_MEMBER);
    const aGauge = (agreeing.gauges ?? []).find((entry) => entry.id === GROUP_MEMBER);
    aPage.id = 123;
    aItem.gauge_ref = 456;
    aGauge.id = 456;
    aItem.group = ' 42 ';
    aItem.state_style = { warn: { style: { palette: { warn: '#00ff00' } } } };
    agreeing.dash.groups = [{
      id: 42,
      channel: ` ${GROUP_CHANNEL} `,
      low_crit: ' 10 ',
      low_warn: 40,
      warn: 230,
      crit: 250,
      members: [{ page_id: ' 123 ', gauge_ref: ' 456 ' }],
    }];
    const agreeHarness = await loadHost(agreeing);
    hostFor(agreeHarness.hosts, GROUP_NON_MEMBER);
    const agreeOptions = hostFor(agreeHarness.hosts, 456).options;
    if (!agreeOptions.instance?.state_style) {
      throw new Error('padded/numeric matching hints ceased to agree on state_style');
    }
    if (agreeOptions.groups?.[0]?.id !== '42' ||
        JSON.stringify(agreeOptions.groups?.[0]?.members) !==
          JSON.stringify([{ page_id: '123', gauge_ref: '456' }])) {
      throw new Error(`padded/numeric agreeing group was not normalized: ` +
        JSON.stringify(agreeOptions.groups?.[0]));
    }
    const agreeResult = realAt(agreeOptions, 25);
    if (agreeResult.group !== '42' || agreeResult.zone !== 'low_warn') {
      throw new Error('padded/numeric matching hints did not bind group zones: ' +
        `group ${agreeResult.group}, zone ${agreeResult.zone}`);
    }
  }

  return { gauge: GROUP_MEMBER, malformedMembersSafe: true, coercedGroup: '42' };
}

// --- label & pictogram (issue #64 / #44) ------------------------------------

/**
 * A canvas that records embedded-image draws and the alpha each was drawn at,
 * plus the text, paint styles, shadows and fill/stroke calls the circular
 * renderers emit. Existing pins only read `draws`; the analog pins read the
 * rest to prove a token reached the canvas.
 */
function makeImageCanvas() {
  const canvas = {
    width: 0,
    height: 0,
    draws: [],
    texts: [],
    strokeTexts: [],
    fills: [],
    strokes: [],
    fonts: [],
    shadowBlurs: [],
    alphaSets: [],
    arcs: [],
  };
  let alpha = 1;
  const alphas = [];
  const ctx = new Proxy(
    { canvas },
    {
      get(target, prop) {
        if (prop in target) return target[prop];
        if (prop === 'measureText') return () => ({ width: 8 });
        if (prop === 'createLinearGradient' || prop === 'createRadialGradient') {
          return () => ({ addColorStop: () => {} });
        }
        if (prop === 'save') return () => { alphas.push(alpha); return 0; };
        if (prop === 'restore') return () => { if (alphas.length) alpha = alphas.pop(); return 0; };
        if (prop === 'drawImage') {
          return (image, dx, dy, dw, dh) => {
            canvas.draws.push({ image, alpha, dx, dy, dw, dh });
            return 5;
          };
        }
        if (prop === 'fillText') {
          return (text, x, y) => {
            canvas.texts.push({
              text: String(text),
              x,
              y,
              alpha,
              fillStyle: target.fillStyle,
            });
            return 3;
          };
        }
        if (prop === 'strokeText') {
          return (text, x, y) => {
            canvas.strokeTexts.push({
              text: String(text),
              x,
              y,
              alpha,
              strokeStyle: target.strokeStyle,
            });
            return 3;
          };
        }
        if (prop === 'arc') {
          return (...args) => {
            canvas.arcs.push(args.map((value) => Number(value)));
            return args.length;
          };
        }
        if (prop === 'fill') {
          return (...args) => {
            canvas.fills.push({ fillStyle: target.fillStyle, alpha });
            return args.length;
          };
        }
        if (prop === 'stroke') {
          return (...args) => {
            canvas.strokes.push({ strokeStyle: target.strokeStyle, alpha });
            return args.length;
          };
        }
        return (...args) => args.length;
      },
      set(target, prop, value) {
        if (prop === 'globalAlpha') {
          alpha = Number(value);
          canvas.alphaSets.push(alpha);
        }
        if (prop === 'font') canvas.fonts.push(String(value));
        if (prop === 'shadowBlur') {
          canvas.shadowBlurs.push({ blur: Number(value), colour: target.shadowColor });
        }
        target[prop] = value;
        return true;
      },
    },
  );
  canvas.getContext = () => ctx;
  return canvas;
}

/** The asset ids drawn by the last frame, resolved from the decoded data URLs. */
function drawnAssetIds(canvas, gauge) {
  const byData = new Map((gauge.assets?.images ?? []).map((asset) => [asset.data, asset.id]));
  return canvas.draws
    .filter((draw) => draw.image && typeof draw.image.src === 'string')
    .map((draw) => {
      const comma = draw.image.src.indexOf('base64,');
      const data = comma >= 0 ? draw.image.src.slice(comma + 7) : '';
      return byData.get(data) ?? data;
    });
}

function makeRealHost(gauge, { values = {}, valueProvider, groups, instance, pageId } = {}) {
  const canvas = makeImageCanvas();
  const statics = [];
  const host = new GaugeCore.GaugeHost({
    canvas,
    gauge,
    dashboardDefaults: null,
    instance: instance ?? null,
    groups: groups ?? null,
    pageId: pageId ?? null,
    valueProvider: valueProvider ?? (() => undefined),
    inputValueProvider: () => undefined,
    channelSource: { getValue: (name) => values[String(name)] },
    createSandboxRunner,
    createStaticCanvas: (w, h) => {
      const c = makeImageCanvas();
      c.width = w;
      c.height = h;
      statics.push(c);
      return c;
    },
  });
  host.resize(160, 160, 1);
  return { host, canvas, statics };
}

/** Drives the five threshold states and returns the art drawn for each. */
function sweepPictogramStates(gauge) {
  const values = { coolant: 10 };
  const { host, canvas } = makeRealHost(gauge, { values });
  const expected = [
    [10, 'low_crit'],
    [100, 'low_warn'],
    [200, 'normal'],
    [240, 'warn'],
    [260, 'crit'],
  ];
  const seen = {};
  let now = 1000;
  for (const [value, state] of expected) {
    values.coolant = value;
    now += 16;
    canvas.draws.length = 0;
    host.render(now);
    if (host.zoneLevel !== state) {
      throw new Error(`pictogram at ${value} reports ${host.zoneLevel}, not ${state}`);
    }
    const draws = canvas.draws.filter((draw) => draw.image && typeof draw.image.src === 'string');
    if (draws.length !== 1) {
      throw new Error(`pictogram at ${state} drew ${draws.length} artworks, expected 1`);
    }
    const ids = drawnAssetIds(canvas, gauge);
    if (ids.length !== 1) {
      throw new Error(`pictogram at ${state} drew ${JSON.stringify(ids)}`);
    }
    seen[state] = { id: ids[0], alpha: draws[0].alpha };
  }
  host.dispose?.();
  return seen;
}

/**
 * Re-vendored engine pin (issue #64): a label draws its authored text with its
 * resolved typography, and a pictogram swaps per-state art through the five
 * thresholds, including the documented fallbacks (unset alert states borrow
 * the on-art in warn -> crit -> low_warn -> low_crit order; unset normal borrows
 * the on-art dimmed by `style.lamp.off_dim`). The documents come from the
 * committed LibreTune label-pictogram fixture, and the editor's gauge-document
 * push path is checked to rebuild the host for both renderers.
 */
async function verifyLabelPictogram() {
  const fixturePath = fileURLToPath(new URL('docs/spec/fixtures/label-pictogram.gdash', root));
  const fixture = JSON.parse(readFileSync(fixturePath, 'utf8'));
  const labelGauge = (fixture.gauges ?? []).find((gauge) => gauge.renderer?.id === 'label');
  const pictogramGauge = (fixture.gauges ?? []).find((gauge) => gauge.renderer?.id === 'pictogram');
  if (!labelGauge || !pictogramGauge) {
    throw new Error('label-pictogram.gdash must carry one label and one pictogram gauge');
  }

  const harness = await loadHost(fixture);
  const labelOptions = hostFor(harness.hosts, labelGauge.id).options;
  const pictogramOptions = hostFor(harness.hosts, pictogramGauge.id).options;
  if (labelOptions.gauge?.style?.label?.text !== 'Coolant °F') {
    throw new Error('host.js did not pass the label document to GaugeHost');
  }
  if (pictogramOptions.gauge?.style?.pictogram?.images?.warn !== 'pict-warn') {
    throw new Error('host.js did not pass the pictogram document to GaugeHost');
  }

  // Draw the fixture's label exactly as authored: text (not the gauge name),
  // size .55 of the short edge and centre alignment. A label is static-only,
  // so its text is drawn into the offscreen static canvas.
  const labelStatic = [];
  const labelHost = new GaugeCore.GaugeHost({
    canvas: makeTextCanvas(),
    gauge: labelGauge,
    dashboardDefaults: null,
    instance: null,
    valueProvider: () => undefined,
    inputValueProvider: () => undefined,
    channelSource: { getValue: () => undefined },
    createSandboxRunner,
    createStaticCanvas: (w, h) => {
      const c = makeTextCanvas();
      c.width = w;
      c.height = h;
      labelStatic.push(c);
      return c;
    },
  });
  labelHost.resize(400, 120, 1);
  labelHost.render(1000);
  const labelStyle = labelHost.resolvedStyle?.label;
  if (!labelStyle || labelStyle.text !== 'Coolant °F') {
    throw new Error(`the label resolved no authored text (${labelStyle?.text})`);
  }
  if (labelStyle.size !== 0.55 || labelStyle.align !== 'center') {
    throw new Error(`the label resolved size/align ${labelStyle.size}/${labelStyle.align}`);
  }
  const labelCanvas = labelStatic[0];
  const drawnLabel = labelCanvas?.texts.find((entry) => entry.text === 'Coolant °F');
  if (!drawnLabel) {
    throw new Error(`the label drew ${JSON.stringify((labelCanvas?.texts ?? []).map((entry) => entry.text))}`);
  }
  if (Math.abs(drawnLabel.x - 200) > 0.5) {
    throw new Error(`the centred label drew at x=${drawnLabel.x}, not 200`);
  }
  const plainFont = labelCanvas.fonts.find((font) => font.includes(' 66px ') &&
    font.includes('"IBM Plex Sans"'));
  if (!plainFont) {
    throw new Error(`the label drew without its .55 short-edge size (saw ${JSON.stringify(labelCanvas.fonts)})`);
  }
  labelHost.dispose?.();

  // A label typography edit through the shipped host rebuilds, draws the
  // authored type (family/weight/italic/size/alignment), and an unchanged push
  // does not.
  const editedLabel = JSON.parse(JSON.stringify(labelGauge));
  editedLabel.style.label = {
    text: 'Coolant °F',
    font: { family: 'Dash Sans', weight: 700, italic: true, tracking: 0.02 },
    size: 0.4,
    align: 'right',
  };
  const labelBefore = harness.hosts.length;
  if (!harness.host.setGauges([editedLabel])) {
    throw new Error('a label typography edit through setGauges reported no rebuild');
  }
  if (harness.hosts.length <= labelBefore) {
    throw new Error('a label typography edit did not rebuild the GaugeHost');
  }
  const editedLabelOptions = hostFor(harness.hosts, labelGauge.id).options;
  const editedStatic = [];
  const editedHost = new GaugeCore.GaugeHost({
    canvas: makeTextCanvas(),
    gauge: editedLabelOptions.gauge,
    dashboardDefaults: null,
    instance: null,
    valueProvider: () => undefined,
    inputValueProvider: () => undefined,
    channelSource: { getValue: () => undefined },
    createSandboxRunner,
    createStaticCanvas: (w, h) => {
      const c = makeTextCanvas();
      c.width = w;
      c.height = h;
      editedStatic.push(c);
      return c;
    },
  });
  editedHost.resize(400, 120, 1);
  editedHost.render(1000);
  const editedStyle = editedHost.resolvedStyle?.label;
  if (editedStyle?.font?.family !== 'Dash Sans' || editedStyle.font.weight !== 700 ||
      editedStyle.font.italic !== true || editedStyle.font.tracking !== 0.02 ||
      editedStyle.size !== 0.4 || editedStyle.align !== 'right') {
    throw new Error(`the edited label resolved ${JSON.stringify(editedStyle)}`);
  }
  const editedCanvas = editedStatic[0];
  const editedText = editedCanvas?.texts.find((entry) => entry.text === 'Coolant °F');
  if (!editedText) throw new Error('the edited label drew no authored text');
  if (Math.abs(editedText.x - 400 * 0.97) > 0.5) {
    throw new Error(`the right-aligned label drew at x=${editedText.x}, not 388`);
  }
  const editedFont = editedCanvas.fonts.find((font) =>
    font.includes('italic 700 48px') && font.includes('"Dash Sans"'));
  if (!editedFont) {
    throw new Error(`the edited label drew without its authored type (saw ${JSON.stringify(editedCanvas.fonts)})`);
  }
  editedHost.dispose?.();
  const settledLabel = harness.hosts.length;
  harness.host.setGauges([editedLabel]);
  if (harness.hosts.length !== settledLabel) {
    throw new Error('an unchanged label push rebuilt the GaugeHost');
  }

  // Five authored art states, selected by the five thresholds.
  const full = sweepPictogramStates(pictogramGauge);
  const expectedFull = {
    low_crit: 'pict-low-crit',
    low_warn: 'pict-low-warn',
    normal: 'pict-normal',
    warn: 'pict-warn',
    crit: 'pict-crit',
  };
  for (const [state, id] of Object.entries(expectedFull)) {
    if (full[state].id !== id || full[state].alpha !== 1) {
      throw new Error(`pictogram ${state} drew ${JSON.stringify(full[state])}, expected ${id} at alpha 1`);
    }
  }

  // Fallback: unset alert states borrow the on-art (crit here, since warn is
  // unset), and normal uses its own off-art.
  const twoArt = JSON.parse(JSON.stringify(pictogramGauge));
  twoArt.style.pictogram.images = { crit: 'pict-crit', normal: 'pict-normal' };
  const two = sweepPictogramStates(twoArt);
  for (const state of ['low_crit', 'low_warn', 'warn', 'crit']) {
    if (two[state].id !== 'pict-crit' || two[state].alpha !== 1) {
      throw new Error(`two-art pictogram ${state} drew ${JSON.stringify(two[state])}, expected pict-crit`);
    }
  }
  if (two.normal.id !== 'pict-normal' || two.normal.alpha !== 1) {
    throw new Error(`two-art normal drew ${JSON.stringify(two.normal)}`);
  }

  // Fallback: an unset normal borrows the on-art dimmed by style.lamp.off_dim.
  const oneArt = JSON.parse(JSON.stringify(pictogramGauge));
  oneArt.style.pictogram.images = { warn: 'pict-warn' };
  oneArt.style.lamp = { off_dim: 0.2 };
  const one = sweepPictogramStates(oneArt);
  if (one.normal.id !== 'pict-warn' || Math.abs(one.normal.alpha - 0.2) > 1e-9) {
    throw new Error(`one-art normal drew ${JSON.stringify(one.normal)}, expected pict-warn at alpha 0.2`);
  }
  for (const state of ['low_crit', 'low_warn', 'warn', 'crit']) {
    if (one[state].id !== 'pict-warn' || one[state].alpha !== 1) {
      throw new Error(`one-art ${state} drew ${JSON.stringify(one[state])}`);
    }
  }

  // A pictogram art edit through the shipped host rebuilds (style.pictogram —
  // and its artwork — are constructor inputs).
  const editedPictogram = JSON.parse(JSON.stringify(pictogramGauge));
  editedPictogram.style.pictogram.images.warn = 'pict-crit';
  const pictogramBefore = harness.hosts.length;
  if (!harness.host.setGauges([editedPictogram])) {
    throw new Error('a pictogram art edit through setGauges reported no rebuild');
  }
  if (harness.hosts.length <= pictogramBefore) {
    throw new Error('a pictogram art edit did not rebuild the GaugeHost');
  }

  // Group member: the pictogram's art is its own, while the state comes from
  // the group's thresholds (the groups machinery already on the vendor path).
  const memberGauge = JSON.parse(JSON.stringify(pictogramGauge));
  memberGauge.data.low_crit = 0;
  memberGauge.data.low_warn = 0;
  memberGauge.data.warn = 9999;
  memberGauge.data.crit = 9999;
  const group = {
    id: 'pictogram-group',
    channel: 'coolant',
    range: { min: 0, max: 280 },
    low_crit: 32,
    low_warn: 150,
    warn: 230,
    crit: 250,
    members: [{ page_id: 'main', gauge_ref: memberGauge.id }],
  };
  const memberValues = { coolant: 10 };
  const member = makeRealHost(memberGauge, {
    values: memberValues,
    groups: [group],
    instance: { group: group.id },
    pageId: 'main',
  });
  if (member.host.groupBinding?.id !== group.id) {
    throw new Error(`the pictogram group member resolved ${member.host.groupBinding?.id}`);
  }
  let now = 1000;
  for (const [value, state, id] of [
    [10, 'low_crit', 'pict-low-crit'],
    [200, 'normal', 'pict-normal'],
    [260, 'crit', 'pict-crit'],
  ]) {
    memberValues.coolant = value;
    now += 16;
    member.canvas.draws.length = 0;
    member.host.render(now);
    if (member.host.zoneLevel !== state) {
      throw new Error(`the pictogram member at ${value} reports ${member.host.zoneLevel}, not ${state}`);
    }
    const ids = drawnAssetIds(member.canvas, memberGauge);
    if (ids.length !== 1 || ids[0] !== id) {
      throw new Error(`the pictogram member at ${state} drew ${JSON.stringify(ids)}, expected ${id}`);
    }
  }
  member.host.dispose?.();

  return { label: labelGauge.id, text: 'Coolant °F', font: editedFont, pictogram: pictogramGauge.id };
}

// --- the live-mode seam ------------------------------------------------------

/**
 * While the link is Live, Kotlin pushes `setMode('channels')` on every
 * `LinkState.Live` refresh — twice a second, by design, because the chrome
 * bar's Hz readout rides the same state object. Every push crosses the
 * `evaluateJavascript` bridge, so the surface must treat a repeated call for
 * its current mode as a no-op: `buildHosts` blanks the stage, and a rebuild at
 * 2 Hz is the gauges flickering on and off for as long as the car is connected.
 */
async function verifyModeStability(bundle) {
  const harness = await loadHost(bundle);
  const built = () => harness.hosts.length;

  // The transition into live data builds the channels-mode hosts.
  harness.host.replaceValues({ rpm: 3000 });
  harness.host.setMode('channels');
  const live = built();
  if (live === 0) throw new Error('no hosts built in channels mode');

  // Five consecutive Live refreshes, each re-pushing the mode.
  for (let i = 0; i < 5; i += 1) {
    harness.host.replaceValues({ rpm: 3000 + i });
    harness.host.setMode('channels');
  }
  if (built() !== live) {
    throw new Error(
      `a repeated setMode('channels') rebuilt the surface ` +
        `(${built()} hosts built over ${live}) — the dash blanks on every live refresh`,
    );
  }

  // Crossing back to test mode is a real transition and must rebuild…
  harness.host.setMode('test');
  if (built() === live) throw new Error('crossing channels -> test did not rebuild the surface');
  const test = built();
  // …but repeating the same mode again must not.
  for (let i = 0; i < 5; i += 1) harness.host.setMode('test');
  if (built() !== test) {
    throw new Error(`a repeated setMode('test') rebuilt the surface (${built()} over ${test})`);
  }

  return { hosts: live };
}

// --- gesture zones (issue #67) -----------------------------------------------

/**
 * The top system inset belongs to Android: `setSafeInset(top)` defines the
 * region, and a swipe whose origin sits inside it (originY < inset) must never
 * call `GyattBridge.showChrome`. A swipe originating at or below the inset is
 * canvas and behaves as before. The pure predicate's boundary (origin above,
 * at and below the inset) is exercised through the real pointer handlers and a
 * recording `showChrome` bridge call.
 */
async function verifyGestureZones(bundle) {
  const harness = await loadHost(bundle);
  const swipe = (fromX, fromY, toX, toY) => {
    const before = harness.chromeRequests.length;
    harness.stage.dispatch('pointerdown', { clientX: fromX, clientY: fromY });
    harness.stage.dispatch('pointerup', { clientX: toX, clientY: toY });
    return harness.chromeRequests.length - before;
  };

  // With no pushed inset (0), any canvas-origin downward swipe opens chrome.
  if (swipe(100, 10, 100, 100) !== 1) {
    throw new Error('a downward canvas swipe without an inset did not ask for chrome');
  }
  if (swipe(10, 10, 200, 100) !== 0) {
    throw new Error('a horizontal-dominant swipe opened chrome');
  }
  if (swipe(100, 10, 100, 50) !== 0) {
    throw new Error('a swipe shorter than the 48 px threshold opened chrome');
  }

  // The bridge push reserves the top inset: origin above it belongs to Android;
  // origin exactly at or below it is canvas.
  harness.host.setSafeInset(40);
  if (swipe(100, 10, 100, 110) !== 0) {
    throw new Error('a swipe originating above the top inset opened app chrome');
  }
  if (swipe(100, 40, 100, 140) !== 1) {
    throw new Error('a swipe originating at the top inset boundary did not open chrome');
  }
  if (swipe(100, 60, 100, 160) !== 1) {
    throw new Error('a swipe originating below the top inset did not open chrome');
  }
  // A new inset is consulted immediately, and unusable values clear the zone.
  harness.host.setSafeInset(80);
  if (swipe(100, 60, 100, 160) !== 0) {
    throw new Error('a raised top inset did not block the old canvas zone');
  }
  harness.host.setSafeInset(-10);
  if (swipe(100, 10, 100, 110) !== 1) {
    throw new Error('a negative inset did not clear the reserved zone');
  }

  // A cancelled gesture is dropped; edit mode still consumes every pointer.
  harness.host.setSafeInset(40);
  const beforeCancel = harness.chromeRequests.length;
  harness.stage.dispatch('pointerdown', { clientX: 100, clientY: 60 });
  harness.stage.dispatch('pointercancel', {});
  harness.stage.dispatch('pointerup', { clientX: 100, clientY: 160 });
  if (harness.chromeRequests.length !== beforeCancel) {
    throw new Error('a cancelled pointer still opened chrome');
  }
  harness.host.setEditMode(true);
  if (swipe(100, 60, 100, 160) !== 0) {
    throw new Error('edit mode let a swipe reveal the app chrome');
  }
  harness.host.setEditMode(false);
  if (swipe(100, 60, 100, 160) !== 1) {
    throw new Error('leaving edit mode did not restore the canvas swipe');
  }

  return { inset: 40, blocked: 10, boundary: 40, canvas: 60 };
}

// --- the fixed page canvas (ADR 0005, amended #84) --------------------------

/**
 * The page is a fixed frame, not the union of its item rects: the frame is
 * always fit uniformly and letterboxed when the stage aspect differs (the
 * retired Fill/Fit`scale` switch and its host API are gone), and one
 * instance's geometry never moves another's. The harness stage is 4:3 while
 * the fixture is 19.5:9, so the fit mapping is exercised on a real mismatch.
 */
async function verifyCanvas(bundle) {
  const harness = await loadHost(bundle);
  if ('setScale' in harness.host) {
    throw new Error('host.js still exposes setScale; the Fill/Fit scale mode is retired');
  }
  if (typeof harness.host.frame().scale !== 'undefined') {
    throw new Error('frame() still reports a scale mode');
  }
  const aspect =
    bundle.viewport?.aspect ?? (bundle.orientation === 'portrait' ? 9 / 19.5 : 19.5 / 9);
  const original = JSON.parse(JSON.stringify(bundle.dash));
  const pageIndex = original.pages.findIndex((page) => (page.items ?? []).length >= 2);
  if (pageIndex < 0) throw new Error('fixture has no page with two instances');
  const [first, second] = original.pages[pageIndex].items;

  const push = (dash) => harness.host.setDash(JSON.stringify(dash));
  const withLayout = (ref, layout) => {
    const dash = JSON.parse(JSON.stringify(original));
    const item = dash.pages[pageIndex].items.find((entry) => entry.gauge_ref === ref);
    item.layout = layout;
    return dash;
  };
  const rectFor = (ref) => harness.host.instances().find((entry) => entry.gauge_ref === ref).screen;
  const near = (actual, expected, label) => {
    if (Math.abs(actual - expected) > 1e-9) {
      throw new Error(`${label}: ${actual} != ${expected}`);
    }
  };

  const full = { x: 0, y: 0, w: 1, h: 1 };

  // Always fit: a full-page instance is exactly the centred, aspect-correct
  // frame, leaving letterbox bars on the 4:3 stage.
  push(withLayout(first.gauge_ref, full));
  const fit = rectFor(first.gauge_ref);
  const frameW = Math.min(1, (STAGE_HEIGHT * aspect) / STAGE_WIDTH);
  const frameH = Math.min(1, STAGE_WIDTH / aspect / STAGE_HEIGHT);
  near(fit.w, frameW, 'fit frame width');
  near(fit.h, frameH, 'fit frame height');
  near(fit.x, (1 - frameW) / 2, 'fit frame x');
  near(fit.y, (1 - frameH) / 2, 'fit frame y');

  // The page never derives from its items: resizing one gauge leaves every
  // neighbour's screen rect untouched.
  push(original);
  const otherBefore = rectFor(second.gauge_ref);
  push(withLayout(first.gauge_ref, { x: 0.31, y: 0.32, w: 0.4, h: 0.41 }));
  const otherAfter = rectFor(second.gauge_ref);
  for (const key of ['x', 'y', 'w', 'h']) {
    near(otherAfter[key], otherBefore[key], `a neighbour's ${key} moved`);
  }

  // An instance outside 0..1 clips at the frame: its box may extend past the
  // edge (the layout is the document's), but the page never grows and the
  // visible part stops at the frame.
  push(original);
  const frameBefore = harness.host.frame();
  push(withLayout(first.gauge_ref, { x: 0.9, y: 0.2, w: 0.4, h: 0.3 }));
  const frameAfter = harness.host.frame();
  for (const key of ['x', 'y', 'w', 'h']) {
    near(frameAfter[key], frameBefore[key], `an off-frame instance resized the page (${key})`);
  }
  const box = hostFor(harness.hosts, first.gauge_ref).options.canvas.parentElement;
  const visible = visibleRectOf(box);
  const frameRect = {
    left: frameBefore.x * STAGE_WIDTH,
    top: frameBefore.y * STAGE_HEIGHT,
    width: frameBefore.w * STAGE_WIDTH,
    height: frameBefore.h * STAGE_HEIGHT,
  };
  near(visible.left, frameRect.left + 0.9 * frameRect.width, 'clip left edge');
  near(visible.width, 0.1 * frameRect.width, 'clipped width');
  near(visible.top, frameRect.top + 0.2 * frameRect.height, 'clip top edge');
  near(visible.height, 0.3 * frameRect.height, 'clipped height');

  // The aspect Kotlin parses is pinned: a rebuild (a mode switch) must not
  // fall back to the bundle's value and move the frame under the editor.
  if (!harness.host.setAspect(1)) throw new Error('setAspect rejected a positive aspect');
  harness.host.setMode('channels');
  near(harness.host.frame().aspect, 1, 'a rebuild dropped the pinned aspect');
  harness.host.setMode('test');
  near(harness.host.frame().aspect, 1, 'a second rebuild dropped the pinned aspect');

  // …and it is the frame, not just a number: the per-dashboard aspect override
  // (issues #39, #58) re-maps the page. The always-fit mapping letterboxes a
  // full-page instance at the pushed shape — a 1:1 frame on this 4:3 stage
  // leaves side bars — which is what makes the setting mean something.
  push(withLayout(first.gauge_ref, full));
  const square = rectFor(first.gauge_ref);
  const squareW = Math.min(1, (STAGE_HEIGHT * 1) / STAGE_WIDTH);
  const squareH = Math.min(1, STAGE_WIDTH / 1 / STAGE_HEIGHT);
  near(square.w, squareW, 'override frame width');
  near(square.h, squareH, 'override frame height');
  near(square.x, (1 - squareW) / 2, 'override frame x');
  near(square.y, (1 - squareH) / 2, 'override frame y');
  if (squareW >= 1) {
    throw new Error('the harness stage is not 4:3, so the override letterbox is untested');
  }
  if (Math.abs(square.w - fit.w) < 0.01 || Math.abs(square.h - fit.h) < 0.01) {
    throw new Error('the override left the bundle-derived frame unchanged');
  }
  const published = harness.host.frame();
  near(published.w, squareW, 'the published frame does not match the override');
  near(published.h, squareH, 'the published frame does not match the override');

  return { aspect, frameW, frameH };
}

// --- per-orientation layouts (Spec #112, issue #114) -------------------------

/**
 * The host receives the active orientation layout's rects and pinned frame
 * aspect together (`setOrientationLayout`). Switching to the alternate layout
 * with the reciprocal frame updates the published frame and every instance
 * rect in one step; the fit-copy mapping preserves every gauge's pixel shape,
 * and switching back restores the document layout exactly.
 */
async function verifyOrientationLayouts(bundle) {
  const harness = await loadHost(bundle);
  const original = JSON.parse(JSON.stringify(bundle.dash));
  const docAspect =
    bundle.viewport?.aspect ?? (bundle.orientation === 'portrait' ? 9 / 19.5 : 19.5 / 9);
  const altAspect = 1 / docAspect;
  const stageAspect = STAGE_WIDTH / STAGE_HEIGHT;
  const near = (actual, expected, label, tolerance = 1e-9) => {
    if (!(Math.abs(actual - expected) <= tolerance)) {
      throw new Error(`${label}: ${actual} != ${expected}`);
    }
  };
  const fitMap = (from, to) => {
    const w = Math.min(1, from / to);
    const h = Math.min(1, to / from);
    return { x: (1 - w) / 2, y: (1 - h) / 2, w, h };
  };
  const fitRect = (rect, map) => ({
    x: map.x + (rect.x || 0) * map.w,
    y: map.y + (rect.y || 0) * map.h,
    w: (rect.w == null ? 1 : rect.w) * map.w,
    h: (rect.h == null ? 1 : rect.h) * map.h,
  });
  const expectedFrame = (aspect) => {
    const w = stageAspect >= aspect ? aspect / stageAspect : 1;
    const h = stageAspect >= aspect ? 1 : stageAspect / aspect;
    return { x: (1 - w) / 2, y: (1 - h) / 2, w, h, aspect };
  };
  const copyDash = (dash, map) => {
    const out = JSON.parse(JSON.stringify(dash));
    for (const page of out.pages ?? []) {
      for (const item of page.items ?? []) {
        item.layout = fitRect(item.layout || { x: 0, y: 0, w: 1, h: 1 }, map);
      }
    }
    return out;
  };

  const map = fitMap(docAspect, altAspect);
  const altDash = copyDash(original, map);
  const initialFrame = harness.host.frame();
  const initialInstances = harness.host.instances();
  if (initialInstances.length === 0) throw new Error('fixture page has no instances to map');

  // Switch to the alternate layout: reciprocal frame aspect + fit-copied rects.
  if (!harness.host.setOrientationLayout(JSON.stringify({ aspect: altAspect, dash: altDash }))) {
    throw new Error('setOrientationLayout refused a valid alternate layout');
  }
  const altFrame = harness.host.frame();
  const wantAlt = expectedFrame(altAspect);
  for (const key of ['x', 'y', 'w', 'h']) {
    near(altFrame[key], wantAlt[key], `alternate frame ${key}`, 1e-6);
  }
  near(altFrame.aspect, altAspect, 'alternate pinned aspect', 1e-9);
  if (Math.abs(altFrame.w - initialFrame.w) < 1e-4 && Math.abs(altFrame.h - initialFrame.h) < 1e-4) {
    throw new Error('switching orientation layouts left the published frame unchanged');
  }
  const altInstances = harness.host.instances();
  if (altInstances.length !== initialInstances.length) {
    throw new Error('layout switch changed the instance set');
  }
  for (const before of initialInstances) {
    const after = altInstances.find(
      (entry) => entry.page_id === before.page_id && entry.gauge_ref === before.gauge_ref,
    );
    if (!after) throw new Error(`layout switch lost ${before.gauge_ref}`);
    const want = fitRect(before.layout, map);
    for (const key of ['x', 'y', 'w', 'h']) {
      near(after.layout[key], want[key], `${before.gauge_ref} layout ${key}`, 1e-6);
    }
    // The published screen rect matches the alternated frame mapping.
    near(
      after.screen.x,
      altFrame.x + after.layout.x * altFrame.w,
      `${before.gauge_ref} screen x`,
      1e-9,
    );
    near(
      after.screen.y,
      altFrame.y + after.layout.y * altFrame.h,
      `${before.gauge_ref} screen y`,
      1e-9,
    );
    near(after.screen.w, after.layout.w * altFrame.w, `${before.gauge_ref} screen w`, 1e-9);
    near(after.screen.h, after.layout.h * altFrame.h, `${before.gauge_ref} screen h`, 1e-9);
    // Gauge pixel shape is preserved exactly through the reciprocal fit.
    near(
      after.screen.w / after.screen.h,
      before.screen.w / before.screen.h,
      `${before.gauge_ref} pixel shape`,
      1e-6,
    );
  }
  // A second push with only the aspect (no dash) re-maps the same layout.
  if (!harness.host.setOrientationLayout(JSON.stringify({ aspect: 1 }))) {
    throw new Error('setOrientationLayout refused an aspect-only switch');
  }
  near(harness.host.frame().aspect, 1, 'aspect-only pin', 1e-9);
  near(harness.host.frame().w, expectedFrame(1).w, 'aspect-only frame width', 1e-9);

  // Fit/letterbox mapping consistency at one window size with reciprocal
  // frames: a full-page gauge is the document frame in one layout and the
  // centred strip of the alternate frame in the other.
  const pageIndex = original.pages.findIndex((page) => (page.items ?? []).length > 0);
  const full = { x: 0, y: 0, w: 1, h: 1 };
  const docFull = JSON.parse(JSON.stringify(original));
  const ref = docFull.pages[pageIndex].items[0].gauge_ref;
  docFull.pages[pageIndex].items[0].layout = full;
  const altFull = copyDash(docFull, map);
  harness.host.setOrientationLayout(JSON.stringify({ aspect: docAspect, dash: docFull }));
  const fullScreen = harness.host.instances().find((entry) => entry.gauge_ref === ref).screen;
  const docFrame = expectedFrame(docAspect);
  harness.host.setOrientationLayout(JSON.stringify({ aspect: altAspect, dash: altFull }));
  const stripScreen = harness.host.instances().find((entry) => entry.gauge_ref === ref).screen;
  const stripFrame = expectedFrame(altAspect);
  near(stripScreen.w, stripFrame.w, 'full-page alternate strip width', 1e-9);
  near(stripScreen.h, stripFrame.h * map.h, 'full-page alternate strip height', 1e-9);
  near(stripScreen.y, stripFrame.y + stripFrame.h * map.y, 'full-page alternate strip y', 1e-9);
  near(
    stripScreen.w / stripScreen.h,
    fullScreen.w / fullScreen.h,
    'full-page gauge pixel shape',
    1e-6,
  );
  if (docFrame.w < 1 || stripFrame.h < 1) {
    throw new Error('the reciprocal frames did not letterbox the 4:3 stage as expected');
  }

  // Switching back to the document layout restores the published frame + rects.
  if (!harness.host.setOrientationLayout(JSON.stringify({ aspect: docAspect, dash: original }))) {
    throw new Error('setOrientationLayout refused the document layout');
  }
  const backFrame = harness.host.frame();
  for (const key of ['x', 'y', 'w', 'h']) {
    near(backFrame[key], initialFrame[key], `restored frame ${key}`, 1e-9);
  }
  const backInstances = harness.host.instances();
  for (const before of initialInstances) {
    const after = backInstances.find(
      (entry) => entry.page_id === before.page_id && entry.gauge_ref === before.gauge_ref,
    );
    if (!after) throw new Error(`restored layout lost ${before.gauge_ref}`);
    for (const key of ['x', 'y', 'w', 'h']) {
      near(after.screen[key], before.screen[key], `restored ${before.gauge_ref} ${key}`, 1e-9);
    }
  }

  // An unusable payload changes nothing.
  near(harness.host.setOrientationLayout(JSON.stringify({ aspect: 0 })), false, 'bad aspect result');
  near(harness.host.setOrientationLayout('{ not json'), false, 'bad payload result');
  near(harness.host.frame().aspect, docAspect, 'bad payload kept the aspect', 1e-9);
  return { docAspect, altAspect, instances: initialInstances.length, frameW: wantAlt.w };
}

// --- page backgrounds (#41) --------------------------------------------------

const BACKGROUND_PNG =
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9Zl1sAAAAASUVORK5CYII=';

/**
 * A dashboard-level image asset is painted inside the page frame: the colour
 * is the page element's background, the image a cover-sized data URL under
 * every gauge, and both survive a rebuild and a document push. A missing or
 * undecodable asset warns and leaves the colour, never a blank dash.
 */
async function verifyBackground(bundle) {
  const fixture = JSON.parse(JSON.stringify(bundle));
  const page = fixture.dash?.pages?.[0];
  if (!page) throw new Error('fixture has no page to carry a background');

  const assetId = 'fixture-bg';
  fixture.dash.assets = {
    ...(fixture.dash.assets ?? {}),
    images: [...(fixture.dash.assets?.images ?? []), { id: assetId, kind: 'png', data: BACKGROUND_PNG }],
  };
  page.background = { color: '#123456', image: assetId };

  // A second page shares the same artwork. It must not be materialised until
  // it is the page on screen: hidden pages would each hold the multi-megabyte
  // data URL (and its decoded bitmap) for the life of the surface.
  const secondId = 'page-second';
  fixture.dash.pages.push({
    ...JSON.parse(JSON.stringify(page)),
    id: secondId,
    name: 'Second',
  });

  const harness = await loadHost(fixture);

  // The stage's children are the page wrappers, in document order: a page may
  // share a gauge instance with another page, so locate it by page, not by
  // gauge_ref.
  const wrapFor = (pageId) => {
    const index = fixture.dash.pages.findIndex((candidate) => candidate.id === pageId);
    const wrap = index < 0 ? null : harness.stage.children[index];
    if (!wrap) throw new Error(`page ${pageId} has no wrapper`);
    return wrap;
  };

  const expectBackground = (pageId, color, label) => {
    const wrap = wrapFor(pageId);
    if (wrap.style.backgroundColor !== color) {
      throw new Error(`${label}: page colour is ${JSON.stringify(wrap.style.backgroundColor)}, expected ${color}`);
    }
    const image = String(wrap.style.backgroundImage ?? '');
    if (!image.startsWith('url("data:image/png;base64,')) {
      throw new Error(`${label}: background image is ${JSON.stringify(image)}`);
    }
    if (!image.includes(BACKGROUND_PNG)) {
      throw new Error(`${label}: the data URL does not carry the asset's bytes`);
    }
    if (wrap.style.backgroundSize !== 'cover') {
      throw new Error(`${label}: background is ${JSON.stringify(wrap.style.backgroundSize)}, not cover`);
    }
    if (wrap.style.overflow !== 'hidden') {
      throw new Error(`${label}: the page is not clipping its background`);
    }
  };

  expectBackground(page.id, '#123456', 'first paint');

  // Backgrounds are lazy: only the visible page is composed.
  const secondWrap = wrapFor(secondId);
  if (secondWrap.style.backgroundImage) {
    throw new Error('a hidden page materialised its background data URL');
  }
  harness.host.setPage(1);
  expectBackground(secondId, '#123456', 'page switch');
  harness.host.setPage(0);
  expectBackground(page.id, '#123456', 'switch back');

  // A mode rebuild reconstructs every page wrapper from the live document.
  harness.host.setMode('channels');
  expectBackground(page.id, '#123456', 'mode rebuild');
  harness.host.setMode('test');
  expectBackground(page.id, '#123456', 'second rebuild');

  // A background edit is a plain document push: no host rebuild, but the
  // wrapper must repaint from the new page object.
  const recoloured = JSON.parse(JSON.stringify(fixture.dash));
  recoloured.pages[0].background = { color: '#654321', image: assetId };
  harness.host.setDash(JSON.stringify(recoloured));
  expectBackground(page.id, '#654321', 'document push');

  // The drag preview is geometry only: one rect, no document and no asset
  // push. It must move the box and leave the background exactly as it was.
  const firstItem = (page.items ?? [])[0];
  const preview = [{ page_id: page.id, gauge_ref: firstItem.gauge_ref, layout: { x: 0.05, y: 0.06, w: 0.2, h: 0.2 } }];
  const hostsBeforePreview = harness.hosts.length;
  if (!harness.host.setLayouts(preview)) {
    throw new Error('the geometry-only preview rejected a built instance');
  }
  if (harness.hosts.length !== hostsBeforePreview) {
    throw new Error('a geometry-only preview rebuilt the GaugeHost');
  }
  const previewRect = harness.host.instances().find((rect) => rect.gauge_ref === firstItem.gauge_ref);
  if (previewRect?.layout.x !== 0.05 || previewRect?.layout.y !== 0.06) {
    throw new Error('a geometry-only preview did not reach the laid-out instance');
  }
  expectBackground(page.id, '#654321', 'geometry-only preview');
  if (!harness.host.setLayouts(null)) throw new Error('setLayouts(null) was rejected');
  const restoredRect = harness.host.instances().find((rect) => rect.gauge_ref === firstItem.gauge_ref);
  if (restoredRect?.layout.x !== (firstItem.layout?.x ?? 0)) {
    throw new Error('setLayouts(null) did not restore the document geometry');
  }

  // Unknown instance: reject the preview rather than blanking the surface.
  if (harness.host.setLayouts([{ page_id: page.id, gauge_ref: 'not-built', layout: { x: 0, y: 0, w: 1, h: 1 } }])) {
    throw new Error('a preview naming an unbuilt instance was accepted');
  }
  expectBackground(page.id, '#654321', 'rejected preview');

  // Unknown asset id: warn, draw the colour, never crash.
  const missing = JSON.parse(JSON.stringify(recoloured));
  missing.pages[0].background = { color: '#0a0b0c', image: 'not-there' };
  const reportsBefore = harness.reports.length;
  harness.host.setDash(JSON.stringify(missing));
  const missingWrap = wrapFor(page.id);
  if (missingWrap.style.backgroundImage !== '') {
    throw new Error('an unknown background asset id still painted an image');
  }
  if (missingWrap.style.backgroundColor !== '#0a0b0c') {
    throw new Error('an unknown background asset id dropped the colour');
  }
  if (harness.reports.length <= reportsBefore ||
      !harness.reports[harness.reports.length - 1].includes('not-there')) {
    throw new Error('an unknown background asset id was never reported');
  }

  // The same (page, asset) pair warns once: applyLayout runs on every drag
  // tick, and every line reaches Diag.
  const warningsForMissing = () =>
    harness.reports.filter((message) => message.includes('not-there')).length;
  const warned = warningsForMissing();
  for (let i = 0; i < 6; i += 1) harness.host.setDash(JSON.stringify(missing));
  if (warningsForMissing() !== warned) {
    throw new Error(
      `a broken background warned ${warningsForMissing() - warned} more times over 6 layouts`,
    );
  }

  // Undecodable payload: same warning rule.
  const corrupt = JSON.parse(JSON.stringify(fixture.dash));
  corrupt.assets.images = [...corrupt.assets.images, { id: 'broken-bg', kind: 'png', data: 'not base64!!' }];
  corrupt.pages[0].background = { color: '#222222', image: 'broken-bg' };
  const corruptBefore = harness.reports.length;
  harness.host.setDash(JSON.stringify(corrupt));
  const corruptWrap = wrapFor(page.id);
  if (corruptWrap.style.backgroundImage !== '') {
    throw new Error('an undecodable background payload still painted an image');
  }
  if (corruptWrap.style.backgroundColor !== '#222222') {
    throw new Error('an undecodable background payload dropped the colour');
  }
  if (harness.reports.length <= corruptBefore) {
    throw new Error('an undecodable background payload was never reported');
  }

  // Replacing an asset with different bytes of the same length must drop the
  // composed-data-URL cache: its key is (page, image id, payload length), so a
  // stale entry would paint the old bytes for the rest of the surface's life.
  const swappedData = BACKGROUND_PNG.slice(0, 20) +
    (BACKGROUND_PNG[20] === 'A' ? 'B' : 'A') + BACKGROUND_PNG.slice(21);
  if (swappedData === BACKGROUND_PNG || swappedData.length !== BACKGROUND_PNG.length) {
    throw new Error('the background swap fixture failed to build a same-length payload');
  }
  const swapped = JSON.parse(JSON.stringify(recoloured));
  swapped.assets.images = swapped.assets.images.map((asset) =>
    asset.id === assetId ? { ...asset, data: swappedData } : asset);
  harness.host.setDash(JSON.stringify(swapped));
  const swappedWrap = wrapFor(page.id);
  const swappedImage = String(swappedWrap.style.backgroundImage ?? '');
  if (!swappedImage.includes(swappedData) || swappedImage.includes(BACKGROUND_PNG)) {
    throw new Error('a same-length asset replacement kept the stale cached background data URL');
  }

  return { page: page.id, asset: assetId, rebuilds: 2 };
}

// --- thumbnail pose (issue #104) --------------------------------------------

/**
 * `prepareThumbnail()` is the library thumbnail renderer's deterministic pose:
 * page 0, normal viewer mode, test signal on, and a frozen mid-sweep sample so
 * every gauge reads a representative value (not the cold-start minimum). The
 * host reports `info: thumbnail-ready` once, after a few rendered frames settle.
 */
async function verifyThumbnailPose(bundle) {
  const fixture = JSON.parse(JSON.stringify(bundle));
  const firstPage = fixture.dash?.pages?.[0];
  if (!firstPage) throw new Error('fixture has no page to pose for a thumbnail');
  fixture.dash.pages.push({
    ...JSON.parse(JSON.stringify(firstPage)),
    id: 'page-thumbnail-second',
    name: 'Second',
  });
  const harness = await loadHost(fixture);
  if (typeof harness.host.prepareThumbnail !== 'function') {
    throw new Error('host.js does not expose GyattHost.prepareThumbnail');
  }

  // Start elsewhere and parked: prepareThumbnail must own page and values.
  harness.host.setPage(1);
  harness.host.setTestSignal(false);
  const builtBefore = harness.hosts.length;
  if (!harness.host.prepareThumbnail()) {
    throw new Error('prepareThumbnail refused a loaded bundle');
  }
  const freshHosts = harness.hosts.slice(builtBefore);
  if (freshHosts.length === 0) {
    throw new Error('prepareThumbnail did not rebuild the surface hosts');
  }
  const firstWrap = harness.stage.children[0];
  const secondWrap = harness.stage.children[1];
  if (!firstWrap || firstWrap.style.display !== 'block') {
    throw new Error('prepareThumbnail did not put page 0 on screen');
  }
  if (!secondWrap || secondWrap.style.display !== 'none') {
    throw new Error('prepareThumbnail left another page visible');
  }

  const gaugeById = Object.fromEntries((fixture.gauges ?? []).map((g) => [g.id, g]));
  const displayHost = freshHosts.find((host) => {
    const gauge = gaugeById[host.gauge?.id];
    const range = gauge?.data?.range;
    return (
      gauge &&
      gauge.renderer?.id !== 'led' &&
      range &&
      typeof range.min === 'number' &&
      typeof range.max === 'number' &&
      range.max > range.min &&
      typeof host.options.valueProvider === 'function'
    );
  });
  if (!displayHost) {
    throw new Error('prepareThumbnail built no sweeping display gauge provider');
  }
  const range = gaugeById[displayHost.gauge.id].data.range;
  const read = displayHost.options.valueProvider;
  harness.frameAt(0);
  const firstValue = read();
  harness.frameAt(4000);
  const laterValue = read();
  if (firstValue !== laterValue) {
    throw new Error(`thumbnail pose was not frozen: ${firstValue} != ${laterValue}`);
  }
  if (!(firstValue > range.min && firstValue < range.max)) {
    throw new Error(
      `thumbnail pose parked at ${firstValue} for range ${range.min}..${range.max}`,
    );
  }

  const readyReports = () =>
    harness.reports.filter((message) => message.includes('info: thumbnail-ready')).length;
  harness.frameAt(16);
  if (readyReports() !== 1) {
    throw new Error(
      `thumbnail pose did not report ready once after settling: ${JSON.stringify(harness.reports)}`,
    );
  }
  harness.frameAt(32);
  if (readyReports() !== 1) {
    throw new Error('thumbnail pose reported ready more than once');
  }
  return { id: displayHost.gauge.id, value: firstValue, range: [range.min, range.max] };
}

// --- analog document facts, host runtime, stale and telltales (#200) ---------

/**
 * Every new analog document fact is a host-construction fact: a gauge push
 * that moves any field must rebuild the GaugeHost, carry the new document, and
 * an unchanged push must not. Placement style_overrides and dashboard defaults
 * are cascade layers the engine resolves in the constructor too.
 */
async function verifyAnalogBindingFacts(bundle) {
  const gaugeById = Object.fromEntries((bundle.gauges ?? []).map((g) => [g.id, g]));
  let item = null;
  for (const page of bundle.dash?.pages ?? []) {
    for (const entry of page.items ?? []) {
      const gauge = gaugeById[entry.gauge_ref];
      if (gauge?.data?.range && gauge.renderer) {
        item = entry;
        break;
      }
    }
    if (item) break;
  }
  if (!item) throw new Error('fixture has no placed gauge for the analog fact pin');
  const base = JSON.parse(JSON.stringify(gaugeById[item.gauge_ref]));
  const edit = (mutate) => {
    const next = JSON.parse(JSON.stringify(base));
    next.style = next.style ?? {};
    next.motion = next.motion ?? {};
    next.assets = next.assets ?? {};
    mutate(next);
    return next;
  };
  const style = (key, value) => edit((g) => { g.style[key] = value; });
  const mergeStyle = (key, value) => edit((g) => {
    g.style[key] = { ...(g.style[key] ?? {}), ...value };
  });
  const palette = (key, value = '#123456') => edit((g) => {
    g.style.palette = { ...(g.style.palette ?? {}), [key]: value };
  });

  const cases = [
    ['name', edit((g) => { g.name = 'Renamed analog'; })],
    ['renderer', edit((g) => { g.renderer = { id: 'round' }; })],
    ['data.value_scale', edit((g) => { g.data.value_scale = 2; })],
    ['data.value_offset', edit((g) => { g.data.value_offset = 10; })],
    ['data.multiplier', edit((g) => { g.data.multiplier = 0.5; })],
    ['data.min_hold', edit((g) => { g.data.min_hold = true; })],
    ['data.peak_hold', edit((g) => { g.data.peak_hold = true; })],
    ['data.scale', edit((g) => { g.data.scale = { type: 'linear' }; })],
    ['data.on_when', edit((g) => { g.data.on_when = { op: 'gt', value: 10 }; })],
    ['data.digits', edit((g) => { g.data.digits = 2; })],
    ['motion.refresh_hz', edit((g) => { g.motion.refresh_hz = 12; })],
    ['motion.startup_sweep', edit((g) => { g.motion.startup_sweep = { duration_ms: 800, easing: 'linear' }; })],
    ['motion.tau_ms', edit((g) => { g.motion.tau_ms = 90; })],
    ['motion.max_slew', edit((g) => { g.motion.max_slew = 2; })],
    ['motion.deadband', edit((g) => { g.motion.deadband = 0.02; })],
    ['style.dial.shape', mergeStyle('dial', { shape: 'square' })],
    ['style.dial.face_deg', mergeStyle('dial', { face_deg: 180 })],
    ['style.dial.start_deg', mergeStyle('dial', { start_deg: 120 })],
    ['style.dial.sweep_deg', mergeStyle('dial', { sweep_deg: 180 })],
    ['style.dial.counter_clockwise', mergeStyle('dial', { counter_clockwise: true })],
    ['style.dial.center_x', mergeStyle('dial', { center_x: 0.1 })],
    ['style.dial.center_y', mergeStyle('dial', { center_y: -0.1 })],
    ['style.dial.margin', mergeStyle('dial', { margin: 0.05 })],
    ['style.face.material', mergeStyle('face', { material: 'matte' })],
    ['style.face.radius', mergeStyle('face', { radius: 0.2 })],
    ['style.face.inset', mergeStyle('face', { inset: 0.05 })],
    ['style.face.image', mergeStyle('face', { image: 'pin-img' })],
    ['style.face.image_fit', mergeStyle('face', { image_fit: 'cover' })],
    ['style.face.image_align', mergeStyle('face', { image_align: 'top_left' })],
    ['style.face.inset_rings', mergeStyle('face', { inset_rings: [{ inset: 0.1, width: 0.02 }] })],
    ['style.bezel.style', mergeStyle('bezel', { style: 'double' })],
    ['style.bezel.width', mergeStyle('bezel', { width: 0.08 })],
    ['style.bezel.highlight', mergeStyle('bezel', { highlight: false })],
    ['style.bezel.profile', mergeStyle('bezel', { profile: 'rounded' })],
    ['style.bezel.finish', mergeStyle('bezel', { finish: 'brushed' })],
    ['style.bezel.inner_ring', mergeStyle('bezel', { inner_ring: { width: 0.02 } })],
    ['style.ticks.major', mergeStyle('ticks', { major: 11 })],
    ['style.ticks.major_step', mergeStyle('ticks', { major_step: 500 })],
    ['style.ticks.mid_step', mergeStyle('ticks', { mid_step: 250 })],
    ['style.ticks.minor_step', mergeStyle('ticks', { minor_step: 100 })],
    ['style.ticks.mid_per_major', mergeStyle('ticks', { mid_per_major: 2 })],
    ['style.ticks.mid_length', mergeStyle('ticks', { mid_length: 0.06 })],
    ['style.ticks.mid_width', mergeStyle('ticks', { mid_width: 0.015 })],
    ['style.ticks.mid_colour', mergeStyle('ticks', { mid_colour: '#123456' })],
    ['style.ticks.minor_length', mergeStyle('ticks', { minor_length: 0.03 })],
    ['style.ticks.minor_width', mergeStyle('ticks', { minor_width: 0.01 })],
    ['style.ticks.minor_colour', mergeStyle('ticks', { minor_colour: '#234567' })],
    ['style.ticks.colour', mergeStyle('ticks', { colour: '#345678' })],
    ['style.ticks.shape', mergeStyle('ticks', { shape: 'dot' })],
    ['style.ticks.radius', mergeStyle('ticks', { radius: 0.9 })],
    ['style.ticks.placement', mergeStyle('ticks', { placement: 'outside' })],
    ['style.ticks.skip_small', mergeStyle('ticks', { skip_small: true })],
    ['style.ticks.zone_colours', mergeStyle('ticks', { zone_colours: true })],
    ['style.labels.every', mergeStyle('labels', { every: 2 })],
    ['style.labels.radius', mergeStyle('labels', { radius: 0.7 })],
    ['style.labels.colour', mergeStyle('labels', { colour: '#abcdef' })],
    ['style.labels.orientation', mergeStyle('labels', { orientation: 'tangential' })],
    ['style.labels.rotation', mergeStyle('labels', { rotation: 12 })],
    ['style.labels.digits', mergeStyle('labels', { digits: 2 })],
    ['style.labels.zone_colours', mergeStyle('labels', { zone_colours: true })],
    ['style.needle.shape', mergeStyle('needle', { shape: 'sword' })],
    ['style.needle.length', mergeStyle('needle', { length: 0.9 })],
    ['style.needle.width', mergeStyle('needle', { width: 0.05 })],
    ['style.needle.taper', mergeStyle('needle', { taper: 0.4 })],
    ['style.needle.hub_radius', mergeStyle('needle', { hub_radius: 0.08 })],
    ['style.needle.glow', mergeStyle('needle', { glow: 0.5 })],
    ['style.needle.shadow', mergeStyle('needle', { shadow: true })],
    ['style.needle.image', mergeStyle('needle', { image: 'pin-img' })],
    ['style.needle.tail', mergeStyle('needle', { tail: { length: 0.15 } })],
    ['style.needle.hub_finish', mergeStyle('needle', { hub_finish: 'metallic' })],
    ['style.readout.size', mergeStyle('readout', { size: 0.2 })],
    ['style.readout.tabular', mergeStyle('readout', { tabular: true })],
    ['style.readout.plate', mergeStyle('readout', { plate: true })],
    ['style.readout.plate_radius', mergeStyle('readout', { plate_radius: 0.2 })],
    ['style.readout.unit_inline', mergeStyle('readout', { unit_inline: true })],
    ['style.readout.align', mergeStyle('readout', { align: 'left' })],
    ['style.readout.radius', mergeStyle('readout', { radius: 0.5 })],
    ['style.title.text', mergeStyle('title', { text: 'PIN' })],
    ['style.title.position', mergeStyle('title', { position: 'bottom' })],
    ['style.title.radius', mergeStyle('title', { radius: 0.4 })],
    ['style.title.transform', mergeStyle('title', { transform: 'upper' })],
    ['style.zones.width', mergeStyle('zones', { width: 0.06 })],
    ['style.zones.inset', mergeStyle('zones', { inset: 0.04 })],
    ['style.zones.opacity', mergeStyle('zones', { opacity: 0.6 })],
    ['style.zones.rounded_caps', mergeStyle('zones', { rounded_caps: true })],
    ['style.zones.normal', mergeStyle('zones', { normal: true })],
    ['style.zones.redline', mergeStyle('zones', { redline: false })],
    ['style.zones.redline_width', mergeStyle('zones', { redline_width: 0.05 })],
    ['style.track.visible', mergeStyle('track', { visible: true })],
    ['style.track.width', mergeStyle('track', { width: 0.05 })],
    ['style.track.colour', mergeStyle('track', { colour: '#111111' })],
    ['style.track.opacity', mergeStyle('track', { opacity: 0.5 })],
    ['style.track.radius', mergeStyle('track', { radius: 0.8 })],
    ['style.track.caps', mergeStyle('track', { caps: 'round' })],
    ['style.markers', style('markers', [{ value: 3000, label: 'X', colour: '#ff00ff', shape: 'triangle' }])],
    ['style.telltales', style('telltales', { peak: { shape: 'dot' }, min: { shape: 'triangle' } })],
    ['style.indicator.type', mergeStyle('indicator', { type: 'arc_fill' })],
    ['style.indicator.arc_fill', mergeStyle('indicator', { arc_fill: { width: 0.05, inset: 0.1 } })],
    ['style.indicator.orbit', mergeStyle('indicator', { orbit: { radius: 0.8, shape: 'triangle' } })],
    ['style.indicator.segments', mergeStyle('indicator', { segments: { count: 12, gap: 0.1 } })],
    ['style.branding', style('branding', { image: 'pin-img', x: 0.1, y: 0.1, width: 0.2, opacity: 0.8 })],
    ['style.stale.opacity', mergeStyle('stale', { opacity: 0.5 })],
    ['style.stale.show_label', mergeStyle('stale', { show_label: false })],
    ['style.stale.label', mergeStyle('stale', { label: 'NO LINK' })],
    ['style.stale.colour', mergeStyle('stale', { colour: '#999999' })],
    ['style.range.readout', mergeStyle('range', { readout: 'clamp' })],
    ['style.range.indicator', mergeStyle('range', { indicator: 'marker' })],
    ['style.range.over_colour', mergeStyle('range', { over_colour: '#ff0000' })],
    ['style.range.under_colour', mergeStyle('range', { under_colour: '#0000ff' })],
    ['style.effects.outer_shadow', mergeStyle('effects', { outer_shadow: 0.5 })],
    ['style.effects.reflection', mergeStyle('effects', { reflection: true })],
    ['style.effects.vignette', mergeStyle('effects', { vignette: true })],
    ['style.effects.text_shadow', mergeStyle('effects', { text_shadow: true })],
    ['style.effects.text_outline', mergeStyle('effects', { text_outline: true })],
    ['style.effects.inner_shadow', mergeStyle('effects', { inner_shadow: 0.3 })],
    ['assets.images', edit((g) => {
      g.assets.images = [{ id: 'pin-img', kind: 'svg', data: '<svg/>' }];
    })],
    ['assets.fonts', edit((g) => {
      g.assets.fonts = [
        { family: 'Pin Sans', weight: 400, italic: false, data: 'AAECAwQFBgc=' },
      ];
    })],
  ];
  for (const token of [
    'face', 'face_accent', 'needle', 'hub', 'trim', 'label', 'value',
    'warn', 'crit', 'low_warn', 'low_crit', 'plate', 'glow', 'bezel',
    'bezel_accent', 'normal',
  ]) {
    cases.push([`style.palette.${token}`, palette(token)]);
  }

  const harness = await loadHost(bundle);
  let checked = 0;
  for (const [name, edited] of cases) {
    harness.host.setGauges([base]);
    const before = harness.hosts.length;
    const rebuilt = harness.host.setGauges([edited]);
    if (!rebuilt) throw new Error(`${name}: a gauge-document edit through setGauges reported no rebuild`);
    if (harness.hosts.length <= before) {
      throw new Error(`${name}: a gauge-document edit did not rebuild the GaugeHost`);
    }
    const options = hostFor(harness.hosts, item.gauge_ref).options;
    if (JSON.stringify(options.gauge) !== JSON.stringify(edited)) {
      throw new Error(`${name}: the rebuilt host does not carry the edited gauge document`);
    }
    const settled = harness.hosts.length;
    harness.host.setGauges([edited]);
    if (harness.hosts.length !== settled) {
      throw new Error(`${name}: an unchanged push rebuilt the GaugeHost`);
    }
    checked += 1;
  }

  // Placement style_overrides and dashboard defaults are cascade layers too.
  harness.host.setGauges([base]);
  const withOverrides = JSON.parse(JSON.stringify(bundle.dash));
  let targetItem = null;
  for (const page of withOverrides.pages ?? []) {
    for (const entry of page.items ?? []) {
      if (entry.gauge_ref === item.gauge_ref) targetItem = entry;
    }
  }
  if (!targetItem) throw new Error('fixture item vanished while checking style_overrides');
  targetItem.style_overrides = { palette: { needle: '#ff00ff' } };
  const overridesBefore = harness.hosts.length;
  harness.host.setDash(JSON.stringify(withOverrides));
  if (harness.hosts.length <= overridesBefore) {
    throw new Error('an instance style_overrides push did not rebuild the GaugeHost');
  }
  if (hostFor(harness.hosts, item.gauge_ref).options.instance?.style_overrides?.palette?.needle !==
      '#ff00ff') {
    throw new Error('the rebuilt host does not carry the instance style_overrides');
  }
  const withDefaults = JSON.parse(JSON.stringify(withOverrides));
  withDefaults.defaults = { style: { palette: { needle: '#00ff00' } } };
  const defaultsBefore = harness.hosts.length;
  harness.host.setDash(JSON.stringify(withDefaults));
  if (harness.hosts.length <= defaultsBefore) {
    throw new Error('a dash.defaults change did not rebuild the GaugeHost');
  }
  if (hostFor(harness.hosts, item.gauge_ref).options.dashboardDefaults?.style?.palette?.needle !==
      '#00ff00') {
    throw new Error('the rebuilt host does not carry the changed dashboard defaults');
  }
  checked += 2;

  return { gauge: item.gauge_ref, facts: checked };
}

/** Per-gauge `motion.refresh_hz` gates drawing under host.js's global frame cap. */
async function verifyRefreshHz(bundle) {
  const targetId = (bundle.dash?.pages ?? [])
    .flatMap((page) => page.items ?? [])
    .map((entry) => entry.gauge_ref)
    .find((ref) => (bundle.gauges ?? []).some((g) => g.id === ref));
  if (!targetId) throw new Error('fixture has no placed gauge for refresh_hz');

  const throttled = JSON.parse(JSON.stringify(bundle));
  const targetGauge = throttled.gauges.find((gauge) => gauge.id === targetId);
  targetGauge.motion = { ...(targetGauge.motion ?? {}), refresh_hz: 10 };
  const harness = await loadHost(throttled);
  const renders = (id) =>
    harness.events.filter((event) => event.type === 'render' && event.id === id).length;

  const targetBefore = renders(targetId);
  harness.frameAt(0);
  if (renders(targetId) !== targetBefore + 1) {
    throw new Error('the first frame did not draw the refresh_hz gauge');
  }
  harness.frameAt(16);
  harness.frameAt(50);
  if (renders(targetId) !== targetBefore + 1) {
    throw new Error('a 10 Hz gauge drew again inside its 100 ms period');
  }
  harness.frameAt(100);
  if (renders(targetId) !== targetBefore + 2) {
    throw new Error('a 10 Hz gauge did not draw at its next period');
  }
  const unthrottled = harness.hosts.find((host) => host.gauge?.id !== targetId);
  if (unthrottled) {
    const otherRenders = harness.events.filter(
      (event) => event.type === 'render' && event.id === unthrottled.gauge.id,
    ).length;
    if (otherRenders < 3) {
      throw new Error('an unthrottled gauge was skipped while a 10 Hz gauge was held');
    }
  }

  // A gauge faster than the global cap still obeys the cap; the cap reaches it.
  const fast = JSON.parse(JSON.stringify(bundle));
  fast.gauges.find((gauge) => gauge.id === targetId).motion = { refresh_hz: 60 };
  const capped = await loadHost(fast);
  capped.host.setFrameRate(30);
  const before = capped.events.filter(
    (event) => event.type === 'render' && event.id === targetId,
  ).length;
  capped.frameAt(0);
  capped.frameAt(16); // skipped by the 30 fps cap
  const afterFirst = capped.events.filter(
    (event) => event.type === 'render' && event.id === targetId,
  ).length;
  if (afterFirst !== before + 1) {
    throw new Error('the 30 fps cap did not hold a 60 Hz gauge at the display cadence');
  }
  capped.frameAt(50);
  const afterDue = capped.events.filter(
    (event) => event.type === 'render' && event.id === targetId,
  ).length;
  if (afterDue !== afterFirst + 1) {
    throw new Error('the global frame cap prevented the next due gauge frame');
  }

  return { gauge: targetId, hz: 10, cappedFps: 30 };
}

/** Preview mount also honours a gauge's own `motion.refresh_hz`. */
async function verifyPreviewRefreshHz() {
  const fixture = JSON.parse(readFileSync(bundlePath, 'utf8'));
  const gauge = JSON.parse(JSON.stringify((fixture.gauges ?? []).find(
    (entry) => entry.renderer?.id !== 'led' && entry.data?.range,
  )));
  if (!gauge) throw new Error('fixture has no gauge for preview refresh_hz');
  gauge.motion = { ...(gauge.motion ?? {}), refresh_hz: 10 };
  const harness = await loadPreview(gauge, { controls: false });
  const renders = () => harness.events.filter((event) => event.type === 'render').length;
  const base = renders();
  harness.frameAt(0);
  if (renders() !== base + 1) throw new Error('the preview did not draw its first frame');
  harness.frameAt(16);
  harness.frameAt(50);
  if (renders() !== base + 1) {
    throw new Error('the preview drew inside a 10 Hz gauge period');
  }
  harness.frameAt(100);
  if (renders() !== base + 2) {
    throw new Error('the preview did not draw at the next 10 Hz period');
  }
  return { gauge: gauge.id, hz: 10 };
}

/**
 * Phone runtime contract: clearValues stops retained values looking live while
 * keeping device sensors, setDataStale reaches every current and later-built
 * GaugeHost across rebuilds, resetTelltales reaches every live host. The real
 * engine pin proves a stale host freezes values/thresholds/peak-min, dims to
 * stale opacity and draws the stale caption, then resumes on live; peak/min
 * reset re-seeds; startup_sweep is a one-shot self-test; gain/offset is applied
 * before motion/thresholds; range clamps readout and draws its indicator.
 */
async function verifyStaleAndTelltales(bundle) {
  // --- host.js bridge methods on the recording host ---
  const harness = await loadHost(bundle);
  const hosts = harness.hosts.slice();
  if (harness.host.setDataStale(true) !== true) {
    throw new Error('setDataStale did not report the stale state');
  }
  if (!hosts.every((host) => host.stale === true)) {
    throw new Error('setDataStale(true) did not reach every built GaugeHost');
  }
  const builtBefore = harness.hosts.length;
  harness.host.setMode('channels');
  const rebuilt = harness.hosts.slice(builtBefore);
  if (rebuilt.length === 0) throw new Error('setMode did not rebuild hosts for the stale rebuild pin');
  if (!rebuilt.every((host) => host.stale === true)) {
    throw new Error('a GaugeHost built while stale did not receive the stale flag');
  }
  harness.host.setDataStale(false);
  const currentHosts = harness.hosts.slice(builtBefore);
  if (!currentHosts.every((host) => host.stale === false)) {
    throw new Error('setDataStale(false) did not resume every GaugeHost');
  }

  const resetCount = harness.host.resetTelltales();
  if (resetCount !== currentHosts.length ||
      !currentHosts.every((host) => host.telltaleResets === 1)) {
    throw new Error(`resetTelltales reached ${resetCount}/${currentHosts.length} hosts`);
  }

  harness.host.pushValues({ rpm: 3000 });
  harness.host.setDeviceValues({ compass: 90 });
  const placedId = harness.hosts[0].gauge?.id;
  const channelSource = hostFor(harness.hosts, placedId).options.channelSource;
  if (channelSource.getValue('rpm') !== 3000) throw new Error('pushValues did not land');
  harness.host.clearValues();
  if (channelSource.getValue('rpm') !== undefined) {
    throw new Error('clearValues left retained ECU values looking live');
  }
  if (channelSource.getValue('compass') !== 90) {
    throw new Error('clearValues dropped device sensor values');
  }

  // --- real engine: stale look / freeze / resume + peak/min reset ---
  const sourceGauge = JSON.parse(JSON.stringify(
    (bundle.gauges ?? []).find((entry) => entry.renderer?.id === 'analog-dial'),
  ));
  let liveValue = 100;
  const engineGauge = JSON.parse(JSON.stringify(sourceGauge));
  engineGauge.id = 'analog-stale-pin';
  engineGauge.name = 'Stale Pin';
  engineGauge.data = {
    channel: 'rpm',
    units: 'rpm',
    range: { min: 0, max: 1000 },
    low_crit: 100,
    low_warn: 200,
    warn: 800,
    crit: 900,
    peak_hold: true,
    min_hold: true,
    digits: 0,
  };
  engineGauge.renderer = { id: 'analog-dial' };
  engineGauge.style = {
    palette: { glow: '#00ffff' },
    stale: { opacity: 0.35, show_label: true, label: 'NO LINK', colour: '#ff2222' },
    telltales: { peak: { shape: 'dot', colour: '#00ffff' }, min: { shape: 'triangle', colour: '#ffff00' } },
    zones: { width: 0.06, inset: 0.05, opacity: 1 },
  };
  engineGauge.motion = undefined;
  const real = makeRealHost(engineGauge, { valueProvider: () => liveValue });
  let now = 1000;
  real.host.render(now); // 100
  liveValue = 400;
  real.host.render((now += 16));
  liveValue = 50;
  real.host.render((now += 16));
  if (real.host.peakValue !== 400 || real.host.minValue !== 50) {
    throw new Error(`peak/min tracked ${real.host.peakValue}/${real.host.minValue}, expected 400/50`);
  }
  real.host.resetTelltales();
  if (real.host.peakValue !== null || real.host.minValue !== null) {
    throw new Error('resetTelltales did not clear peak/min');
  }
  liveValue = 200;
  real.host.render((now += 16));
  if (real.host.peakValue !== 200 || real.host.minValue !== 200) {
    throw new Error('peak/min did not re-seed from the next live sample after reset');
  }
  const frozenDisplay = real.host.displayValue;
  const frozenZone = real.host.zoneLevel;
  real.host.setDataStale(true);
  if (real.host.dataStale !== true) throw new Error('dataStale did not report true');
  real.canvas.texts.length = 0;
  real.canvas.alphaSets.length = 0;
  liveValue = 900;
  real.host.render((now += 16));
  if (real.host.displayValue !== frozenDisplay) {
    throw new Error('stale data still moved the needle/readout');
  }
  if (real.host.peakValue !== 200 || real.host.minValue !== 200) {
    throw new Error('stale data advanced peak/min or thresholds');
  }
  if (real.host.zoneLevel !== frozenZone) {
    throw new Error(`stale data changed threshold zone from ${frozenZone} to ${real.host.zoneLevel}`);
  }
  const staleCaption = real.canvas.texts.find((entry) => entry.text === 'NO LINK');
  if (!staleCaption) {
    throw new Error(`stale look drew no caption (saw ${JSON.stringify(real.canvas.texts.map((t) => t.text))})`);
  }
  if (!real.canvas.alphaSets.some((alpha) => Math.abs(alpha - 0.35) < 1e-9)) {
    throw new Error('stale look did not dim to style.stale.opacity (0.35)');
  }
  real.host.setDataStale(false);
  real.canvas.texts.length = 0;
  real.canvas.alphaSets.length = 0;
  for (let i = 0; i < 12; i += 1) real.host.render((now += 16));
  if (real.canvas.texts.some((entry) => entry.text === 'NO LINK')) {
    throw new Error('stale caption remained after returning live');
  }
  if (real.host.peakValue !== 900) {
    throw new Error(`peak did not resume after stale (${real.host.peakValue})`);
  }
  real.host.dispose?.();

  // --- one-shot startup sweep (including unbound range-min handover) ---
  const sweepGauge = JSON.parse(JSON.stringify(engineGauge));
  sweepGauge.id = 'analog-sweep-pin';
  sweepGauge.data = { channel: '', range: { min: 0, max: 1000 }, digits: 0 };
  sweepGauge.motion = { startup_sweep: { duration_ms: 1000, easing: 'linear' } };
  const unbound = makeRealHost(sweepGauge, { valueProvider: () => undefined });
  unbound.host.render(2000);
  if (!unbound.host.startupSweepActive) throw new Error('startup sweep did not start');
  if (Math.abs(unbound.host.displayValue - 0) > 1e-6) {
    throw new Error(`startup sweep started at ${unbound.host.displayValue}, expected min 0`);
  }
  unbound.host.render(2500);
  if (Math.abs(unbound.host.displayValue - 1000) > 1e-6) {
    throw new Error(`startup sweep midpoint is ${unbound.host.displayValue}, expected max 1000`);
  }
  unbound.host.render(3000);
  if (unbound.host.startupSweepActive) throw new Error('startup sweep did not finish');
  if (Math.abs(unbound.host.displayValue - 0) > 1e-6) {
    throw new Error(`unbound startup sweep handed over to ${unbound.host.displayValue}, expected range min`);
  }
  unbound.host.render(3500);
  if (unbound.host.startupSweepActive) throw new Error('startup sweep repeated');
  unbound.host.dispose?.();

  // --- gain/offset order of operations and range handling ---
  const scaledGauge = JSON.parse(JSON.stringify(engineGauge));
  scaledGauge.id = 'analog-scale-pin';
  scaledGauge.data = {
    channel: 'rpm',
    range: { min: 0, max: 1000 },
    value_scale: 2,
    value_offset: 100,
    warn: 450,
    crit: 480,
    digits: 0,
  };
  scaledGauge.style = {
    range: { readout: 'clamp', indicator: 'label', over_colour: '#ee1111' },
  };
  const scaled = makeRealHost(scaledGauge, { valueProvider: () => 200 });
  for (let i = 0; i < 80; i += 1) scaled.host.render((now += 16));
  if (Math.abs(scaled.host.displayValue - 500) > 1.5) {
    throw new Error(`value_scale/offset gave ${scaled.host.displayValue}, expected 200*2+100=500`);
  }
  if (scaled.host.zoneLevel !== 'crit') {
    throw new Error(`transformed value judged ${scaled.host.zoneLevel}, expected crit`);
  }
  scaled.host.dispose?.();

  const ranged = makeRealHost(scaledGauge, { valueProvider: () => 1200 });
  for (let i = 0; i < 100; i += 1) ranged.host.render((now += 16));
  if (Math.abs(ranged.host.displayValue - 2500) > 5) {
    throw new Error(`ranged gauge display ${ranged.host.displayValue}, expected 1200*2+100`);
  }
  const readoutTexts = ranged.canvas.texts.map((entry) => entry.text);
  const over = ranged.canvas.texts.find((entry) => entry.text === 'OVER');
  if (!over) {
    throw new Error(`range indicator did not draw OVER (saw ${JSON.stringify(readoutTexts)})`);
  }
  if (over.fillStyle !== '#ee1111') {
    throw new Error(`over-range indicator painted ${over.fillStyle}, expected #ee1111`);
  }
  if (!readoutTexts.includes('1000')) {
    throw new Error(`clamped readout did not print 1000 (saw ${JSON.stringify(readoutTexts)})`);
  }
  ranged.host.dispose?.();

  return { hosts: harness.hosts.length, resets: resetCount, staleLabel: 'NO LINK' };
}

/**
 * Rendering pins for the re-vendored analog appearance tokens and foundation
 * fixes through host.js's pushed document and the shipped engine.
 */
async function verifyAnalogAppearance(bundle) {
  const gauge = JSON.parse(JSON.stringify(
    (bundle.gauges ?? []).find((entry) => entry.renderer?.id === 'analog-dial'),
  ));
  gauge.id = 'fixture-tach';
  gauge.name = 'Analog Pin';
  gauge.data = {
    channel: 'RPMValue',
    units: 'rpm',
    range: { min: 0, max: 8000 },
    low_crit: 1000,
    low_warn: 2000,
    warn: 6000,
    crit: 7000,
    peak_hold: true,
    min_hold: true,
    multiplier: 0.5,
    digits: 1,
    inputs: { aux: { channel: 'oil', range: { min: 0, max: 100 } } },
  };
  gauge.renderer = { id: 'analog-dial' };
  gauge.assets = {
    images: [
      { id: 'pin-face', kind: 'svg', data: 'face-data' },
      { id: 'pin-needle', kind: 'svg', data: 'needle-data' },
      { id: 'pin-brand', kind: 'svg', data: 'brand-data' },
    ],
  };
  gauge.style = {
    palette: {
      face: '#101010',
      face_accent: '#202020',
      needle: '#00ff00',
      hub: '#888888',
      trim: '#cccccc',
      label: '#eeeeee',
      value: '#ffffff',
      warn: '#ffaa00',
      crit: '#ff0000',
      low_warn: '#203040',
      low_crit: '#102030',
      plate: '#050505',
      glow: '#00ffff',
      bezel: '#abcdef',
      bezel_accent: '#fedcba',
      normal: '#0a0b0c',
    },
    dial: {
      start_deg: 200,
      sweep_deg: 300,
      counter_clockwise: true,
      shape: 'partial',
      face_deg: 320,
      center_x: 0.02,
      center_y: -0.02,
      margin: 0.04,
    },
    face: {
      material: 'matte',
      radius: 0.15,
      inset: 0.04,
      image: 'pin-face',
      image_fit: 'cover',
      image_align: 'top_left',
      inset_rings: [{ inset: 0.12, width: 0.02, colour: '#abcdef', opacity: 0.8 }],
    },
    bezel: {
      style: 'double',
      width: 0.08,
      highlight: true,
      profile: 'rounded',
      finish: 'brushed',
      inner_ring: { width: 0.02, colour: '#fedcba', inset: 0.03 },
    },
    ticks: {
      major: 9,
      major_step: 1000,
      mid_per_major: 2,
      mid_step: 500,
      minor_step: 100,
      length: 0.1,
      width: 0.02,
      mid_length: 0.06,
      mid_width: 0.015,
      mid_colour: '#123456',
      minor_length: 0.03,
      minor_width: 0.01,
      minor_colour: '#234567',
      colour: '#888888',
      shape: 'dot',
      radius: 0.9,
      placement: 'outside',
      zone_colours: true,
    },
    labels: {
      every: 1,
      radius: 0.7,
      colour: '#dddddd',
      orientation: 'tangential',
      rotation: 5,
      digits: 0,
      zone_colours: true,
    },
    needle: {
      shape: 'tapered',
      length: 0.85,
      width: 0.06,
      taper: 0.5,
      hub_radius: 0.09,
      glow: 0.8,
      shadow: true,
      image: 'pin-needle',
      tail: { length: 0.15, width: 0.04, taper: 0.3 },
      hub_finish: 'metallic',
    },
    readout: {
      size: 0.2,
      tabular: true,
      plate: true,
      plate_radius: 0.2,
      unit_inline: true,
      align: 'left',
      radius: 0.5,
    },
    title: {
      text: 'PIN TITLE',
      position: 'bottom',
      radius: 0.45,
      transform: 'upper',
    },
    zones: {
      width: 0.07,
      inset: 0.04,
      opacity: 0.8,
      rounded_caps: true,
      normal: true,
      redline: false,
      redline_width: 0.05,
    },
    track: {
      visible: true,
      width: 0.05,
      colour: '#101010',
      opacity: 0.6,
      radius: 0.8,
      caps: 'round',
    },
    markers: [{ value: 3000, label: 'SHIFT', colour: '#ff00ff', shape: 'triangle' }],
    telltales: {
      peak: { shape: 'dot', colour: '#00ffff', size: 0.06, radius: 0.9 },
      min: { shape: 'triangle', colour: '#ffff00', size: 0.05, radius: 0.85 },
    },
    indicator: { type: 'needle' },
    branding: { image: 'pin-brand', x: 0.1, y: 0.1, width: 0.2, opacity: 0.8 },
    stale: { opacity: 0.35, show_label: true, label: 'NO LINK', colour: '#ff2222' },
    range: { readout: 'clamp', indicator: 'label', over_colour: '#ee1111', under_colour: '#2222ee' },
    effects: {
      outer_shadow: 0.5,
      reflection: true,
      vignette: true,
      text_shadow: true,
      text_outline: true,
      inner_shadow: 0.3,
    },
  };
  gauge.motion = { refresh_hz: 12, startup_sweep: { duration_ms: 900, easing: 'ease_in_out' } };

  // Host.js passes the full analog document through its gauge-document seam.
  const miniBundle = JSON.parse(JSON.stringify(bundle));
  miniBundle.gauges = miniBundle.gauges.map((entry) =>
    entry.id === gauge.id ? JSON.parse(JSON.stringify(gauge)) : entry);
  const harness = await loadHost(miniBundle);
  const options = hostFor(harness.hosts, gauge.id).options;
  if (JSON.stringify(options.gauge) !== JSON.stringify(gauge)) {
    throw new Error('host.js did not pass the analog gauge document to GaugeHost');
  }

  let liveValue = 5000;
  const real = makeRealHost(options.gauge, {
    valueProvider: () => liveValue,
    instance: options.instance,
  });
  let now = 2000;
  for (let i = 0; i < 80; i += 1) real.host.render((now += 16));
  const resolved = real.host.resolvedStyle;
  if (!resolved) throw new Error('analog gauge resolved no style');
  const expect = (condition, message) => {
    if (!condition) throw new Error(message);
  };
  expect(resolved.dial.startDeg === 200 && resolved.dial.sweepDeg === 300 &&
    resolved.dial.counterClockwise === true && resolved.dial.shape === 'partial' &&
    resolved.dial.faceDeg === 320 && resolved.dial.centerX === 0.02 &&
    resolved.dial.centerY === -0.02 && resolved.dial.margin === 0.04,
    `dial tokens resolved ${JSON.stringify(resolved.dial)}`);
  expect(resolved.face.image === 'pin-face' && resolved.face.imageFit === 'cover' &&
    resolved.face.imageAlign === 'top_left' && resolved.face.insetRings.length === 1,
    `face tokens resolved ${JSON.stringify(resolved.face)}`);
  expect(resolved.bezel.style === 'double' && resolved.bezel.profile === 'rounded' &&
    resolved.bezel.finish === 'brushed' && resolved.bezel.innerRing?.colour === '#fedcba',
    `bezel tokens resolved ${JSON.stringify(resolved.bezel)}`);
  expect(resolved.ticks.majorStep === 1000 && resolved.ticks.midStep === 500 &&
    resolved.ticks.minorStep === 100 && resolved.ticks.shape === 'dot' &&
    resolved.ticks.zoneColours === true && resolved.ticks.placement === 'outside' &&
    resolved.ticks.colour === '#888888',
    `ticks tokens resolved ${JSON.stringify(resolved.ticks)}`);
  expect(resolved.labels.every === 1 && resolved.labels.orientation === 'tangential' &&
    resolved.labels.zoneColours === true && resolved.labels.rotation === 5,
    `labels tokens resolved ${JSON.stringify(resolved.labels)}`);
  expect(resolved.needle.tail?.length === 0.15 && resolved.needle.hubFinish === 'metallic' &&
    resolved.needle.glow === 0.8 && resolved.needle.shadow === true &&
    resolved.needle.image === 'pin-needle',
    `needle tokens resolved ${JSON.stringify(resolved.needle)}`);
  expect(resolved.title.text === 'PIN TITLE' && resolved.title.position === 'bottom' &&
    resolved.title.radius === 0.45,
    `title tokens resolved ${JSON.stringify(resolved.title)}`);
  expect(resolved.readout.unitInline === true && resolved.readout.tabular === true &&
    resolved.readout.align === 'left' && resolved.readout.plate === true &&
    resolved.readout.radius === 0.5,
    `readout tokens resolved ${JSON.stringify(resolved.readout)}`);
  expect(resolved.zones.normal === true && resolved.zones.redline === false &&
    resolved.zones.redlineWidth === 0.05,
    `zones tokens resolved ${JSON.stringify(resolved.zones)}`);
  expect(resolved.track.visible === true && resolved.track.colour === '#101010' &&
    resolved.track.caps === 'round',
    `track tokens resolved ${JSON.stringify(resolved.track)}`);
  expect(resolved.markers.length === 1 && resolved.markers[0].label === 'SHIFT' &&
    resolved.markers[0].shape === 'triangle',
    `markers resolved ${JSON.stringify(resolved.markers)}`);
  expect(resolved.telltales.peak?.shape === 'dot' && resolved.telltales.min?.shape === 'triangle',
    `telltales resolved ${JSON.stringify(resolved.telltales)}`);
  expect(resolved.branding?.image === 'pin-brand' && resolved.stale.opacity === 0.35 &&
    resolved.stale.label === 'NO LINK' && resolved.range.readout === 'clamp' &&
    resolved.range.indicator === 'label' && resolved.range.overColour === '#ee1111',
    'branding/stale/range tokens did not resolve');
  expect(resolved.effects.outerShadow === 0.5 && resolved.effects.reflection === true &&
    resolved.effects.vignette === true && resolved.effects.textShadow === true &&
    resolved.effects.textOutline === true && resolved.effects.innerShadow === 0.3,
    `effects resolved ${JSON.stringify(resolved.effects)}`);
  expect(resolved.palette.bezel === '#abcdef' && resolved.palette.bezelAccent === '#fedcba' &&
    resolved.palette.normal === '#0a0b0c',
    'new palette tokens did not resolve');

  const statics = real.statics;
  const staticCanvas = statics[0];
  if (!staticCanvas) throw new Error('analog gauge drew no static layer');
  const staticStrokes = staticCanvas.strokes.map((entry) => entry.strokeStyle);
  const staticTexts = staticCanvas.texts.map((entry) => entry.text);
  const staticDraws = drawnAssetIds(staticCanvas, gauge);
  expect(staticCanvas.texts.some((entry) => entry.text === 'PIN TITLE'),
    `title override not painted (saw ${JSON.stringify(staticTexts)})`);
  expect(staticCanvas.strokeTexts.some((entry) => entry.text === 'PIN TITLE'),
    'effects.text_outline did not stroke the title');
  expect(staticCanvas.shadowBlurs.some((entry) => entry.blur > 2),
    'effects.outer_shadow/text_shadow did not reach the canvas');
  expect(staticCanvas.texts.some((entry) => entry.fillStyle === '#ff0000'),
    'labels.zone_colours did not colour a crit-zone tick label');
  expect(staticDraws.includes('pin-brand'),
    `branding overlay did not draw its asset (drew ${JSON.stringify(staticDraws)})`);
  for (const colour of ['#102030', '#203040', '#0a0b0c', '#ffaa00', '#ff0000']) {
    expect(staticStrokes.includes(colour),
      `zone band/low-side zone colour ${colour} was not stroked (saw ${JSON.stringify(staticStrokes.slice(-12))})`);
  }
  expect(staticStrokes.includes('#101010'), 'track stroke colour did not draw');
  expect(staticStrokes.includes('#abcdef'), 'face inset ring colour did not draw');
  expect(staticStrokes.includes('#fedcba'), 'bezel inner ring colour did not draw');

  const mainDraws = drawnAssetIds(real.canvas, gauge);
  expect(mainDraws.includes('pin-face'), 'face image did not draw');
  expect(mainDraws.filter((id) => id === 'pin-needle').length >= 2,
    'needle.image did not draw through both glow + shadow passes');
  expect(real.canvas.shadowBlurs.some((entry) => entry.colour === '#00ffff' && entry.blur > 4),
    'needle.glow shadow did not apply');
  expect(real.canvas.shadowBlurs.some((entry) => entry.colour === 'rgba(0, 0, 0, 0.45)'),
    'needle.shadow drop shadow did not apply alongside glow');
  expect(real.canvas.texts.some((entry) => entry.text === 'SHIFT'),
    'markers[].label did not paint');
  const mainFills = real.canvas.fills.map((entry) => entry.fillStyle);
  expect(mainFills.includes('#ff00ff'), 'marker colour did not paint');
  expect(mainFills.includes('#00ffff') && mainFills.includes('#ffff00'),
    'peak/min telltale colours did not paint');
  const readout = real.canvas.texts.find((entry) => entry.text === '2500.0 rpm');
  expect(!!readout, `readout did not draw 5000 * 0.5 with inline units (saw ` +
    `${JSON.stringify(real.canvas.texts.map((entry) => entry.text))})`);
  expect(readout.x < 80, `left-aligned analog readout drew at x=${readout.x}`);
  expect(real.canvas.alphaSets.some((alpha) => Math.abs(alpha - 0.35) < 1e-9),
    'effects.vignette did not set its alpha');
  real.host.dispose?.();

  // Bezel `double` is visually distinct from `flat` (extra groove stroke).
  const flatGauge = JSON.parse(JSON.stringify(gauge));
  flatGauge.style.bezel.style = 'flat';
  const flat = makeRealHost(flatGauge, { valueProvider: () => 5000 });
  flat.host.render(1000);
  const doubleStrokes = staticCanvas.strokes.length;
  const flatStrokes = flat.statics[0]?.strokes.length ?? 0;
  if (!(doubleStrokes > flatStrokes)) {
    throw new Error(`bezel double drew ${doubleStrokes} strokes, flat ${flatStrokes}`);
  }
  flat.host.dispose?.();

  // `style.dial` is routed through arc-sweep and round too (not only dials).
  for (const rendererId of ['arc-sweep', 'round', 'tach', 'fuel-meter']) {
    const dialed = JSON.parse(JSON.stringify(gauge));
    dialed.renderer = { id: rendererId };
    dialed.style = {
      dial: { start_deg: 270, sweep_deg: 120, counter_clockwise: true },
      palette: gauge.style.palette,
    };
    const undialed = JSON.parse(JSON.stringify(dialed));
    delete undialed.style.dial;
    const withDial = makeRealHost(dialed, { valueProvider: () => 5000 });
    withDial.host.render(1000);
    const withoutDial = makeRealHost(undialed, { valueProvider: () => 5000 });
    withoutDial.host.render(1000);
    const a = JSON.stringify(withDial.statics[0]?.arcs ?? []);
    const b = JSON.stringify(withoutDial.statics[0]?.arcs ?? []);
    if (a === b) {
      throw new Error(`${rendererId} ignored style.dial (arcs identical)`);
    }
    withDial.host.dispose?.();
    withoutDial.host.dispose?.();
  }

  // Title position moves the drawn title between top and bottom.
  const titleTop = JSON.parse(JSON.stringify(gauge));
  titleTop.style.title.position = 'top';
  const top = makeRealHost(titleTop, { valueProvider: () => 5000 });
  top.host.render(1000);
  const topTitle = top.statics[0]?.texts.find((entry) => entry.text === 'PIN TITLE');
  const bottomTitle = staticCanvas.texts.find((entry) => entry.text === 'PIN TITLE');
  if (!topTitle || !bottomTitle || !(topTitle.y < 80 && bottomTitle.y > 80)) {
    throw new Error(`title.position did not move the title (top ${topTitle?.y}, bottom ${bottomTitle?.y})`);
  }
  top.host.dispose?.();

  // Over-range clamp + indicator on the animated gauge as well.
  liveValue = 9000;
  const rangedGauge = JSON.parse(JSON.stringify(gauge));
  const rangedHost = makeRealHost(rangedGauge, { valueProvider: () => 9000 });
  let rangeNow = 3000;
  for (let i = 0; i < 100; i += 1) rangedHost.host.render((rangeNow += 16));
  const rangedTexts = rangedHost.canvas.texts.map((entry) => entry.text);
  if (!rangedTexts.includes('4000.0 rpm') || !rangedTexts.includes('OVER')) {
    throw new Error(`range clamp/indicator did not paint (saw ${JSON.stringify(rangedTexts)})`);
  }
  rangedHost.host.dispose?.();

  return { gauge: gauge.id, renderer: 'analog-dial' };
}

// --- drive the bundle the way host.js does ----------------------------------

const bundle = JSON.parse(readFileSync(bundlePath, 'utf8'));
const pages = bundle.dash?.pages ?? [];
if (pages.length === 0) throw new Error('bundle has no pages');

const gauges = Object.fromEntries((bundle.gauges ?? []).map((g) => [g.id, g]));
let rendered = 0;
let painterGauges = 0;
let blank = [];

for (const page of pages) {
  for (const item of page.items ?? []) {
    const gauge = gauges[item.gauge_ref];
    if (!gauge) throw new Error(`instance references missing gauge ${item.gauge_ref}`);

    if (gauge.renderer?.source) painterGauges += 1;

    const range = gauge.data?.range ?? { min: 0, max: 1 };
    const signal = GaugeCore.createTestSignal('sweep', range.min, range.max, { periodMs: 6000 });

    const canvas = makeCanvas();
    const host = new GaugeCore.GaugeHost({
      canvas,
      gauge,
      dashboardDefaults: bundle.dash?.defaults ?? null,
      instance: item,
      valueProvider: () => signal(0),
      inputValueProvider: () => undefined,
      channelSource: { getValue: () => undefined },
      createSandboxRunner,
      createStaticCanvas: (w, h) => {
        const c = makeCanvas();
        c.width = w;
        c.height = h;
        return c;
      },
    });

    host.resize(400, 300, 2);
    // Painter ops arrive through a promise, so frames must be interleaved with
    // microtask turns — a purely synchronous loop would never see them.
    for (let frame = 0; frame < 12; frame += 1) {
      host.render(frame * 16);
      await tick();
    }
    rendered += 1;

    if (canvas.ops() === 0) blank.push(item.gauge_ref);
  }
}

if (blank.length) throw new Error(`rendered nothing: ${blank.join(', ')}`);
if (runnerFailures.length) throw new Error(`painter failures: ${runnerFailures.slice(0, 3).join(' | ')}`);
if (painterGauges > 0 && runnerCalls === 0) {
  throw new Error(`${painterGauges} custom painters but the runner was never called — they all fell back`);
}

const testSignal = await verifyTestSignal(bundle);
const thumbnailPose = await verifyThumbnailPose(bundle);
const canvas = await verifyCanvas(bundle);
const orientationLayouts = await verifyOrientationLayouts(bundle);
const background = await verifyBackground(bundle);
const dashEdits = await verifyDashEdits(bundle);
const gaugeEdits = await verifyGaugeEdits(bundle);
const gaugeAdd = await verifyGaugeAdd(bundle);
const typography = await verifyTypography();
const fonts = await verifyFonts(bundle);
const frameGate = await verifyFrameGate(bundle);
const modeStability = await verifyModeStability(bundle);
const gestureZones = await verifyGestureZones(bundle);
const groups = await verifyGroups();
const authoredGroup = await verifyStoreAuthoredGroup();
const standaloneStateStyle = await verifyStandaloneStateStyle(bundle);
const groupSanitize = await verifyGroupSanitization(bundle);
const labelPictogram = await verifyLabelPictogram();
const analogFacts = await verifyAnalogBindingFacts(bundle);
const refreshHz = await verifyRefreshHz(bundle);
const previewRefreshHz = await verifyPreviewRefreshHz();
const staleTelltales = await verifyStaleAndTelltales(bundle);
const analogAppearance = await verifyAnalogAppearance(bundle);
const preview = await verifyPreview();
const previewControls = await verifyPreviewControls();
const previewGroups = await verifyPreviewGroupOverrides();

console.log(`ok: ${rendered} gauges rendered from ${bundlePath.split(/[\\/]/).pop()}`);
console.log(`    engine ${(readFileSync(enginePath).length / 1024).toFixed(0)} KB, ` +
  `${bundle.channels?.entries?.length ?? 0} channels, ` +
  `${painterGauges} custom painter(s) ran`);
console.log(`    canvas: ${canvas.aspect.toFixed(4)} frame, always fit ` +
  `${canvas.frameW.toFixed(3)}x${canvas.frameH.toFixed(3)} of the stage, ` +
  `neighbours independent, off-frame clips`);
console.log(`    orientation layouts: ${orientationLayouts.docAspect.toFixed(4)} <-> ` +
  `${orientationLayouts.altAspect.toFixed(4)} reciprocal frames, ` +
  `${orientationLayouts.instances} instance rects fit-copied with pixel shape preserved, ` +
  `switch back restores frame + rects`);
console.log(`    background: ${background.asset} painted lazily in ${background.page}, ` +
  `survives ${background.rebuilds} rebuilds, preview keeps it, bad assets warn once`);
console.log(`    test signal: parked at a cold start; ${testSignal.pair.join(' + ')} agree, ` +
  `${testSignal.lamps} lamp channel(s) switch`);
console.log(`    thumbnail pose: ${thumbnailPose.id} frozen at ${thumbnailPose.value.toFixed(1)} ` +
  `inside ${thumbnailPose.range.join('..')}, page 0, ready after settle`);
console.log(`    dash edits: ${dashEdits.gauge} -> ${dashEdits.channel} / ` +
  `${dashEdits.preset} motion, geometry without a rebuild`);
console.log(`    gauge documents: ${gaugeEdits.gauge} re-scaled to ${gaugeEdits.max} / ` +
  `${gaugeEdits.units}, rebuild only on a binding fact`);
console.log(`    add gauge: ${gaugeAdd.gauge} joins ${gaugeAdd.page}, document before ` +
  `instance and membership alone rebuilds`);
console.log(`    typography: ${typography.gauge} draws "${typography.text}" in ` +
  `${typography.font}`);
console.log(`    fonts: ${fonts.faces} face(s) decoded before the static paint, ` +
  `${fonts.rejected} rejected and reported`);
console.log(`    frame gate: ${frameGate.fps} fps skips a 16 ms tick, draws the 34 ms one`);
console.log(`    mode seam: ${modeStability.hosts} hosts steady across repeated live-refresh pushes`);
console.log(`    gesture zones: inset ${gestureZones.inset} blocks origin ${gestureZones.blocked}, ` +
  `boundary ${gestureZones.boundary} and canvas ${gestureZones.canvas} open chrome`);
console.log(`    groups: ${groups.member} five states (${groups.states.join('/')}), ` +
  `${groups.fadeMs} ms fade, ${groups.nonMember} keeps its own thresholds`);
console.log(`    authored group: ${authoredGroup.member} sweeps ` +
  `${authoredGroup.states.join('/')} with a ${authoredGroup.fadeMs} ms fade`);
console.log(`    state_style membership: ${standaloneStateStyle.gauge} standalone leftover ` +
  `ignored (${standaloneStateStyle.baseWarn}), agreed member applies (${standaloneStateStyle.memberWarn}), ` +
  `group/membership pushes rebuild`);
console.log(`    group sanitize: malformed member entries/groups dropped safely, ` +
  `normalized ids bind group ${groupSanitize.coercedGroup} zones`);
console.log(`    label & pictogram: ${labelPictogram.label} draws "${labelPictogram.text}" in ` +
  `${labelPictogram.font}; ${labelPictogram.pictogram} picks five state arts ` +
  `(fallbacks + group member pinned)`);
console.log(`    analog facts: ${analogFacts.gauge} rebuilt for ${analogFacts.facts} document/placement/default facts`);
console.log(`    refresh_hz: ${refreshHz.gauge} holds ${refreshHz.hz} Hz under the ${refreshHz.cappedFps} fps cap; preview holds ${previewRefreshHz.hz} Hz`);
console.log(`    stale/telltales: ${staleTelltales.hosts} hosts stale/reset/clear reached, caption "${staleTelltales.staleLabel}", peak/min re-seed, startup sweep, gain/offset, range clamp`);
console.log(`    analog appearance: ${analogAppearance.gauge} ${analogAppearance.renderer} resolves and paints tokens/foundation fixes`);
console.log(`    preview: ${preview.gauge} sweeps ${preview.sweep.join(' -> ')} ` +
  `(range ${preview.range.join('..')}), lamp toggles ${preview.lamp.join(' -> ')}; ` +
  `lifecycle reports mounted/fetch/stage+gauge, 0x0 retry resizes ` +
  `${preview.lifecycle.resize.join('x')} (percentage #gauge of #stage) once and stops, ` +
  `stalled stage reports both layers`);
console.log(`    preview controls: ${previewControls.gauge} opt-in ?controls=1 pause/play/restart/` +
  `step ${previewControls.range.join('..')} (render continues while paused/stepped), ` +
  `default mount stays automatic`);
console.log(`    preview group overrides: ${previewGroups.gauge} ?group=1 reaches the engine ` +
  `(jitter low_crit ${previewGroups.jitter.low_crit} / low_warn ${previewGroups.jitter.low_warn} / ` +
  `warn ${previewGroups.jitter.warn}, thresholds ${previewGroups.thresholds.warn}), default keeps groups null`);
