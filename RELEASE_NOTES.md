# v0.2.10 (Build 221)

## 全局旧架构清理、详情页同步与独立包名切割 (`com.poixtig.kino`)
- **彻底切换为独立包名 `com.poixtig.kino`**：全量迁移 `android-tv`（525 个 Kotlin 文件，含 `compose/`、`hud/`、`ui/`）与 `shared` 共享模块（`catpaw` / `emby` / `glass` / `source` 共 11 个文件）至 `com.poixtig.kino.*`，同步更新 `AndroidManifest.xml` 安装包 ID、三处 C JNI 桥接符号（`python_bridge.c` / `quickjs_deadline.c` / `node_bridge.c`）、`proguard-rules.pro` 混淆规则与 `build_android_tv.py` 构建配置，并更换为全新独立的 `kino` 发布签名证书。
- **安装提示**：由于安装包 ID 切换为 `com.poixtig.kino`，电视端将以独立新应用安装（不会覆盖旧版）；建议先通过 WebDAV 云同步或局域网备份迁移历史记录与收藏，再卸载旧版。
- **旧版命名与路由收口**：移除废弃的 `TvV17MineScreen`，统一 `TvV17*` 前缀为简洁 `Tv*`，统一片源切换弹窗 TV 路由至 Compose，并强化详情页 ClearLogo 艺术字体、背景剧照与选集列表在刮削出错或手动纠偏后的单一事实来源同步。

## 全栈现代化升级（Compose 1.8.3 · Rust Edition 2024 · Android 15 Target SDK 35）
- **Jetpack Compose 与基础库升级**：Compose 12 个核心依赖整体升级至 `1.8.3`，Lifecycle 升级至 `2.8.7`，Collection 升级至 `1.5.0`，ProfileInstaller 升级至 `1.4.0`，并补齐 `jspecify 1.0.0`（全部通过官方 Maven SHA-256 校验）。
- **Rust 流媒体数据面升级至 Edition 2024**：`native/kino-stream-core` 升级至 `edition = "2024"`，32 处 JNI 导出符号全部迁移至 `#[unsafe(no_mangle)]`。
- **目标系统版本升级至 Android 15 (`targetSdkVersion = 35`)**：同步补齐 Android 13+ 细粒度媒体权限（`READ_MEDIA_VIDEO` / `IMAGES` / `AUDIO`），并保留旧版 TV 盒子存储兼容。
- **结构化 Kotlin 协程桥接**：新增 `core/KinoCoroutines.kt`，在 Compose 弹窗中引入生命周期感知的 `rememberCoroutineScope` + `KinoCoroutines.onIo` 调度。

## 全量 TV 界面 Jetpack Compose 覆盖（共 33 个 Compose 模块）
- **观看历史页 Compose 化**：新增 `KinoComposeHistoryScreen.kt`，TV 端历史记录网格、进度条、菜单管理、清空与云端同步全部切换为 Jetpack Compose。
- **播放器工具弹窗 Compose 化**：新增 `KinoComposePlaybackToolModals.kt`，覆盖在线字幕搜索与语言筛选、字幕样式抽屉、画面调节（亮度/对比度/饱和度/色温/滤镜）、弹幕搜索绑定、播放工具栏排序与首次播放遥控引导。
- **系统弹窗与全局标准对话框 Compose 化**：新增 `KinoComposeSystemToolModals.kt`，在 TV 端统一接管所有标准 `AppDialog`（确认/单选/列表弹窗，自动覆盖 30+ 处系统与片源弹窗），并重写顶部导航栏自定义、TMDB 配置与连通性测试、隐私空间 4 位遥控数字键盘。
- **低频扫码、源核验与诊断表单 Compose 化**：新增 `KinoComposeUtilityModals.kt`，覆盖源核验进度弹窗、首页壁纸扫码上传、手机全局伴侣多网卡二维码、手机扫码配置与局域网接收码、崩溃日志多选提交与扫码导出。

## Phase 1 Full Jetpack Compose Migration
- **首页第一排「继续观看」稳定同步**：保留「继续观看」原名，冷启动异步预热历史记录及云端恢复/清理后即时同步至 Compose 首页，左侧稳定展示 2 张卡片 + 竖线分隔 + 右侧「热门剧集」。
- **顶部悬浮导航栏 Jetpack Compose 重写**：新增 `KinoComposeTopNavBar.kt`，完整接管 TV 顶部胶囊导航栏（全部 8 枚矢量图标、GPU 焦点缩放、3.5 秒无操作自动隐藏、方向键左右循环与下键/返回键即时回落内容区）。
- **纯业务状态控制器抽离**：将首页与详情页状态抽离至 `KinoHomeStateController.kt` 与 `KinoDetailStateController.kt`，将 `KinoComposeHomeBridge` / `KinoComposeDetailBridge` 精简为纯生命周期宿主。
- **物理清理旧版首页网格渲染器**：彻底删除 `KinoHomeGridRenderer.kt`（476 行旧 View 网格构建与贴图裁剪代码），并同步升级自动化回归检查至 81 项。

