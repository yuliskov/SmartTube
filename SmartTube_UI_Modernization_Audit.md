# SmartTube UI Modernization — Technical Audit

**Date:** December 25, 2026  
**Status:** Read-only architectural audit; implementation not started  
**Upstream:** https://github.com/yuliskov/SmartTube  
**Visual reference:** https://github.com/sudharsan-ak/haventv-launcher

## 1. Objective and non-negotiable scope

Modernize SmartTube's presentation using Haven TV Launcher's Liquid Glass treatment and the presentation quality of YouTube on Apple TV. SmartTube remains the source of truth for all functionality. This is a thin visual patch, not a new player or independently maintained product.

- Preserve all features, labels, actions, defaults, settings, themes, color options, remote mappings, navigation, accessibility, playback, authentication, networking, search, subscriptions, and data handling.
- Preserve existing performance logic, preview lifecycle, resource cleanup, and device compatibility.
- No framework migration, Compose adoption, dependency upgrades, opportunistic refactoring, new features, or replacement of existing widgets merely for appearance.
- Repositioning existing elements is permissible only after design approval and verification of unchanged interaction behavior.
- No changes to updater configuration, application identity or signing without separate explicit approval.
- No implementation, commits, forks or APK builds were performed during this audit.

## 2. Evidence and limitations

The audit used GitHub source retrieval, recursive repository trees, full-file retrieval and targeted inspection of resource references, methods and integration points. SmartTube search excerpts were associated with commit `e95c66287d8d0f1a33c1ab5b7c23073ec6c9cefe`; subsequent retrievals used master, so the combined findings are not a single immutable snapshot. The inspected SharedModules revision was `4307bd0c20928bd4c0820c7a45fbfb73ee92a248`. Re-pin and verify all sources against the selected stable release before implementation.

The SmartTube tree contained 4,687 entries and Haven 265 entries at inspection. The main app layout inventory contains 50 layouts plus one RTL override. The earlier count of 47 was incorrect. The main resource inventory reported 93 files. The bundled Leanback inventory reported 225 Java files and 60 layouts. These are snapshot observations, not guarantees for future releases.

The audit is targeted and architectural, not a line-by-line certification of every library. Some Java findings derive from filtered method/resource references. No merged-resource build, runtime rendering, device tests, performance benchmarks or upstream patch application have been executed. Local Git access failed during earlier inspection; source retrieval was performed through GitHub. The separate tvOS-inspired fork was not independently verified. All design decisions below are proposals unless explicitly stated as scope requirements.

## 3. Architecture and dependency boundaries

`settings.gradle` includes smarttubetv, common, chatkit, leanbackassistant, leanback-1.0.0, fragment-1.1.0, filepicker-lib, doubletapplayerview and slidableactivity. SharedModules and MediaServiceCore are Git submodules; Amazon ExoPlayer 2.10.6 is bundled. Root Gradle excludes the standard AndroidX Leanback and Fragment artifacts in favor of modified local modules. Do not replace these libraries.

Preferred architecture:

```text
Official stable source + exact submodules
  -> existing SmartTube application and modified Leanback
  -> application-level visual resources and narrow styling integrations
  -> customized APK
```

Priority: new app-level drawables/styles first; existing layout styling second; minimal Java styling only when programmatic assignments override resources. Avoid editing bundled libraries or submodules. Resource override precedence must be verified in the actual merged resources.

## 4. Theme system

Primary sources: `smarttubetv/src/main/res/values/{styles,colors,dimens}.xml`, `common/.../prefs/MainUIData.java`, `MotherActivity.java`, `BrowseActivity.java`.

Existing attributes include `brandColor`, `brandAccentColor`, `shelfBackground`, `cardDefaultBackground`, `cardSelectedBackground`, `cardProgressStyle`, `appLogo`. Base styles include `App.Theme.Leanback.Player`, `.Browse`, `.GuidedStep`, `.Preferences.Base`, `.Preferences`, `.Preferences.Opaque`. Eight scheme families were observed: Teal, DarkGrey, Red, DarkGrey.OLED, Leanback.OLED, DarkGrey2.OLED, Leanback.Blue, Leanback.Blue.OLED. Some share settings theme mappings. MainUIData persists the scheme index and resolves player/browse/settings resources dynamically. Preserve mappings and defaults; do not introduce a hardcoded palette.

