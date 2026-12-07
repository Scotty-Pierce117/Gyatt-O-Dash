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
const bundlePath = process.argv[2] ?? fileURLToPath(new URL('docs/spec/fixtures/format-fixture.gydash', root));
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

console.log(`ok: ${rendered} gauges rendered from ${bundlePath.split(/[\\/]/).pop()}`);
console.log(`    engine ${(readFileSync(enginePath).length / 1024).toFixed(0)} KB, ` +
  `${bundle.channels?.entries?.length ?? 0} channels, ` +
  `${painterGauges} custom painter(s) ran`);
