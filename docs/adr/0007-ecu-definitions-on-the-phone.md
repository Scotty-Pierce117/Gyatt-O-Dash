# ECU definitions live on the phone

ADRs [0002](0002-decode-from-an-exported-manifest.md), [0003](0003-bundle-is-a-frozen-snapshot.md) and [0004](0004-the-phone-is-a-peer-author.md) kept the phone free of INI: LibreTune parsed it, and bundles carried a frozen manifest. Authoring against a chosen channels source has now outgrown that: the app needs a first-class **ECU definition** it can list, group by ECU family, validate against, remap from and map between. So definitions may be parsed and stored on the phone — from a bundled asset, a catalogue download, a user `.ini` import, a dashboard's stored manifest, or a connected ECU's signature — while a **bundle** stays a frozen, self-contained snapshot: it still carries its own manifest and remains the decode contract, so a definition update never changes how an existing dashboard decodes.

## Considered Options

- **Keep the no-INI rule and pre-convert every definition on a desktop** — preserves 0002–0004 unchanged, but blocks in-app import of a user's own `.ini` and leaves the phone unable to reconcile definitions with dashboards.
- **Decode live frames from the active definition** — always current, but breaks the frozen-snapshot guarantee and lets a definition update change a dashboard under the driver.

## Consequences

- The phone owns a definition parser and a definition store; parsing failures, signatures and envelope fields become phone-side validation.
- `Manifest` stays the bundle-side frozen extract of a definition; `ECU definition` is the first-class entity. Decode still reads the bundle.
- ADRs 0002, 0003 and 0004 are amended by this ADR, not deleted: their decode and bundle rules stand.