Existing dimensions include standard card 200x110dp, shorts 120x200dp, tiny 150x25dp, channel 200x30dp, title 16sp, subtitle 12sp, badge 14sp, app corner radius override 12dp, grid spacing 15dp, margin 25dp. These are resource baselines, not guaranteed effective dimensions. Grid scale and UI scale affect actual layout. Player window transparency has an explicit BackgroundManager warning; Android 8 preference opacity fallback must remain.

## 5. Main application layout inventory

Root: `smarttubetv/src/main/res/layout/`. Classification: V = visual candidate; R = restricted, preserve hierarchy/IDs/classes/state/focus; P = protected, leave unchanged unless separately justified. No classification authorizes implementation before design approval.

| File | Class | Boundary |
|---|---|---|
| `abc_tooltip.xml` | V | Tooltip surface |
| `activity_playback.xml` | R | Playback host |
| `channel_card.xml` | R | Channel card bindings |
| `channel_header.xml` | R | Search controls |
| `chat_preference_fragment.xml` | R | Chat list |
| `dialog_list_preference_item_multi.xml` | R | Selection controls |
| `fragment_app_settings.xml` | R | Settings host |
| `fragment_channel.xml` | R | ChannelFragment |
| `fragment_channel_uploads.xml` | R | ChannelUploadsFragment |
| `fragment_grid.xml` | R | Grid container |
| `fragment_main.xml` | R | BrowseFragment |
| `fragment_multi_grid.xml` | R | Grid docks |
| `fragment_playback.xml` | R | Playback fragment |
| `fragment_search_tags.xml` | R | Search host |
| `fragment_signin.xml` | P | Authentication host |
| `fragment_webbrowser.xml` | P | Browser host |
| `guidedstep_second_guidance.xml` | R | Guidance structure |
| `icon_header_item.xml` | V | Header icon and label |
| `lb_browse_title.xml` | R | NavigateTitleView |
| `lb_control_bar.xml` | R | Control container |
| `lb_image_card_view.xml` | R | Existing card structure |
| `lb_image_card_view_themed_content.xml` | V | Text styling; preserve scrolling |
| `lb_image_card_view_themed_title.xml` | V | Text styling; preserve scrolling |
| `lb_playback_fragment.xml` | R | Video/subtitle/chat/overlay layers |
| `lb_playback_transport_controls_row.xml` | R | Controls, seek bar, thumbnails, time |
| `lb_search_bar.xml` | R | Editor, speech and settings orbs |
| `lb_title_view.xml` | R | Directional focus relationships |
| `lb_title_view_logo.xml` | R | Logo and clock |
| `lb_vertical_grid.xml` | R | Grid identity |
| `lb_vertical_grid1.xml` | R | Grid identity |
| `lb_vertical_grid2.xml` | R | Grid identity |
| `lb_video_card_view.xml` | R | Preview, info, title, badges |
| `lb_video_surface.xml` | P | Video rendering |
| `lb_video_texture.xml` | P | Video rendering |
| `leanback_list_preference_fragment.xml` | R | List and scrolling |
| `leanback_list_preference_item_multi.xml` | R | Multi-select |
| `leanback_list_preference_item_single.xml` | R | Single-select |
| `leanback_preference.xml` | R | Preference binding |
| `leanback_preference_fragment.xml` | R | Panel and title |
| `preference_widget_checkbox.xml` | V | Preserve checked state |
| `search_field.xml` | R | Input behavior |
| `settings_card.xml` | V | Existing action card |
| `text_badge_image_view.xml` | V | Preserve badges and progress |
| `text_badge_image_view_red.xml` | V | Preserve red variant |
| `view_loading_card.xml` | V | Loading appearance only |
| `view_options_item.xml` | R | Option values |
| `view_tag_card.xml` | V | Suggestion icon/text |
| `webbrowser.xml` | P | Embedded WebView |
| `widget_preview_card.xml` | R | LoopingVideoView lifecycle |
| `youtube_overlay.xml` | P | Custom overlay implementation |

