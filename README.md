# Gyatt-O-Dash

An Android dashboard viewer for [LibreTune](https://github.com/Scotty-Pierce117/LibreTune) gauge clusters.

You design the dash on the desktop, export it as a `.gdash` bundle, copy it to the
phone, and the phone renders it live from an ECU connected over USB-OTG serial, or
over a Bluetooth SPP adapter for the cable-free case (see [Connect](#connect)).

> **Status:** shipped and growing — the viewer renders, edits and re-exports. The
> route to the feature-rich, stable era is charted in
> [issue #30](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/30) (the v3
> wayfinder map).

## How it fits together

The app opens on a Material 3 shell — **Dashboards home**, the **AI screen** and
**Settings** — with no bottom navigation bar. Dashboards home has one compact
top bar with the tappable app logo (opening the **Credits** popup), an inline
search pill, **AI** and **Settings** actions, plus a small plus FAB whose
speed-dial actions are **New dashboard** and **Import .gdash bundle**. Its
Gmail-style list has row overflow/long-press actions and swipe-to-delete with
Undo; the AI screen and Settings each carry a top-bar back arrow to Dashboards
home. The AI screen embeds authoring (chat, history, and an overflow for the
authoring skill / Paste dashboard JSON), and Settings carries **Definitions**
(ECU definitions and the active definition), **AI authoring** and
**Diagnostics** (the rolling log, **Share diagnostics** and the last crash
report).

```
LibreTune (desktop)  ──export──▶  .gdash bundle  ──import──▶  Gyatt-O-Dash (phone)
                                                                      │
                                                  USB-OTG serial or Bluetooth SPP (115200)
                                                                      ▼
                                                                    ECU
```

- **Both apps are editors.** The desktop authors and exports; the phone edits its
  documents, saves gauges and re-exports — a dash round-trips through `.gdash` in
  both directions ([ADR 0004](docs/adr/0004-the-phone-is-a-peer-author.md)).
- **The bundle is the whole contract.** It carries the dashboard, every gauge it
  references, the gauge artwork, and a manifest that says how to read this ECU's
  realtime frames.
- **The phone does four jobs:** decode bytes into named channels, supply the
  channels no ECU publishes (compass bearing, G-meter) from its own sensors,
  render gauges from those channels, and author — edit, save and re-export
  dashboards.
- **ECU definitions are first class.** Settings → Definitions manages installed
  ECU definitions — the bundled Speeduino definition, one-tap catalogue downloads
  for rusEFI/FOME/Speeduino, imported MegaSquirt MS2/MS3 `.ini` files and
  definitions derived from a dashboard — grouped by family and signature, with
  one **active definition** used for authoring, remapping, palette channels and
  conversion. A dashboard still decodes from its bundle's frozen manifest;
  opening one authored against another definition offers conversion into a new
  entry ([ADR 0007](docs/adr/0007-ecu-definitions-on-the-phone.md),
  [ADR 0008](docs/adr/0008-one-active-ecu-definition.md),
  [ADR 0009](docs/adr/0009-definition-distribution-and-licensing.md)). If you
  imported `ms3pro.ini` before 0.17.2, re-import it so the corrected parser
  output is stored.

## Install

The only supported install is the APK attached to a
[GitHub release](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/releases):
Android 8.0 (API 26) or newer, "install unknown apps" allowed for whichever app
opens the file, and the download checked against the `SHA256SUMS.txt` published
beside it.

> **A release-signed build will not install over a debug-signed one — and crossing
> from one to the other wipes the library unless you export first.**
>
> The two builds carry different signing certificates, and Android refuses to
> update an app whose signing certificate changed. The only way across is to
> uninstall, and uninstalling deletes the app's private storage: every imported
> dashboard, every gauge edit made on the phone, the entire document library.
>
> The way out is the app's own headline feature. **Export the dash first** — open
> it from **Dashboards home**, then use **Save to file** or **Share** in the
> row's action sheet (long-press the row, tap its ⋯ button, or swipe to delete
> only after exporting). The `.gdash` it writes
> carries every phone-side edit, the way a bundle from LibreTune carries every
> desktop-side one. Keep that file off the phone, uninstall, install the release
> APK, then *Import a bundle* and pick the file back up. Everything exported
> survives; everything that was never exported does not.

## Export from LibreTune

1. Open the project, and the dashboard you want on the phone, in LibreTune.
2. **File → Export for Gyatt-O-Dash…**. The dialog writes one `.gdash` bundle: the
   dash, every gauge it references, the gauge artwork, and the manifest that says
   how to read this ECU's realtime frames.
3. Copy that file to the phone — USB, a cloud folder, a message to yourself,
   anything that lands it in the phone's file system.
4. On the phone, **Import a bundle** in the library takes it from there. Importing
   a dashboard the library already holds never installs silently: it asks whether
   to keep the phone's edits and swap only the Baseline, to adopt the new bundle
   over them, or to keep both as separate entries — both apps are editors, so
   neither side discards the other's work unasked
   ([ADR 0004](docs/adr/0004-the-phone-is-a-peer-author.md)).

## Connect

- **USB-OTG serial, the supported path.** A USB-C OTG adapter (or a USB-C to
  USB-A cable) from the phone to the MS3Pro's USB port, running **115200 baud,
  8N1**. Open the dashboard and press **Connect** in its top bar; the app opens
  the first serial port the prober recognises (FTDI, CDC-ACM, CH34x, CP21xx), and
  Android asks for permission to use the device the first time. When the
  connected ECU's reported signature disagrees with the **active definition**,
  the chrome status warns *different definition* (a warning, never a refusal);
  decoding still follows the dashboard's frozen manifest.
- **Known-good hardware — verified 2026-12-13:** MS3Pro (USB) over a USB-C OTG
  adapter, 115200 8N1, on the reference device
  ([docs/spec/devices.md](docs/spec/devices.md)).
- **Bluetooth SPP — implemented, awaiting a hardware run.** Pair a **Classic
  Bluetooth (SPP, not BLE)** RS-232 adapter in Android's Bluetooth settings, then
  tap **Bluetooth** beside **Connect** in the dash's top bar and pick it. The app
  only lists adapters Android has already bonded to; it never pairs, scans or
  changes the adapter. Set the adapter itself to **115200 8N1 with no flow
  control** and the correct DTE/DCE position — the app cannot configure the
  puck, and a 9600/19200 or flow-control default looks like a dead link. Android
  asks for the **Nearby devices** permission the first time, with an explanation.
  A BT578-class puck is the reference hardware; once picked, the adapter choice
  is remembered and the dash reconnects on launch like the cable does. Expect
  **lower read rates than the cable** (20+ reads/s with a good adapter, up to 45%
  fewer with some): fine for live gauges, not for high-rate work. The first
  connect to each adapter says so once.

## Decisions

- [ADR 0001](docs/adr/0001-render-with-gauge-core-in-a-webview.md) — render with
  `gauge-core` in a WebView rather than porting the renderers to Kotlin.
- [ADR 0002](docs/adr/0002-decode-from-an-exported-manifest.md) — decode in Kotlin
  from an exported manifest rather than sharing LibreTune's Rust core.
- [ADR 0003](docs/adr/0003-bundle-is-a-frozen-snapshot.md) — the bundle is a frozen,
  self-contained snapshot; the phone holds no tune.
- [ADR 0004](docs/adr/0004-the-phone-is-a-peer-author.md) - the phone is a peer
  author: imports thaw into documents, the bundle survives as the read-only
  Baseline, and `.gdash` travels in both directions.
- [ADR 0005](docs/adr/0005-the-page-is-a-fixed-canvas.md) - every page is a
  fixed normalized frame at the dashboard's design aspect; `fill` stretches it,
  `fit` letterboxes it, nothing is laid out from the items, and the phone may
  override the frame aspect per dashboard.
- [ADR 0006](docs/adr/0006-the-palette-is-a-dedicated-window.md) - the add-gauge
  palette is a dedicated window, not a sheet over the edit overlay.
- [ADR 0007](docs/adr/0007-ecu-definitions-on-the-phone.md) - ECU definitions
  live on the phone; bundles stay frozen, self-contained decode contracts.
- [ADR 0008](docs/adr/0008-one-active-ecu-definition.md) - one active ECU
  definition applies globally, with conversion staged as a new entry.
- [ADR 0009](docs/adr/0009-definition-distribution-and-licensing.md) -
  definitions ship by licence: Speeduino bundled, rusEFI/FOME fetched at runtime,
  MegaSquirt MS2/MS3 linked and imported from the user's own copy.
- [ADR 0010](docs/adr/0010-orientation-layouts-and-global-orientation-setting.md) -
  every non-dashboard surface follows the device orientation sensor; one global
  orientation setting locks the dashboard viewer, and each dashboard carries portrait
  and landscape orientation layouts (the alternate layout stays phone-side).
- The wire format itself: [docs/spec/bundle-v2.md](docs/spec/bundle-v2.md).
- Vocabulary: [GLOSSARY.md](GLOSSARY.md).

## Layout

| Path | What lives there |
|---|---|
| `decoder/` | Pure-JVM Kotlin: the document store, edit session and gauge library, bundle parse/validation/export, the ECU definition parser/store/conversion, byte decode, the expression interpreter, and which **device channels** a bundle asks for. No Android dependency, so its tests run in CI without an emulator. |
| `app/` | The Android app: the Material 3 shell, library, dashboard and gauge editors, palette/preview windows, in-app AI authoring, Settings → Definitions, the USB and Bluetooth SPP links, the WebView gauge surface, and the sensor maths behind the compass and G-meter. |
| `docs/spec/` | The bundle format, its fixtures, and the golden vectors generated by LibreTune. |
| `docs/adr/` | Why the load-bearing decisions are what they are. |
| `tools/` | The launcher icon's source picture and the script that mipmaps it, plus the WebView host probe. |

```bash
./gradlew :decoder:test    # the golden vectors are the acceptance test
```

A JDK 21 on `PATH` (or `JAVA_HOME`) is the only prerequisite; the wrapper fetches
Gradle itself.

## Signing

Release APKs are signed with a single long-lived key, never with the debug key.

- **The key.** RSA 4096, self-signed, `CN=Gyatt-O-Dash`, 25 years, alias
  `gyatt-o-dash`. The keystore lives **outside the repository**, at
  `%USERPROFILE%\.gydash-signing\gyatt-o-dash-release.jks` on the machine that cut
  it, beside `gyatt-o-dash-release-credentials.txt` (store password, key password,
  alias). Neither file is ever committed: `.gitignore` refuses `*.jks`,
  `*.keystore` and `.gydash-signing/` as a backstop, so a keystore dropped into
  the tree by accident cannot be committed.
- **Back up that directory.** Losing the keystore means every future update needs
  a new app identity — Android refuses an install whose certificate changed, so
  every existing user would have to uninstall, and an uninstall wipes their
  library (see [Install](#install)). Losing the password file makes the keystore
  unusable: the key cannot be recovered from it by anyone. Keep it in a password
  manager and on one offline copy.
- **CI.** [`.github/workflows/release.yml`](.github/workflows/release.yml) runs on
  a `v*` tag. The keystore travels as the repository secret `KEYSTORE_BASE64`;
  the password, alias and key password arrive as `KEYSTORE_PASSWORD`, `KEY_ALIAS`
  and `KEY_PASSWORD`. The job decodes the keystore into the runner's temp
  directory, builds `:app:assembleRelease`, verifies the signature with
  `apksigner`, and publishes `Gyatt-O-Dash-<tag>-release.apk` plus
  `SHA256SUMS.txt` to the GitHub release with `gh release create`. The only
  copies of the key are the secrets and the backup above.
- **Locally**, the same four values are read from the environment; nothing else
  changes:

  ```bash
  export GYATT_RELEASE_KEYSTORE="$HOME/.gydash-signing/gyatt-o-dash-release.jks"
  export GYATT_RELEASE_KEYSTORE_PASSWORD='<store password>'
  export GYATT_RELEASE_KEY_ALIAS='gyatt-o-dash'
  export GYATT_RELEASE_KEY_PASSWORD='<key password>'
  ./gradlew :app:assembleRelease     # app/build/outputs/apk/release/app-release.apk
  ```

  With any of the four unset, `assembleRelease` still builds — it produces
  `app-release-unsigned.apk`, which cannot be installed. That is deliberate: a
  contributor with no keystore can build and test, they just cannot ship. Debug
  builds are untouched and keep the debug key.

### Cutting a release

Bump `versionCode` and `versionName` in `app/build.gradle.kts`, commit, then push
a tag named `v<versionName>` (`v0.7.0` for `versionName = "0.7.0"`). The workflow
warns if the tag and the stamped version disagree, because the APK's About screen
would otherwise name a version the tag does not. The release notes are the
commits since the previous tag.

## Non-goals

No tune writes, no burns, no datalogging. The viewer never mutates the ECU.

## Licence

GPL-2.0-only. The app renders with `@libretune/gauge-core`, which is GPL-2.0-only.
The APK bundles Speeduino's `speeduino.ini` ECU definition under GPL-2.0; rusEFI
and FOME definitions are fetched at runtime and MegaSquirt MS2/MS3 definitions are
imported from the user's own copy (ADR 0009; see
[app/src/main/assets/NOTICE.md](app/src/main/assets/NOTICE.md)).
