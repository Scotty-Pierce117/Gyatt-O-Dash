# Gyatt-O-Dash — Implementation Guide for AI Agents

An Android editor and viewer for LibreTune dashboard clusters. The phone is a
**peer author** (ADR 0004): imported dashes thaw into documents it owns, edits
write those documents, exports round-trip `.gdash` both ways. Vocabulary is
canonical in `GLOSSARY.md` — use its terms, never the _Avoid_ list.

## Layout

| Path | What lives there |
|---|---|
| `decoder/` | Pure-JVM Kotlin: the document store, the edit session, the gauge library, the ECU definition parser/store/conversion, bundle parse/validation, export. No Android dependency — **this is the test surface**; every contract gets its test here. |
| `app/` | The Android app: the WebView host glue, the edit overlay, the gauge editor, the Edit bubble, Settings → Definitions, the in-app authoring surfaces, and the transports (`transport/`, USB + Bluetooth SPP behind one `DashboardConnection` seam). |
| `app/src/main/assets/host.js` | The phone's host: mounts the vendored engine, owns the bridge (`bindingSignature` rebuild facts, `setLayouts` geometry-only pushes). |
| `app/src/main/assets/gauge-core.js` | **Vendored build artifact, not source.** Rebuilt from LibreTune by `tools/build-gauge-core.ps1`; never hand-edited. `NOTICE.md` records the vendored commit. |
| `docs/spec/bundle-v2.md` | The `.gdash` wire format — the whole contract with the desktop. |
| `docs/adr/` | The load-bearing decisions: peer author (0004), the fixed page frame (0005), orientation layouts and the global orientation setting (0010). Read before touching the model or the layout. |
| `tools/verify-host.mjs` | **The host contract, executable.** A host or engine change without a pin here is unproven. |

## Build and gates

A JDK 21 lives at `%USERPROFILE%\.gydash-tools\jdk-21` (set `JAVA_HOME`) — the
wrapper fetches Gradle itself.

```bash
./gradlew :decoder:test        # the contract suite (pure JVM, no emulator)
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
node tools/verify-host.mjs    # every pin, green or the tree is not shippable
```

**Gotcha:** `tools/build-gauge-core.ps1` writes to a CWD-relative path — run it
with this repo as the working directory, or the bundle lands in whatever
directory you were standing in.

## The model facts that shape every change

- **Documents are the truth.** A library entry is `<id>/dash.json` +
  `<id>/gauges/*.json` against an untouched `<id>.baseline.gdash` (ADR 0004).
  Every write goes through `AtomicWrite.kt`; **never delete the only copy of
  user data before its replacement is proven readable**.
- **Every edit is a buffered session action** (`decoder/EditSession.kt`):
  nothing touches a document until Save, one action = one undo step (100
  deep), the recovery draft makes uncommitted edits survive process death, and
  the exit warning guards deliberate leaves. Any new store write path must
  consult the session — the guard is conventional, so read `Documents.kt`'s
  `sessions[id]` call sites before adding one.
- **The host rebuilds on binding facts, not geometry** (`host.js`
  `bindingSignature`): a pushed field an editor writes must be a fact or the
  screen never hears about it — and the pattern is a hand-maintained list, so
  every new document-level fact needs its entry plus a harness pin.
- **Pages are a fixed frame** (ADR 0005): nothing derives from item rects,
  overflow clips, editing is WYSIWYG in the frame's mapping, `anchor` stays
  deferred. Five zone states (`low_crit | low_warn | normal | warn | crit`)
  with per-state style ride the groups machinery; groups own one channel +
  thresholds, members own their look.

## UI design language

