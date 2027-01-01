## v0.2.58 (Build 269)

### 优先主源管理与点片自动命中
- **线路管理新增「★ 优先主源」可视化管理**：片源管理顶栏新增 `★ 优先主源` 模式与 `清空主源` 快捷操作，支持点卡片原地切换 `★ 主源1 / ★ 主源2` 顺位并在卡片常驻金色顺位徽标；批量操作栏同步新增「★ 设为优先主源」。
- **点击影视优先匹配设定主源**：详情页全源并发搜源引入 1.2s 主源等待窗口与无感升舱机制，严格按 `primaryRank` 择优绑定，避免被快返回的非主源抢占；同步修复片源快照缓存键与多主源排序。

### 播放页选集/弹幕与 Compose 弹窗深度加固
- **彻底修复选集及 Compose 弹窗闪现空白玻璃**：为 `PluginDialogStyler` 增加 Compose 窗口与 `tv-playback-side-drawer` / `kino-compose-view` 免疫守卫，杜绝插件样式器劫持应用原生弹窗。
- **修复弹幕底行半行裁切与全站焦点自愈**：优化 `TvNativeDialogKit` 右侧抽屉滚动高度计算，消除底行文字半截裁切；全量对齐 10 处模态框为 `KeyUp` 返回/Esc、补齐 10-Foot 安全边距与 `focusRestorer()`，并将全部残余裸 `scrollToItem` / `requestFocus` / 裸 `dismiss()` 迁移至安全原语。

### 精准 Android TV 硬件探测与 32 位稳定性加固
- **重写设备配置探测与智能调优推荐**：支持 `largeHeap` 堆上限、sysfs 物理核心与 `/proc/meminfo` 兜底、CMA 保留区标称内存估算、`VideoCapabilities` 4K 硬解能力校验、`AudioManager` 输出直通编码（AC3/E-AC3/Atmos/DTS/TrueHD）探测及 API 30+ `DisplayManager` 物理 4K 模式识别，消除误报与并发等待丢回调。
- **32 位内存与国际化细节加固**：`KinoBitmapPool.decodeReusable()` 增加 `OutOfMemoryError` 兜底清理；统一残余 `Locale.ROOT` 格式化；全量通过 96 项核心回归检查与 CI 质量门禁。
