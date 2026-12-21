# Handoff — settings overhaul

> **Status (2026-12-21): implemented and delivered in 0.22.0 (versionCode 79), merged to
> `feature/ai-composer-compact`; issues #167–#169 closed.** Local branch only — not
> pushed or tagged. The debug APK is delivered to
> `C:\Users\SPTuner\My Drive\Projects\Gyatt-O-Dash\Gyatt-O-Dash-0.22.0-debug.apk`
> (13,938,812 bytes, SHA-256
> `79D2F4CA8C0B110AF7262D8E95E6E0E0B891B1CDC0215C23EBE440E6FC3D0C84`) with its checksum
> appended to `SHA256SUMS.txt` and `INSTALL.md` updated. The sections below are the
> settled design, kept as the reference; work happened in per-agent worktrees and merged
> back here. Final merged-tree gates: decoder 621 tests / app 760 tests, 0 failures; APK
> build green; `node tools/verify-host.mjs` all pins green.

## Tracker

Three issues, each worked by its own implementor, code reviewer and tester (pinned model
`opencode-go/deepseek-v4.1-flash`):

- **Issue 1 (#167) — Settings copy sweep + frame-rate control** (also removes the
  reasoning-effort block from Settings): landed `a675929`, review fix `7b6714d`
  (`Settings.kt` doc 24.., About InfoHint keeps the ECU-safety caveat); code review and
  tester PASS; merged fast-forward into `feature/ai-composer-compact`.
- **Issue 2 (#168) — AI authoring page + base-URL catalogue**: landed `26076d0`, merged
  #167+#169 tip in `175ca6f` (single `normalizeProvider` shared with #169's reasoning
  helpers), fixed the Fetch-models invalidation/fetching-state defect and trimmed-id
  dedupe in `868162c`, final nits `d7db26d`; code review and tester PASS on the final
  head.
- **Issue 3 (#169) — Reasoning effort in the AI chat composer**: landed `25858cd`, merged
  #167 tip in `4801af1`, hardened nits/tests in `0b3720c` (legacy helpers removed,
  loading-config explicit Auto, KDoc + extra decoder tests); code review and tester PASS
  on the final head.

Each issue carried its implementor / code reviewer / tester triple on
`opencode-go/deepseek-v4.1-flash`; comments with commit hashes and evidence are on
#167, #168 and #169. ADR 0011
(`docs/adr/0011-base-url-catalogue-from-models-dev.md`) records the models.dev decision.

Read each issue with `gh issue view <n> -R Scotty-Pierce117/Gyatt-O-Dash --comments`.

## Settled decisions

### 1. Global Settings copy sweep

- Scope: the Settings tab, the new **AI authoring page**, and the dashboard-chrome Settings
  overlay because it hosts the same `SettingsScreen`. Settings → Definitions and the
  definition wizard are untouched; the dashboard More sheet's Settings row is untouched.
- Delete every nonessential setting description: card/row captions, toggle detail lines,
  field helper/supporting lines, and the About tagline/blurb.
- Keep every **Info hint**; move any essential caveat or format example from removed copy
  into the Info hint owned by that setting or field (add a hint where a field has none:
  Base URL, Model, API key).
- Keep functional/status/error text, the frame-rate/Poll-rate value readouts, active
  definition status, diagnostics summary, crash-report viewer/actions, version line, and
  the `Definition licences: see NOTICE.md.` label with its hint.
- Remove the `Reasoning effort` block from Settings in this issue (its replacement is
  Issue 3).

Exact removals in `app/src/main/kotlin/dev/gyattodash/app/ui/SettingsEntry.kt` at 0.21.1:

