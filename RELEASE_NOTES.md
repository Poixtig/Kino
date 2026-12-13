## v0.0.68 (versionCode 77)
- **libmpv 0.42.0 满血内核校验与构建配方**：核验 `dev.jdtech.mpv:libmpv:1.1.0`（mpv 0.42.0 + FFmpeg 9.0.2 + libass 0.17.5 + libcurl 8.23.0 + dav1d 1.5.4 + libplacebo 7.387.0 + MediaCodec + AAudio），并补充 `scripts/native/build_libmpv_android.sh` 支持 `armeabi-v7a` 含 `libbluray` 自定义编译配方。
- **彻底修复 MPV 进不去、销毁超时误回退 Exo 与卡顿掉帧**：`MpvPlayer.release()` / `destroyNativePlayer()` 前先主动中断并关闭 `BlurayIsoProxy` / `KinoIsoEngine` 本地 HTTP 流与在途 OkHttp Range 请求，再发送 `mpv command("stop")` 解除网络阻塞后执行 `destroy()`；将 `DEFAULT_DESTROY_WAIT_BUDGET_MS` 放宽至 6.5s，放宽 `iso=true` 场景 `black_screen_rebind` / `black_screen_fallback` 首帧超时至 12s/8s；接入 `MPV_EVENT_LOG_MESSAGE` 与 `END_FILE reason/error` 运行日志；面向Android TV S Pro（MT9655 / `armeabi-v7a`）强制零拷贝硬解与安全缓存（`hwdec=mediacodec`、`hwdec-codecs=all`、`vo=gpu`、`gpu-context=android`、`opengl-es=yes`、`ao=aaudio,audiotrack`、`framedrop=vo`、`vd-lavc-fast=yes`、`deband=no`、`interpolation=no`、`cache=yes`、`demuxer-max-bytes=96MiB`、`demuxer-max-back-bytes=24MiB`、`demuxer-readahead-secs=15`）。
- **加固 KinoIsoEngine 蓝光正片选择**：以关联 `.m2ts` 物理总字节数最大为第一优先级（扫描上限提升至 256 个 MPLS），严格过滤总时长 < 300 秒且体积 < 盘内最大 `.m2ts` 50% 的提示/花絮播放列表；MPLS 解析异常时直接回退到 `BDMV/STREAM` 下体积最大的单个 `.m2ts` 文件。
- **修复 9978 端口扫码导出网页打不开**：修复 `registerExportPage` 拼接双斜杠 `//export/` 导致 404 的根因，确保 `KinoCompanionServer` 明确绑定 `0.0.0.0:9978` 并在导出弹窗中自动拉起服务；严格遍历 `NetworkInterface` 筛选 `isUp && !isLoopback && !isVirtual` 且优先 `wlan0`/`eth0` 的私有局域网 IPv4（`192.168.x.x` / `10.x.x.x` / `172.16-31.x.x`），在二维码下方明文完整展示 URL。
- **修复「正在检查更新」无限转圈**：元数据检查统一设置 `connectTimeout=6s`、`readTimeout=8s` 与 28s 总时限看门狗，覆盖 5 组 GitHub 镜像代理 + 直连/Raw 轮询，捕获全量异常并展示具体失败原因，同时提供「重试检查更新」按钮。

## v0.0.65 (versionCode 74)
- Tuned ExoPlayer high-bitrate playback (`MoviePlayer` / `TvExoLoadControl`): raised target buffer to 96 MiB (32-bit safe), increased start/rebuffer thresholds (2.5s / 5.0s) with 15s–60s buffer window and 10s back-buffer, and expanded `DefaultExtractorsFactory` TS search window to 4 MiB for Blu-ray PGS subtitle and multi-audio discovery.
- Fixed `KinoIsoEngine` Blu-ray ISO playback: ranked MPLS playlists by referenced `.m2ts` byte size + >=5min feature duration (preventing short region-lock warning clips from hijacking playback), capped MPLS mount probing to 32 candidates for fast mount, and increased HTTP Range read-ahead blocks from 256 KiB to 2 MiB (16 MiB window, 3-block prefetch).
- Fixed MPV 4K high-bitrate stutter (`MpvPlayer`): defaulted to zero-copy `hwdec=mediacodec` + `vo=gpu` (reserving `gpu-next` / `mediacodec-copy` for Anime4K), raised native demuxer cache to 120 MiB / 32 MiB back-buffer, and disabled `deband`/`interpolation` with `vd-lavc-fast=yes`.
- Added a 16 MiB text-payload circuit breaker in `Spider` OkHttp client and an `OutOfMemoryError` guard in `CspEngine.detail` to prevent misbehaving JAR spiders from triggering multi-GB heap allocations.