Every new UI element, page, dialog, sheet, icon or animation follows Google's
**Material 3 / Material You** design guidance and the app's Google-style
overhaul (`Map: Gyatt-O-Dash Google-style UI overhaul`, issue #79; settled
foundations in #78). Start from the official Material 3 component and pattern
for the job — `NavigationBar`, top app bar, search bar, FAB, `ModalBottomSheet`,
`Snackbar`, list rows, edge-to-edge insets, Material Symbols vector icons,
Material motion — with system dynamic colour, adapting the nearest official
pattern before inventing bespoke styling. Keep the car-safe driving gestures
intact. The main checkout's untracked `docs/research/google-ui-material3-toolchain.md`
and `google-ui-overhaul-audit.md` hold the verified BOM 2024.10.01 component/API
facts and the obsolete-control audit.

**Copy and Info hints:** assume technical users. Keep visible supporting copy to
one concise actionable caption or essential constraint; move rationale, caveats
and advanced detail behind a tappable **Info hint** (`ui/InfoHint.kt`, a curated
`ic_info` icon with a persistent Material 3 rich tooltip/popover) next to the
label or section that owns it, and delete filler/beginner handholding. Leave
button/field labels, runtime errors/status messages, destructive confirmation
facts and the exported authoring-skill markdown unchanged.

## Agent orchestration (how this repo gets built)

Subagents on the pinned model `opencode-go/deepseek-v4.1-flash` carry
implementation. The standards below were earned the hard way — the parenthetical
is the incident that wrote each line:

- **Claim first.** Assign `@me` on the ticket before any work
  (`gh issue edit <n> --add-assignee '@me'` — quote it in PowerShell).
- **Never two agents in one checkout.** Parallel work goes in `git worktree
  add` per agent, each with its own `local.properties`, removed after merge.
  (A stray agent once edited another agent's tree mid-flight.)
- **Mandate scope in the prompt:** "this issue ONLY: when done, comment,
  report, and stop." (An agent that finished its stage kept going into
  another ticket and duplicated a whole decision.)
- **The driving session verifies, then merges.** Re-run the gates yourself on
  the branch (`--rerun-tasks`), merge fast-forward when possible, resolve
  conflicts by keeping both sides' intent, and gate the **merged** tree — two
  green branches have hidden an integration race before.
- **HITL is never delegated.** Grilling rounds go to the driving dev through
  the question tool; no agent answers for them. Glossary entries land with the
  decision they name.
- **Same-surface work is sequential.** Two agents whose files overlap wait
  for each other; only disjoint lanes run concurrently.

## Delivery runbook

**Every APK rule (applies automatically to every build of this project — debug,
fix, intermediate or release):** before reporting a build task complete, copy
the APK to the Google Drive folder
`C:\Users\scott\My Drive\Projects\Gyatt-O-Dash\Gyatt-O-Dash-<version>-debug.apk`
(or the release equivalent), update/append its SHA-256 line in
`SHA256SUMS.txt` in that same folder, and update `INSTALL.md` there (new build
= "the one to install", demote the predecessor). Verify the file exists in
that folder and its checksum matches. Never report a build complete without
delivering it there.

**Large-section delivery rule:** every time a large section of work is
completed (for example a QA element batch or full QA run, a bug-fix batch, an
audit lane, or an integration-review batch), build the debug APK
(`:app:assembleDebug`; a fresh build is required whenever the branch tip or
delivered APK is missing/stale) and deliver it to the Gyatt-O-Dash Google Drive
folder using the APK rule above before reporting that section complete. This
applies even when no release/tag was requested.

1. Bump `versionName`/`versionCode` in `app/build.gradle.kts` (era bumps:
   0.6 authoring, 0.7 editor/warnings, 0.8 palette/radio, 0.9 finished list),
   commit `chore: version …`, push main.
2. Build `:app:assembleDebug`; copy to
   `C:\Users\scott\My Drive\Projects\Gyatt-O-Dash\Gyatt-O-Dash-<v>-debug.apk`;
   append the SHA256 to that folder's `SHA256SUMS.txt`; update `INSTALL.md`
   there (new build = "the one to install", demote the old, add an era blurb).
3. Releases cut themselves: `git tag v<version>` + push runs
   `.github/workflows/release.yml` (apksigner-verified, release attached).
   The keystore is `~/.gydash-signing/` — **backed up by the owner, never
   committed**; the signature-migration caveat (export your dash before
   switching debug→release) is in the README.

## Trackers

- Issues: GitHub `Scotty-Pierce117/Gyatt-O-Dash` via `gh` (`-R` always — the
  session cwd may be the LibreTune repo). The wayfinder map for the v3 effort
  is issue **#30**: the destination, the decisions index, and the open
  frontier live there; read it before starting anything.
- **ECU definitions — Spec #98, tickets #99–#102 — implemented in 0.17.x**
  (closed 2026-12-17; see commits from `7681707` through `8e7b01c`). Settled
  decisions, glossary terms, ADRs 0007–0009 and the historical handoff live in
  `docs/handoff/ecu-definitions.md`. Recent post-release fixes (0.17.1–0.17.3)
  cover MS3 `.ini` parsing and alias-aware conversion; read that handoff and the
  git log before resuming definition work.
- **Orientation setting, landscape/portrait interfaces and per-orientation dashboard
  layouts — Spec #112, tickets #113–#116 — implemented in 0.19.0** (closed 2026-12-19;
  commits `71f2458` through the 0.19.0 version bump on local `main`, not pushed or
  tagged). Settled decisions, glossary terms, ADR 0010 (plus the amendment notes in
  ADRs 0005/0006), the historical interface audit and the Ticket D review/audit record
  live in `docs/handoff/orientation-layouts.md`. Read that handoff before touching
  rotation, the page frame, the palette window or any interface layout.
- **Analog gauge editor customization — branch `feature/analog-customization`,
  version 0.23.3** (Specs #190/#191/#193/#194/#195/#200–#202; Basic/Advanced
  editor modes in ADR 0012). Emulator QA is **in progress**: 7 of 13 elements
  verified in Basic and Advanced modes, with open findings B1–B8. Progress,
  per-element evidence, remaining scopes, bugs, resume steps and required
  tools live in `docs/handoff/analog-editor-qa.md`; the shared agent brief is
  `docs/handoff/analog-editor-qa-protocol.md` and the UI helper is
  `tools/qa/emulator-ui.ps1`. Read the handoff before continuing QA or touching
  the analog editor.
- LibreTune is the sibling repo (`C:\Users\SPTuner\Documents\Projects\LibreTune`):
  the shared Rust model, the engine we vendor, and the desktop's own repo.
  Format-level changes build there first (`source_code/AGENTS.md` has its
  conventions), then re-vendor. Its issue tracker carries our deferred
  desktop-prep queue.

## Never

Never push to any remote without the driving dev's instruction for that push.
Never report a build complete without placing its APK, SHA-256 line and
`INSTALL.md` update in `C:\Users\scott\My Drive\Projects\Gyatt-O-Dash\`.
Never burn, tune-write, or datalog from the phone — the README's non-goals are
the app's law.

## Agent skills

### Issue tracker

Issues live in this repo's GitHub Issues and skills use the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

Five canonical labels: `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: `GLOSSARY.md` at the repo root and ADRs in `docs/adr/`. See `docs/agents/domain.md`.
