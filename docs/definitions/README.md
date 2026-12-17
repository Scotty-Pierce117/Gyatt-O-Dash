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
- MegaSquirt MS2/MS3 definitions are proprietary and are **never** listed or
  hosted here. The catalogue only links to the MegaSquirt firmware package pages
  for the user to import their own `.ini` (validated against the reported
  signature).
- Update a revision when an upstream signature gains a new revision; keep old
  signatures listed only while they may still be fetched.

## The phone's catalogue

The one-tap definitions in the app's Add definitions view are constants in
`decoder/.../DefinitionCatalogue.kt`:

| Family | Kind | Source |
|---|---|---|
| rusEFI | Download | `rusefi.com/online/ini/rusefi/...` (signature-addressed) |
| FOME | Download | `FOME-Tech/fome-fw` generated board `.ini` |
| Speeduino | Download | `speeduino/speeduino` `reference/speeduino.ini` |
| MegaSquirt MS2 | External link + `.ini` import | `msextra.com` firmware package |
| MegaSquirt MS3 | External link + `.ini` import | `msextra.com` firmware package |

Connected-ECU lookups derive the signature-addressed URL from the reported
signature for rusEFI, FOME and Speeduino; MegaSquirt opens its downloads page
for the user to import the matching `.ini`.