## v0.0.64 (versionCode 73)
- Decoupled `scripts/build_android_tv.py` and `scripts/build_python_android.py` from `build_catpaw_android.py` by moving the shared NDK `toolchain()` helper into `scripts/android_build_common.py`.
- Removed 65 obsolete repository files (~5.85 MiB) left over from dropped Node.js/CatPaw and Skulpt runtimes (`shared/catpaw/`, `shared/script-host/python-host/`, obsolete build/prepare scripts, and deprecated Node/Drpy/Guard test suites).

## v0.0.63 (versionCode 72)
- Eliminated per-frame `Typeface.create(...)` and `RectF` allocations inside `SubtitleOverlayView.onDraw` by hoisting static `Typeface` constants and reusing a pre-allocated `pillRect`.
- Converted the detail-screen cast strip (`TvV17DetailScreen`) from eager `HorizontalScrollView` + `LinearLayout` inflation to a recycled horizontal `RecyclerView` (`CastStripAdapter`) with a shared oval `ViewOutlineProvider` and lazy portrait decoding.

## v0.0.62 (versionCode 71)
- Removed the redundant legacy Skulpt JS-Python fallback (`assets/python-host/`, 2.22 MiB uncompressed) and orphaned AV1/VP9 license files (`libgav1-LICENSE`, `libvpx-LICENSE`, `libvpx-PATENTS`) from the APK; `.py` spiders now run exclusively on the built-in native CPython 3.11 engine (`NativePythonEngine`).
- Synchronized frontend UI and remote-config settings by removing the obsolete CPython-vs-Skulpt toggle from `SettingsScreen`, `TvSettingsRegistry`, `TvRemoteConfigDialog`, and `TvRemoteConfigServer`, and updating the `DecoderSupport` status label.

## v0.0.61 (versionCode 70)
- Deleted 6 dead Java/Kotlin runtime files left over after removing the unused Node.js/CatPaw runtime (`CatPawHost.java`, `NodeRuntime.java`, `CatPawEngine.java`, `DrpyEngine.java`, `GuardEngine.java`, and `KinoCatPawCache.kt`), while preserving native Python 3.11 (`.py`), QuickJS/WebView (`.js`), and torrent/magnet support.
- Removed dead `catpaw://`, `DrpyEngine`, `GuardEngine`, and `CatPawHost` branches across `SourceController`, `SpiderGatewayServer`, `ImageLoader`, `GlobalSearchScreen`, `TvSourceCheck`, `TvDetailHost`, `TvNativeCheckService`, `Cms`, `JsEngine`, and `KinoMemoryGuardian`.
- Routed `JsEngine.DrpyRuleDetected` fallback directly to `WebViewJsEngine` (`webview-drpy-host.js`) so DRPY JavaScript rules remain runnable without Node.js.

## v0.0.60 (versionCode 69)
- Replaced blocking `SharedPreferences.commit()` disk flushes on UI and page-load paths with non-blocking `.apply()` in `HomeScreen`, `MainActivity` (plugin main-thread recovery guard), `SourceSiteManager`, and `KinoMainNavigationController`, while preserving synchronous `.commit()` in fatal crash-exit, backup-restore, and keystore/transactional writers.
- Converged remaining one-shot `new Thread()` spawns in `AlistAccounts` (connection verification) and `SystemPlayer` (external SRT subtitle download) onto `KinoExecutors.executeIo`.

## v0.0.59 (versionCode 68)
- Deleted 11 orphaned dead Java source files (`androidx/media3/decoder/av1/*`, `androidx/media3/decoder/vp9/*`, and `CatPawSettings.java`) left over after dropping unused native runtimes.
- Removed dead pre-API-16 `Handler`/`Api16Clock` fallback wrapper in `MotionLoop`, folded 7 redundant pre-API-23 `SDK_INT` guards in `PlayerChrome` and `MoviePlayer`, and removed 2 unused imports in `Spider`.

## v0.0.58 (versionCode 67)
- Converted the Continue-Watching and Favorites horizontal rails in `TvV17MineScreen` from eager `HorizontalScrollView` + `LinearLayout` inflation to recycled horizontal `RecyclerView` adapters (`ContinueShelfAdapter` / `FavoritesShelfAdapter`) with ViewHolder reuse, shared rounded `ViewOutlineProvider`, and lazy off-screen poster decoding.
- Expanded shelf capacity to 16 recent history items and 24 favorites while reducing initial view inflation and preserving D-pad focus behavior.

