# Kino v0.1.89 (Build 200)

## Highlights
- **Phase 2 Home & Library Apple TV+ / Infuse UI Overhaul**:
  - Upgraded the inline Library category strip (`HomeScreenSwitchAndTabSupport` + `CategoryFlow`) from bare floating text to tactile obsidian glass pills (`SURFACE_GLASS_LOW` / `SURFACE_GLASS_MID` with `1dp` specular hairline rims) that invert cleanly to pure pearl white (`FOCUS_FILL_PEARL` + dark ink) on TV remote focus, with generous `10dp` spacing and zero legacy selection-ring clutter.
  - Added an Apple TV+ obsidian glass **Library Error Self-Rescue Card (`libraryErrorCard`)** in `HomeScreen` with D-pad focus wiring (`KinoHomeFocusNavigator`): when an extension source fails or times out, users now see a structured error card with two large pearl-invert remote actions (**「重试加载」** and **「切换片源」**) reachable directly with `↓`.
