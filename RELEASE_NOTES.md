# Kino v0.1.83 (Build 192)

## Highlights
- **Subtitle & Danmaku Typography (Source Han Sans SC Variable Font)**: Replaced the previous bundled rounded font (deleted to avoid APK bloat) with open-source **Source Han Sans SC / Noto Sans SC Variable Font** (`SIL OFL 1.1`) configured at optical `wght=500` Medium on Android 8.0+ for crisp, balanced cinema subtitle clarity.
- **Unified Subtitle Appearance & Layout Menu (`字幕外观与排版`)**: Merged the redundant subtitle size/position and style/color menu entries across both the player subtitle popup and Settings into a single unified entry (`字幕外观与排版`) that opens the live full-screen preview tuner directly.
- **Refined 5 Cinema Subtitle Style Presets & Bilingual Auto-Styling**:
  - **双语经典 · 白中黄外** (Default): Automatically detects bilingual subtitles and renders Chinese lines in cinema soft-white (`#F2F2F5`, `100%`) and foreign lines in warm amber-gold (`#FFCE54`, `72%`), with crisp thin outline and diffused drop shadow.
  - **影院纯白 · 细边柔影**: Monochrome cinema soft-white (`#F2F2F5`) with subtle bilingual size hierarchy.
  - **原盘暖黄 · 细边柔影**: Classic Blu-ray warm yellow (`#F5DC82`) for high-contrast visibility on bright scenes.
  - **双语黑底 · 强光清晰**: Bilingual white + amber-gold over a translucent obsidian pill backdrop for bright/HDR scenes.
  - **极简柔影 · 无边通透**: Borderless pure diffused drop shadow with bilingual tinting.
- **Seek Preview Positioning & Real Video Frame Compatibility**:
  - Fixed a bug where resetting `translationY` after setting `panel.y` caused the seek preview frame to jump to the top of the screen on first reveal, and removed the duplicate timecode shown beneath the skeleton card.
  - Enabled HTTP 301/302/307/308 redirect following, full playback header forwarding (`Referer`, `Origin`, `Cookie`, `Authorization`, `User-Agent`), relaxed signed CDN URL matching, and automatic native `MediaMetadataRetriever` HTTP/HLS fallback for non-206 or encrypted HLS streams.