## v0.0.57 (versionCode 66)
- Added `KinoBitmapPool` (`com.poixtig.kino.core`), a thread-safe bounded `inBitmap` reuse pool (8 MiB cap), and integrated it across `ImageLoader` decode paths so pre-downscale buffers and cancelled/stale decodes are reused instead of triggering native heap churn.
- Removed frontend UI entries for previously dropped native runtimes: removed `"CatPaw 本机配置"` from `AccountPanel`, removed `"CatPaw 配置"` from `SourcePicker`, and removed software AV1/VP9 decoder checks and labels from `DecoderSupport`.

## v0.0.56 (versionCode 65)
- Added `KinoExecutors` (`com.poixtig.kino.core`) providing shared bounded IO/cleanup pools and bounded thread-pool factories with idle core-thread timeout to reclaim native thread stacks.
- Replaced all 3 unbounded `Executors.newCachedThreadPool()` instances in `Spider` (DoH resolver, DoH HTTP dispatcher, shared spider HTTP dispatcher) with bounded pools (`8` / `16` / `32` max threads).
- Converged ad-hoc one-shot `new Thread()` spawns in `SpiderGatewayServer`, `CastService`, `UpdateManager`, `MoviePlayer` (ISO mount & MIME sniff), and `TvPlatformCodecList` onto `KinoExecutors`.

## v0.0.55 (versionCode 64)
- Eliminated remaining per-frame `onDraw` allocations in `TvSpecBadgeView` (cached vertical and horizontal `LinearGradient` shaders), `TvArtisticTitleView` (hoisted static glow offset vectors), and `VideoOutput` (cached backdrop draw `Rect`).
- Added API 30+ seamless adaptive frame-rate matching via reflection (`Surface.setFrameRate` with `CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS` on API 31+) in `VideoOutput`, wired to `MoviePlayer.getVideoFrameRate()` and `PlaybackController` with automatic reset on surface teardown.

## v0.0.54 (versionCode 63)
- Switched Android TV DEX compilation from D8 to R8 bytecode shrinking (`-dontobfuscate`) with `aapt2 --proguard`, AAR consumer rules, and dedicated `android-tv/proguard-rules.pro`.
- Preserved all JNI bridges (MPV, QuickJS, jlibtorrent, FFmpeg, native Python), internal reflection targets, Media3/AndroidX/Coroutines contracts, and external Spider DEX host APIs while pruning unreachable library bytecode.

## v0.0.53 (versionCode 62)
- Removed bundled Node.js / CatPaw native runtime (`libnode.so` and `assets/catpaw/`) from the Android TV package while retaining native Python 3.11 spider support, QuickJS, and libtorrent magnet playback.
- Removed redundant ExoPlayer software video decoders (`libgav1JNI.so`, `libvpxV2JNI.so`) and corresponding `Libgav1VideoRenderer` registration, relying on hardware MediaCodec decoding with MPV/FFmpeg fallback.
- Ensured NDK `libc++_shared.so` is explicitly packaged and fixed `llvm-strip --strip-unneeded` path resolution in the TV build script to further shrink native libraries.

## v0.0.52

- **第五阶段第 2 批（设置页零绘制分配与焦点/导航路径精简）**：
  - `MobileShell.SettingIconView` 复用 `RectF` 与 `Path` 缓存对象，消除设置页图标 `onDraw` 内的 40 处瞬时对象分配，提升设置页滚动与焦点切换流畅度。
  - 清理 `FocusMotion`、`KinoMainNavigationController`、`SourcePicker`、`WebViewJsEngine` 中残留的 `minSdkVersion=23` 旧系统兼容判断与冗余 `isTvDevice()` 分支。

## v0.0.51

- **第五阶段精简与渲染优化**：
  - `MiniDetails` 缓存顶部/底部渐变着色器（仅在高度变化时重建），消除详情页滚动期间的每帧 `LinearGradient` 分配。
  - 清理 `GlobalSearchScreen`、`PlaybackController`、`SettingsScreen`、`AppDialog`、`SourceController` 5 个高频界面控制器中的不可达非 TV 分支与移动端遗留逻辑。

## v0.0.50

