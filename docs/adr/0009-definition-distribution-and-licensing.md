# Definitions ship by licence, not by convenience

> **Amended by the definition wizard (Dec 2026):** the app links to the vendor's firmware-package page and reads the user's own downloaded **firmware package** archive (`.zip`) or `.ini` on device; it still never hosts, bundles or redistributes MegaSquirt definitions. The wizard covers the open families too: rusEFI and FOME fetch from upstream at runtime and Speeduino can use its bundled copy or the upstream reference, with no vendor archive.

The app wants definitions for rusEFI, FOME, Speeduino and MegaSquirt MS2/MS3 out of the box, but the files are not equally redistributable. Speeduino's `speeduino.ini` is GPL-2.0, the same licence family as this app, so it ships bundled. rusEFI and FOME definitions are GPL-3.0 with additional terms, which a GPL-2.0-only APK should not redistribute, so the app fetches them from upstream at runtime (rusEFI publishes signature-addressed files at `rusefi.com/online/ini/`). MegaSquirt MS2/MS3 definitions are proprietary and explicitly not redistributable outside MegaSquirt hardware sales, so the app only links to the firmware package and reads the user's own downloaded `.zip` or `.ini` on device. A connected ECU's reported **signature** drives lookup and download where upstream publishes a signature-addressed file; it never supplies the file itself.

## Considered Options

- **Bundle all four families** — best out-of-the-box coverage, but redistributes MS2/MS3 files against their licence and pulls GPL-3.0 data into a GPL-2.0-only APK.
- **Relicense the app GPL-3.0-or-later and bundle the open families** — legally cleaner for rusEFI/FOME, but a project-wide licence change and still no MS2/MS3.
- **Bundle nothing and download everything at first run** — cleanest legally, but no offline definitions and a setup step before authoring.

## Consequences

- The APK carries only GPL-2.0-compatible definition data (Speeduino), with its licence and attribution in `NOTICE.md`.
- The definition catalogue is presented through one **definition wizard** for rusEFI, FOME, Speeduino and MegaSquirt MS2/MS3: open families fetch from upstream at runtime or use Speeduino's bundled copy, and MegaSquirt links to the official release page and reads the user's own firmware package; the manifest that drives update badges lists only what may be fetched.
- Every definition records its family, signature, source URL or import origin and licence, so provenance is visible in the detail sheet and About notices.
- rusEFI/FOME remain available to every user without the app hosting or redistributing their files.
