# Decode from an exported manifest

> **Amended by [ADR 0007](0007-ecu-definitions-on-the-phone.md):** the phone may now parse
> ECU definition `.ini` files for its definition store; decoding still reads the manifest
> baked into the bundle, exactly as below.

The phone turns realtime bytes into named **channels** with a Kotlin decoder driven by a
manifest baked at export time: per channel `offset`, type, scale, translate, bit span,
fallbacks, and expressions serialized as an AST. LibreTune already parses the INI and
knows the definition, so the phone never parses INI at all — and the desktop and phone
never share a Rust binary.

LibreTune's decode path is not fully pre-computable: `[OutputChannels]` entries can carry
`{ ... }` expressions (for example `lambda = { afr / stoich }`) that read tune constants
at runtime and are evaluated in dependency order. So the bundle must carry those
expressions, and the phone must evaluate them.

## Considered Options

- **Share `libretune-core` via UniFFI / cargo-ndk.** One canonical parser and zero drift,
  but `serialport`, `git2`, `wasmtime`, `mlua`, `zstd` and `reqwest` all compile
  unconditionally today; feature-gating them plus an NDK build plus a blocking-I/O bridge
  from Kotlin's USB/Bluetooth sockets is weeks of work before the first dash appears.
- **Evaluate at export, ship plain channels only.** Cheapest, but every gauge driven by a
  computed or math channel silently reads nothing.

## Consequences

- Two implementations of the expression semantics exist. They are held together by
  golden vectors generated in LibreTune (fixed frame bytes → expected channel values)
  that the Kotlin decoder must pass; divergence fails CI rather than a drive.
- Expression coverage is a dial, not a wall: v1 handles arithmetic, comparisons,
  bitwise, ternary, and the common math functions; `table()` and the stateful helpers
  are deferred.
