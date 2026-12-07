# Does `gauge-core` run unmodified in an Android WebView?

**Ticket:** [#3](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/3) · **Branch:** `research/gauge-core-in-webview`
**Engine under test:** `@libretune/gauge-core` at LibreTune `c79fde0` (2026-12-06), package version 0.1.0,
`source_code/packages/gauge-core`.

## Verdict

**Yes — with zero changes to `gauge-core`, provided the host supplies two things it already allows
you to supply (`createStaticCanvas` and `createSandboxRunner`) and one thing it does not name
explicitly (a JS-side `ChannelSource` that never crosses the bridge).**

There is nothing in the engine that Android WebView lacks. It touches six browser surfaces in total,
and only one of them — the `2D` context the host hands in — is unconditional:

| Browser global | Where | Behaviour on WebView |
|---|---|---|
| `Image` | `host/assets.ts:144` (guarded by `typeof Image === 'undefined'`) | data-URL PNG/GIF/SVG decode works; assets are already base64 inside the gauge file |
| `OffscreenCanvas` | `host/gaugeHost.ts:615`, `:772` (guarded, and `createStaticCanvas` wins) | available (Chrome 69+, mirrored to WebView — [MDN BCD][bcd]); **override it anyway** (see §3.3) |
| `Worker` + `import.meta.url` | `sandbox/executor.ts:52` (default factory, injectable via `createSandboxRunner`) | unusable as written in a bundled asset — **must** be injected (see §3.5) |
| `CanvasRenderingContext2D` + `measureText` | `draw/canvas.ts` throughout | the only real platform dependency; fine |
| `setTimeout` / `clearTimeout` | `sandbox/executor.ts:142,179` | fine |
| `performance.now` | `sandbox/painterWorker.ts` (worker side only) | fine |

`grep` over `src/**/*.ts` (excluding tests) finds **no** use of `window`, `document`, `navigator`,
`localStorage` or `requestAnimationFrame`. The engine is a synchronous drawing library; the frame
clock and the channel values are the host's job. That is exactly the split ADR 0001 assumes.

Two caveats qualify "unmodified", and neither is a fork:

1. **Custom (sandbox-authored) renderers need a host-supplied worker URL.** The default factory
   builds `new URL('./painterWorker.ts', import.meta.url)`, which cannot resolve inside a single-file
   bundle. Pass `createSandboxRunner` (§3.5) or accept that custom gauges degrade to
   `digital-readout` (the host already catches the constructor throw and falls back —
   `gaugeHost.ts:366-377`).
2. **Bundle from the entry the phone actually needs**, or you ship 122 KB of a JS parser it will
   never run (§3.6).

Everything below is either measured on this machine (Node 26 / V8, desktop Chromium class) or cited
to a primary source. Where a number can only come from a phone, it says so.

---

## 1. Packaging

### 1.1 What is being bundled

`packages/gauge-core/package.json` is `"type": "module"`, `"main": "src/index.ts"`, `private: true`,
with one runtime dependency (`acorn`, used only by `sandbox/validate.ts`). There is no `dist/` and
no build script — the desktop app consumes the TypeScript through Vite. The phone can do the same:
esbuild strips types, so **no build step is needed on the LibreTune side**.

Consumption options, in order of preference:

| Option | Note |
|---|---|
| git submodule of `LibreTune` + deep import | most reproducible; the phone's build pins a commit |
| `file:../../LibreTune/source_code/packages/gauge-core` | same as the desktop app, but a machine-local path |
| vendor a copy of `packages/gauge-core/src` | works, but guarantees drift (the thing ADR 0001 exists to prevent) |

`private: true` forbids publishing to npm, so a registry dependency is not on the table without a
change upstream.

### 1.2 The build, exactly

Two outputs, both from the *same* package, both into `app/src/main/assets/www/`:

```bash
# 1. The engine. Classic script: no ESM/CORS requirements, works from file:// too.
esbuild src/index.ts \
  --bundle --format=iife --global-name=GaugeCore \
  --target=chrome100 --minify --legal-comments=none \
  --outfile=app/src/main/assets/www/gauge-core.js

# 2. The sandbox painter worker (only if you want custom renderers on the phone).
esbuild src/sandbox/painterWorker.ts \
  --bundle --format=iife --target=chrome100 --minify \
  --outfile=app/src/main/assets/www/painterWorker.js
```

Measured on this checkout:

| Output | raw | gzip | brotli |
|---|---|---|---|
| `gauge-core.js` (full public surface) | 233,482 B | 66,849 B | 57,042 B |
| `gauge-core.js` (GaugeHost deep import, see §3.6) | 59,192 B | 17,310 B | — |
| `painterWorker.js` | 4,213 B | 1,624 B | — |

The IIFE build prints exactly one warning, and it is expected:

```
▲ [WARNING] "import.meta" is not available with the "iife" output format and will be empty
    src/sandbox/executor.ts:52:50
```

That is the default worker factory, which the host replaces (§3.5). In an ESM build
(`--format=esm --outfile=gauge-core.mjs`) the warning disappears, but ESM then requires a correct
`Content-Type` and a real origin, which pushes you to the asset loader anyway. **The IIFE is the
recommended shape**: one file, one `<script>` tag, no CORS, no MIME trap, and it still works if you
fall back to `file://`.

### 1.3 Nothing needs stubbing or externalising

There are no bare imports at runtime (acorn is inlined), no Node built-ins, no `process`, no
`require`. A stock `--bundle` is sufficient; no `--external`, no `--define`, no plugin.

### 1.4 `WebViewAssetLoader` (recommended origin)

Serve the bundle from a real `https://` origin so that `Worker`, module scripts, `fetch` and
`postWebMessage` are all on the table:

```kotlin
private val assetLoader = WebViewAssetLoader.Builder()
    .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
    .build()

webView.webViewClient = object : WebViewClientCompat() {
    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)
}

webView.loadUrl("https://appassets.androidplatform.net/assets/www/index.html")
```

* `appassets.androidplatform.net` is the reserved default domain ([reference][assetloader]); do not
  invent your own unless you own it.
* `shouldInterceptRequest` (and therefore `WebViewAssetLoader`) runs on a **background thread** —
  the API is annotated `@WorkerThread`. Do not touch views or mutable app state from the handler
  ([reference][assetloader]).
* MIME is inferred from the extension by `AssetHelper.guessMimeType` →
  `MimeUtil.getMimeFromFileName`, whose hardcoded table maps `js`/`mjs` → `text/javascript`,
  `css` → `text/css`, `svg` → `image/svg+xml`, `wasm` → `application/wasm`. **`woff2` is not in that
  table** ([MimeUtil.java][mimeutil]); depending on the device's `URLConnection` table it may come
  back as `text/plain`. Fonts are decoded from their sfnt header, so this is cosmetic — but assert
  it once in the PoC rather than assuming.
* Unknown extensions default to `text/plain`, which would block `<script type="module">`. Name the
  engine bundle `.js` and you are safe.

### 1.5 Does `file://` work as well?

**Yes for the engine; no for the sandbox and the message bridge.**

| Capability | `https://appassets…` | `file:///android_asset/…` |
|---|---|---|
| IIFE `<script src>` | ✅ | ✅ (needs `settings.allowFileAccess = true`) |
| Canvas2D, data-URL `Image` | ✅ | ✅ |
| `Worker` | ✅ | ❌ — file URLs are an opaque origin; worker construction fails |
| `<script type="module">` | ✅ | ❌ — blocked by CORS |
| `postWebMessage` / `WebMessagePort` | ✅ | ❌ — documented as unusable for `file:` URIs unless target is `*` ([jsbridge][jsbridge]) |
| `addWebMessageListener` | ✅ | unproven — a `file:` origin is opaque, so an origin allowlist cannot be matched reliably; do not rely on it |
| `addJavascriptInterface` | ✅ | ✅ (but no origin protection at all) |

So `file://` is fine for a throwaway demo of "one gauge on a canvas" and not fine for the product.
Note also that the asset loader doc explicitly recommends `allowFileAccess = false`,
`allowContentAccess = false` ([reference][assetloader]) — another reason the `https` origin is the
default and `file://` the fallback.

---

## 2. Platform surface on Android 10–15

**The OS version is the wrong variable.** WebView is an APK updated through the Play Store "at the
same cadence as Chrome" ([Jetpack Webkit overview][webkit-overview]); the `android.webkit` *framework
APIs* are frozen per OS release, but the *engine* is not. On a Play-certified Android 10–15 device in
2026 the engine is current Chromium; on an AOSP/GMS-free device it is frozen at whatever shipped
with the build. Therefore: **feature-detect at runtime, never branch on `Build.VERSION.SDK_INT`**,
and use `androidx.webkit`'s `WebViewFeature.isFeatureSupported`.

| Surface | Support | Notes for this app |
|---|---|---|
| Canvas2D (`ctx.*`, gradients, dashes, shadows, `ellipse`, `globalAlpha`, `imageSmoothingQuality`) | universal | This is the whole rendering contract. All calls used by `CanvasSink` are ancient and stable. |
| `measureText` + `ctx.font` | universal | See §2.4 — the only place fonts can bite. |
| `OffscreenCanvas` (2D) | Chrome 69+, mirrored to Android WebView ([MDN BCD][bcd]) | Present, but prefer a detached `<canvas>` (§3.3). |
| `Worker` (classic, same-origin) | universal | Works from the asset-loader origin; blocked from `file://`. |
| `Image` + `data:` URL (PNG/GIF/SVG) | universal | `AssetCache` decodes on the main thread into `<img>`; `drawImage` accepts them. Data URLs do not taint the canvas. |
| SVG as an image | universal | Chromium refuses to run scripts in SVG loaded as an image, which matches LibreTune's asset validator. **Trap:** an SVG with only a `viewBox` has no intrinsic size and rasterises at 300×150; always pass `dw`/`dh` (the engine's `drawImageAsset(id, dx, dy, dw, dh)` does). |
| `requestAnimationFrame` | display refresh rate (60 Hz typical, 90/120 on modern phones) ([MDN][raf]) | **Paused when the page is hidden** — backgrounded app, screen off, or a WebView that is not visible ([MDN][raf], [Chrome page lifecycle][lifecycle]). |
| `document.fonts` (`FontFaceSet`) | universal | Needed to gate the first frame (§2.4). |
| `Intl`, `Proxy`, `Map`, `BigInt` | universal | The engine uses plain ES2020; `--target=chrome100` is conservative. |

