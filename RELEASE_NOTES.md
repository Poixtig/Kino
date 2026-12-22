# Kino v0.1.84 (Build 193)

## Highlights
- **Live Subtitle Size & Weight Sync on Both Engines (`libmpv` + ExoPlayer)**:
  - Fixed a bug where changing subtitle **size (`字号`)**, **weight (`粗细`)**, **vertical margin (`高度`)**, or **style preset (`风格`)** inside `字幕外观与排版` only updated the preview overlay and ExoPlayer's `SubtitleOverlayView`, leaving videos played with `libmpv` unchanged.
  - Added live `MpvPlayer.applySubtitleAppearance(...)` syncing (`sub-font-size`, `sub-scale`, `sub-bold`, `sub-border-size`, `sub-margin-y`, `sub-color`, `sub-back-color`, `sub-shadow-offset`) both during player initialization and in real time while adjusting sliders.
- **Bold High-Contrast Bilingual Cinema Subtitle Defaults (`双语经典 · 白中黄外`)**:
  - Upgraded `KinoSubtitleTypeface` to cache discrete Source Han Sans SC Variable Font `'wght'` buckets (`300`–`800` in steps of `50`), replacing the abrupt `isFakeBoldText` jump at weight `72` on Android 8.0+ while keeping `onDraw()` zero-allocation.
  - Tuned default bilingual subtitle aesthetics for punchy living-room readability:
    - Primary Chinese line: **`wght=700` Bold** (default weight `80`), larger default size (`46`, cap `56dp`), pure white (`#FFFFFF`), slightly tighter tracking (`-0.01f`), and crisp rounded dark outline (`#F2040408`) with diffused drop shadow.
    - Secondary foreign line: **`56%`** relative height (stronger Chinese/English visual hierarchy), warm golden yellow (`#FFD84A`), compact line gap (`6%`).
  - Added live numeric `字重` readout to the `字幕外观与排版` preview alignment badge.
