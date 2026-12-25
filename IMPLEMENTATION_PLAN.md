# SmartTube UI modernization — Implementation plan

Date: 2026-12-25 | Status: planning only. No repository changes or APK builds performed.

## 0. Inputs and precedence

Read AGENTS.md first, then DESIGN_SPEC.md, approved HTML prototypes and technical audit. Audit is a historical snapshot, not a single immutable source revision. Reverify paths and resource precedence on selected stable source. User approval is required before implementation and separately for any navigation or packaging exception.

## 1. Baseline and patch architecture

- Identify official stable release and corresponding source SHA; record release tag, commit, submodule SHAs, toolchain and ABI. Do not assume master version 33.02 from audit is stable.
- Clone with exact submodules. Ensure `settings.gradle` does not resolve unintended sibling SharedModules/MediaServiceCore directories. Inspect existing Gradle wrapper, signing and flavors; no upgrades.
- Build unmodified baseline with existing toolchain; record lint/build results and target TV behavior. Capture screenshots and timings for comparison. Do not uninstall existing app or risk user data.
- Establish small visual patch series against upstream. New app resources preferred; keep custom changes isolated and reviewable. No CI automation that publishes without approval.

## 2. File-level candidate map

Paths below are candidates, not blanket permission. `R` means restricted styling only; `G` means gated investigation. Resolve exact paths against pinned source.

| Phase | Candidate paths/classes | Boundary |
|---|---|---|
| Shared tokens | `smarttubetv/src/main/res/values/{styles,colors,dimens}.xml`, new app drawables and API-qualified overrides | R: preserve theme mappings, existing settings and effective density |
| Cards | `lb_image_card_view*.xml`, `lb_video_card_view.xml`, `channel_card.xml`, `settings_card.xml`, `text_badge_image_view*.xml`, `VideoCardPresenter`, `ComplexImageCardView`, `ComplexImageView`, `CardProgressBar` | R: backgrounds/borders/text only; preserve previews, bind/unbind, badges, selection and sizing logic |
| Sidebar | `icon_header_item.xml`, `IconHeaderItemPresenter`, `BrowseFragment`, `ExtendedHeadersSupportFragment` | R: visual assignments only; no long-press, key or header transition changes |
| Header/search | `lb_title_view.xml`, RTL counterpart, `lb_search_bar.xml`, `search_field.xml`, `NavigateTitleView`, `SearchSupportFragment`, `ChannelHeaderPresenter` | R: preserve all orbs, IDs, focus, voice, IME and visibility |
| Settings | `settings_card.xml`, `fragment_app_settings.xml`, `leanback_preference*.xml`, `dialog_list_preference_item_multi.xml`, `preference_widget_checkbox.xml`, `AppDialogFragment`, `AppPreferenceManager`, `ViewUtil` | R: compact tiles and minor panel styling; preserve category routing and input semantics |
| Channels | `channel_card.xml`, `channel_header.xml`, existing tiny/channel presenters | R: theme-aware pills and shared card styling; preserve filter and state |
| Playback | `lb_playback_transport_controls_row.xml`, `lb_control_bar.xml`, `lb_playback_fragment.xml`, `PlaybackControlsPresenter`, `PlaybackTransportRowPresenter`, `VideoPlayerGlue` | G: source investigation complete; stable revalidation and exact access-path approval pending; glue protected |
| Seek and video surface | `SeekBar`, `lb_video_surface.xml`, `lb_video_texture.xml`, preview layouts | Protected for this phase; inspect only |
| Libraries | bundled Leanback, SharedModules, MediaServiceCore, ExoPlayer | Protected; no edits without explicit narrow exception (dependencies remain protected) |

Full layout inventory and relevant classes are in the audit. Resource merge must confirm app overrides actually win. Do not assume every card uses one presenter.

## 3. Implementation sequence and checkpoints

