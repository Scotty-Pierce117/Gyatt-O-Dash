# The bundle is a frozen, self-contained snapshot

> **Amended by [ADR 0007](0007-ecu-definitions-on-the-phone.md):** the phone may now parse
> and store ECU definitions for authoring; a bundle is still a frozen snapshot and remains
> the decode contract, so a definition update never changes an existing dashboard.

> **Superseded (policy half) by [ADR 0004 — the phone is a peer author](0004-the-phone-is-a-peer-author.md):**
> the decode half below survives intact — the manifest and envelope stay frozen,
> and no INI reaches the decode path ([ADR 0007](0007-ecu-definitions-on-the-phone.md) now lets definitions be stored for authoring). What changed is authoring: importing thaws
> `dash` and `gauges` into phone-owned documents, kept against the read-only
> Baseline.

A `.gdash` file carries the dashboard, its gauges, the artwork, and a manifest of the
channels the dashboard needs — with tune constants already folded to literals and the
channel table reduced to the set the gauges can reach. The phone therefore holds no tune,
parses no INI, and needs no network: it can render a dashboard from one file plus a
stream of bytes.

The alternative — ship the INI and let the phone parse it — would put a second INI
parser, a second constants reader and a whole tune model on the phone, all to serve
expressions that evaluate to a handful of channels. Freezing at export makes the phone's
job "decode bytes, apply an AST" and makes the desktop the single source of truth.

## Considered Options

- **Superset of the existing `ltdashbundle` export.** One file for both apps, but the
  phone would have to accept files that legitimately lack a manifest, and the format's
  version would be entangled with the dashboard model's.
- **Ship the INI and the dashboard.** No exporter logic beyond a zip, but the phone
  grows a parser for a 1 MB file format with preprocessor directives, and every INI
  quirk becomes the phone's bug.
- **Reference the desktop at runtime.** A live link removes freezing entirely, but the
  viewer must work in a car with no laptop present, which is the whole point.

## Consequences

- A dashboard exported today keeps rendering after the tune changes: gauge ranges and
  thresholds are the author's, and constants are frozen. Re-export to update them.
- The manifest is a closure, so a bundle that references a channel is explicit about it;
  adding a gauge on the phone is impossible by design, and that is fine — the desktop
  edits.
- Expression coverage is decided by the exporter, which can refuse a dashboard using a
  function the reader does not implement, instead of shipping one that silently reads
  zero.