RTL override: `layout-ldrtl/lb_title_view.xml`. Preserve mirrored directional relationships. Standard title controls include search, account, language and exit PiP; account uses a custom long-click orb. Do not replace it with a generic button.

## 6. Drawables and rendering

| Resource | Existing behavior / proposed boundary |
|---|---|
| `lb_card_outline.xml` | Existing translucent outline; refine only where rounded-corner preference permits |
| `lb_search_outline.xml`, `rounded_search_bg.xml` | Theme-aware glass candidate |
| `lb_search_orb.xml`, `lb_control_button_secondary.xml` | Preserve transparent outline clipping fix and focus/ripple states |
| `player_background_controls.xml`, `player_background_controls_new.xml` | Preserve overlay coverage; refine gradients |
| `player_background_suggestions.xml` | Existing suggestions background |
| `default_background_gradient.xml` | Preserve theme identity |
| `progress_bar_grey.xml`, `progress_bar_red.xml`, `progress_bar_semi_red.xml` | Preserve all progress color options |
| `search_bar_cursor.xml` | Preserve theme-colored cursor |
| `text_bg.xml` | Check usage before changes |
| `tooltip_frame_dark_mod.xml`, `tooltip_frame_light_mod.xml` | Tooltip appearance |
| `transparent_dialog_item_bg.xml` | Preserve focused/unfocused selector states |

Use existing Android resource qualifiers including drawable-v21. Do not change window transparency or capture video frames to simulate glass.

## 7. Haven design reference

Source root: `app/src/main/java/com/aktvhome/launcher/ui/` in Haven. Inspected `Common.kt`, `Focus.kt`, `settings/OverlayParts.kt`, `settings/Personalize.kt`, `theme/ThemeColors.kt`, `kingdom/KingdomHome.kt`, `Overlays.kt`, `watch/Panels.kt`.

- `OverlayParts.kt`: glassPanel modifier, default alpha 0.74, neutralGlass tint, white 0.12 / transparent / black 0.08 gradient, GlassCard.
- `Common.kt`: focused scale 1.08, rounded 14dp, accent/white focus ring, GlassDialog.
- `KingdomHome.kt`: animated glow, background gradients, radial effects, motion-off path.
- `watch/Panels.kt`: HavenOverlay dim 0.45, panel radius 28dp, alpha 0.92, default width 860dp and height fraction 0.88.

These values are reference observations, not approved SmartTube tokens. Reproduce visual principles through native drawables and existing views, not Compose migration. Glass does not require continuous real-time blur for the inspected treatment. Strong glass for sidebar/settings/dialogs; moderate for playback controls; minimal on cards; none over video or thumbnails themselves. Preserve all existing themes and customization. Any additional blur must be separately justified and benchmarked.

## 8. Presentation classes and protected behavior

Paths below are relative to `smarttubetv/src/main/java/com/liskovsoft/smartyoutubetv2/tv/` unless otherwise noted.

