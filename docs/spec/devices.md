# Devices

A dashboard does **not** need to be scaled per phone. `LayoutRect` is normalized `0..1`, so a
`GaugeInstance` fills whatever rectangle the app hands it; the renderer maps that to pixels at
whatever the canvas is. What actually varies between devices is:

1. **Aspect ratio** the author designs against,
2. **Cutout and rounded corners** (masked by the app, not the bundle),
3. **Render density**, because ADR 0001 caps dpr.

This file records the devices we design and test against, and what each number means here.

## Reference device — Galaxy S26 Ultra

| | |
|---|---|
| Panel | 6.9″ LTPO AMOLED, **1440 × 3120**, 19.5:9, 1–120 Hz |
| Aspect ratio | **2.1667** — exactly the format fixture's `viewport.aspect` |
| Density | 2.625 at FHD+ (the shipping default), 3.5 at QHD+ |
| CSS viewport | **≈ 411 × 891 dp** at either density (1440 ÷ 3.5 = 411.4; 1080 ÷ 2.625 = 411.4) |
| Cutout | punch-hole, top centre in portrait → on one side edge in landscape |
| Our dpr cap | **2** (ADR 0001), so a gauge canvas renders at 2× dp — about 76 % of the panel's 2.625×. Gauges are chunky shapes and thick numerals; this is deliberate and cheaper in memory. If small text looks soft during [#13](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/13), the cap is the first thing to revisit. |

Consequences worth stating plainly:

- A dashboard authored at 19.5:9 fills this phone edge to edge, in landscape, with no letterboxing.
- The bundle's `viewport.aspect` is the dashboard's **page frame**: every page is a fixed normalized `0..1` canvas of that shape ([ADR 0005](../adr/0005-the-page-is-a-fixed-canvas.md)). The app maps the whole frame to its real window — the `fill` setting stretches it, `fit` scales it uniformly and letterboxes. It is still not a device clamp: nothing is cropped or expanded because the window differs, and the stored layout never changes.
- `viewport.safe_insets` is a **preview hint** only. The app applies the real insets from `WindowInsets` / the display cutout at runtime, because only the phone knows where its hole is and which way it is being held.

## Adding a device

Add a row with panel resolution, aspect, density and cutout. The designer's phone-frame list
(#12) reads from this table; a device not listed can still run any dashboard — this is about
what the author sees while designing, not a compatibility list.
