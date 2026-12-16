## Kino TV v0.1.22 (`versionCode: 131`)

精选同步上游 MarcoMovie `0.7.21`–`0.7.23` 核心增量，全面恢复 DRPY / FTY Guard 站源支持并升级官方直连网盘扫码、智能选线与直播体验。

### DRPY / FTY Guard 恢复与全源网盘同步
- **恢复 DRPY 与 FTY `*Guard` 站源**：解除 `SourceController` 对 DRPY 与 Guard 源的拦截，合入 `TvFtyCredentialHarvester` 与 `TvFtyQuarkSession` 凭据收割与会话恢复能力（`catpaw://` 嵌入式 Node 运行时将在下一版本补齐）。
- **官方直连网盘扫码登录（`TvNetdiskDirectQr`）**：在「网盘与配置中心」新增夸克、UC（扫码①）、百度、阿里云盘官方直连扫码入口，无需依赖特定站源弹窗；升级网盘状态标签，清晰区分「已入库 · 双端加速已就绪 / 可同步全源」与「站源已登录 · 待同步全源」。
- **UC 双端加速防降级与 Wex 同步扩展（`NetdiskCookieSync`）**：新增 `isRedundantUcTvDowngrade` 保护，防止重复同步时裸 `refresh_token` 覆盖包含 `device_id` 的完整 UC TV 双端 JSON；支持从统一 JSON 自动重建完整双端凭证并扩展 `AiWex` / `WexFnw` 配置同步；内置 UC 半截 `__pus` Cookie 预热补齐 `__puus`。

### 智能选线、直播常显时间与刮削优化
- **智能默认选线与空目录回退**：`SourcePreferences` 扩展夸父 / 优汐 / 嘟嘟 / 阿狸等网盘别名识别，详情页默认优先选中直连或已登录网盘线路并自动跳过「待补链」占位；`CatalogScreen` 为 `folder` 空目录卡片补充详情回退探测。
- **直播右上角常显时间与 EPG 匹配强化**：同步上游增强版 `LiveEpgService` 节目单匹配逻辑（保留 Kino 缓存清理联动），新增独立「直播右上角常显时间」开关（默认开启，直播菜单与设置页同步可控）。
- **艺术字（ClearLogo）片名清洗与弹窗焦点**：新增 `TvTitleNormalizer`，自动剥离 `臻彩`、`杜比视界`、`高码`、`网盘线路` 等修饰词提升艺术字命中率；`AppDialog` 暴露当前活跃非安全弹窗状态便于遥控焦点控制。

### 安装说明
- **32 位设备（推荐小米电视 S Pro Mini LED 等 32 位系统电视）**：下载 `Kino-v0.1.22-armeabi-v7a-tv.apk`
- **64 位设备（Android TV 64 位盒子/电视）**：下载 `Kino-v0.1.22-arm64-v8a-tv.apk`
