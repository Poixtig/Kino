## Kino v0.1.44 (code 153)

### 详情页黄金一屏布局与遥控器长按动效降级
- **详情页黄金一屏与脏标题清洗**：收束 `DetailScreen` 顶部海报留白比例（`0.15f → 0.11f`，54–92dp）并扩宽底部信息区 Overscan 左右安全边距至 **48dp**，让上方主视觉/操作区与下方剧集分组/首行剧集卡在 16:9 一屏内完整同框；同时接入 `TvTitleNormalizer.cleanDisplayTitle` 清洗详情页主标题噪点。
- **蓝牙遥控器长按连发动效降级**：在 `FocusMotion` 中新增 160ms 连发冷却窗（`noteRapidKeyRepeat` / `isRapidKeyRepeatActive`）并与 `KinoMainNavigationController` 联动，长按方向键高速穿梭海报墙或剧集网格时自动跳过中间帧弹簧动画（保留确认键 `0.97x` 按压回弹），显著减轻 Mali-G52 等电视 GPU 填充率负担。

### 全站 14sp 字号收尾与 CI 永久红线固化
- **详情页 / 设置页 / 云同步弹窗收尾统一**：将 `DetailScreen`（7 处）与 `SettingsScreen`（7 处）剩余的 `11sp`–`13sp` 标签、提示与副标题统一提升至 **14sp**；清理 `PlaybackDialogs` 粗细滑块与 `CloudSyncDialog` 状态徽章残留的青色值（统一为 `#0A84FF` 滑块色与 `#E6E8EC` 单色文本）。
- **CI 静态门禁永久规则固化**：将 `TvSearchPosterAdapter` 与 `CrashReportDialog` 加入 `scripts/kino_ci_gate.py` 单色暗光严格白名单，并新增 `check_tv_ux_and_stability_invariants()` 永久守护标题清洗、搜索主卡聚合、24 卡分页、点播超时静默降级、320dp 侧边快捷面板、扫码导日志、连发动效降级与播放器主线程清理 8 项核心防线。
