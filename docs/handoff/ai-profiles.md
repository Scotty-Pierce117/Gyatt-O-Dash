# Handoff — AI profiles, connection test and setup prompt

> **Status (2026-12-21): grilling in progress.** Decisions below are settled; open
> questions follow until the remaining round closes. Base: `feature/ai-composer-compact`
> at 0.22.0 (versionCode 79); delivery bumps to 0.23.0 (versionCode 80). No push or tag.

## Settled decisions

### AI profiles

- An **AI profile** is one saved **authoring provider** setup: editable unique name plus
  provider, Base URL, Model, API key and the capability toggles (Model accepts images,
  Show thinking). Reasoning effort is NOT part of a profile; it stays the app-wide chat
  chip and is preserved when switching profiles.
- Existing single config migrates into the first active profile (auto-suggested name:
  `Provider · model` when a model is set, else `Profile 1`; API key preserved).
- Profile names: trimmed, non-blank, max 64 chars, case-insensitively unique; auto-suggestion
  `Provider · model` when a model is set else `Profile N`; collisions append ` 2`, ` 3`, …;
  rename rejects blank/duplicate with an inline error. Dropdown rows show the profile name
  with a provider · model subtitle.
- Editing stays live on the active profile (no dirty state/Save button). The AI authoring
  page profile row has:
  - a profile **dropdown** with a checkmark on the active profile; selecting switches
    active profile immediately and persists it;
  - an adjacent **overflow** with **Save as new profile…** (dialog prefilled with an
    editable auto-suggested name; copies active provider/base URL/model/API key/capability
    toggles into a new profile and switches to it), **Rename…** (name dialog) and
    **Delete** (confirmation; last profile cannot be deleted; deleting the active profile
    selects the next remaining profile). No blank-profile starter.
