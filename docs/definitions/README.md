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
  hosted or bundled. The general **definition wizard** covers them with a
  four-step flow that suggests the firmware package, links to the official
  release page and reads the user's own `.zip` or `.ini` on device.
- Update a revision when an upstream signature gains a new revision; keep old
  signatures listed only while they may still be fetched.

## The phone's catalogue

Add definitions shows the Import `.ini`/`.zip` card and **one general ECU
definition wizard** card; there are no one-tap catalogue cards. The curated
sources are constants in `decoder/.../DefinitionCatalogue.kt`; the MegaSquirt
wizard's curated package table lives in `decoder/.../MegaSquirtPackages.kt`:

| Family | Kind | Source |
|---|---|---|
| rusEFI | Definition wizard (open family) | Connected-derived `rusefi.com/online/ini/rusefi/...` URL when recognised; otherwise curated pinned `proteus_f4` build (URL, expected signature, SHA-256) |
| FOME | Definition wizard (open family) | Connected-derived generated board URL when recognised; otherwise curated `FOME-Tech/fome-fw` master `fome_proteus_f4.ini` (no pin) |
| Speeduino | Definition wizard (open family) | Explicit choice of **Bundled** (app copy) or **Latest upstream** (`speeduino/speeduino` `reference/speeduino.ini`, or connected-derived) |
| MegaSquirt MS2/MS3 | Definition wizard (four steps) | Official `msextra.com` firmware release page; the user's `.zip` or `.ini` is read on device |

The wizard fetches open-family bytes to memory at Next, verifies checksum,
signature and family, and writes nothing until Finish; restored open-family
Review state re-fetches from its saved source descriptor. MegaSquirt MS2/MS3
definitions are never hosted or bundled, and the app never downloads a
firmware package itself. The Add definitions Import card accepts both `.ini`
and `.zip` from device storage; a `.zip` lists its `.ini` entries and opens
the same import confirmation sheet.

Connected-ECU lookups derive the signature-addressed URL from the reported
signature for rusEFI, FOME and Speeduino. Every connected acquisition path
routes through the **definition wizard** prefilled with the reported signature:
the connected card's Upstream and FirmwarePage branches open it with **Add this
definition**, and the mismatch dialog/auto-add effect does the same; there is
no silent direct upstream fetch from the connected card. Manual import for an
unaddressed signature keeps the direct `.ini` picker with its expected-signature
guard, and stored matches keep the Switch actions.