## Phase 2 Full Jetpack Compose Migration
- **全源搜索弹窗 Compose 重写**：新增 `KinoComposeAllSourceSearchModal.kt`，复用 `SearchCoordinator` 与 `TvSearchMatcher` 并发搜索，提供实时来源过滤胶囊、5 列自适应卡片网格与 GPU 焦点缩放。
- **手动刮削弹窗 Compose 重写**：新增 `KinoComposeScrapeModal.kt`，支持片名编辑检索、剧集/电影/季数筛选、候选海报卡一键绑定与清除覆盖，并即时同步详情页与选集缓存。
- **分类与片库页 Compose 重写**：新增 `KinoComposeCatalogScreen.kt`，完整接管 `CatalogScreen` 分类网格与分页片单，保留 LRU 列表缓存与空目录探测回退。
- **片源切换与管理弹窗 Compose 重写**：新增 `KinoComposeSourcePickerModal.kt`，基于 `PickerSnapshot` 提供分组筛选、站点切换、管理模式与仓库/订阅入口。
- **全局搜索页旧 View 短路**：为 `GlobalSearchScreen` 补齐 `composeBridge.isMounted()` 短路，消除 TV 搜索时的隐藏旧 View 渲染开销。

## Phase 3 Full Jetpack Compose Migration
- **电视设置中心 Compose 重写**：新增 `KinoComposeSettingsScreen.kt`，在 TV 端以 6 分类双栏 Jetpack Compose 接管 `SettingsScreen`，通过无 View 拦截器复用全部现有设置项、开关与偏好持久化逻辑。
- **网盘账号面板 Compose 重写**：新增 `KinoComposeAccountModal.kt`，以纯 Compose 卡片网格展示全部 11 家网盘实时登录状态，完整复用原有扫码②双模式路由与手机伴侣入口。
- **多端云同步弹窗 Compose 重写**：新增 `KinoComposeCloudSyncModal.kt`，提供 WebDAV 地址/账号/密码配置、自动同步与订阅同步开关、明文 HTTP 风险校验及局域网直连入口。
- **统一扫码二维码弹窗 Compose 重写**：新增 `KinoComposeQrModal.kt`，统一承接 `TvRemoteConfigDialog` 手机全能配置与 `NetdiskQrBubble` 网盘直连/UC TV/插件镜像扫码登录，支持实时状态刷新与屏幕常亮管理。

## Phase 4 Full Jetpack Compose Migration
- **播放内全量菜单 Compose 重写**：新增 `KinoComposePlayerBubble.kt` 接管 TV 端 `PlayerBubble.showStructured`，统一以右侧半透明毛玻璃 Compose 面板呈现选集、线路/画质、倍速、音轨、字幕、解码器、片头片尾与更多工具菜单。
- **弹幕设置面板 Compose 重写**：新增 `KinoComposeDanmuSettingsModal.kt` 接管 TV 端 `DanmuSettingsPanel.showAppDialog`，覆盖分剧/全局开关、透明度、显示区域、字号、速度、最大行数、类型过滤、时间偏移与自定义服务地址，实时持久化并回调生效。
- **直播三栏频道抽屉 Compose 重写**：新增 `KinoComposeLiveChannelDrawer.kt` 接管 TV 端 `TvLiveChannelDrawer.show`，不中断播放实时展示分组栏、频道列表与右侧 EPG 节目单进度条，集成收藏、切源与手机扫码排台入口。
- **片头片尾跳过调节弹窗 Compose 重写**：新增 `KinoComposeSkipAdjusterModal.kt` 接管 TV 端 `PlaybackDialogs.showSkipAdjuster`，支持快捷预设、±5s/±15s 微调与一键设为当前播放位置。

## Phase 5 Full Jetpack Compose Migration
- **统一 Compose 根协调器与提示弹窗**：新增 `KinoComposeAppRoot.kt` 并在 `MainActivity.presentRoot` 初始化阶段预装 Activity 级 Compose Lifecycle/SavedState/ViewModel 宿主，彻底消除首次进入 Compose 页面时的 `WindowRecomposer` 延迟；同时在 TV 端以纯 Compose 提示/确认弹窗接管 `MainActivity.notice`。
- **全量 Compose 迁移终验**：全量 29 个 Compose 模块通过语法、花括号平衡、零前端品牌文案检查与 85 项自动化回归检查 + 网盘传输校验 + CI 安全与质量门禁。