- **重构精简第四批（渲染与线程性能专项）**：
  - 消除 5 个高频自定义视图绘制期（`onDraw`）的瞬时对象分配：`ImmersivePoster` 缓存渐变着色器与 `DST_IN` 混合模式、`ImageLoader` 复用壁纸目标矩形、`PlayerChrome.StateGlyph` / `MobileShell.IosSwitchView` / `PlayerBubble` 复用 `RectF` 与 `Path`，降低滚动与播控动画期间的 GC 抖动。
  - 将 `CatPawSettings` 局域网中继的每请求裸线程以及 `DownloadManager` 清理/中止裸线程统一收敛至 `KinoLanServerRuntime` 有界并发会话，避免突发请求导致线程暴涨。

## v0.0.48

- **重构精简第三批**：将 7 个局域网扫码服务（配置传输、远程配置、扫码搜索、远程输入、导航自定义、壁纸上传、崩溃日志分享）中重复实现的 HTTP 响应头组装、状态码映射、UTF-8 精确读取、HTML 转义与 Socket 关闭逻辑统一收敛至 `KinoLanServerRuntime.kt`，消除 7 份重复样板代码。

## v0.0.46

- **重构精简第二批**：折叠 `MainActivity`、`PlayerChrome`、`PlaybackControls`、`HomeScreen` 中恒定的非 TV 死分支与移动端布局代码（移除 `PlayerChrome` 移动端竖向工具栏/锁屏布局、`MainActivity` 导航栏高度测量与竖横屏切换死路径及 17 处不可达 `else` 分支），保留播放艺术标题与全部 TV 交互逻辑不变。

## v0.0.45

- **重构精简第一批**：清理全库 180+ 处未使用 Java `import`；移除 `minSdkVersion=23` 下永不触发的旧版系统兼容分支（`UiCompat`、`WebResolver`、`PluginDialogStyler`、`TvHistoryPage`、`MainActivity`）以及 `WebResolver.LegacyClient` 死类与遗留字段。

## v0.0.44

- **第四阶段冗余代码清理**：移除 54 个零调用死方法（涵盖历史直播旧路径、旧版 TLS 兼容层、冗余媒体缓存与配置队列接口、废弃手势/弹幕快照/旧版顶栏与筛选工具函数）以及主界面残留的不可达非 TV 分支，净精简逾千行代码，进一步缩减 DEX 与安装包体积。

## v0.0.43 (2026-12-13)

### 精简重构完整发布版
- **累计精简超 1,590 行冗余与不可达代码**：移除未引用死类 `SpeedLockCapsule`、清理 `AccountPanel` 约 617 行手机端云盘二级页、`MobileShell` 已废弃底部抽屉选择器、`HomeScreen` 122 行手机端历史卡片，以及 12 个核心类中的不可达手机分支与零引用死方法。
- **修复 Kotlin 属性桥接编译问题**：恢复 `OnboardingScreen.getController()` 供 `KinoMainNavigationController.kt` 属性访问，确保双线 CI 编译通过并发布正式安装包。

## v0.0.42 (2026-12-13)

### 深度精简重构与构建修复
- **修复 `v0.0.41` 残留调用并彻底清理死代码**：移除 `MainActivity` 中最后一处已删方法 `applyMobileSystemBars` 的调用及不可达的手机端离线下载队列初始化。
- **第二轮深度精简**：精简 `HomeScreen` 中 122 行不可达的手机端历史卡片构建逻辑，并移除 `PlaybackControls`、`SourceController`、`GlobalSearchScreen`、`OnboardingScreen`、`SettingsScreen` 中 14 个零引用死方法（两轮累计精简超 1,590 行冗余代码）。

## v0.0.41 (2026-12-12)

### 代码重构与精简优化
- **移除未引用死类与历史手机端残留页面**：删除零引用类 `SpeedLockCapsule`、清理 `AccountPanel` 中约 610 行不可达的手机端云盘二级页及辅助构建代码，以及 `MobileShell` 中已废弃的底部抽屉选择器。
- **清理 TV 端不可达的手机分支与冗余方法**：统一移除 `MainActivity`、`PlaybackController`、`SettingsScreen`、`VideoFilterDialog`、`CloudSyncDialog`、`AddressInput`、`SourceController`、`CatalogScreen`、`FavoritesScreen`、`PlayerChrome`、`ImmersivePoster`、`MobileDetailScreen` 中的手机端系统栏/旋转/刘海屏/剪贴板粘贴分支及无调用方法，累计精简 1,280+ 行冗余代码，降低 DEX 体积与维护复杂度。

## v0.0.40 (2026-12-12)