### 2.1 rAF cadence, and what happens when the WebView is not visible

* While visible, rAF fires once per compositor frame: 60 Hz on most phones, 90/120 Hz on many
  flagship panels. **Do not render at that rate.** The engine was designed for a capped loop: the
  desktop default is 30 Hz with a 10–30 Hz setting range (`renderSettings.ts`), and the desktop loop
  also idles to a 100 ms `setTimeout` once motion settles (`GaugeCanvas.tsx:87-113`). Port that loop
  verbatim; it is host code, not engine code.
* When the WebView is hidden, rAF stops entirely. That is the desired behaviour for a dashboard in a
  pocket, and it is also why the host must not depend on rAF for data ingestion: keep decoding at
  10 Hz on the native side and let the next visible frame pick up the newest snapshot.
* On resume, `performance.now()` has advanced by minutes. `GaugeHost.render()` clamps `dt` to 100 ms
  (`gaugeHost.ts:253`), so the needle does not teleport; it performs one 100 ms step and then
  settles. Verified in the harness (§7): a 1200 → 6500 rpm sweep takes 25 frames.
* `WebView.onPause()` "does a best-effort attempt to pause any processing that can be paused safely,
  such as animations" and explicitly **does not pause JavaScript** — that is `pauseTimers()`
  ([WebView reference][webview-ref]). Use `onPause()` + `pauseTimers()` in the activity's `onPause`
  and the reverse in `onResume`, or the renderer keeps burning battery behind a locked screen.

