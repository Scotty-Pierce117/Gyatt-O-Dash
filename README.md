# Gyatt-O-Dash

An Android dashboard viewer for [LibreTune](https://github.com/Scotty-Pierce117/LibreTune) gauge clusters.

You design the dash on the desktop, export it as a `.gydash` bundle, copy it to the
phone, and the phone renders it live from an ECU connected over USB-OTG serial or a
Bluetooth SPP adapter.

> **Status: pre-implementation.** The route is charted in
> [issue #1](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/1); the map
> lists every decision still open and every ticket blocked behind one.

## How it fits together

```
LibreTune (desktop)  ──export──▶  .gydash bundle  ──import──▶  Gyatt-O-Dash (phone)
                                                                      │
                                                          USB-OTG / BT SPP
                                                                      ▼
                                                                    ECU
```

- **The desktop stays the editor.** Pages, gauge placement, styles and motion are
  authored in LibreTune; the phone never edits them.
- **The bundle is the whole contract.** It carries the dashboard, every gauge it
  references, the gauge artwork, and a manifest that says how to read this ECU's
  realtime frames.
- **The phone does two jobs:** decode bytes into named channels, and render gauges
  from those channels.

## Decisions

- [ADR 0001](docs/adr/0001-render-with-gauge-core-in-a-webview.md) — render with
  `gauge-core` in a WebView rather than porting the renderers to Kotlin.
- [ADR 0002](docs/adr/0002-decode-from-an-exported-manifest.md) — decode in Kotlin
  from an exported manifest rather than sharing LibreTune's Rust core.
- [ADR 0003](docs/adr/0003-bundle-is-a-frozen-snapshot.md) — the bundle is a frozen,
  self-contained snapshot; the phone holds no tune.
- The wire format itself: [docs/spec/bundle-v1.md](docs/spec/bundle-v1.md).
- Vocabulary: [GLOSSARY.md](GLOSSARY.md).

## Non-goals

No tune writes, no burns, no datalogging, no gauge editing on the phone. The viewer
never mutates the ECU.

## Licence

GPL-2.0-only. The app renders with `@libretune/gauge-core`, which is GPL-2.0-only.
