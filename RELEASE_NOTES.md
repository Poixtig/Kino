# Kino v0.1.39

## 65 英寸 Mini LED 视觉与字号全量收尾
- **全量清零剩余 `< 14sp` 客厅小字号**：将 `DanmuSettingsPanel`、`AccountPanel`、`AddressInput`、`CatPawSettings`、`CloudSyncDialog`、`SettingsScreen` 与 `SourcePicker` 中残余的 `11.5sp ~ 13.5sp` 按钮、输入框与提示文字统一抬升至 `14sp` 起步，保证 2.5~3.0 米客厅视距轻松可读。
- **消除云同步弹窗暗光“闪光弹”与防光晕收口**：将 `CloudSyncDialog` 获焦时的整行纯白底填充改为深灰底 `#2A303C` + 柔亮灰描边 `#E6E8EC`（开启态标签统一采用 tvOS 天蓝 `#0A84FF` 轻透胶囊），同步柔化 `AppDialog` 焦点边框并将快进预览缩略图底色从纯黑改为防光晕深灰 `#0F1115`。
