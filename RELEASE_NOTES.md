## Kino TV v0.1.23 (`versionCode: 132`)

全量恢复 CatPaw / DRPY / Guard 嵌入式 Node.js 运行时，并接入 UC TV 双端加速（扫码②）与云盘分享直连解析。

### CatPaw / DRPY / Guard 嵌入式 Node.js 运行时
- **三大引擎全面恢复**：引入 `shared/catpaw` 运行时、`CatPawHost` / `NodeRuntime` 桥接层与 `CatPawEngine`、`CatPawSettings`、`DrpyEngine`、`GuardEngine`（含无 NEON 老旧 ARM32 盒子崩溃保护与 Guard → CSP 自动回退），解除 `SourceController` 对 `catpaw://` 的拦截并恢复全源搜索支持。
- **CatPaw 凭据镜像同步与退出清理**：`NetdiskCookieSync` 新增 `mirrorToCatPawConfig` 与 `clearDriveFromCatPawConfig`，全源同步时自动镜像凭据至 `files/catpaw/wexfnwconfig.json`，退出登录时同步清理。
- **分架构单 ABI 打包**：`build_android_tv.py` 集成 `build_catpaw_android.py`，`armeabi-v7a` 与 `arm64-v8a` 各自仅打包对应架构的 `libnode.so` 与 `libmarco_node.so`（保持 16KB 页对齐与 SHA-256 校验完整）。

### UC TV 双端加速（扫码②）与云盘分享直连解析
- **UC TV 扫码②入口**：合入 `TvUcTvOpenApi`，在「网盘与配置中心」新增「UC TV 原画（扫码② 双端加速）」卡片与扫码入口（`NetdiskQrBubble.showNativeUcTvQrBubble`），与 UC 网页 Cookie（扫码①）协同工作并受防降级保护。
- **UC / 夸克分享直连与 4K 播放优化**：合入 `TvCloudShareResolver` 并接入 CatPaw 网盘解析链路，自动识别并跳过 UC 非会员 1 分钟宣传片（切换至 UC TV 完整原画流）、支持最多 16 层 BFS 子目录查找与 10 GB 免费空间自动裁剪，并保持 HLS `.m3u8` 直通 Media3 播放。

### 安装说明
- **32 位设备（推荐小米电视 S Pro Mini LED 等 32 位系统电视）**：下载 `Kino-v0.1.23-armeabi-v7a-tv.apk`
- **64 位设备（Android TV 64 位盒子/电视）**：下载 `Kino-v0.1.23-arm64-v8a-tv.apk`