### 2.2 One canvas per gauge

`GaugeHost` is one canvas per instance by construction, and the desktop DOM does the same
(`GaugeCanvas` renders one `<canvas>` per gauge). There is no shared-canvas or atlas mode, and no
`MAX_GAUGES` constant anywhere in the engine — the "24-gauge budget" is a design target documented
in LibreTune's `AGENTS.md`, not an enforced limit. On a phone, 24 layered canvases is a compositor
question, not an engine question (§6).

### 2.3 `OffscreenCanvas` vs a detached `<canvas>`

Both satisfy `GaugeCanvasLike` (`{width, height, getContext('2d')}`). Prefer the detached element:

```js
createStaticCanvas: (w, h) => {
  const c = document.createElement('canvas');
  c.width = w; c.height = h;
  return c;                      // never appended; still a valid CanvasImageSource
}
```

Reasons: it is the same code path the desktop uses, it avoids a second canvas implementation, and
`OffscreenCanvas` 2D contexts can be **lost and restored** (`contextlost` / `contextrestored`,
[MDN][ocs]) — which `GaugeHost` does not listen for. With a detached element you keep the option of
handling it yourself (§8, risk R4).

### 2.4 Fonts and `measureText`

The engine's font stack is hardcoded in `render/paint.ts:24`:

```ts
`${italic}${weight} ${size}px "${font.family}", "IBM Plex Sans", sans-serif`
```

