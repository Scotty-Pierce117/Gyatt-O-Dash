# Render with gauge-core in a WebView

The phone renders **gauges** with LibreTune's `@libretune/gauge-core` running in an
Android WebView, not with a Kotlin reimplementation of the twelve renderers. Every
renderer already draws through `DrawSink` — a canvas-shaped op stream with no queries —
and `index.ts` names "the future standalone gauge app" as that surface's intended
consumer, so the engine was built for exactly this host. A Kotlin port would mean every
gauge fix, style-token change and new renderer landing twice, and the two would visibly
drift within a month.

## Considered Options

- **Kotlin/Compose port.** Best raw performance and no JS runtime, but a permanent
  second implementation of the style cascade, motion integrator and every painter.
- **JS engine embed (QuickJS/J2V8) replaying ops onto an Android Canvas.** Keeps the
  renderers, skips the WebView, but adds an engine dependency and a hand-written sink
  bridge for no gain over a WebView that already has a canvas.

## Consequences

- The APK ships a JS bundle built from `packages/gauge-core`; CI must rebuild it when
  LibreTune's engine moves.
- Custom (sandbox-authored) gauges run on the phone with the same op budget and
  timeout as the desktop, so a dashboard looks the same in both places.
- The app needs a WebView host layer: asset loader, one canvas per **instance**, and a
  channel bridge.
- Frame rate is a user setting, from 30 fps up to the display's maximum refresh, and
  render dpr is capped at 2. A painter forces a redraw every frame, so a painter-heavy
  dash at 120 Hz costs about 4× its 30 fps cost — the setting is where that trade is
  made. Measured: 0.25 ms per frame of JS for 24 gauges; GPU compositing, not the
  engine, is the bottleneck.
- Host invariants: load through `WebViewAssetLoader` (`file://` blocks workers and
  modules), push one JSON channel snapshot per poll tick instead of per-frame bridge
  calls, read `ChannelSource.getValue` from a JS map, and load fonts before the first
  static-layer paint.
