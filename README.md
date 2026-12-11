# Kino (Android TV)

Pure Android TV cinema player refactored directly on top of [MarcoMovie](https://github.com/Pilipala9919/MarcoMovie)'s mature `android-tv` codebase, tailored for **Xiaomi TV S Pro Mini LED** (`armeabi-v7a`, 192 MB Dalvik heap, 4K HDR10/Dolby Vision/Atmos, 120Hz).

## Highlights (`v0.1`)
- **Pure Android TV Only**: Stripped all non-TV platforms (`android-mobile`, `lite`, `flutter`, `ios`, `macos`, `tvos`, `gateway`) and locked packaging to `com.poixtig.kino` (`armeabi-v7a`).
- **Zero-Download Blu-ray / DVD `.iso` Streaming**: Added `BlurayIsoProxy` (UDF 2.50 + ISO-9660 + BDMV `.mpls` main-feature selection + DVD `VIDEO_TS` VOB chain) wired into `LocalProxy` (`/iso/...`) and `MoviePlayer` for instant seekable streaming over local storage or HTTP Range netdisks.
- **Netdisk & Playback Speed Optimization**:
  - Upgraded `QuarkRangeReadAhead` from 2 lanes to **6 concurrent lanes** (24 MB heap-safe sliding window) across Quark, UC, Baidu, Aliyun, 115, PikPak, WebDAV, and `/iso/` streams.
  - Tuned `TvExoLoadControl` for 192 MB Dalvik heap (`1.2s` fast-start reserve, `3.0s` rebuffer recovery, large chunk reads enabled).
  - Enabled `VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS` for 120Hz cinema cadence and expanded direct-play fast-path to skip blocking pre-play probes on netdisk/WebDAV/ISO URLs.
- **Redesigned Brand & Loader**:
  - **A1 Optical-Balance Logo**: Sculpted pure white `K` with upper-right `#FF3B30` cinema tally dot across all 1:1 adaptive icons and textless 16:9 TV Banners.
  - **Aperture Sweep Loader**: Rewritten zero-allocation `BrandLogoLoaderView` featuring 22° diagonal cinema light-beam sweep, calm red dot pulse, and hairline red-to-white progress bar.

## Build
```bash
python scripts/build_android_tv.py
```

## License
GPL-3.0-only (see `LICENSE`, `NOTICE`, and `THIRD_PARTY_NOTICES.md`).
