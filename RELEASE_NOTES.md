# v0.1.91 (Build 202)

## 阶段四：全局弹窗、设置页、搜索与二级抽屉 Apple TV+ 质感统一

- **全局页面基底与控件升级（`TvPageSurface`）**：统一设置页、全局搜索键盘坞、直播卡片与账号面板至曜石影院（Obsidian Cinema）深邃基底与 `1dp` 镜面微光描边；聚焦态全面切换为珍珠白反色渐变与 `2dp` 纯白高亮边框，全程 `elevation = 0f` 防止电视光晕；顶部时钟启用等宽数字（`tnum`），分钟跳动零抖动。
- **全局弹窗视觉精修（`AppDialog`）**：弹窗按钮与复选控件告别发灰半透明底色，升级为深邃曜石玻璃底 + 聚焦珍珠白反色 / `2dp` 纯白描边。
- **分栏设置页精修（`SettingsScreen` & `KinoSettingsCategoryAndRowHelper`）**：左侧分类栏与右侧链接/开关行统一补齐静息 `1dp` 曜石微光边框与聚焦珍珠白反色 + `2dp` 纯白边线，层次更清晰、远距辨识度更高。
- **播放二级抽屉与直播频道抽屉统一（`KinoPlaybackSubtitleStyleDrawer` & `TvLiveChannelDrawer`）**：字幕样式抽屉、片头片尾跳过胶囊与直播三栏频道抽屉渐变遮罩全面对齐曜石黑画布，画面过渡更纯净。
