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

const sandbox = {
  console,
  performance: { now: () => Date.now() },
  setTimeout: (fn) => { fn(); return 0; },
  clearTimeout: () => {},
  requestAnimationFrame: () => 0,
  devicePixelRatio: 2,
  Image: class {},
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
 * 19.5:9 frame, so `fit` must letterbox).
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
    addEventListener() {},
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
  const rejectFamilies = new Set(options.rejectFontFamilies ?? []);

  class RecordingHost {
    constructor(options) {
      this.options = options;
      this.gauge = options.gauge;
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
    /** The stage node: one `.page` wrapper per document page, in order. */
    stage,
    frameAt(ms) {
      // A real rAF timestamp is never 0; host.js uses 0 as "not started yet".
      frame(1000 + ms);
    },
  };
}

function hostFor(hosts, gaugeId) {
  const matches = hosts.filter((host) => host.gauge?.id === gaugeId);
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
  if (!String(good.source).startsWith('data:font/ttf;base64,')) {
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

// --- the fixed page canvas (ADR 0005) ----------------------------------------

/**
 * The page is a fixed frame, not the union of its item rects: `fill` stretches
 * the dashboard's design aspect to the stage, `fit` letterboxes it, and one
 * instance's geometry never moves another's. The harness stage is 4:3 while
 * the fixture is 19.5:9, so both mappings are exercised on a real mismatch.
 */
async function verifyCanvas(bundle) {
  const harness = await loadHost(bundle);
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

  // fit: a full-page instance is exactly the centred, aspect-correct frame.
  harness.host.setScale('fit');
  push(withLayout(first.gauge_ref, full));
  const fit = rectFor(first.gauge_ref);
  const frameW = Math.min(1, (STAGE_HEIGHT * aspect) / STAGE_WIDTH);
  const frameH = Math.min(1, STAGE_WIDTH / aspect / STAGE_HEIGHT);
  near(fit.w, frameW, 'fit frame width');
  near(fit.h, frameH, 'fit frame height');
  near(fit.x, (1 - frameW) / 2, 'fit frame x');
  near(fit.y, (1 - frameH) / 2, 'fit frame y');

  // fill: the same document covers the whole stage.
  harness.host.setScale('fill');
  const filled = rectFor(first.gauge_ref);
  near(filled.x, 0, 'fill x');
  near(filled.y, 0, 'fill y');
  near(filled.w, 1, 'fill width');
  near(filled.h, 1, 'fill height');

  // Neither mapping may derive the page from its items: resizing one gauge
  // leaves every neighbour's screen rect untouched.
  for (const mode of ['fill', 'fit']) {
    harness.host.setScale(mode);
    push(original);
    const otherBefore = rectFor(second.gauge_ref);
    push(withLayout(first.gauge_ref, { x: 0.31, y: 0.32, w: 0.4, h: 0.41 }));
    const otherAfter = rectFor(second.gauge_ref);
    for (const key of ['x', 'y', 'w', 'h']) {
      near(otherAfter[key], otherBefore[key], `${mode}: a neighbour's ${key} moved`);
    }
  }

  // An instance outside 0..1 clips at the frame: its box may extend past the
  // edge (the layout is the document's), but the page never grows and the
  // visible part stops at the frame.
  harness.host.setScale('fit');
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
  // (issues #39, #58) re-maps the page. In `fit` a full-page instance must
  // letterbox at the pushed shape — a 1:1 frame on this 4:3 stage leaves side
  // bars — which is what makes the setting mean something.
  harness.host.setScale('fit');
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

  return { page: page.id, asset: assetId, rebuilds: 2 };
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
const canvas = await verifyCanvas(bundle);
const background = await verifyBackground(bundle);
const dashEdits = await verifyDashEdits(bundle);
const fonts = await verifyFonts(bundle);
const frameGate = await verifyFrameGate(bundle);
const modeStability = await verifyModeStability(bundle);

console.log(`ok: ${rendered} gauges rendered from ${bundlePath.split(/[\\/]/).pop()}`);
console.log(`    engine ${(readFileSync(enginePath).length / 1024).toFixed(0)} KB, ` +
  `${bundle.channels?.entries?.length ?? 0} channels, ` +
  `${painterGauges} custom painter(s) ran`);
console.log(`    canvas: ${canvas.aspect.toFixed(4)} frame, fit ` +
  `${canvas.frameW.toFixed(3)}x${canvas.frameH.toFixed(3)} of the stage, ` +
  `neighbours independent, off-frame clips`);
console.log(`    background: ${background.asset} painted lazily in ${background.page}, ` +
  `survives ${background.rebuilds} rebuilds, preview keeps it, bad assets warn once`);
console.log(`    test signal: parked at a cold start; ${testSignal.pair.join(' + ')} agree, ` +
  `${testSignal.lamps} lamp channel(s) switch`);
console.log(`    dash edits: ${dashEdits.gauge} -> ${dashEdits.channel} / ` +
  `${dashEdits.preset} motion, geometry without a rebuild`);
console.log(`    fonts: ${fonts.faces} face(s) decoded before the static paint, ` +
  `${fonts.rejected} rejected and reported`);
console.log(`    frame gate: ${frameGate.fps} fps skips a 16 ms tick, draws the 34 ms one`);
console.log(`    mode seam: ${modeStability.hosts} hosts steady across repeated live-refresh pushes`);
