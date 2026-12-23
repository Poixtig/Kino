# Kino v0.1.86 (Build 197)

## Highlights
- **Apple TV+ & Infuse Global TV UI/UX Overhaul**:
  - Refined `HomeAmbient` and poster color extraction to deep cinema obsidian graphite (`#08090D`) with restrained ambient glow, eliminating high-saturation blue/purple washes across Home, Library, and Detail views.
  - Upgraded `TvV17Theme` and `TvGlassTier` tokens (`14dp` cards, `22dp` pills, `26dp` frosted modal sheets, subtle top specular rims) while keeping zero-blur 60fps performance on 32-bit Android TV GPUs.
  - Tuned global `FocusMotion` (`TV_SPRING_FREQ = 21.0f`, `-2dp` upward parallax lift), `TvV17PosterCard` (`1.082x` lift + specular white rim), `AppDialog` (`50dp` rows, `26dp` radius), and detail glass button focus lift.
- **Apple TV+ Seek Time Needle (`TvSeekTimeNeedle`) & Legacy Preview Removal**:
  - Replaced the floating frame preview box with a minimal Apple TV+ style vertical optical time needle (`1.6dp` shaft pinned to timeline thumb X + compact tabular timecode capsule, `elevation = 0f`, 65ms smooth glide X) for both full HUD and fullscreen quick-seek.
  - Completely removed legacy seek frame preview source files (`TvSeekFramePreview.kt`, `KinoSeekFramePreviewPolicySupport.kt`, `TvSeekPreviewAnchor.kt`, `TvSeekPreviewGeometry.kt`, `TvSeekPreviewPreference.kt`, `TvSeekPerf.kt`), the obsolete `快进预览小窗` setting toggle, and the dedicated preview dispatcher.
