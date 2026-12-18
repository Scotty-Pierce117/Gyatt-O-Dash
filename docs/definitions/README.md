# Hosted ECU definition manifest

`docs/definitions/manifest.json` is the update manifest the phone fetches on a
manual **Refresh** in Settings → Definitions (Spec #98, Ticket B item 5; ADR
0009). It is served raw from GitHub main:

```
https://raw.githubusercontent.com/Scotty-Pierce117/Gyatt-O-Dash/main/docs/definitions/manifest.json
```

The app keeps the last successfully fetched snapshot and its `lastCheckedAt`
time in `definitions/updates.json` beside the definitions index, so an offline
phone still shows the last-checked time and any badges from the previous
comparison. There are no background checks.

## Schema (`schema_version: 1`)

```json
{
  "schema_version": 1,
  "definitions": [
    {
      "family": "rusEFI",
      "signature": "rusEFI master.2026.12.16.proteus_f4.3987388026",
      "revision": 1,
      "url": "https://rusefi.com/online/ini/rusefi/master/2026/12/16/proteus_f4/3987388026.ini",
      "licence": "GPL-3.0-or-later",
      "sha256": "b89b72a30a184458e6a193bd3e5afbc15aea976075295d0a164a00eae3e8f636"
    }
  ]
}
```

- `family` — one of `rusEFI`, `FOME`, `Speeduino` (open families only; see
  policy below).
- `signature` — the exact signature the `.ini` reports.
- `revision` — the newest hosted revision of that signature. An installed
  definition at the same or newer revision is current; an older installed
  revision or an absent signature counts as an update ("N updates available").
- `url` — signature-addressed upstream `.ini` URL, fetched at runtime.
- `licence` — the definition's licence, recorded on the installed download.
- `sha256` — optional lower-case hex SHA-256 of the `.ini` bytes. When present
  the app verifies the checksum before parsing/installing; the parsed signature
  and family are always verified too.

## Policy (ADR 0009)

- Only open families whose `.ini` may be fetched at runtime (rusEFI, FOME,
  Speeduino) are listed. Bundled Speeduino is GPL-2.0; rusEFI and FOME are
  GPL-3.0-or-later and are never redistributed in the APK.
- MegaSquirt MS2/MS3 definitions are proprietary and are **never** listed,
  hosted or bundled. Add definitions offers one MegaSquirt MS2/MS3 **definition
  wizard** card that suggests the firmware package, links to the official
  release page and reads the user's own `.zip` or `.ini` on device.
- Update a revision when an upstream signature gains a new revision; keep old
  signatures listed only while they may still be fetched.

## The phone's catalogue

The one-tap definitions in the app's Add definitions view are constants in
`decoder/.../DefinitionCatalogue.kt`; the MegaSquirt wizard's curated package
table lives in `decoder/.../MegaSquirtPackages.kt`:

| Family | Kind | Source |
|---|---|---|
| rusEFI | One-tap download | `rusefi.com/online/ini/rusefi/...` (signature-addressed) |
| FOME | One-tap download | `FOME-Tech/fome-fw` generated board `.ini` |
| Speeduino | One-tap download | `speeduino/speeduino` `reference/speeduino.ini` |
| MegaSquirt MS2/MS3 | Definition wizard card | Official `msextra.com` firmware release page; the user's `.zip` or `.ini` is read on device |

MegaSquirt MS2/MS3 definitions are never hosted or bundled, and the app never
downloads a firmware package itself. The Add definitions Import card accepts
both `.ini` and `.zip` from device storage; a `.zip` lists its `.ini` entries
and opens the same import confirmation sheet.

Connected-ECU lookups derive the signature-addressed URL from the reported
signature for rusEFI, FOME and Speeduino. A connected MegaSquirt MS2/MS3 ECU
opens the **definition wizard** with the reported signature prefilled where the
curated release table recognizes it; there is no generic downloads-page
auto-open. Direct import from device remains available.