| Class / path | Finding and boundary |
|---|---|
| `presenter/VideoCardPresenter.java` | Theme background colors, card binding, Glide cleanup, progress, preview mode, text settings and thumbnail quality. Only decorative assignment points may change. |
| `presenter/TinyCardPresenter.java`, `presenter/ShortsCardPresenter.java` | Existing size overrides use grid scale. Preserve. |
| `presenter/IconHeaderItemPresenter.java` | Header inflation, icon loading and selection opacity. Style existing item. |
| `presenter/ChannelHeaderPresenter.java` | Search editor, speech and settings orbs, focus and recognition callbacks. Preserve callbacks. |
| `ui/browse/BrowseFragment.java` | BrowseSupportFragment, section adapter, brand color, header transition and badge. Preserve. |
| `ui/browse/video/VideoGridFragment.java`, `MultipleRowsFragment.java` | Existing row/grid adapters, selected item and card presenters. Preserve. |
| `ui/browse/video/GridFragmentHelper.java` | UI scale, spacing, margins and column calculations. Do not modify formulas. |
| `ui/mod/leanback/headers/ExtendedHeadersSupportFragment.java` | Click, long-click and remote key handlers. Protected. |
| `ui/widgets/complexcardview/ComplexImageCardView.java`, `ComplexImageView.java` | Preview lifecycle, selection, mute, text scroll, badges and progress. Protected behavior. |
| `NavigateTitleView.java` | Account switching, language, PiP and focus search. Preserve class and listeners. |
| `ui/widgets/styled/CardProgressBar.java` | Reads cardProgressStyle; resource styling candidate. |
| `ui/playback/PlaybackFragment.java`, `PlaybackActivity.java` | Playback delegation and remote handling. Protected. |
| `ui/mod/leanback/playerglue/tweaks/PlaybackControlsPresenter.java` | More actions, control visibility, time/progress. Style only. |
| `ui/mod/leanback/playerglue/tweaks/PlaybackTransportRowPresenter.java` | Normal/seek states, thumbnails, description, quality/time visibility, focus/key handlers. Preserve all states. |
| `ui/mod/leanback/misc/SeekBar.java` | Drawing, buffered progress, segment markers, touch and accessibility seeking. Drawing only if resources insufficient. |
| `ui/mod/leanback/search/SearchSupportFragment.java` | Search editor/orb focus, result-position visibility. Protected interaction. |
| `ui/search/tags/vineyard/SearchTagsFragmentBase.java` | Search suggestions and progress. Preserve. |
| `ui/channel/ChannelFragment.java` | Channel view, rows, header and recovery. Preserve. |
| `ui/dialogs/AppDialogFragment.java` | Category routing, overlay/transparency, IDs, click callbacks, chat/comments and lifecycle workarounds. Protected. |
| `ui/dialogs/AppPreferenceManager.java` | Preference construction. Protected. |
| `util/ViewUtil.java` | Programmatic transparent dialog backgrounds and row selector. Narrow visual integration candidate. |

Additional custom preference and chat/comment classes were inventoried but not exhaustively inspected. Before modifying any related screen, review the exact call sites and state transitions.

## 9. Bundled Leanback

Root: `leanback-1.0.0/src/main/`.

- BaseCardView reads cardForeground/cardBackground; ImageCardView exposes image/title/content/badge/info-area styles.
- FocusHighlightHelper controls scale, shadow, dimming AND calls setSelected(hasFocus). Selection drives SmartTube preview behavior; never replace this handler.
- ListRowPresenter controls spacing, shadows and fading edges; RowHeaderPresenter controls header layout/opacity; SearchOrbView controls elevation, scale and pulse.
- BrowseSupportFragment and HeadersSupportFragment set sidebar brand/background colors programmatically. XML alone may not suffice. Retain color inputs and all selection/focus behavior.
- ControlBarPresenter and PlaybackControlsRowPresenter set backgrounds and progress colors; actual SmartTube custom presenters must take precedence in implementation analysis.
- RowPresenter and VerticalGridPresenter preserve key listeners, selection and grid behavior.
- `res/values/values.xml` and API 18/19/21/22 variants expose themes, focus and transitions. Library defaults: focus zoom 106/110/114/118%, orb 120%, unselected header opacity 50%, header selection 150ms, sidebar transition 250ms, orb pulse 1000ms. Verify effective app overrides before changing anything.

## 10. Existing customization contract

`common/.../app/presenters/settings/MainUISettingsPresenter.java` and `common/.../prefs/MainUIData.java` are protected. Preserve scheme selection, rounded card corners toggle, multiline titles/subtitles, automatic scrolling and speed, unlocalized titles, preview modes, thumbnail source/quality, UI and grid scales, individual top buttons, home/player clocks, ending time, channel sorting, old channel layout, pinned rows, playlist rows/grid, channel filtering/search bar/auto-load, fullscreen and existing API-dependent visibility. Rounded corners must never be forced.

`PlayerSettingsPresenter.java` (683 lines) and `PlayerData.java` (901 lines) are protected. Preserve configurable player buttons, OK behavior, auto-hide, seeking type/previews/confirmation/increment/number keys, subtitle styles/scale/position/language, playback speed and per-video/channel behavior, clock/ending time, live chat, zoom/pixel ratio, sleep timer, audio language/delay/volume, playback modes, presets, buffering and developer options. Control bars must adapt to enabled controls rather than assume a fixed set.

