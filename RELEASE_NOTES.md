# Kino v0.0.17（Android TV 专版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本完成**方案 F 第三阶段（Phase F3）**，将 `ImmersivePoster.java` 中超过 2,400 行的豆瓣/B站/Bing 元数据、评分、演职员解析与宽图精选抓取引擎整体拆离至独立模块 `ImmersiveMetadataScraper.java`，完成方案 F 收官。

## 本次更新内容
- **详情页元数据与宽图抓取引擎模块化（`ImmersiveMetadataScraper.java`）**：
  - 将 `DoubanCandidate`、`DoubanSubjectBundle`、豆瓣 Rexxar/B站/Bing 宽图与竖图校验抓取、豆瓣/烂番茄评分解析、演职员与详情结构化解析及其独立缓存整体迁出至 `ImmersiveMetadataScraper.java`（2,471 行）。
  - `ImmersivePoster.java` 聚焦全屏海报渲染、氛围色提取与滚动模糊交互，代码行数由 `6,097` 行缩减至 `3,743` 行（净减 **2,354 行**，精简 **38.6%**），并保留全部对外兼容转发入口。
- **零回归保障**：保持全部 Android TV 大屏交互、遥控器焦点导航、海报氛围色、ClearLogo、演职员展示、蓝光/DVD ISO 原盘直放、CatPaw Open 低内存优化与多镜像自动更新完整可用。

## 下载与校验
- 安装包：`Kino-v0.0.17-armeabi-v7a-tv.apk`（支持直接覆盖或应用内自动更新）
- 校验文件：`Kino-v0.0.17-armeabi-v7a-tv.apk.sha256`
