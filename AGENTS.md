# AGENTS.md — mandatory project rules

## Mission

Maintain a thin visual patch over official SmartTube. Do not independently maintain or redesign SmartTube functionality. Read DESIGN_SPEC.md, IMPLEMENTATION_PLAN.md and SmartTube_UI_Modernization_Audit.md before work. User instructions override proposals; if documents conflict, choose the more restrictive interpretation and ask.

## Hard boundaries

- Never change playback engine, codecs, buffering, streaming, seeking calculations, audio, subtitles, AFR, authentication, account state, networking/API, search logic, subscriptions, history, playlists, SponsorBlock, DeArrow, data storage, performance logic, settings definitions/defaults or preference keys.
- Never change remote mappings, existing callbacks, long-press behavior, focus graph, accessibility actions, enabled/disabled semantics, visibility conditions, navigation order or access paths without explicit approval of a narrowly scoped exception.
- Preserve every existing feature, label, option, theme, localization, view ID and binding. Do not add features or remove controls. No hardcoded Haven palette, new theme selector or forced density.
- No Compose migration, WebView UI replacement, dependency upgrades, library replacement, broad refactors, formatting sweeps, unrelated bug fixes or copied functional patches from other forks.
- Never modify SharedModules, MediaServiceCore, bundled ExoPlayer or other dependencies for appearance. Bundled Leanback changes require explicit file/method approval if app-level overrides fail.
- No application ID, signing, updater, versioning or distribution changes without separate approval. Never commit secrets, keystores, account images or personal screenshots.

## Authorized design vs implementation

Approved design direction is documented in DESIGN_SPEC.md. It does not authorize unrestricted implementation. Playback source investigation is complete for the inspected snapshot. Grouping and overflow still require exact mapping/access-path approval and stable-source revalidation. Existing split-view settings already work; style them without changing their mechanism. Compact settings geometry must preserve navigation and scale. If a design cannot be implemented without behavior changes, stop that portion and explain alternatives; continue independent approved work only if authorized.

## Work procedure

1. Identify exact official stable source commit and pinned submodules; verify clean tree and build baseline. Do not use master as a substitute for stable without approval.
2. State phase, candidate files, intended visual changes, protected behavior and tests. Get approval for any scope expansion.
3. Prefer new app-level drawables/styles; then minimal existing XML style attributes; then narrowly scoped Java styling assignments only if necessary. Preserve IDs, view types, layout contracts, focus attributes, listener wiring and lifecycle.
4. Keep one focused patch/commit per approved component. Avoid unrelated changes. Never reset or overwrite user work. Do not push, publish or release without explicit permission.
5. Compare custom diff against corresponding upstream commit, not prior custom release. Check protected paths, XML semantics, Java method changes, dependencies, resources and submodule pointers. Fail closed on unexpected changes.
6. Build using pinned existing Gradle/SDK/NDK configuration. Record commands, versions, output and failures. Never claim tests ran when they did not.
7. Report changed files, visual changes, protected-behavior evidence, tests, unresolved risks and rollback instructions. Ask before proceeding through an unresolved gate.

## Upstream updates

Use official stable release as base. Fetch exact source and submodules, reapply visual patches, stop on conflicts, rerun checks/build/regression and require review before release. Never auto-resolve conflicts in functional code. Official updater may offer an incompatible official APK; do not change or use it for custom updates until packaging strategy is approved. Preserve upstream license and notices.

## Definition of done

Approved appearance, no unauthorized semantic changes, baseline and custom builds verified, regression matrix passed on target TV, all enabled controls reachable, all themes and scale options respected, no material performance regression. If device testing is unavailable, label the phase unverified rather than complete.

## Playback-specific enforcement (2026-12-25)

- Keep VideoPlayerGlue action creation, original primary/secondary adapters, action IDs, object identity, ordering for key lookup, state invalidation, short/long dispatch and key handling intact. Do not move actions out of authoritative adapters. Preserve multi-action state and bound-action invalidation.
- Group only presentation views. Any new overflow affordance, focus graph or additional navigation step requires explicit approval. Do not use the inactive MoreActions presenter as if it were active. Preserve shared row focus preference and focus recovery.
- Protect BasePlayerController.fitVideoIntoDialog(), mFitVideoStart/mFitVideoFinish, HQDialogController, PlayerUIController, CommentsController and AppDialogPresenter lifecycle. No edits to resize calculations, zoom, gravity, callbacks, opt-out or settings categories. Do not force video resizing or add a renderer.
- Existing playback settings action is the settings entry point; preserve its enabled preference. Never replace captions/speed long-press fallback or chat behavior.
- Source findings are not runtime proof. Revalidate against selected stable commit, then test all controls and dialog transitions on Sony TV. If exact navigation preservation conflicts with approved visual layout, stop that component and request a narrow exception.