## 11. Common and external shared resources

Common layouts: debug_view (diagnostics), dim_container (screen dimming), simple_edit_dialog (input), web_proxy_dialog (host/port/credentials/type). Preserve IDs, input types, IME actions, checked state, visibility and system window styles. Only decorative input styling is a candidate.

Pinned SharedModules: https://github.com/yuliskov/SharedModules/tree/4307bd0c20928bd4c0820c7a45fbfb73ee92a248

`sharedutils/src/main/res/layout/`: dialog_check_item_multi, dialog_check_item_single, dialog_custom_title, dialog_edit_text, generic_selection_dialog. `AppDialogBase` / `AppDialogButtonStyle` and `dialog_item_background.xml` provide text/background/focus/radio/button styling. Preserve focused/unfocused selectors and existing checked text view types. Monospace appears deliberate; investigate before changing. Prefer app-level overrides; do not fork SharedModules. MediaServiceCore remains protected.

## 12. Compatibility and build

Pinned constants: minimum SDK 17 (correcting earlier assumption of 18), compile SDK 34, build tools 30.0.3, Leanback 1.0.0, Java 8 source compatibility; F-Droid min SDK 21. JDK 17 and AGP 7.4.2 used by upstream CI. Verify selected stable release values before building. Preserve existing API-specific behavior, including Android 8 opaque dialog fallback. No new runtime dependencies or SDK changes.

Upstream `.github/workflows/CI.yml`: recursive submodules, JDK 17, Gradle cache, optional signing, lintStbetaRelease, clean assembleStbetaRelease, optional VirusTotal, ARM64/ARMv7/x86/universal artifacts. Reuse approach for stable baseline; do not copy upstream secrets. VirusTotal is supplementary, not a guarantee of safety.

## 13. Updater and packaging: unresolved approval gate

Application IDs observed: base app.smarttube, stable org.smarttube.stable, beta org.smarttube.beta, F-Droid app.smarttube.fdroid. Application ID is linked to search suggestion authorities/intent data and VideoContract.CONTENT_AUTHORITY. Separate package identity may affect integrations and requires a dedicated audit and approval. Android signing prevents replacing official APK with differently signed APK under the same identity. Preserve official installation until a safe test strategy is agreed.

`common/.../app/presenters/dialogs/AppUpdatePresenter.java` reads R.array.update_urls; stable and beta flavor resource files provide separate manifests:
- https://github.com/yuliskov/SmartTubeNext/releases/download/latest/smarttube_stable2.json
- https://github.com/yuliskov/SmartTubeNext/releases/download/latest/smarttube_beta2.json

SharedModules appupdatechecker2: AppUpdateChecker checks cached APK freshness and matching package name, AppVersionChecker compares numeric versionCode and supports ABI-specific download URLs, AppDownloader downloads APK, SettingsManager persists check interval and latest version. Android installer enforces signing for updates. Existing updater UI supports changelog and installation action. A custom manifest resource override could potentially reuse this mechanism without rewriting it, but changing update source is a functional configuration exception, not approved. Same-upstream-version visual revisions need a versionCode policy. Manual installation is the current plan; package/signing and official update interaction must be resolved before installing a custom APK. Do not silently disable or redirect updater.

## 14. Upstream synchronization proposal

1. Detect official stable release and identify corresponding source commit; do not assume master equals stable.
2. Check out exact source and recursive pinned submodules in a clean workspace. Avoid sibling SharedModules/MediaServiceCore directories overriding pins.
3. Apply small, isolated visual commits/patches; never overwrite entire upstream files blindly.
4. Compare customized tree against the SAME upstream baseline, not the previous custom release.
5. Enforce allowlist and structural checks; stop on conflicts or changed protected integration points.
6. Build upstream baseline and customized variant using equivalent configuration; lint and test.
7. Review changes and regression results before publishing any APK.
8. Record upstream SHA, submodule SHAs, patch revision, build configuration, APK hashes and signing identity.

