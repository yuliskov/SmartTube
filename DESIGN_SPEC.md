# SmartTube UI modernization — Design specification

Date: 2026-12-25 | Status: design direction agreed; native implementation not started.

## 1. Intent and references

SmartTube remains the product and source of truth. Use Haven TV Launcher's Liquid Glass visual language and the official YouTube TV playback layout, without importing their functional architecture.

- Upstream: https://github.com/yuliskov/SmartTube
- Haven: https://github.com/sudharsan-ak/haventv-launcher
- Secondary visual references: https://github.com/ycngmn/NoTubeTV and https://github.com/reisxd/TizenTubeCobalt. Do not use their runtime or feature patches.
- `SmartTube_Home_Prototypes.html`: approved **A — Haven Glass**.
- `SmartTube_Playback_Revised.html`: approved **A — YouTube Groups**; supersedes the initial playback prototype.
- `SmartTube_UI_Modernization_Audit.md`: technical evidence and limitations.

HTML is a visual simulation only. Do not port its JavaScript, fake data, button inventory, navigation or hardcoded theme colors to Android. Existing source wins whenever a prototype disagrees with actual behavior.

## 2. Shared visual system

| Token / component | Direction | Constraint |
|---|---|---|
| Background | Existing theme background, restrained depth | OLED remains black where currently black |
| Glass surface | Subtle translucent fill, soft gradient and thin highlight | Native drawable first; no mandatory real-time blur |
| Border | Low contrast resting edge; clearer focused edge | Use theme-aware contrast, not fixed accent |
| Focus | Clearly visible from sofa distance | Preserve selected/activated/focused distinctions and existing scale behavior |
| Typography | Cleaner hierarchy and readable metadata | Existing UI scale, localization and multiline preferences win |
| Corners | Rounded surfaces where appropriate | Respect existing rounded-card setting; no forced radius on thumbnails |
| Motion | Restrained, existing transitions preferred | No continuous decorative animation or extra rendering load |
| Icons | Consistent sizing and visual weight | Existing meanings, labels and state indicators retained |

Resolve colors through existing theme resources (`brandColor`, `brandAccentColor`, `shelfBackground`, `cardDefaultBackground`, `cardSelectedBackground`, `cardProgressStyle`, etc.). Preserve all eight theme families and their stored IDs, defaults and mappings. No new theme selector. Teal, DarkGrey, Red, DarkGrey.OLED, Leanback.OLED, DarkGrey2.OLED, Leanback.Blue and Leanback.Blue.OLED were observed in the audit; verify exact names against pinned source. Prototype values are not production tokens. Preserve Android 8 opaque preference fallback and RTL layouts.

## 3. Home, sidebar and shared cards

Approved: Home Option A. Sidebar gets layered glass, restrained selected/focused treatment and existing icons/labels. Keep section order, configured visibility, scroll, expand/collapse, search, profile, language/PiP actions, clock and logo. Do not add navigation sections or make sidebar permanently visible.

Cards: shared thumbnail and metadata styling, subtle surface and focus edge; retain original thumbnail aspect ratio, duration/live/upcoming/count badges, progress, preview lifecycle, title/subtitle visibility, grid density, scale and multiline settings. Do not obscure imagery with glass. Preserve all existing card variants and bindings.

| Screen | Treatment |
|---|---|
| Home, Music | Existing rows and headings, shared cards |
| Shorts | Existing portrait cards and layout |
| History | Existing grid and watch progress |
| Playlists | Existing counts, privacy and metadata |
| Subscriptions | Existing live/upcoming indicators and grid |
| Channels | Existing filter, avatars and channel list; polish pills without changing selection/state semantics |
| Search | Existing text/voice/settings controls and results; shared styling only |
| Channel details/uploads | Existing structure and shared styling |
| Suggested videos and chapters | Shared card styling only where compatible; no new navigation or rearrangement |
| Seek thumbnails, chapter markers and seek interaction | Leave unchanged for now |

Specialized card implementations may not inherit automatically. Inspect and test rather than assume.

## 4. Playback overlay

Approved visual reference: revised prototype Option A, inspired by user's official YouTube TV screenshots.

