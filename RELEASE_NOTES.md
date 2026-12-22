# Kino v0.1.76 (Build 185)

## 全局液态玻璃统一与品牌资产升级
- 全局统一中性暗黑液态玻璃视觉体系，上线 47 枚官方规格徽标（`assets/badges/obsidian/`）并在后台异步预热常用徽标，同时更新品牌图标、16:9 TV Banner 与 `MiniDetails` 细节展示
- 优化 `KinoApertureRenderer` 与 `KinoHomeHeroViews` 合成层次

## TV GPU 流畅度调优与遥控器交互升级
- 移除 `KinoHomeHeroStageView` 全屏离屏 `saveLayer`/FBO，改用单层 `#0E0E11` 渐变遮罩与快速连按直切
- `PlayerChrome` 与 `TvLiveChannelDrawer` 阴影层按 `TvGlassTier.isWeakTvGpu()` 自动降级，并修复抽屉阴影调用点；快速连按 DPAD 时跳过 160ms 海报淡入，Hero 防抖调优至 180ms
- 电视播放交互升级：返回键支持 2 秒内双击干净退回详情页；方向上键直达选集/换源抽屉、下键切换底部控制栏；长按快进触发阈值由 500ms 缩短至 300ms
- 设置页支持分层返回（右侧设置项先退回左侧分类栏）；首页支持返回顶部及零延迟双击退出提示
