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
