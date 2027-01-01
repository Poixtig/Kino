## v0.2.56 (Build 267)

### 观影交互、片源管理与选集体验升级
- **观看历史原源秒开**：`TvDetailHost` 新增有界 24 条 LRU 详情缓存（低内存自动释放），从观看历史点击续播时直接复原上次所在片源与线路零等待打开，冷启动则延后后台多源预搜，不再出现反复全量重载。
- **多主源优先匹配与片源拉篮**：支持同时收藏多个优先主源（`★`），点击热门/推荐条目时按优先主源置顶匹配；详情页匹配源超过 4 个时提供「片源拉篮 ▾」2 列液态玻璃抽屉，支持直切片源、就地星标管理优先主源、选中源精准首焦与返回键防透传。
- **切源保留刮削与官方总集数对齐**：在详情页切换不同片源时自动继承已锁定刮削元数据并跨源对齐当前集数，避免切换后海报或集数错乱；新增 `KinoEpisodeCountFormatter`，详情页与播放器选集统一展示官方总集数并在本源未完结时标注更新进度（如 `共 24 集（本源更新至 18 集）`）。
- **无损画质规格分窗与多季按序排列**：新增 `KinoLineSpecSplitter`，当同一网盘/片源线路混排不同画质规格或重复版本时，零过滤拆分为独立可选线路窗口（`4K原盘` → `4K杜比视界` → `4K HDR` → `4K` → `2K` → `1080P` → `720P` → `其他`，同规格多版本自动分入 `(版本2)` 不丢集）；多季混排且带季/集标注时自动按第 1 季第 1 集至最新季最新集顺序重排，番外/花絮顺延至末尾。

### 底层稳定性、音频 HAL 与全仓架构加固
- **音频焦点与音效 HAL 零泄漏**：新增 API-23 兼容的 `TvAudioFocusHelper`（API 26+ 使用 `AudioFocusRequest` 改善 HDMI/CEC 焦点仲裁），并修复 `PlaybackEffects` 在电视音频 HAL 抛错时的原生 `LoudnessEnhancer` 句柄泄漏。
- **全仓生命周期、弹窗与协程取消安全**：全仓异步 UI 回调补齐 `isFinishing || isDestroyed` 守卫；全部 Dialog 显隐收口至 `TvDialogFocusCoordinator.safeShow/safeDismiss` 与 `AppDialog` 根部焦点令牌回滚；新增取消安全滚动原语 `kinoScrollToItem` / `kinoSnapToItem` 并消除挂起函数 `runCatching` 吞取消风险；`KinoIsoRangeReader` 预取异常正确向上传播 `CancellationException`。
- **Compose TV、Kotlin 与 Rust 零退化门禁**：40 个 Compose 模块全覆盖 `key`/`contentType` 与弱 GPU 降级；生产 Kotlin 代码实现零非空断言（`!!`）、API-23 集合兼容与全量 `Locale.ROOT` 规范；`kino-stream-core`（Rust Edition 2024）保持零 `unsafe` / 零 Panic 与 100% `catch_unwind` 防护，并同步固化至 CI 门禁与 91 项核心回归检查。