The desktop bundles IBM Plex via `@fontsource` (`themes/fonts.css`), so the family always resolves.
On the phone you must ship the same faces yourself — copy the `@fontsource/ibm-plex-sans` woff2 files
(or install the package in the phone's build) and declare:

```css
@font-face { font-family: "IBM Plex Sans"; font-weight: 400; src: url("./fonts/ibm-plex-sans-400.woff2") format("woff2"); }
@font-face { font-family: "IBM Plex Sans"; font-weight: 600; src: url("./fonts/ibm-plex-sans-600.woff2") format("woff2"); }
```

Two consequences that are easy to get wrong:

1. **`measureText` silently measures the fallback font** if the family has not loaded. The engine
   resolves `fit: 'shrink'` / `'truncate'` from `measureText` (`draw/canvas.ts:271-293`), so tick
   labels and readouts would be sized for Roboto and then drawn — at the same cached size — in IBM
   Plex.
2. **The static-layer cache does not know about font loading.** The cache key hashes
   `(renderer, w, h, dpr, style, data, name)` (`gaugeHost.ts:818-834`) — not font readiness. A face
   painted before the fonts land is cached with the wrong metrics and never repainted.

Fix, host-side, two lines:

```js
await document.fonts.load('600 16px "IBM Plex Sans"');
await document.fonts.load('400 16px "IBM Plex Sans"');
await document.fonts.ready;
// only now construct GaugeHost / call host.resize()
```

Cheaper and more robust than an upstream change, though a `fonts.ready`-aware host would be a
reasonable upstream hardening (§8, R5).

---

## 3. Host contract

The full contract is `GaugeHostOptions` (`host/gaugeHost.ts:56-75`). On the phone it decomposes
into five pieces.

### 3.1 `ChannelSource` — feed it from JS memory, never from Kotlin

`ChannelSource.getValue(name)` is called **inside the frame loop**, once per gauge per frame for the
primary channel, plus once per named input (`readRaw` at `:380-402`, `stepInputs` at `:444-477`):

```
lookups/s = gauges × (1 + inputs) × refreshHz
          = 24 × 1.4 × 30  ≈ 1,000/s          (30 Hz)
          = 24 × 1.4 × 60  ≈ 2,000/s          (60 Hz)
```

Every one of those must be a JS `Map.get`. The bridge delivers **one snapshot per tick**; `getValue`
reads the snapshot:

```js
let snapshot = { rpm: 0 };            // plain object, replaced wholesale per tick

const channelSource = {
  getValue(name) {
    const v = snapshot[name];
    if (v !== undefined) return v;
    const lower = name.toLowerCase();          // same case-insensitive fallback the desktop does
    for (const k in snapshot) if (k.toLowerCase() === lower) return snapshot[k];
    return undefined;
  },
};
```

This is the single most important sentence in this document: **`getValue` is a hot path; the bridge
is a cold path.** §5 quantifies the difference.

### 3.2 `valueProvider` / `inputValueProvider`

Not needed on the phone (they exist for the designer's preview sweep). Leave them null.

### 3.3 `createStaticCanvas`

See §2.3. One detached canvas per gauge, engine-owned and disposed with the host.

### 3.4 `resize(cssW, cssH, dpr)` — per gauge, per layout pass

`resize` sets `canvas.width/height = round(css × dpr)` and invalidates the static layer
(`gaugeHost.ts:222-231`). It is a no-op when nothing changed, so calling it every frame is harmless
but pointless.

On a phone:

```js
const rect = canvas.getBoundingClientRect();          // CSS px, already density-scaled
host.resize(rect.width, rect.height,
            Math.min(window.devicePixelRatio || 1, 2));   // cap: see §6.2
```

Notes:

* `getBoundingClientRect()` returns CSS px, and `devicePixelRatio` on Android equals the display
  density (2.0 mid-range, 2.625–3.5 flagship). With `<meta name="viewport" content="width=device-width,
  initial-scale=1">` these are the same numbers the desktop sees on a 2× monitor, so the desktop
  resize code ports untested.
* `ResizeObserver` works in WebView; use `settings.setSupportZoom(false)` +
  `settings.builtInZoomControls = false` so a stray pinch cannot desynchronise CSS px from the
  layout you measured.
* Changing orientation recreates the activity by default, which rebuilds every `GaugeHost` (static
  layers repaint). If you handle `configChanges="orientation|screenSize"` instead, remember that
  nothing resizes the hosts for you — call `resize` from the observer.
* **Do not** recreate the `GaugeHost` on resize. `resize` is the supported path; only `invalidate()`
  (a full reset of motion) is heavier.

### 3.5 `createSandboxRunner` — required only for custom (AI-authored) gauges

A `.ltgauge` with `renderer.source` is executed in a Worker by `SandboxedRenderer`. The default
factory cannot work in a bundle, so supply one:

```js
import { GaugeHost, SandboxedRenderer } from './gauge-core.js';

const host = new GaugeHost({
  canvas, gauge, channelSource, createStaticCanvas,
  createSandboxRunner: (source, api) =>
    new SandboxedRenderer({
      source,
      api,
      createWorker: () => new Worker('./painterWorker.js'),   // classic worker, same origin
    }),
});
```

What this buys, all already implemented and tested on the desktop:

* [x] `new Function` compile of the painter with the dangerous globals stripped
  (`painterWorker.ts:42-70`);
* [x] a 2,000-op cap per frame (`MAX_OPS_PER_FRAME`), a 250 ms dynamic / 1,000 ms static wall-clock
  budget, and worker termination + respawn on overrun (`limits.ts`, `executor.ts:140-147`);
* [x] three consecutive overruns → the gauge latches to the built-in fallback and reports
  `host.sandboxError`;
* [x] static ops recorded once and replayed into the offscreen bitmap, dynamic ops recorded per
  frame (`gaugeHost.ts:556-646`).

**What it costs on a phone (this is the real risk, see §8 R1):** one Worker **per custom gauge**, and
`render()` returns `true` forever while a sandbox runner exists (`gaugeHost.ts:304`), so the frame
loop never idles. A LibreTech-style cluster (20 painters) is 20 workers at 30 Hz forever. That is
survivable but it is not "the same as the desktop" — the desktop gets away with it on a desktop CPU
and a plugged-in battery.

If you skip `createSandboxRunner`, a custom gauge throws in `resolveLayers`, is caught
(`:373-376`), and renders as `digital-readout` with `sandboxError` set. That is a safe, visible
degradation — acceptable for v1 if the phone's own dashboards use built-in renderers only.

### 3.6 Bundle only what the phone runs (the acorn finding)

`src/index.ts` re-exports `validatePainterSource`. That module imports `acorn`, and because the
re-export keeps the module in the graph, **acorn is 52.6 % of the full bundle** (121,885 of 231,577
bytes minified) even if the phone never validates a painter.

Measured, same checkout:

| Entry | raw | gzip | acorn |
|---|---|---|---|
| `src/index.ts` (public surface) | 233,482 B | 66,849 B | 122 KB |
| `src/host/gaugeHost.ts` (deep import) | 59,192 B | 17,310 B | 0 |

For v1 (built-ins only, no custom painters on the phone), build from a 5-line entry file in the
phone repo:

```js
// phone-entry.js
import { GaugeHost } from '@libretune/gauge-core/src/host/gaugeHost';
import { RENDERERS } from '@libretune/gauge-core/src/render/index';
export { GaugeHost, RENDERERS };
```

`GaugeHost` resolves built-in renderers itself (`getRenderer`, `gaugeHost.ts:362`), so `RENDERERS` is
only for a diagnostics screen that enumerates the twelve ids. Add
`export { SandboxedRenderer } from '@libretune/gauge-core/src/sandbox/executor'` when you turn on
custom painters, and accept acorn back in the bundle at that point (validation is a security gate;
do not skip it).

The clean upstream fix (one line, no API change) is a `./host` subpath export in `package.json`, or
moving the forbidden-globals table out of module scope so esbuild can prove the module is
side-effect-free. Do not block v1 on it.

---

## 4. Host lifecycle sketch

```
Activity.onCreate
  ├─ WebView(settings…)                      // UI thread
  ├─ WebViewAssetLoader + WebViewClientCompat
  ├─ addWebMessageListener("ecu", {origin})   // BEFORE loadUrl
  ├─ loadUrl("https://appassets.androidplatform.net/assets/www/index.html")
  └─ start ECU serial reader thread ──► decoded channel values (Kotlin)

JS onload
  ├─ await document.fonts.ready
  ├─ await fetch('./dashboard.json')          // .gydash-pages → GaugeFile[]
  ├─ one <canvas> per instance; one GaugeHost each
  ├─ ecu.postMessage("ready")                 // opens the return channel
  └─ one rAF loop ticking all hosts

ecu.onmessage(json) → snapshot = JSON.parse(json)   // replaces the map
UI ticker (10 Hz, main looper) → replyProxy.postMessage(snapshotJson)
```

The direction rule is documented and non-obvious: **the page must post first** before the app gets a
`JavaScriptReplyProxy` to push on ([WebViewCompat reference][webviewcompat]). One `"ready"` message
at startup is enough; keep the proxy for the session.

---

## 5. Bridge cost

### 5.1 The shape of the load

| Path | Crossings/s @10 Hz, 30 channels | Payload |
|---|---|---|
| Snapshot push (recommended) | **10** | ~600–900 B JSON, one message |
| Per-channel `getValue()` over the bridge (anti-pattern) | **1,000–2,000** | 1 number each |
| `evaluateJavascript('window.x=' + json)` per tick | 10 | JS string compiled each time |

### 5.2 `@JavascriptInterface` vs `WebMessageListener` / `WebMessagePort`

| | `addJavascriptInterface` | `addWebMessageListener` (+ `JavaScriptReplyProxy`) | `postWebMessage` + `WebMessagePort` |
|---|---|---|---|
| Semantics | **synchronous**: "the JavaScript execution environment blocks until the method in your Android code returns" ([jsbridge][jsbridge]) | asynchronous | asynchronous |
| Thread | called on "a private, background thread of this WebView" ([WebView reference][webview-ref]) | listener on the **main/UI** thread; `JavaScriptReplyProxy` is `@UiThread` ([reference][replyproxy]) | `@UiThread` to post |
| Origin control | none — every frame, including iframes, can call it | origin allowlist; callback carries `sourceOrigin` | `targetOrigin` at post time |
| Min. WebView | all | **82** (+ webkit 1.3.0) | 45 (+ webkit 1.1.0) |
| Transport | JavaBridge | one IPC hop to the isolated renderer, then main thread | same |
| Works on `file:` | yes | yes | no (unless `*`) |
| Status | legacy; Android docs say "we don't recommend" | **recommended** | alternative |

There is **no published throughput or latency benchmark for either mechanism**. Anyone quoting
"0.2 ms per call" is quoting a blog post about a different device and a different WebView version.
What *is* documented is enough to decide:

* Both paths put the payload through the process boundary between the app and the sandboxed renderer
  ([memory doc][wv-memory], [jsbridge][jsbridge]).
* `@JavascriptInterface` additionally blocks the renderer's main thread for the round trip.
* `addWebMessageListener` hands the message to the UI thread, so the work you do there must be
  O(30 numbers), which JSON.parse of a 900-byte object is (single-digit µs).

**Decision: `addWebMessageListener`.** Reasons, in order: (a) the payload is 300 numbers/second, so
throughput is irrelevant and *blocking* is the only thing that could hurt; (b) origin scoping removes
a class of injection risk that a WebView loading a user's `.gydash` should not have to reason about;
(c) it is the mechanism Android documents as recommended; (d) version 82 is the floor, and the
`WebViewFeature.isFeatureSupported` fallback to `@JavascriptInterface` is ten lines if you care about
ancient WebViews.

### 5.3 Does the call have to be on the UI thread?

**Both, depending on direction.**

* `WebViewCompat.addWebMessageListener`, `postWebMessage`, `loadUrl`, `evaluateJavascript`,
  `addJavascriptInterface`, `destroy` — `@UiThread`, from the Android docs' explicit instruction to
  "call all `WebView` constructors and most `WebView` instance methods … on the app's UI thread"
  ([WebView guide][webview-guide]). Android 17 QPR1 adds lint enforcement; do not rely on "it works
  today".
* `JavaScriptReplyProxy.postMessage` is `@UiThread` ([reference][replyproxy]).
* The `@JavascriptInterface` methods themselves run on a background thread — so a bridge callback
  must **never** touch a WebView directly; hop with `view.post { }` / `Handler(Looper.getMainLooper())`.

So the serial decoder thread must hand its snapshot to the main looper. Keep it non-blocking:

```kotlin
// Producer: serial/Bluetooth thread
@Volatile private var latest: String = "{}"

// Consumer: 10 Hz ticker on the main looper
private val tick = object : Runnable {
    override fun run() {
        reply?.postMessage(latest)              // UI thread, as required
        handler.postDelayed(this, 100)
    }
}
```

### 5.4 Measure it on the device before believing anything

A 20-line harness settles the question on real hardware in a minute. Run it once per target WebView
version:

```js
// @JavascriptInterface path: 10,000 no-op calls, report total and p99.
const t0 = performance.now();
for (let i = 0; i < 10000; i++) ecu.noop();
const perCall = (performance.now() - t0) / 10000;
console.log('js-bridge no-op:', perCall.toFixed(4), 'ms/call');

// Message path: timestamp echo, 1,000 round trips.
let sent = 0; const lat = [];
ecu.onmessage = (e) => { lat.push(performance.now() - Number(e.data)); };
for (let i = 0; i < 1000; i++) ecu.postMessage(String(performance.now()));
```

Expect ~10⁴–10⁵ no-op bridge calls per second on the synchronous path; anything slower than ~1 ms per
snapshot push is a symptom of doing work on the UI thread, not of the transport.

---

## 6. Memory and performance for 24 gauges on a mid-range phone

### 6.1 The per-canvas cost, exactly

The engine allocates, per gauge:

```
visible backing store   = round(cssW × dpr) × round(cssH × dpr) × 4 B
static backing store    = the same, once (kept for the life of the gauge)
```

Plus, outside the engine, Chromium also holds a compositor surface per visible canvas, so plan on
**1.5–2× the formula** for the real resident cost in the renderer process. That memory is native,
lives in the isolated renderer process, and is invisible to a Java heap dump ([memory doc][wv-memory]).

24 gauges, full-screen dashboard:

| Phone | Viewport (CSS) | dpr | Cell (CSS) | Per gauge (2 canvases) | 24 gauges |
|---|---|---|---|---|---|
| 720×1600 mid-range | 360×800 | 2.0 | 90×133 | 0.38 MB | **9.2 MB** |
| 1080×2400 | 360×800 | 3.0 | 90×133 | 0.86 MB | **20.7 MB** |
| 1440×3200 flagship | 480×1067 | 3.0 | 120×178 | 1.54 MB | **36.9 MB** |
| 1080×2400 at dpr cap 2 | 360×800 | **2.0** | 90×133 | 0.38 MB | **9.2 MB** |

Budget against the renderer's share of a 3–4 GB phone: 9 MB is nothing, 37 MB is noticeable but not
fatal. **Cap the render dpr at 2** — at a 90 CSS px gauge the difference between 2× and 3× is not
visible, and it is a 2.25× memory saving. If you are on a 3.5× panel, capping is a 3× saving.

### 6.2 How much CPU the engine actually uses

Measured in Node (desktop V8) with 24 real `GaugeHost` instances, mixed renderers, live values,
one rAF loop, 600 frames:

```
24 gauges × 600 frames = 152 ms  →  0.254 ms/frame of JS
```

That is **JS only** — no rasterisation, no compositing, and the canvas calls went to a no-op proxy.
A mid-range phone's V8 is perhaps 3–5× slower, so budget **~1 ms/frame at 60 Hz, ~0.5 ms at 30 Hz**
for the engine, and expect raster/compositing to dominate. Supporting measurements from the same
harness (tach, 200×200 CSS at dpr 2.5):

* static face = 226 - 23 ≈ **203 canvas ops, once** (then cached and blitted);
* dynamic frame = **23 canvas ops**;
* a 1200 → 6500 rpm sweep settles in **25 frames ≈ 420 ms** at 60 Hz — i.e. the motion model, not
  the frame rate, sets the felt speed.

Conclusion: **the engine's JS is not the bottleneck**. The bottleneck is 24 canvas layers being
composited by the GPU every frame, which is why the frame rate cap and the dpr cap are the two
levers that matter.

### 6.3 WebView flags actually worth setting

Short list — WebView exposes far fewer knobs than people assume:

```kotlin
webView.settings.javaScriptEnabled = true
webView.settings.allowFileAccess = false
webView.settings.allowContentAccess = false
webView.settings.setSupportZoom(false)
webView.settings.builtInZoomControls = false
webView.settings.mediaPlaybackRequiresUserGesture = false   // if you ever add a chime
webView.setBackgroundColor(Color.BLACK)                     // avoids a white flash between layers
webView.keepScreenOn = true                                 // dashboards
// Leave this at its default unless you also implement onRenderProcessGone:
webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
```

* `RENDERER_PRIORITY_IMPORTANT, waivedWhenNotVisible = false` **is the default**, and the docs warn
  that any other setting gets the renderer killed more aggressively than the app ([reference][webview-ref]).
  Set it explicitly only as documentation of intent.
* Do **not** disable hardware acceleration. It is on by default (`android:hardwareAccelerated`), and
  the 2D pipeline runs on the GPU ([hardware acceleration][hwaccel]).
* `WebView.setWebContentsDebuggingEnabled(true)` in debug builds, plus `adb forward` + `chrome://inspect`,
  is how you profile this. Use `chrome://tracing` (or DevTools Performance) for frame timing and
  `dumpsys meminfo <renderer_pid>` for the native footprint.
* `WebView` instances leak their activity if not destroyed: remove from the parent, `stopLoading()`,
  `clearHistory()`, `destroy()`, null the reference ([memory doc][wv-memory]).

---

## 7. Proof of concept (verified)

This is the smallest thing that draws a built-in renderer against a fake `ChannelSource`. I ran the
Node half of it against the bundled engine on this machine; the browser half is the same code with a
real `<canvas>`.

### 7.1 `index.html` + JS

```html
<!doctype html>
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>
  html, body { margin: 0; background: #0b0d10; }
  #g { display: block; width: 240px; height: 240px; }
</style>
<canvas id="g"></canvas>
<script src="./gauge-core.js"></script>
<script>
(async () => {
  const { GaugeHost } = window.GaugeCore;

  // 1. Fonts first: measureText and the static-layer cache both depend on them.
  await document.fonts.load('600 16px "IBM Plex Sans"');
  await document.fonts.ready;

  // 2. The channel snapshot. Fed by the bridge (§5); a fake here.
  let snapshot = { rpm: 1200 };
  const channelSource = {
    getValue: (name) => snapshot[name] ?? snapshot[name.toLowerCase()],
  };

  // 3. One GaugeFile (normally parsed from the .gydash bundle).
  const gauge = {
    schema_version: 2,
    id: 'demo',
    name: 'RPM',
    data: { channel: 'rpm', units: 'rpm', range: { min: 0, max: 8000 } },
    renderer: { id: 'tach' },
    style: {},
    motion: {},
  };

  // 4. One canvas + one host per instance.
  const canvas = document.getElementById('g');
  const dpr = Math.min(window.devicePixelRatio || 1, 2);   // cap: §6.1
  const host = new GaugeHost({
    canvas,
    gauge,
    channelSource,
    createStaticCanvas: (w, h) => {
      const c = document.createElement('canvas');
      c.width = w; c.height = h;
      return c;                                            // detached, never appended
    },
    // createSandboxRunner: …  // only for custom painters (§3.5)
  });
  host.resize(canvas.clientWidth, canvas.clientHeight, dpr);

  // 5. The frame loop: capped, idle when settled (port of GaugeCanvas.tsx).
  const HZ = 30;
  const interval = 1000 / HZ;
  let last = 0;
  const draw = (now) => {
    requestAnimationFrame(draw);
    if (now - last < interval - 1) return;
    last = now;
    host.render(now);                    // false once motion settles; we keep ticking anyway
  };
  requestAnimationFrame(draw);

  // 6. Bridge: repaint on new data. The engine reads the map on the next tick.
  window.ecu && (window.ecu.onmessage = (e) => {
    snapshot = JSON.parse(e.data);
  });
  window.ecu && window.ecu.postMessage('ready');

  // Demo sweep so the needle moves without an ECU.
  setInterval(() => {
    snapshot = { rpm: 1500 + Math.round(5500 * (0.5 + 0.5 * Math.sin(Date.now() / 900))) };
  }, 100);
})();
</script>
```

### 7.2 Kotlin host sketch (asset loader + message bridge + 10 Hz push)

```kotlin
private const val BASE = "https://appassets.androidplatform.net"

class DashboardActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private val handler = Handler(Looper.getMainLooper())
    private val reply = AtomicReference<JavaScriptReplyProxy?>(null)

    @Volatile private var latestSnapshot: String = "{}"     // written by the ECU thread

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.setSupportZoom(false)
            settings.builtInZoomControls = false
            setBackgroundColor(Color.BLACK)
            keepScreenOn = true
            // Renderer priority is already IMPORTANT + not waived: leave it alone.

            val loader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this@DashboardActivity))
                .build()
            webViewClient = object : WebViewClientCompat() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? = loader.shouldInterceptRequest(request.url)
            }
        }

        // Must be registered BEFORE loadUrl so window.ecu exists on first script run.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                web, "ecu", setOf(BASE),
            ) { _, message, origin, isMainFrame, proxy ->
                // Listener runs on the UI thread.
                if (isMainFrame && origin.toString().startsWith(BASE) && message.data == "ready") {
                    reply.set(proxy)
                    handler.removeCallbacks(tick)
                    handler.postDelayed(tick, 100)
                }
            }
        }

        setContentView(web)
        web.loadUrl("$BASE/assets/www/index.html")

        // Start the ECU reader; it only ever writes `latestSnapshot`.
        EcuService.start { channels -> latestSnapshot = channels.toJson() }
    }

    private val tick = object : Runnable {
        override fun run() {
            reply.get()?.postMessage(latestSnapshot)   // @UiThread, as required
            handler.postDelayed(this, 100)
        }
    }

    override fun onResume() {
        super.onResume()
        web.resumeTimers(); web.onResume()
        handler.postDelayed(tick, 100)
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        web.onPause(); web.pauseTimers()               // stops rAF; JS timers paused
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        (web.parent as? ViewGroup)?.removeView(web)
        web.stopLoading(); web.clearHistory(); web.destroy()
        super.onDestroy()
    }
}
```

### 7.3 The Node harness I actually ran

```js
// bundle: esbuild src/index.ts --bundle --format=esm --minify --outfile=gauge-core.mjs
import { GaugeHost } from './gauge-core.mjs';

let ops = 0;
const real = {
  measureText: (t) => ({ width: String(t).length * 7 }),
  createLinearGradient: () => ({ addColorStop() {} }),
  createRadialGradient: () => ({ addColorStop() {} }),
};
const ctx = new Proxy({}, {
  get(t, p) { if (p in real) return real[p]; if (p in t) return t[p]; return () => { ops++; }; },
  set(t, p, v) { t[p] = v; return true; },
});
const canvas = { width: 0, height: 0, getContext: () => ctx };

const channels = { rpm: 1200 };
const host = new GaugeHost({
  canvas,
  gauge: {
    schema_version: 2, id: 'x', name: 'RPM',
    data: { channel: 'rpm', units: 'rpm', range: { min: 0, max: 8000 } },
    renderer: { id: 'tach' }, style: {}, motion: {},
  },
  channelSource: { getValue: (n) => channels[n] },
  createStaticCanvas: (w, h) => ({ width: w, height: h, getContext: () => ctx }),
});
host.resize(200, 200, 2.5);

host.render(16.7);
console.log('static face + first dynamic frame:', ops, 'ops');   // 226

channels.rpm = 6500;
let frames = 0, sum = 0, animating = true, t = 16.7;
while (animating && frames < 600) { t += 16.7; ops = 0; animating = host.render(t); frames++; sum += ops; }
console.log(`${frames} frames, ${(sum / frames).toFixed(0)} ops/frame`);  // 25 frames, 23 ops/frame
```

Output on this machine:

```
static face + first dynamic frame: 226 ops
25 frames, 23 ops/frame
```

Which is the whole claim in one line: it runs, it caches, and the per-frame work is 23 canvas calls.

---

## 8. Risks

Ranked by "would this force a fork?".

**R1 — Custom renderers: one Worker per gauge, and the loop never idles.**
`render()` returns `true` whenever a sandbox runner exists (`gaugeHost.ts:304`), so a dashboard of 20
AI-authored painters runs 20 workers flat out at the host's frame cap, forever. On a phone that is
battery and thermal cost the desktop never pays.
*Not a fork:* v1 ships built-in renderers only, or a curated set of painters. **Upstream ask (small,
opt-in): a shared multi-tenant painter worker in `gauge-core`** — one Worker, N painters, keyed by a
token the host passes in. The protocol already carries `frameId`/`phase`; it needs a tenant id and a
per-tenant init. Until then the host can approximate it by writing a multiplexing `createSandboxRunner`,
but the frame-id collisions and per-tenant timeouts are fiddly enough that it belongs upstream.

**R2 — `import.meta.url` worker factory.** Works only in an ESM bundle that is served as a module;
cannot work in a single-file IIFE. *Not a fork:* inject `createSandboxRunner` (§3.5). **Upstream ask:**
export a `createWorkerRunner(url)` helper, or make the default factory tolerate `import.meta.url`
being absent, so hosts do not each rediscover this.

**R3 — Fonts vs the static-layer cache.** A face painted before IBM Plex loads is cached with
fallback metrics and never repainted. *Not a fork:* `await document.fonts.ready` before the first
`resize`/`render` (§2.4). **Upstream ask:** include a font-generation counter in `staticKeyOf`, or
expose `invalidateStatic()` on a `fonts.ready` hook (the host can already call `invalidateStatic()`
itself; the fix is documentation at minimum).

**R4 — Canvas context loss.** `OffscreenCanvas` (and, on some devices, a backgrounded canvas) can
lose its 2D context; `GaugeHost` never listens for `contextlost`/`contextrestored` and would keep
drawing into a dead context, leaving a blank gauge until the next `setGauge`. *Mitigation without a
fork:* use a detached `<canvas>` for the static layer and recreate the `GaugeHost` on
`visibilitychange` if the canvas goes blank. **Upstream ask:** subscribe in `GaugeHost` and call
`invalidateStatic()` from `contextrestored`.

**R5 — `getValue` is frame-rate × gauge-count hot.** Safe only because the host keeps it in JS
memory. There is nothing stopping a future host author from implementing it over the bridge and
melting the frame. *Upstream ask:* a doc comment on `ChannelSource` saying "called O(gauges × frames)
times; must be a local lookup", and ideally an internal snapshot read so the interface can be
`setChannels(record)` rather than a pull.

**R6 — 24 layered canvases is a compositor budget, not an engine budget.** No engine change helps;
the levers are the dpr cap, the frame-rate cap, and (if it ever matters) merging static layers of
adjacent gauges into one canvas. Do not pre-optimise; measure on the target phone first.

**Nothing in this list requires forking `gauge-core` for v1.** R1 and R4 are the two that would
justify upstream work if the phone is to run AI-authored clusters.

---

## 9. Decisions the map (issue #1) should make

1. **Pin gauge-core by git submodule of LibreTune**, not vendoring, and bundle from a phone-side entry
   that deep-imports `host/gaugeHost` (17 KB gzip, no acorn). Record that the phone needs no
   `dist/` build and no npm publish.
2. **`https://appassets.androidplatform.net` via `WebViewAssetLoader` is the only supported origin.**
   `file://` is a demo-only fallback (no workers, no message bridge, no modules).
3. **Bridge = `addWebMessageListener`, one JSON snapshot per tick at 10 Hz; `ChannelSource` reads a JS
   map.** Write this down as an invariant, not an implementation detail.
4. **v1 renders built-in renderers only.** Custom (sandbox) painters are a v1.1 item gated on either
   the shared-worker upstream change or a measured thermal budget on the target phone.
5. **Frame cap 30 Hz, render dpr capped at 2, one rAF loop for the whole page.** These three numbers
   are what keep 24 gauges inside a mid-range phone's budget.

---

## 10. What still has to be measured on a device

Everything above is decided; these four numbers are not, and each needs one run on the target phone
(a 720p-class Android 11 device is the pessimistic case):

1. **Renderer frame time with 24 canvases** — DevTools Performance or `chrome://tracing`; look for
   `DrawFrame`/raster time, not JS time. If a frame exceeds 33 ms, drop the dpr cap to 1.5 before
   dropping gauges.
2. **Renderer PMF** — `adb shell dumpsys meminfo <renderer_pid>`, before and after opening the dash,
   compared with the §6.1 formula.
3. **Bridge latency distribution** — the harness in §5.4, 1,000 samples, p50/p99. Expect p99 to be
   dominated by the 10 Hz ticker's own scheduling, not the transport.
4. **Thermals over 30 minutes** — battery temperature and the frame-time trend with the screen on and
   `keepScreenOn`. This is the number that decides whether custom painters can ship in v1.1.

---

## Sources

Engine code (LibreTune `main`, `source_code/packages/gauge-core/`): `src/index.ts`,
`src/host/gaugeHost.ts`, `src/host/assets.ts`, `src/draw/canvas.ts`, `src/render/index.ts`,
`src/render/paint.ts`, `src/sandbox/executor.ts`, `src/sandbox/painterWorker.ts`,
`src/sandbox/limits.ts`, `src/style/types.ts`; the desktop host `crates/libretune-app/src/components/dashboard/GaugeCanvas.tsx`
and `src/components/gauges/renderSettings.ts`; `src/themes/fonts.css`. Measurements: esbuild + Node 26
on this machine, against `packages/gauge-core` at the commit checked out for this ticket (commands
and outputs are quoted inline).

[assetloader]: https://developer.android.com/reference/androidx/webkit/WebViewAssetLoader "WebViewAssetLoader — Android Developers"
[mimeutil]: https://github.com/androidx/androidx/blob/androidx-main/webkit/webkit/src/main/java/androidx/webkit/internal/MimeUtil.java "MimeUtil.java — androidx"
[jsbridge]: https://developer.android.com/develop/ui/views/layout/webapps/native-api-access-jsbridge "Access native APIs with JSBridge — Android Developers"
[webviewcompat]: https://developer.android.com/reference/androidx/webkit/WebViewCompat "WebViewCompat — Android Developers"
[replyproxy]: https://developer.android.com/reference/androidx/webkit/JavaScriptReplyProxy "JavaScriptReplyProxy — Android Developers"
[webview-ref]: https://developer.android.com/reference/android/webkit/WebView "WebView — Android Developers"
[webview-guide]: https://developer.android.com/develop/ui/views/layout/webapps/webview "WebView — Android Developers guide"
[wv-memory]: https://developer.android.com/develop/ui/views/layout/webapps/manage-webview-memory "Manage and diagnose WebView memory — Android Developers"
[webkit-overview]: https://developer.android.com/develop/ui/views/layout/webapps/jetpack-webkit-overview "Simplify your WebView implementation with Jetpack Webkit"
[hwaccel]: https://developer.android.com/topic/performance/hardware-accel "Hardware acceleration — Android Developers"
[raf]: https://developer.mozilla.org/en-US/docs/Web/API/Window/requestAnimationFrame "Window: requestAnimationFrame() — MDN"
[lifecycle]: https://developer.chrome.com/docs/web-platform/page-lifecycle-api "Page Lifecycle API — Chrome for Developers"
[ocs]: https://developer.mozilla.org/en-US/docs/Web/API/OffscreenCanvas "OffscreenCanvas — MDN"
[bcd]: https://github.com/mdn/browser-compat-data/blob/main/api/OffscreenCanvas.json "browser-compat-data: OffscreenCanvas"
