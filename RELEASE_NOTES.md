# Kino v0.1.90 (Build 201)

## Highlights
- **Phase 3 — Apple TV+ × Infuse Detail Screen & Episode Card Overhaul**:
  - **Cinema Edge-to-Edge Episode Cards (`TvEpisodeFocusCard`)**: Switched episode stills from `FIT_CENTER` (letterboxed) to full-bleed `CENTER_CROP` inside `10dp` rounded frames, replaced washed-out milky-grey card fills with deep obsidian glass (`SURFACE_GLASS_LOW` / `#1A1E29` on focus), added `2dp` pure-white specular focus rim with smooth `1.055x` / `-2dp` parallax lift, and highlighted `上次观看` status in warm cinema gold (`#FFD84A`).
  - **Hero Action Row & Icon Contrast Fix (`TvV17DetailScreen` + `DetailScreen`)**: Fixed the `全源搜索` magnifying-glass icon turning invisible (white-on-white) when focused by dynamically inverting its tint to dark ink (`TEXT_ON_FOCUS`), unified `播放/续播`, `收藏`, and line/shelf pills onto anti-blooming obsidian/pearl tokens with `elevation = 0f`, and elevated plot synopsis typography to `14.5sp` (`1.2x` line spacing) for effortless 3-meter living-room readability.
