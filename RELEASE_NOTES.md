# Kino v0.1.83 (Build 192)

## Highlights
- **Subtitle & Danmaku Typography (Source Han Sans SC Variable Font)**: Replaced the previous bundled rounded font with open-source **Source Han Sans SC / Noto Sans SC Variable Font** (`SIL OFL 1.1`) configured at optical `wght=500` Medium on Android 8.0+ for crisp, balanced cinema subtitle clarity.
- **Seek Preview Positioning & Layout Fix**: Fixed a bug where resetting `translationY` after setting `panel.y` caused the seek preview frame to jump to the top of the screen on first reveal; removed the duplicate timecode shown beneath the skeleton card when no video frame is loaded yet.
- **Real Video Frame Preview Compatibility**:
  - Enabled HTTP 301/302/307/308 redirect following and full playback header forwarding (`Referer`, `Origin`, `Cookie`, `Authorization`, `User-Agent`) across both HLS `.m3u8`/`.ts` and progressive Range preview fetches.
  - Relaxed HLS and progressive VOD URL matching so signed CDN streams with query parameters or opaque paths are no longer rejected.
  - Added an automatic native `MediaMetadataRetriever` HTTP/HLS fallback whenever custom Range or TS-segment extraction fails (such as non-206 servers, chunked streams, or encrypted HLS playlists).
