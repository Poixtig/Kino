# Kino v0.1.88 (Build 199)

## Highlights
- **Fixed Fast-Forward / Rewind Time Needle Animation (`TvSeekTimeNeedle`)**:
  - Synchronized fade-in (`110ms`) and fade-out (`150ms`) across the time needle, timecode pill, fullscreen slim rail, and left/right time labels, eliminating the orphan floating needle glitch when releasing fullscreen quick-seek.
  - Eliminated zero-alpha flicker when rapidly re-tapping `← / →` during fade-out by resuming smoothly from the current alpha.
  - Switched continuous D-pad key-repeat tracking (`< 180ms` repeat interval) to pixel-locked zero-lag updates so the needle stays glued to the SeekBar thumb without stutter, while preserving a crisp `55ms` horizontal glide on discrete single-tap jumps.
- **Dead UI Component Cleanup**:
  - Removed 9 unreferenced `ui/components/` prototype files (~1,500 lines of dead code) that were never wired into any screen, while retaining active `TvDesignTokens` and `TvPlayedProgressBar`.