### 核心修复
- **蓝光 ISO 原盘 `3003` 播放修复**：完善 `KinoIsoEngine` 对 UDF 2.50 元数据分区/物理分区（Long AD `partRef`、`extType` 与 `metaMirrorLoc`）的解析，并新增 BDAV 192 字节 `.M2TS` 自动剥离 4 字节时间头、实时转换为标准 188 字节 `0x47` 对齐 MPEG-TS 流（支持精确 HTTP Range 拖动），消除 ExoPlayer 报 `3003` 无法识别容器的问题。
- **首页切换片源即时生效**：移除 `SourcePicker` 切源后等待异步持久化队列才刷新的竞态，改为同步立即执行首页原地切换；修正状态比对改以首页当前实际展示站点为准，并在保留首页失效时自动回退重建，彻底解决“显示已切换但内容未变”的问题。
- **未识别剧集信息时卡片视觉优化**：移除无单集剧照时的竖版封面重复回退，改为自动折叠为紧凑精致的文字选集卡片（隐藏空白画面框与“暂无本集小结”占位字样），避免整屏重复竖图显得生硬。

## v0.0.39 (versionCode 48)
- **网盘 ISO 原盘播放修复**：`KinoIsoEngine` 新增 UDF 2.50 Metadata Partition 解析并升级 `HttpRangeIsoReader` 为 OkHttp Range 请求与重定向追踪，修复网盘点播 ISO 原盘文件挂载失败问题。
- **全局 `:9978` 手机伴侣同屏自动跳转**：将传源、局域网同步、全能配置、网盘扫码登录、导航排序、直播排台与崩溃分享全部接入 `:9978` 全局代理路由，扫码一次不断连并随电视操作自动跳转对应页面。
- **首页海报栏 TMDB 直绑与纯白无衬线粗黑体**：优先直绑 TMDB 海报消除豆瓣/TMDB 切换跳变，收紧 D-Pad 防抖（110ms），未识别艺术字默认改为纯白无衬线粗黑体。
- **同名剧集/动漫视觉海报纠偏**：`🎯 匹配纠偏` 支持同时检索 TMDB、豆瓣与 Bangumi，针对动漫分类加权排序，并提供带海报缩略图与简介的可选卡片列表。
- **片库切换防卡死、剧集预览兜底与精确/模糊搜索**：修复首页切换片库源偶发不刷新或卡死；剧集预览无单集剧照时自动回退剧集剧照/海报而非空白“暂无本机画面”；搜索页新增「精确搜索 / 模糊搜索」切换；`CspEngine` 拦截空响应与 HTML 页，播放器缓冲动效提速至 0.68s 并同步详情页入场过渡。

# Kino v0.0.38（Android TV 专版 · 全局手机伴侣输入同步 + Phase L3 搜索分栏 Kotlin 化）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本打通 **全应用全局扫码/手机伴侣同步**，并完成 **Phase L3** 搜索页分栏焦点与动效层 Kotlin 化重构。

## 本次更新内容
- **全应用全局手机伴侣同步（`KinoCompanionServer.kt` + `TvQrInputHelper.java` + `TvSearchDiscoverySupport.java`）**：
  - **一次扫码，全端通用**：将搜索框扫码、设置页与各配置弹窗的输入二维码全部统一接入 `:9978` 持久手机伴侣枢纽。手机扫码或收藏书签后，切换页面或重新打开输入框均无需重新扫码。
  - **活跃输入框自动同步**：当电视端打开搜索框、影视源配置、直播订阅或任意文本输入弹窗时，手机伴侣网页顶部自动弹出「同步输入」卡片，实时同步标题与提示并一键上屏或清空。
- **Phase L3：搜索分栏焦点与动效层 Kotlin 化（`KinoSearchPaneController.kt`）**：
  - 将 `GlobalSearchScreen.java` 左右分栏焦点追踪、左侧面板折叠/展开动画、海报墙动态列数与比例计算、以及折叠提示气泡完整迁入 `KinoSearchPaneController.kt`。
  - `GlobalSearchScreen.java` 由 `4,287` 行进一步精简至 `3,826` 行（净减 **`461` 行**）。
- **直接覆盖升级**：使用永久固定发布签名证书，支持从 `v0.0.35` – `v0.0.37` 直接覆盖安装或应用内自动更新。

## 下载与校验
- 安装包：`Kino-v0.0.38-armeabi-v7a-tv.apk`
- 校验文件：`Kino-v0.0.38-armeabi-v7a-tv.apk.sha256`
