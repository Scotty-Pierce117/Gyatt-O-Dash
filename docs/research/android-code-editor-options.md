# Android code-editor options for painter editing

Research for ticket [#33](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/33), 2026-12-12.
Feeds the gauge-code-editor decision: gauges are drawn by sandboxed painter code
(`ltgauge-draw/1`) that the app already executes, so the open question is **what
surface a phone user edits that code in, and how a bad painter is caught and shown**.

Everything below is checked against a primary source (project docs, release notes,
library source, or this repo). Where a claim is my inference it says so.

## 1. The constraints this repo already imposes

These are facts from the code, not preferences — any editor choice has to fit them.

- **The sandbox is JavaScript, validated by a bundled acorn parser.** `gauge-core`
  exports `validatePainterSource(source) → { ok, diagnostics: [{ message, line?, column? }] }`.
  It parses with acorn 8.19.0 (`ecmaVersion: "latest"`, `locations: true`), then walks
  the AST rejecting a fixed set of globals (`eval`, `Function`, `fetch`, `Worker`,
  `globalThis`, `document`, `setTimeout`, `URL`, …), the members `constructor`,
  `__proto__`, `prototype`, `import()` and `with`. Budgets: 65536 bytes of source,
  2000 ops/frame, 250 ms/render, 100 ms/frame.
  (`app/src/main/assets/gauge-core.js`: `validatePainterSource`, `FORBIDDEN_GLOBALS`,
  `FORBIDDEN_MEMBERS`, `MAX_RENDERER_SOURCE_BYTES`, and the `PAINTER_API_REFERENCE`
  string.)
- **Diagnostics are line/column, not offsets.** The acorn path reports
  `line` + 1-based `column`; the `PAINTER_API_REFERENCE` text ships inside the bundle
  already, so an editor can show the real API reference without a second copy.
- **A painter is a classic script defining `drawStatic(ctx)` and/or `drawDynamic(ctx)`**,
  drawing through a canvas-shaped one-way sink (no queries, no `measureText`), and there
  is no `import`/`export`. That matters for editor features: no module resolution, no
  types, one flat file. (`PAINTER_API_REFERENCE`.)
- **The only JS runtime on the phone is the render WebView.** The app renders with
  `gauge-core` under `WebViewAssetLoader` (`https://appassets.androidplatform.net`),
  one canvas per instance, with a `@JavascriptInterface` bridge
  (`app/src/main/kotlin/dev/gyattodash/app/ui/GaugeSurface.kt`, ADR 0001). There is no
  Kotlin JS engine in `decoder/`: validation on the phone means "run acorn in the
  WebView" (or ship a second validator).
- **The host validates before it compiles, and reports only the first message.**
  `host.js:376` `createSandboxRunner` calls `GaugeCore.validatePainterSource`, and on
  failure `report('error', 'painter rejected: ' + first.message)` then throws, so
  `GaugeHost` falls back to the built-in renderer with `sandboxError` set. Runtime
  throws are caught per frame (`report('error', 'painter: ' + e.message)`) and resolve
  to zero ops — the gauge draws blank that frame.
  So today: **a bad painter is caught, but the user sees one unlabelled string and a
  gauge that quietly became a different gauge.** Nothing maps a diagnostic back to a
  line of the source the user looks at.
- **App build facts**: app `minSdk 26`, `compileSdk 35`, Compose BOM `2024.10.01`
  (`app/build.gradle.kts`); GPL-2.0-only.

## 2. Code-editor views

### 2.1 sora-editor — still the only mature option on Android

Primary sources: the library repo, its docs, its source tree.

- Latest release **0.24.7, 2026-10-17**; prior releases 0.24.6 (2026-06-10), 0.24.5
  (2026-03-17), 0.24.4 (2026-01-17). Actively maintained, not abandoned.
  (GitHub releases API for `Rosemoe/sora-editor`.)
- **LGPL-2.1**, ★1.5k, 241 forks. Features listed in the README: incremental syntax
  highlight, auto-completion with TextMate snippets, auto-indent, code-block lines,
  scale text, undo/redo, search/replace, word wrap, non-printable chars **diagnostic
  markers**, text magnifier, sticky scroll, bracket matching, event system, TextMate and
  TreeSitter support.
- **Not Compose-native.** The official guide's Compose integration is `AndroidView`
  wrapping `CodeEditor` (a `View`), with a `CodeEditorState` holder and
  `LaunchedEffect` to push text in; it explicitly says `CodeEditor` is the only widget
  that needs `AndroidView` and warns to use `Modifier.weight(1f)` rather than
  `fillMaxSize()` when other composables sit below it.
  (`project-sora.github.io/sora-editor-docs/guide/code-editor-in-compose`.)
- **Real diagnostics plumbing**, which is exactly what a painter editor needs:
  `io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion(startIndex, endIndex,
  severity, id, detail)` with severities `TYPO / WARNING / ERROR`, plus
  `DiagnosticProvider`, `DiagnosticsContainer`, `EditorDiagnosticTooltipWindow`,
  `DefaultDiagnosticTooltipLayout`. Note the API is **character offsets**, so the app's
  line/column diagnostics need an offset conversion (or the validator should also emit
  `pos`).
- **Phone-first affordances ship in the library**: `SymbolInputView` (a symbol/tab bar
  for soft keyboards), `KeyboardUtils`, `SymbolPairMatch`, text magnifier, scale text.
  That is the answer the library gives to "no Tab key on a touch keyboard".
- **minSdk 23**, targetSdk/compileSdk 37 (`build-logic/.../Versions.kt`). Compatible
  with the app's minSdk 26. *Inference, to check at integration time:* the app's
  `compileSdk 35` is below the library's 37, and AGP enforces the newer `compileSdk`
  when an AAR declares one, so adopting it probably means bumping the app's
  `compileSdk`/AGP.
- **Who ships it**: both of the credible open-source Android editors are Compose shells
  around it. `massivemadness/Squircle-CE` (Apache-2.0, ★1.9k) depends on
  `io.github.rosemoe:editor` + `io.github.rosemoe:language-textmate` 0.24.3.
  `Visual-Code-Space/Visual-Code-Space` (GPL-3.0, ★707) depends on
  `io.github.Rosemoe.sora-editor:editor`, `editor-lsp`, `language-textmate`,
  `language-treesitter` 0.23.5 with VSCode TextMate grammars on the device.
  `AndroidCSOfficial/android-code-studio` (★1.5k) reports updating to a fork
  `0.24.7-acs` in its release notes — i.e. "successors" in the wild are forks, not
  replacements.

### 2.2 Compose-native options — real, but young

| Library | What it is | State (2026-12) | Fit for a painter editor |
|---|---|---|---|
| `numq/kortex` (Apache-2.0, ★10) | Compose Multiplatform editor on a Skia canvas with a rope buffer; `KortexCodeEditor`, folding, multi-cursor, completion, and a `DiagnosticsProvider` that returns `CodeIssue.Error(range = TextRange(TextPosition(line, column), …), message, source, code)` rendered as squiggles | 1.1.0 on Maven Central, Android API 24+, single author, last push 2026-10-25 | Closest thing to a native IDE editor, and its diagnostics are **line/column** — a direct match for `validatePainterSource`. But: no JS grammar (you implement `TokenProvider` yourself), the documented keymap is desktop-only (`Ctrl+D`, `Alt+Click`, `Tab`), and I found **no evidence of soft-keyboard/IME handling or of an app shipping it**. |
| `markusressel/KodeEditor` (MIT, ★94) | Compose code editor with syntax highlighting and pinch-to-zoom | last push 2026-12-09 | Small, alive; read its source before trusting highlight quality. |
| `AmrDeveloper/CodeView` (MIT, ★417) | Custom-View editor: configurable language, themes, autocomplete, snippets, "errors and warns with different colors" | last push **2023-12-30** | Stale; not Compose. |
| `massivemadness/EditorKit` (Apache-2.0, ★84) | Predecessor of Squircle's editor stack, multi-language parser/styler | last push 2025-02-19 | Superseded by sora-editor in its own author's app. |
| `hossain-khan/android-compose-highlight` (MIT) | Compose text field + **highlight.js in a hidden WebView**, tokens converted to `AnnotatedString`; ships `SyntaxHighlightedTextEditor` (debounced), 190+ languages, 0.41.1 on Maven Central; cold start 120–180 ms, warm 8–20 ms per its README | active; used in a Play Store app | Cheapest route to good JS colouring on a plain Compose field, at the cost of a hidden WebView doing the tokenising and no diagnostics/gutter. |
| `re-ovo/bettertext` | Kotlin port of highlight.js 11.11.1 for Compose | active | Read-only/streaming text; not an editor. |

The honest summary: **there is no Compose-native editor with the maturity, grammar
ecosystem and on-phone ergonomics of sora-editor.** Compose-native means building the
editor, or adopting a young library and owing it.

### 2.3 WebView editors

- **CodeMirror 6** (MIT): `@codemirror/lang-javascript` provides `javascriptLanguage`
  (a `LRLanguage` over the **Lezer** JS parser with highlighting + indentation),
  snippets, local-variable completion, and an `esLint` bridge; `@codemirror/lint` adds
  the diagnostic layer (ranges + severity + gutter). The `lang-javascript` repo has moved
  to `code.haverbeke.berlin` — it is actively developed. CodeMirror is designed for
  browsers, so it inherits the platform's IME/touch behaviour rather than fighting it.
- **Monaco** is out: its own README FAQ answers "Is the editor supported in mobile
  browsers or mobile web app frameworks?" with **"No."**, and it needs web workers —
  relevant because this repo already learned that `file://` blocks workers and modules
  (ADR 0001), while `WebViewAssetLoader` origins do not.
- **Architectural fit is unusually good here**: the app already runs `gauge-core` in a
  WebView behind an asset loader. A CodeMirror editor in that same page could call
  `GaugeCore.validatePainterSource` **in-process**, turn `{line, column}` straight into
  CodeMirror diagnostics via `@codemirror/lint`, and use Lezer for highlighting — no
  Kotlin/JS bridge, no second JS engine, no TextMate grammars, no new native dependency.
  Cost: an editor that is not Compose (nested WebView inside the Compose tree), bridge
  plumbing for text in/out, and a WebView cold start.

## 3. Syntax highlighting for JavaScript

Three viable routes, ordered by cost for this app:

1. **Lezer via CodeMirror** — the JS grammar is maintained by the CodeMirror project,
   no grammar files to ship, no regex-engine mismatch. (Chosen path if the editor lives
   in the WebView.)
2. **TextMate grammar via sora-editor's `language-textmate` (tm4e)** — highest fidelity
   (VSCode's own `javascript.tmLanguage.json`), but the module README is explicit: sora
   does **not** maintain a bundle of grammars or themes; you fetch them from TextMate /
   VSCode, and "we don't guarantee that all language bundles can be correctly analyzed,
   due to regex library difference — include `oniguruma-native` to use the same regex
   library as VSCode". So: JS grammar JSON + `oniguruma-native` per ABI = APK size and
   native build surface.
3. **highlight.js in a hidden WebView** (compose-highlight) — trivial to adopt, 190+
   languages, but read-only colouring on a `TextField`; no gutter, no folding, no
   diagnostics.

## 4. IME and gesture ergonomics — what actually breaks on a phone

The load-bearing fact, from Android's own docs:

> "When handling keyboard events with the `KeyEvent` class and related APIs, expect that
> the keyboard events are coming only from a hardware keyboard. **Never rely on receiving
> key events for any key on a soft input method** (an on-screen keyboard)."
> — developer.android.com, *Handle keyboard input*

Consequences for a painter editor:

- **Tab, Escape, arrows, Ctrl/Alt chords do not arrive from the on-screen keyboard.**
  Indentation, comment toggling and block selection must therefore be **on-screen
  affordances**, not keybindings. This is why sora-editor ships `SymbolInputView` and why
  Kustom's formula editor puts functions in a picker.
- **The soft keyboard is a "best-effort" hint, not a contract.** Compose's
  `KeyboardOptions` docs say soft keyboards "make best-effort attempts to comply … Key
  layouts and flag behaviours are ultimately determined by the active IME". The only
  levers are `KeyboardType.Ascii` (or `Text`), `capitalization = None` and
  `autoCorrectEnabled = false` (added 1.7.0; the old `autoCorrect` is deprecated) — and
  for a WebView/CodeMirror editor the equivalent is `autocapitalize="off"`,
  `autocorrect="off"`, `spellcheck="false"`, `inputmode="text"`.
- **Hardware keyboard detection is real but is not the common case**: tablets, Chromebooks
  and OTG keyboards send `KeyEvent`s, so Tab-indent and Tab-escape can be offered
  conditionally on `onKeyEvent`/`onPreviewKeyEvent`, but they must not be the only path.
- **Touch text editing needs the magnifier and long-press actions** that a phone user
  expects (Android's `Magnifier`; Compose's text toolbar). A custom canvas editor
  (kortex) has to reimplement these; sora-editor already has a magnifier and a text
  action window.
- **Screen reality**: a phone in landscape fits ~20–25 columns of 12 sp monospace
  (inference from the app's own landscape gauge dashboards). That argues for short
  painters, a symbol bar, and reading the source in a full-screen editor rather than a
  dialog — but it also argues that **the phone is a fine surface for touching up a
  painter, and a bad surface for authoring one**.

## 5. Precedents: how shipped apps surface script errors

- **Kustom (KWGT/KLWP/KLCH)** — its formula language is the closest analogue to
  `ltgauge-draw/1` (a sandboxed, single-expression/user-function script attached to a
  visual element). The docs state the design directly: "Kustom employs simple functions
  to display text or information in text form, visible in the formula editor. **Mistakes
  in basic stuff are flagged, and a text preview is always provided.**"
  Failures at runtime are not swallowed: users see literal `err: <exception>` text (e.g.
  `err: java.io.IOException: unable to read file …`) reported on Kustom's own forum, and
  the formula editor renders error text in red (a forum request to change "the unreadable
  red #933938 … in the kode editor" confirms the colouring exists).
  Kustom also documents that editing complex Kode is **delegated**: since 3.08 an
  `org.kustom.intent.action.EDIT_KODE` intent lets an external editor app take over, with
  the current Kode passed in `org.kustom.extra.KODE` and the result returned as
  `org.kustom.KODE`. Two lessons: *validate in the editor with a visible preview*, and
  *it is legitimate for the phone editor to be the simple one*.
- **Tasker** — `JavaScriptlet` runs user JS inline in a task with Tasker's functions
  available; the userguide documents scoping, lifetimes, libraries and a per-action
  timeout, and tells users to disable Auto Exit for async code. It does **not** document
  diagnostic display, and I found no first-party statement about error surfacing, so I am
  not claiming one — only that a mature automation app ships a plain-text JS box with a
  timeout and no IDE pretensions.
- **Editors that ship sora-editor** (Squircle CE, Visual Code Space, Android Code Studio)
  are the existence proof that an Android View editor inside a Compose app is normal and
  shippable; Visual Code Space/Android Code Studio additionally wire LSP diagnostics into
  it, which is the same shape as painter diagnostics (ranges + severity + message).
- **Kortex** demonstrates the Compose-native alternative's error surface: `CodeIssue.Error`
  carrying a `TextRange` in line/column plus a message, drawn as a squiggle.

## 6. What this means for the decision

The survey supports three coherent options, and the ticket's question can be answered
without picking one:

**A. sora-editor in `AndroidView`, JS via TextMate + oniguruma-native.**
Mature, proven in Compose shells, has diagnostics (offset-based) and a symbol bar for
soft keyboards. Cost: an LGPL native-ish dependency, grammar files, oniguruma per ABI,
a likely `compileSdk` bump, and a second JS toolchain to keep in step with the bundle
the sandbox actually runs.

**B. CodeMirror 6 in the WebView that already runs `gauge-core`.**
The validator, the API reference and the draw-op sandbox are already in that page:
`validatePainterSource` can drive `@codemirror/lint` directly, Lezer gives free JS
highlighting, and the editor is MIT with no new Android dependency. Cost: a WebView
editor inside Compose (focus/IME handoff, text bridge), and no Compose-native look.

**C. A plain Compose field with good colouring (compose-highlight or hand-rolled) and
diagnostics rendered as a list under the field.**
Cheapest by far; no gutter, no folding, no squiggles. Adequate **only** if the phone
surface is a "touch-up + explain the error" editor and the desktop stays the real
authoring surface.

Independently of A/B/C, the error-surfacing half of the decision has one clear
requirement the repo does not meet today: **a rejected painter must show every
diagnostic with its line/column (not just `diagnostics[0]`), keep the previous painter
rendering instead of blanking the gauge, and offer the `PAINTER_API_REFERENCE` text
beside the source.** The current per-frame `report('error', …)` in `host.js` also needs
to be rate-limited, because a painter that throws every frame floods the bridge.

Two smaller findings worth carrying into the decision:

- The 65536-byte source budget, 2000 ops/frame and 250 ms/frame limits are the natural
  content of an editor status line ("412 lines · 8.1 KB / 64 KB").
- `PAINTER_API_REFERENCE` already lives in the shipped bundle, so the reference pane
  costs nothing to build in any option.

## Sources

- `app/src/main/assets/gauge-core.js` — `validatePainterSource`, `FORBIDDEN_GLOBALS`,
  `FORBIDDEN_MEMBERS`, `MAX_RENDERER_SOURCE_BYTES`, `PAINTER_API_REFERENCE`,
  `SandboxedRenderer`, `RENDER_TIMEOUT_MS`, acorn 8.19.0.
- `app/src/main/assets/host.js:367-417` — `createSandboxRunner`, validation-before-compile,
  `report('error', …)` surface, blank-frame behaviour.
- `app/src/main/kotlin/dev/gyattodash/app/ui/GaugeSurface.kt`; `docs/adr/0001-render-with-gauge-core-in-a-webview.md` —
  WebView + `WebViewAssetLoader` + bridge; `file://` blocks workers.
- sora-editor: <https://github.com/Rosemoe/sora-editor> (README, LGPL-2.1);
  releases <https://api.github.com/repos/Rosemoe/sora-editor/releases>;
  `build-logic/convention/src/main/kotlin/Versions.kt` (0.24.7, minSdk 23, compileSdk 37);
  `editor/.../lang/diagnostic/DiagnosticRegion.java`; `editor/.../widget/SymbolInputView.java`;
  Compose guide <https://project-sora.github.io/sora-editor-docs/guide/code-editor-in-compose>;
  TextMate module <https://github.com/Rosemoe/sora-editor/blob/main/language-textmate/README.md>.
- Shipping Compose apps around sora-editor: `massivemadness/Squircle-CE`
  (`gradle/libs.versions.toml`), `Visual-Code-Space/Visual-Code-Space`
  (`gradle/libs.versions.toml`), `AndroidCSOfficial/android-code-studio` release notes.
- Compose-native: `numq/kortex` README (license, diagnostics API, keymap, platforms);
  `markusressel/KodeEditor`; `AmrDeveloper/CodeView`; `massivemadness/EditorKit`;
  `hossain-khan/android-compose-highlight` README (hidden WebView + highlight.js,
  timings); `re-ovo/bettertext`.
- CodeMirror: <https://github.com/codemirror/lang-javascript> (`javascriptLanguage`,
  Lezer, `esLint`, `@codemirror/lint`); Monaco FAQ
  <https://github.com/microsoft/monaco-editor> ("supported in mobile browsers? No.").
- IME: <https://developer.android.com/develop/ui/views/touch-and-input/keyboard-input/commands>
  (hardware-only `KeyEvent`); Compose `KeyboardOptions`
  <https://developer.android.com/reference/kotlin/androidx/compose/foundation/text/KeyboardOptions>
  (`autoCorrectEnabled`, `KeyboardType.Ascii`, "best-effort" IME contract).
- Kustom: <https://docs.kustom.rocks/docs/reference/functions/> ("Mistakes in basic stuff
  are flagged, and a text preview is always provided");
  <https://docs.kustom.rocks/docs/developers/implement_kode_editor/> (`EDIT_KODE` intent);
  forum reports of `err: <exception>` rendering and red error text.
- Tasker JavaScript: <https://tasker.joaoapps.com/userguide/en/javascript.html>.