Do not auto-resolve UI conflicts or auto-publish unreviewed builds. Upstream feature changes are welcome; only our own delta is constrained. New features may inherit shared styling but are not guaranteed to do so. Major upstream UI changes may require patch maintenance.

## 15. Modification allowlist and enforcement

| Area | Policy |
|---|---|
| App drawable resources and new visual resources | Preferred; preserve state selectors and theme inputs |
| App styles/colors/dimens | Restricted; preserve scheme identities and geometry settings |
| App layouts and RTL overrides | Restricted; preserve IDs, classes, hierarchy, focus and visibility semantics |
| Java presenters/custom drawing | Explicit method-level approval; decorative changes only |
| Bundled Leanback | Avoid direct edits; exceptional visual change only after approval |
| Common settings/prefs, playback controllers, data/network/auth | Protected |
| MediaServiceCore, SharedModules, ExoPlayer, submodule pins | Protected from our changes |
| Build, manifest, signing, updater | Protected pending explicit packaging decision |

Proposed automated checks: changed-file allowlist, protected path rejection, XML ID/class/focus attribute comparison, listener and preference change detection, dependency/manifest checks, resource merge inspection, lint/build and manual review of approved Java diffs. These are proposed controls, not implemented tools. Static checks cannot prove functional equivalence. Treat any unexplained delta as a failure. Maintain AGENTS.md with permanent scope constraints before implementation.

## 16. Regression and acceptance matrix

| Area | Required checks |
|---|---|
| Remote | D-pad all directions, OK, Back, long press, gamepad, focus restoration, RTL |
| Home | Sections, rows/grids, scrolling, loading/errors, badges, watch progress, previews and cleanup |
| Cards | Standard/shorts/tiny/channel, rounded on/off, text modes, grid/UI scale, thumbnail quality |
| Search | Text/voice, suggestions, settings orb, keyboard, result focus and visibility |
| Channel/subscriptions | Existing layouts, sorting/filtering, pinned rows, playlists, pagination |
| Playback | Play/pause, seek modes, buffered/segment markers, thumbnails, quality, speed, audio, subtitles, chat, PiP, screen dimming |
| Player controls | Different enabled-button sets, normal/seek states, clock/ending time, auto-hide |
| Dialogs | Single/multi-select, nested/back, transparent/opaque/overlay, chat/comments, input and proxy |
| Accounts | Sign-in, switch, existing long-press actions; no auth changes |
| Themes | All eight schemes, OLED contrast, focus visibility, readable text, RTL |
| Compatibility | Older API fallback, Sony TV, supported ABI, existing rendering modes |
| Performance | Baseline vs custom startup, scrolling, frame pacing, memory, preview cleanup, playback/HDR |
| Packaging | Install/update identity, signing, version ordering, no unintended official replacement |

No dedicated application UI regression suite was found in the inspected usual test directories; upstream lint/build alone is insufficient. Establish baseline screenshots and metrics before implementation. Device tests and acceptance remain pending. No performance improvement or equivalence is claimed yet.

## 17. External visual references

SmartTube PR #6334 (https://github.com/yuliskov/SmartTube/pull/6334) was inspected. It includes nonvisual changes: VideoLoaderController/FormatInfoPrefetcher, BrowsePresenter behavior, settings changes and ExoPlayerInitializer buffer change (2500 to 1000ms). Do not use it as implementation base. The separate tvOS-inspired fork remains unverified; use only as visual inspiration if reviewed. Official YouTube on Apple TV is a presentation reference, not a functional specification.

## 18. Roadmap and current status

- Architectural and targeted presentation audit: substantially complete.
- Consolidated audit: this document.
- Next: approve shared design system (theme-aware tint, edge, radius, focus, typography, spacing, motion and compatibility rules).
- Then discuss screens individually: home/cards, sidebar, playback overlay, settings/dialogs, search, channel/subscriptions, remaining screens.
- Resolve packaging/updater exception separately; create AGENTS.md and patch enforcement before coding.
- Implement incrementally only after approval; build baseline and custom APK; test on Sony TV; approve each stage.