| Setting | Removed visible copy |
|---|---|
| Frame rate | `Caps how often the dashboard redraws.` |
| Poll rate | `Caps how often the ECU is asked for data.` |
| AI authoring | `Bring your own provider and API key.` (the whole section moves in Issue 2) |
| AI Base URL field | `Required for OpenAI-compatible endpoints, e.g. https://api.deepseek.com/v1` (moves into a new field InfoHint) |
| AI Model field | `modelHint(provider)` supporting line (moves into a new field InfoHint) |
| AI API key field | `Optional for local endpoints. Stored encrypted (Android Keystore); never logged.` / `Stored encrypted (Android Keystore); never logged.` (moves into a new field InfoHint) |
| AI capability toggles | `Attach reference photos to requests.` and `Display reasoning summaries in replies.` (their InfoHints stay) |
| Appearance → Dynamic color | `Use the system Material You palette.` / `Requires Android 12 or newer.` (InfoHint stays) |
| Appearance → Orientation | `Locks the dashboard viewer only.` (InfoHint stays) |
| ECU definitions → Unmapped channel warnings | `Flag channels missing from the active definition.` (InfoHint stays) |
| About | `Peer editor and author for LibreTune dashboard clusters. Never writes to the ECU.` (InfoHint stays; version line and Definition licences label stay) |

Keep dynamic/status text such as `Loading AI settings…`, fetch status/error cards,
`Fetching…`, diagnostics messages, and crash-report placeholders.

### 2. Frame rate control

- Slider range is `24..MAX` where `MAX` is the device display refresh rate rounded the
  same way as today and remains the default (`frameRateFps = null`). Stops above the
  device ceiling are hidden and duplicates collapse (on a 60 Hz panel `60` and `MAX` are
  one stop; on 144 Hz the top is `MAX` = 144).
- Snap stops: `24, 30, 50, 60, 90, 120, MAX` (filtered to `<= MAX`, distinct asc).
- No tick dots or stop markers: continuous Material 3 `Slider` (`steps = 0`), no labels
  under the track. Dragging snaps the thumb to the nearest listed stop; release writes
  that stop (top stop stores `null`). A manually entered non-stop value (e.g. `75`) keeps
  the thumb at its actual value until the next drag.
- Editable numeric text box beside/under the slider: shows the current whole number
  (`60` on 60 Hz, `144` on 144 Hz); no literal `MAX` text in the box. Reaching/typing the
  device ceiling stores `null` (MAX). Updates live while the slider moves.
- Text box commit: on IME Done or focus loss. Blank, non-numeric or out-of-range text
  reverts to the current value. Any whole number in `24..MAX` is valid (not only stops).
  Keyboard is numeric (`KeyboardType.Number`), single line, selectable/editable text; use
  48 dp touch targets and Material 3 styling.
- Update the Frame-rate InfoHint to describe the range, the stops, MAX = display refresh
  default, the 24 fps floor and manual entry.
- `Settings.frameRateFps` remains `Int?` (`null` = display MAX); no schema change.
  `SettingsStore`/`frameRateCeiling` tests updated/added; `host.js` already accepts any
  positive fps and needs no change.

### 3. AI authoring page (Settings subpage)

- The AI authoring section leaves the main Settings scroll. In Settings it becomes a
  compact tappable row/card with icon + `AI authoring` + InfoHint + secondary functional
  status (`OpenAI · gpt-5-mini`, `OpenAI-compatible · deepseek-chat`, or `Not configured`)
  + chevron. No descriptive caption.