- Title and existing metadata top left, leaving central video unobstructed. Preserve every existing metadata field and visibility setting, including chapter title, codec, resolution, frame rate, clock, current/total and remaining time.
- Full-width existing seek bar above main controls. Preserve chapter marks, scrubbing, thumbnails, time updates and accessibility.
- Left group: channel, existing information/description action and subscribe where available.
- Center: previous, play/pause, next, centered independently of side group widths.
- Right group: engagement, comments/chat, playlist, captions and settings, using compact glass pills.
- Additional enabled controls accessible via secondary panels; do not silently discard or enable any control. The proposed mapping is recorded below; exact overflow access and focus behavior remain an approval gate. Audit reported 27 configurable buttons, not a guaranteed inventory for all versions. Enumerate actual actions from pinned source and include conditional actions, state and long press.
- Keep existing suggested rows below controls and existing overlay auto-hide behavior.

The approved layout permits exploring limited access-path changes, but is not blanket authorization to change D-pad behavior or introduce new menu actions. Before coding, present exact action mapping, focus graph, disabled/hidden states and extra click costs for explicit approval. Preserve current controls until this gate passes.

## 5. Split-view panels

Approved: settings and comments use a video-left, panel-right composition. SmartTube already uses BasePlayerController.fitVideoIntoDialog() for comments and existing playback settings. Preserve it unchanged; validate lifecycle, surface type, aspect ratio, zoom, subtitles, live chat, restoration and focus on device. Preserve the existing opt-out and left-side comments preference. No playback engine changes. If reuse is unsafe, stop and report; do not substitute a new engine or silently choose a floating overlay.

Panel: theme-derived glass, readable rows, subtle border, clear focus. Existing comments content, avatars, replies and metadata remain. Existing quality, speed, audio, captions and other setting dialogs retain choices and callbacks. Nested menu content in prototypes is illustrative, not a new settings taxonomy.

## 6. Main settings and dialogs

Main settings: compact horizontal glass cards, smaller icons, left-aligned labels; retain category order and all categories. Three columns in concept are illustrative; adapt to existing UI scale and grid constraints. Preserve sidebar behavior. Nested settings: retain existing right-side panel, hierarchy, row order, checkboxes, radio buttons, values, scrolling and Back behavior. Minor surface, corner and focus polish only. Context menus, account selection and dialogs receive the same restrained treatment, not a structural redesign.

## 7. Acceptance

Visual review on actual Sony TV at existing scale settings, with all themes, focus states, long localized labels, RTL, different button configurations, live videos and thumbnails. No clipped text or focus, no loss of controls, no unexpected video dimming when overlay is hidden. Compare to baseline for performance and behavior. Final appearance must be approved on device; HTML approval is not proof of native feasibility.

## Playback investigation addendum (2026-12-25)

The following is a proposed visual mapping, not permission to change access paths. Source inspection found 16 primary and 11 secondary configurable actions. Recheck against pinned stable source.

| Proposed group | Existing action IDs (27 total) |
|---|---|
| Left (3) | `action_channel`, `action_info`, `action_subscribe` |
| Center (3) | Existing previous, play/pause, next action objects |
| Right (4) | `action_thumbs_up`, `action_thumbs_down`, `action_chat`, `action_playlist_add` |
| Settings (2) | `lb_control_closed_captioning`, `lb_control_high_quality` |
| Additional playback (4) | `action_video_speed`, `action_repeat`, `action_seek_interval`, `action_afr` |
| Additional display (6) | `action_video_zoom`, `action_rotate`, `action_flip`, `action_screen_dimming`, `action_sound_off`, `action_pip` |
| Additional actions (5) | `action_search`, `action_share`, `action_playback_queue`, `action_content_block`, `action_video_stats` |

The settings gear must invoke the existing high-quality/playback-settings action, not a replacement menu. Preserve its existing categories, labels and values. Chat is the existing action, not a new comments button. Preserve its context-dependent behavior. Keep additional enabled controls directly reachable until an exact overflow interaction is approved. Disabled controls must not be forced visible, including the gear and transport controls. The HTML remains illustrative.

Split-view panels must retain the existing effective width (37% times UI scale, or 33% in cutout mode), zoom/gravity calculations and dialog lifecycle. Use decorative inset surfaces within the existing footprint rather than changing its geometry. No forced split view when upstream opts out or cannot resize. No change to existing nested dialog navigation.