| Phase | Deliverable | Exit condition |
|---|---|---|
| 0 | Pinned baseline and build | Source/toolchain recorded; baseline build succeeds |
| 1 | Shared native glass resources | All theme variants resolve, OLED and API fallback preserved |
| 2 | Home/sidebar/cards | Option A reviewed; D-pad, previews, density and badges unchanged |
| 3 | Settings, channels, search and dialogs | Compact cards and minor polish; existing hierarchy and actions intact |
| 4 | Playback technical investigation | Source investigation complete; stable revalidation, exact focus/access mapping and approval pending |
| 5 | Playback Option A | Approved arrangement only; all enabled controls reachable, existing semantics retained |
| 6 | Split-view settings/comments | Existing mechanism reused safely; restoration and subtitles validated |
| 7 | Full regression and packaging decision | Device review and approved installation/update plan |
| 8 | Upstream sync rehearsal | Reapply patch on another official revision, review conflicts, no silent changes |

Phase 4 source investigation has been performed; remaining approval and runtime gates are not closed. No phase is automatically authorized merely by being listed.

## 4. Playback gate: action mapping

Inspect actual `PlayerSettingsPresenter`, `PlayerData`, `VideoPlayerGlue`, `PlaybackControlsPresenter`, `PlaybackTransportRowPresenter` and current action adapters. Record each action ID, label, icon/state, visibility predicate, primary/secondary membership, order, click/long-click handler, focus neighbors, existing overflow and return focus. Verify whether `MoreActions` is active in current layout. Compare baseline vs proposed access paths including number of remote clicks, conditional actions and every button configuration. Center transport independently without hiding controls. Do not implement new overflow or grouping semantics until user approves exact mapping. The 27 count in audit is provisional for selected release.

## 5. Split-view gate

Trace comments opening from action callback to dialog/panel, video surface resize and restoration. Inspect overlay flags, surface/texture handling, aspect ratio, zoom, subtitles, live chat, PiP, AFR, focus and lifecycle on Back, app background and video switch. Identify reusable existing mechanism and its assumptions. Compare settings dialog lifecycle. Demonstrate feasibility without playback-engine edits; if impossible, report blocker and request a decision. Do not force a floating panel or new video renderer.

## 6. Enforcement design

Proposed local/CI checks (not implemented):

- Diff exact upstream SHA against custom tree; reject protected paths and unexpected submodule changes. Explicit allowlist of files and approved methods; review every exception.
- Parse changed XML and compare IDs, classes, click handlers, focus/navigation attributes, accessibility, visibility and input properties. Flag hierarchy/geometry changes for review; allow approved decorative attributes only.
- Inspect Java AST or method-level diffs; reject changed callbacks, conditions, state writes and lifecycle except explicitly approved narrow changes. Text matching alone is insufficient.
- Verify theme mappings, strings, settings keys/defaults, dependencies, manifest, signing and updater unchanged. Compare merged resources and lint/build outputs.
- Human review remains necessary; static checks cannot prove semantic equivalence.

## 7. Regression matrix

| Area | Baseline vs custom checks |
|---|---|
| Remote | D-pad all directions, OK, Back, long press, focus restoration, accessibility |
| Home/cards | Rows, grids, previews, progress, live/upcoming, counts, multiline, scroll, scale |
| Channels/search | Filter, avatars, voice/text, suggestions, result selection |
| Settings | All categories, radio/checkbox, nested dialogs, values/defaults, persistence |
| Themes | All eight, OLED, rounded corners, UI/grid scales, RTL, long labels |
| Playback | Play/pause, prev/next, seek/chapters/thumbs, speed, quality, captions, audio, repeat, all enabled/disabled buttons, overlay auto-hide |
| Split view | Comments/replies, settings open/close, aspect ratio, subtitles, live chat, restore, background/resume |
| Account/data | Existing auth, switch, history, playlists, subscriptions, no data loss |
| Performance | Cold/warm startup, scroll/focus responsiveness, frame drops, memory, preview lifecycle, playback stability; compare same TV/content/settings |
| Compatibility | Target Sony TV, existing API fallbacks, surface/texture modes and ABI |

