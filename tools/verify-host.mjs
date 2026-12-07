/**
 * Verifies the WebView host's contract against the real engine, headlessly.
 *
 *   node tools/verify-host.mjs [path-to-bundle]
 *
 * The app's `host.js` assumes a handful of things about `@libretune/gauge-core`:
 * that the IIFE exposes the names we call, that `createTestSignal` takes the
 * range we pass, that `GaugeHost` accepts the options we give it, and that a
 * frame renders without throwing into a canvas of the size we hand it. None of
 * that is proven by `assembleDebug` — it is proven here, in Node, against the
 * same `gauge-core.js` the APK ships.
 *
 * Exits non-zero on the first broken assumption, so CI can gate on it.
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
        if (prop === 'canvas') return canvas;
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

for (const name of ['GaugeHost', 'createTestSignal', 'createRecordingContext']) {
  if (!(name in GaugeCore)) throw new Error(`GaugeCore.${name} is missing — host.js calls it`);
}

// --- drive the fixture the way host.js does --------------------------------

const bundle = JSON.parse(readFileSync(bundlePath, 'utf8'));
const pages = bundle.dash?.pages ?? [];
if (pages.length === 0) throw new Error('fixture has no pages');

const gauges = Object.fromEntries((bundle.gauges ?? []).map((g) => [g.id, g]));
let rendered = 0;

for (const page of pages) {
  for (const item of page.items ?? []) {
    const gauge = gauges[item.gauge_ref];
    if (!gauge) throw new Error(`instance references missing gauge ${item.gauge_ref}`);

    const range = gauge.data?.range ?? { min: 0, max: 1 };
    const signal = GaugeCore.createTestSignal('sweep', range.min, range.max, { periodMs: 6000 });
    const low = signal(0);
    const high = signal(3000);
    if (!Number.isFinite(low) || !Number.isFinite(high)) {
      throw new Error(`${item.gauge_ref}: test signal produced a non-finite value`);
    }

    const canvas = makeCanvas();
    const host = new GaugeCore.GaugeHost({
      canvas,
      gauge,
      dashboardDefaults: bundle.dash?.defaults ?? null,
      instance: item,
      valueProvider: () => signal(0),
      inputValueProvider: () => undefined,
      channelSource: { getValue: () => undefined },
      createStaticCanvas: (w, h) => {
        const c = makeCanvas();
        c.width = w;
        c.height = h;
        return c;
      },
    });

    const box = { w: 400, h: 300 };
    host.resize(box.w, box.h, 2);
    for (let frame = 0; frame < 10; frame += 1) host.render(frame * 16);
    rendered += 1;

    if (canvas.ops() === 0) {
      throw new Error(`${item.gauge_ref}: rendered a frame without drawing anything`);
    }
  }
}

console.log(`ok: ${rendered} gauges rendered from ${bundlePath.split(/[\\/]/).pop()}`);
console.log(`    engine ${(readFileSync(enginePath).length / 1024).toFixed(0)} KB, ` +
  `${bundle.channels?.entries?.length ?? 0} channels in the manifest`);
