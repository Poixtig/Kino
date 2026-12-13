## v0.0.84

- **冷启动开屏统一方案 3A**：同步重绘 `logo_mark.png`、`tv_start_brand.png` 与 `tv_start_brand.xml`，彻底移除冷启动旧版图标与残留文字，全链路统一为方案 3A 纯标志视觉。
- **动效稳定性与省电修复**：
  - 修复无封面海报卡片骨架微光（M1）可能持续 60fps 刷新的问题，增加 6 秒自动静止上限、减弱动效开关与窗口焦点检测。
  - 完善全局搜索光带（S3）后台/退出清理与减弱动效保护。
  - 修复状态提示胶囊（M3）连续弹出时的属性动画冲突与页面切换残留保护。
  - 关闭首页 `TvScrollView` 边缘发光（`OVER_SCROLL_NEVER`），搭配隐藏垂直滚动条使无限下滑更干净。
- **无用代码精简**：彻底删除主程序已不再使用的废弃模块（`DownloadManager`、`TvOfficialNotice`、`TvMineActionMetrics` 及对应旧测试），减小包体与 DEX 负担。