- Tapping opens a full-screen **AI authoring** page with a Back arrow and title, matching
  the Settings → Definitions pattern. Back returns to Settings; system Back from the
  page does the same. Works from both hosts of `SettingsScreen` (shell Settings tab and
  dashboard chrome's Settings overlay), and landscape/portrait.
- The page holds provider chips (`OpenAI`, `Anthropic`, `Google`, `OpenAI-compatible`),
  Base URL, Model + dropdown, **Fetch models**, API key, capability toggles (Model accepts
  images, Show thinking), and existing InfoHints plus the new field InfoHints. Provider
  controls still save live through `onAuthoringConfig` (no Save button).
- Loading state (`authoringConfig == null`) and transient fetch status/error cards keep
  working.
- Base URL is visible and editable for **all four** providers:
  - Empty = that provider's default (OpenAI/Anthropic/Google); OpenAI-compatible requires
    a base URL as today.
  - Tapping a different provider chip by hand clears Base URL so the new provider uses
    its built-in default (or blank/required for OpenAI-compatible) — a manual switch
    must not keep a wrong-protocol base URL.
  - Picking a **Base URL catalogue** entry sets provider + base URL together.
  - Changing Base URL or provider clears previously fetched model suggestions.

### 4. Base URL catalogue (Fetch base URLs)

- New pure-JVM decoder helper (suggested `LlmBaseUrls` / `LlmCatalog` in `decoder/`,
  tested with fake `HttpTransport` and fixture JSON; no live network in tests).
- Source: `GET https://models.dev/api.json`. Parse provider entries keyed by id; each
  entry has `name`, optional `api` base URL and `npm` protocol marker. Hide entries with
  no `api` URL (25 of 330 at the 2026-12-21 snapshot); keep the 305 with a URL.
- Protocol mapping:
  - `@ai-sdk/anthropic` (8 entries) → provider `anthropic`. models.dev URLs end in `/v1`
    (e.g. `https://api.minimax.io/anthropic/v1`) while Gyatt's Anthropic adapter appends
    `/v1/messages` and `/v1/models`; strip the trailing `/v1` when filling (and make the
    Anthropic base handling tolerate a user typing `/v1` too if practical) so paths are
    not doubled.
  - `@ai-sdk/openai-compatible`, `@ai-sdk/openai`, `@openrouter/ai-sdk-provider`,
    `merge-gateway-ai-sdk-provider` (all other entries with `api`) → provider
    `compatible` with the URL as listed.
  - Picker rows show provider name, base URL and a protocol tag (Anthropic vs
    OpenAI-compatible); searchable by name/url/id.
- **Fetch base URLs** action on the AI authoring page (with Base URL): GETs the catalogue
  on `Dispatchers.IO` via `UrlConnectionTransport`; on success with entries opens a
  searchable Material dialog/bottom sheet (`LazyColumn`, search field); tapping a row
  fills Base URL, sets the mapped provider, clears cached fetched models and closes the
  picker. Base URL stays directly editable. Status/error card mirrors Fetch models
  (`Fetched N base URLs.`, empty/error message on the error card; scrub URLs/keys like
  `LlmModels`). No caching across process; fetching again refetches.
- Network permission already exists. Response is ~7 MB; parse defensively with
  `kotlinx.serialization` and skip malformed entries rather than crashing.
- Update the AI authoring InfoHint if needed so users know fetching pulls a public
  catalogue.

### 5. Reasoning effort in the AI chat composer

- Remove the reasoning-effort control from the AI authoring page (Settings). The stored
  field stays `LlmProviderConfig.reasoningEffort` (app-wide, persisted in
  `EncryptedAuthoringConfigStore` as today).
- Add a slim left-aligned chip row just above the composer pill in
  `AuthoringChatScreen.kt` (`Reasoning: Auto` style). Tapping opens a Material 3 menu of
  choices. Attach, text field and Send/Stop stay untouched; chip remains available in
  portrait, landscape and compact layouts (`authoringChatLayoutFor` compact mode included).
  It is usable while a reply streams; changes apply to the next send. It also appears in
  the standalone `AuthoringActivity` host via the same `AuthoringHost` screen.
- Options are provider-aware (values stored lowercase):
  - Auto (`""`) — always available; leaves provider default unset.
  - OpenAI: Auto, Minimal (`minimal`), Low (`low`), Medium (`medium`), High (`high`),
    XHigh (`xhigh`), Max (`max`).
  - Google: Auto, Minimal, Low, Medium, High, XHigh (no Max; decoder already accepts all
    these in `GOOGLE_THINKING_LEVELS`).
  - OpenAI-compatible: Auto, Minimal, Low, Medium, High, XHigh, Max (DeepSeek uses Max,
    OpenRouter XHigh; endpoints may vary).
  - Anthropic: Auto only; chip stays visible but disabled with a hint that Anthropic uses
    adaptive thinking without effort (decoder still ignores effort).
- Unsupported stored effort for the active provider displays and **sends** as Auto
  (no effort parameter) without erasing the stored value; switching to a provider that
  accepts it makes it visible again until the user picks a new choice. Ensure request
  construction does not fall back to the raw stored value when it is invalid for the
  active provider (current `effortFor` falls back to config effort; normalize effective
  effort per provider before/at build or pass an explicit override).
- **Show thinking** stays as the capability toggle on the AI authoring page. When it is
  off, the chat chip is visible but disabled with a hint that Show thinking is off; the
  stored selection is preserved and takes effect when turned back on. Providers already
  omit reasoning/effort when `supportsThinking` is false.
- Send path: pass the displayed normalized effort from `AuthoringChatScreen` through
  `AuthoringRunRequest` → `AuthoringRunManager.executeRun` → `AuthoringChat.StreamOptions`
  overrides (or equivalent) so a chip change immediately before Send is honored even if
  the async config save has not flushed yet. Keep `AuthoringChat.send` legacy path
  compatible.
- Update `AuthoringSettingsLogic` (`reasoningOptions` / `normalizeEffort`) into
  provider-aware helpers with pure tests; keep existing stored four values working.

### 6. Issue orchestration, branch, delivery

- Integration branch: `feature/ai-composer-compact` (contains local-only 0.20.0–0.21.1
  commits ahead of `origin/main`). Every agent works in its own `git worktree add` branch
  off the current integration tip with its own `local.properties`; the driving session
  verifies and fast-forward merges each branch, then runs gates on the merged tree.
- Three issues (triples: implementor, code reviewer, tester each; model
  `opencode-go/deepseek-v4.1-flash`). Issue 2 starts after Issue 1 merges (same Settings
  files); Issue 3 runs in parallel with Issue 1 (disjoint chat files). Claim with
  `gh issue edit <n> --add-assignee '@me'`, scope prompts "this issue ONLY: when done,
  comment, report, and stop."
- Gates: `$env:JAVA_HOME="$env:USERPROFILE\.gydash-tools\jdk-21"; ./gradlew.bat
  :decoder:test :app:testDebugUnitTest :app:assembleDebug --rerun-tasks --console=plain;
  node tools/verify-host.mjs` on the final merged tree.
- Delivery after merge and gates: bump `versionName` to `0.22.0` / `versionCode` to `79`
  in `app/build.gradle.kts`, commit `chore: version 0.22.0`, build debug APK, copy to
  `C:\Users\SPTuner\My Drive\Projects\Gyatt-O-Dash\Gyatt-O-Dash-0.22.0-debug.apk`, append
  its SHA-256 to `SHA256SUMS.txt`, update `INSTALL.md` (new build = the one to install,
  demote predecessor, add era blurb), verify checksum. Do not push or tag.

## Acceptance checklist

- Settings copy sweep: no remaining visible setting descriptions/captions/supporting
  lines in scope; every Info hint preserved and new field hints present; functional status
  strings intact; pure helper copy tests where practical (no Compose UI test dependency).
- Frame rate: pure tests for stops/ceiling filtering, snap-to-nearest-stop, text
  validation/clamping/MAX->null, non-stop thumb value; slider renders no steps/ticks;
  numeric box commits on Done/blur and reverts bad input; SettingsStore tests pass.
- AI authoring page: opens as subpage with Back from both Settings hosts; row shows
  provider · model or Not configured; Base URL visible for all providers; manual provider
  switch clears base URL; fields save live; fetch models still works and clears on base
  URL change.
- Base URL catalogue: decoder tests for models.dev parsing, protocol mapping, `/v1`
  stripping, malformed/missing-api entries, URL/key scrubbing, HTTP errors; UI searchable
  picker/testable pure logic; picking maps provider + URL and clears fetched models.
- Reasoning effort: chip above composer in all layouts; provider-aware options and
  normalization tests; disabled for Show thinking off and Anthropic (with hint); stored
  unsupported value displays/sends Auto while preserved; app-wide persistence works in
  shell and standalone Activity; next-send override honored; no reasoning control remains
  in AI authoring settings.
- Final merged tree: all gates green including `verify-host.mjs`; debug APK 0.22.0
  delivered to Drive with SHA-256 and `INSTALL.md` updated. No push.

## Code map (0.21.1 snapshot)

- Settings UI: `app/src/main/kotlin/dev/gyattodash/app/ui/SettingsEntry.kt`
  (`SettingsScreen` 137–165, AI card 325–685, FrameRateSlider 1171–1197,
  `SettingsCard` 1199–1234, `FRAME_RATE_MIN` 110–119, `displayRefreshRate` 1261–1277).
- Settings hosts: `MainActivity.kt` 1412–1443 (shell tab) and
  `DashboardScreen.kt` 2834–2867 (`DashboardSettingsHost` overlay); `onSettings` save
  wiring `MainActivity.kt` 152–157; `DashboardBack.kt` 88 `settingsOpen ->
  DashboardClose.CloseSettings`; `ShellLogic.kt` 104–105 tab Back.
- Settings store: `Settings.kt` (`Settings.frameRateFps: Int?`, `SettingsStore` JSON
  `settings.json`); tests in `app/src/test/kotlin/dev/gyattodash/app/SettingsStoreTest.kt`.
- Frame-rate runtime: `DashboardScreen.kt` 659–670 pushes `GyattHost.setFrameRate` to
  `host.js`; `host.js` `frameGate` 1326–1339, `setFrameRate` 1537–1547; host pins
  `tools/verify-host.mjs` 1720–1770 (no change needed for arbitrary positive fps).
- Authoring config/persistence: `AuthoringConfig.kt`,
  `EncryptedAuthoringConfigStore.kt` (`reasoning_effort` key), `AuthoringLogic.kt`
  `AuthoringSettingsLogic` 245–270.
- Provider layer: `decoder/src/main/kotlin/dev/gyattodash/decoder/LlmProviders.kt`
  (`LlmProviderConfig`, `LlmRequest.reasoningEffort`, `effortFor` 668–670,
  OpenAI Responses 795–803, compatible 1029–1031, Google `thinkingConfig` 1670–1680 and
  `GOOGLE_THINKING_LEVELS` 1757, Anthropic 1143–1475 ignores effort);
  `LlmModels.kt` (Fetch models pattern to mirror: `LlmModels.fetch` 83–140, parser
  161–203, scrub 154–159); tests `decoder/src/test/.../LlmProvidersTest.kt`,
  `LlmStreamingTest.kt`.
- Chat UI/run path: `AuthoringChatScreen.kt` (signature 137–170, top bar 1031–1091,
  composer 1232–1390, `send()` 859–900), `AuthoringRunManager.kt` (`AuthoringRunRequest`
  129–139, `executeRun` options 344–354), `AuthoringChat.kt` (`StreamOptions` 102–115,
  `sendStreaming` 189–243), `AuthoringHost.kt` 162–266, `AuthoringActivity.kt`,
  `AuthoringHome.kt`; tests `AuthoringLogicTest.kt`, `AuthoringRunManagerTest.kt`,
  `AuthoringChatStreamingTest.kt`, `OrientationLayoutTest.kt`.
- Settings subpage pattern: `DefinitionsFlow.kt` (overlay launched from `MainActivity`
  `definitionsOpen` state 1643–1661; `DashboardScreen` closes overlay then opens flow
  2856–2859). AI authoring page can be local state/BackHandler inside `SettingsScreen` or a
  shared overlay flow callable from both hosts; make system Back close the page first.

## Delivery record (0.22.0)

- Integration branch `feature/ai-composer-compact`, final source head `d7db26d`; version
  bump commit `3bc1791` (`versionName 0.22.0`, `versionCode 79`). No push or tag.
- Final merged-tree forced gates (driving session, `--rerun-tasks`): BUILD SUCCESSFUL
  (47 tasks), decoder 621 tests / app 760 tests, 0 failures/errors/skipped;
  `node tools/verify-host.mjs` all pins green.
- Debug APK delivered to
  `C:\Users\SPTuner\My Drive\Projects\Gyatt-O-Dash\Gyatt-O-Dash-0.22.0-debug.apk`
  (13,938,812 bytes, SHA-256
  `79D2F4CA8C0B110AF7262D8E95E6E0E0B891B1CDC0215C23EBE440E6FC3D0C84`), checksum line
  appended to `SHA256SUMS.txt`, `INSTALL.md` updated (0.22.0 is the one to install;
  0.21.1 demoted/superseded). Verified file exists and hash matches.

## Open questions

None — frontier empty after three grilling rounds (2026-12-21). The driving dev confirmed
shared understanding and approved opening #167–#169 with implementor/reviewer/tester
triples on `opencode-go/deepseek-v4.1-flash`; ADR 0011 requested and written. All three
issues implemented, reviewed, tested, merged and delivered in 0.22.0.