- Profile dropdown lives at the top of the Settings → **AI authoring page**.
- On the **AI screen** and chat top bar, the existing MoreVert overflow ("Authoring
  actions") gains a **Profile** section at the top on both Author home and chat: profile
  rows with a checkmark on the active profile (scrollable if many), tapping switches the
  active profile immediately and closes the menu; a divider then the existing Save skill
  to Files… / Share skill… / Paste dashboard JSON… items. Shared by the shell AI screen
  and standalone `AuthoringActivity`.
- The Settings compact **AI authoring** row shows `Profile · Provider · model` (e.g.
  `Work · OpenAI · gpt-5-mini`), blank model `Profile · Not configured`, and the loading
  state while config loads.

### Connection test

- A compact **Test** button sits beside the profile row (wrapping responsively with
  dropdown/overflow), always visible on opening the AI authoring page. Label `Test`.
  Inline status card directly below: `Testing…`, success
  `Connected — <provider> · <model> replied in <N> ms.`, failure with scrubbed provider
  error on an error surface.
- Probe semantics: send a minimal prompt (e.g. `Reply with OK.`) through the same
  streaming provider path authoring uses (`LlmProvider.stream`), with
  `reasoningEnabled = false` and a tiny max-token budget, using the on-screen active
  profile values (captured at click). Success requires the stream to complete with a
  non-blank reply; consumes a few tokens. Never touches conversations/history or stores
  the probe result as a profile; errors scrub API keys/URLs. Button disabled while testing;
  result clears on profile switch or field change and late results are ignored (token
  guard).

### No-profile setup prompt

- **Readiness**: a profile is usable when it satisfies the same requirements AI chat
  already enforces: model non-blank; API key non-blank for hosted OpenAI, Anthropic and
  Google; Base URL non-blank for OpenAI-compatible (API key optional for local
  OpenAI-compatible endpoints). Capability toggles do not affect readiness.
- **Any profile usable rule**: at every gated AI entry point, if at least one saved
  profile is usable, open normally and — when the active profile is not usable —
  automatically switch the active profile (and persist it) to the first usable profile
  in creation order. The setup prompt appears only when **no** saved profile is usable.
- **Gated entry points**: all AI entry points — the Dashboards home top-bar AI icon
  (shell AI screen) and standalone `AuthoringActivity` launches (palette **Revise with
  AI…**, gauge editor **Edit with AI**).
- **Prompt**: Material 3 AlertDialog titled `AI authoring isn't set up`, short body
  pointing to Settings → AI authoring, primary **Open AI authoring**, secondary
  **Not now** (outside tap/Back also dismiss). On the main screen, Open AI authoring
  switches to the Settings tab with the AI authoring page already open (Back returns to
  Settings, then Dashboards home); the AI tab is not opened and Not now stays on
  Dashboards home.
- **Standalone AuthoringActivity** (palette Revise with AI…, gauge editor Edit with AI):
  when no profile is usable, the same prompt appears; Open AI authoring starts
  `MainActivity` on Settings → AI authoring (CLEAR_TOP/SINGLE_TOP intent extra like
  `definitionsIntent`) and closes the standalone `AuthoringActivity` (cancelled result to
  the palette/gauge editor); Not now/Back also closes it and returns to the caller. If
  any profile is usable, the first usable profile is auto-selected when needed and
  authoring opens normally.

### Process, branch, delivery

- Two issues with implementor / code reviewer / tester triples on
  `opencode-go/deepseek-v4.1-flash` (#170 profiles/test/Settings page; #171 AI screen
  switcher/setup prompt). #171 starts after #170 merges (depends on profile state/store).
- Continue on `feature/ai-composer-compact`; after merged-tree gates bump `0.23.0`
  (`versionCode 80`), build debug APK and deliver to Drive with SHA-256 + `INSTALL.md`
  update; no push/tag.

## Code map (0.22.0 snapshot)

- Config/model: `app/src/main/kotlin/dev/gyattodash/app/AuthoringConfig.kt`
  (`AuthoringConfigStore`, `rememberAuthoringConfig`), `EncryptedAuthoringConfigStore.kt`
  (plain prefs `authoring_config` + encrypted `authoring_secrets` single `api_key`),
  `AuthoringChat.kt` (`providerFor` hosted-key/model/base checks 266–285),
  `AuthoringLogic.kt` `AuthoringSettingsLogic` (provider labels, summary, fetch/chip
  helpers).
- Settings UI: `ui/SettingsEntry.kt` (`SettingsScreen` hosts `aiAuthoringOpen`
  rememberSaveable ~line 200; compact AI row ~330–350; `AiAuthoringPage` 802–882;
  `AuthoringProviderControls` 886–1153; `BaseUrlPickerSheet` 1158+; `ModelFetchState` in
  `AuthoringLogic.kt`).
- Hosts: `MainActivity.kt` (`rememberAuthoringConfig` 134; `App` passes
  `authoringConfig`/`onAuthoringConfig` to `LibraryScreen`/`AuthoringHost`/`SettingsScreen`/
  `DashboardScreen`/`StagedPreviewHost`; intents `pasteIntent`, `openDashboardIntent`,
  `definitionsIntent` 184–208; `openDefinitionsRequest` `onNewIntent` pattern 91–107,
  167–181; `onOpenAi` 1257–1262; `onOpenSettings` 1263); `DashboardScreen.kt`
  `DashboardSettingsHost` 2834–2867; `AuthoringHost.kt`; `AuthoringActivity.kt`
  (standalone wrapper, config binding 68/96/154, `onOpenDefinitions` 229–239, companion
  intent 254–291).
- AI entry points: `LibraryScreen.kt` top-bar AI icon 286–291 (`onOpenAi`); palette
  `ui/PaletteWindow.kt` 333–348 (`Revise with AI…`); gauge editor
  `ui/GaugeEditorSurface.kt` 285–300 (`launchEditWithAi`).
- AI screen menus: `ShellLogic.kt` `AuthoringTabModel` 251–255 / `AuthoringMenuAction`;
  `AuthoringHome.kt` 433–489; `AuthoringChatScreen.kt` 1031–1091; `AuthoringHost.kt`
  route 162–266; `AuthoringChatScreen.kt` composer reasoning chip uses
  `reasoningChipState(authoringConfig)` and `onAuthoringConfig`.
- Tests: `app/src/test/.../AuthoringLogicTest.kt`, `AuthoringChatTest.kt`,
  `AuthoringChatStreamingTest.kt`, `AuthoringRunManagerTest.kt`,
  `EncryptedAuthoringConfigStore` untested (Android Keystore; keep pure logic in app JVM
  tests), `decoder/src/test/.../LlmStreamingTest.kt`/`LlmProvidersTest.kt` for provider
  wire paths, `tools/verify-host.mjs` for host.

## Issue map

- **Issue 1 (#170)** — AI profiles store/migration + AI authoring page profile row
  (dropdown, Save as new/Rename/Delete, Test button and streaming probe) + Settings row
  summary. No blockers.
- **Issue 2 (#171)** — AI screen/chat Authoring actions profile section + all-entry-point
  setup prompt/first-usable auto-select + redirect to Settings → AI authoring + config
  sync between standalone and main. Blocked by #170.

## Open questions

None — frontier empty after four grilling rounds (2026-12-21). Driving dev confirmed
shared understanding and approved opening #170/#171 with triples on
`opencode-go/deepseek-v4.1-flash`, current-branch integration and 0.23.0 APK delivery
(no push).
