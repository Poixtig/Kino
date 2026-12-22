# Kino v0.1.85 (Build 194)

## Highlights
- **Stable / Preview Update Channel Switcher (`正式版 / 测试版更新通道`)**:
  - Added an interactive `更新通道` selector in the TV Software Update screen (`UpdateScreen`), letting users switch between **正式版（稳定发布）** and **测试版（抢先体验）** directly with the TV remote.
  - Wired `UpdateManager.setChannel(...)` to persist channel selection, clear cached release offers cleanly on channel switch, and immediately check the newly selected channel.
  - Added dedicated preview channel feed routing in `UpdatePolicy` (`preview-feed/android-tv.json` with full multi-mirror acceleration) and updated the release workflow to mark `-beta`/`-rc` tags as GitHub Pre-releases while keeping the rolling `preview-feed` metadata in sync.