**Final gate:** No functional change is authorized. The audit supports feasibility, not a guarantee of zero regressions. Remaining work includes stable-commit revalidation, exact method-level review before edits, merged-resource verification, packaging decisions, automated enforcement implementation and runtime/device testing.

## 18. Follow-up playback source investigation (2026-12-25)

Read-only GitHub master source review; line numbers are snapshot anchors, not stable-release guarantees. Revalidate exact SHA before implementation.

| Source (class basename) | Observed evidence |
|---|---|
| VideoPlayerGlue.java | 140–196: 16 primary configurable actions; 199–240: 11 secondary; 252–261 click/long-click dispatch; 382–433 dispatch and state invalidation; 505–517 remote key lookup across original adapters; 524–565 multi-action state and long-press fallback for captions/speed. |
| PlaybackTransportRowPresenter.java (app tweaks) | 432–433 shared row focus preference; 917–934 creates two ControlBarPresenter instances with common listeners; 1097–1106 binds original adapters. Separate MoreActions presenter is not active here. |
| ControlBarPresenter.java (app tweaks) | 98–103 focus settings; 148–161 focus recovery and spacing; 330–347 focus configuration. |
| BasePlayerController.java | 43–77 resize and restore callbacks; 389–399 registers them with dialog presenter. |
| HQDialogController.java | 40–64 existing high-quality action opens playback settings and already registers split view; existing categories include quality/audio, presets, zoom, network, buffer, audio delay, pitch and sleep timer. |
| CommentsController.java | 49–62 registers split view and hides controls. |
| PlayerUIController.java | 195 subtitles; 251 playlist; 478 seek interval; 488 info; 518 share register split view. |
| AppDialogPresenter.java | 61–74 finish callbacks and cleanup; 98–100 view initialization/start callbacks; 124–138 show lifecycle. |
| PlayerTweaksData.java | 682–687 existing disable-resize preference; 784 default false. |

Sources reside under `smarttubetv/src/main/java/com/liskovsoft/smartyoutubetv2/tv/` (playback/other under ui, presenters under ui/mod/leanback/playerglue/tweaks) and `common/src/main/java/com/liskovsoft/smartyoutubetv2/common/` (app/models/playback, controllers, app/presenters, prefs). Upstream: https://github.com/yuliskov/SmartTube.

| Proposed group | Existing action IDs (27 total) |
|---|---|
| Left (3) | `action_channel`, `action_info`, `action_subscribe` |
| Center (3) | Existing previous, play/pause, next action objects |
| Right (4) | `action_thumbs_up`, `action_thumbs_down`, `action_chat`, `action_playlist_add` |
| Settings (2) | `lb_control_closed_captioning`, `lb_control_high_quality` |
| Additional playback (4) | `action_video_speed`, `action_repeat`, `action_seek_interval`, `action_afr` |
| Additional display (6) | `action_video_zoom`, `action_rotate`, `action_flip`, `action_screen_dimming`, `action_sound_off`, `action_pip` |
| Additional actions (5) | `action_search`, `action_share`, `action_playback_queue`, `action_content_block`, `action_video_stats` |

Original primary order: play/pause, previous, next, repeat, speed, PiP, dimming, chat, search, share, seek interval, zoom, rotate, flip, sound off, AFR. Secondary order: high quality, channel, like, dislike, subtitles, playlist, subscribe, info, queue, content block, stats. Each is gated by its existing player-button preference. Proposed groups are visual only, not approved adapter mutations.

Split view uses current format, skips missing format/overlay/opt-out, calculates dialog width as 37% times UI scale (33% in cutout mode), adjusts for aspect ratio, skips zoom above 130%, sets gravity to start or end for left comments, restores saved zoom and center gravity on finish. Preserve exactly. Existing playback settings already use this mechanism; no engine or controller edits planned. Panel width changes could invalidate the existing calculation, so retain footprint.

Conclusion: source-level investigations complete; no runtime proof. Exact focus graph, overflow access-path approval, pinned stable revalidation, baseline build, packaging and device tests remain pending. No code modified. Earlier design-discussion next steps are superseded by the approved design specification.