Record pass/fail/not run and evidence. No invented thresholds; establish baseline and agree acceptable variance before claiming performance parity.

## 8. Packaging and upstream synchronization

Separate approval required for package ID, signing key, install coexistence, data migration, versionCode and updater. Existing stable/beta/fdroid identities and official updater must not be changed casually. Android signature mismatch may prevent replacement; never uninstall official app without explicit approval. Keep keys local and out of Git. Manual custom installation is the initial proposed workflow, not a completed decision.

For each official stable update: identify exact source commit, sync submodules, apply isolated patches (three-way where appropriate), halt on conflicts, compare against new upstream, run enforcement/build/regression, review and approve APK. No automatic conflict resolution in functional code or auto-publishing. Upstream features using shared components may inherit styling; new UI or upstream layout changes may need manual review. Maintain a patch manifest and release log with upstream SHA, patch revisions, tests and known issues.

## 9. Rollback and reporting

Keep baseline untouched, phase commits independently revertible, no destructive reset. On failure revert only custom patch or stop before applying; do not overwrite user changes. Report exact files, commands, test results, blockers, deviations and next approval gate. No claim of functional equivalence until actual device testing.

## 10. Playback investigation results and implementation constraints

Source review on 2026-12-25 (master snapshot, not pinned stable). See audit addendum for source paths and line anchors. Sections 4–5 remain acceptance gates, not requests to repeat the completed source discovery.

### Action presentation

| Proposed group | Existing action IDs (27 total) |
|---|---|
| Left (3) | `action_channel`, `action_info`, `action_subscribe` |
| Center (3) | Existing previous, play/pause, next action objects |
| Right (4) | `action_thumbs_up`, `action_thumbs_down`, `action_chat`, `action_playlist_add` |
| Settings (2) | `lb_control_closed_captioning`, `lb_control_high_quality` |
| Additional playback (4) | `action_video_speed`, `action_repeat`, `action_seek_interval`, `action_afr` |
| Additional display (6) | `action_video_zoom`, `action_rotate`, `action_flip`, `action_screen_dimming`, `action_sound_off`, `action_pip` |
| Additional actions (5) | `action_search`, `action_share`, `action_playback_queue`, `action_content_block`, `action_video_stats` |

Keep original adapters authoritative because VideoPlayerGlue.findAction searches primary then secondary for remote key codes. The active transport presenter binds two ControlBarPresenter instances, not the separate MoreActions presenter. Use presentation-only grouping keyed by original action identity, retaining existing presenter binding, adapter observers, state updates, selection and click/long-click dispatch. No duplicate action objects. Do not implement overflow until exact access path and focus changes are approved; if all enabled controls cannot fit, retain baseline layout for that configuration pending approval. Preserve row synchronization preference and focus recovery. Verify original labels and conditional visibility against stable source.

### Split view

HQDialogController already calls fitVideoIntoDialog() before opening existing playback settings. Comments, subtitles, playlist add, seek interval, video info and share also call it. No new resizing implementation is needed. Preserve BasePlayerController and AppDialogPresenter lifecycle unchanged. Style existing dialog surfaces inside their effective footprint; preserve existing width, opaque fallback, overlay flags, opt-out, comments-left preference, aspect-ratio guards and zoom restoration. Do not add a new settings hierarchy. Verify surface/texture modes, subtitles, portrait and cinema content, UI scales, nested Back, repeated open/close, video switch, background/resume, and missing-format cases on device.

### Next executable step

After user authorizes repository work, pin official stable source and submodules and build unmodified baseline. Begin shared resources/cards before risky playback grouping. Record baseline focus paths and action inventory, then request explicit approval for any changed access path. Packaging/signing/updater decisions remain separate. No native changes or builds have occurred.