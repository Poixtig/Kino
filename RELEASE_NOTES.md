## Kino Android TV v0.1.0

### 1. 五层片头 / 片尾自动跳过引擎（本地章节 + 多云端保底）
- 新增 **MKV / MP4 内嵌章节**直接识别（MPV 引擎零延迟读取 `OP / Opening / Intro / ED / Ending / Credits` 章节）。
- `TvCommunitySkipClient` 升级为 **内嵌章节 → TheIntroDB → IntroDB → 两段式 AniSkip（精确时长失败自动去时长重试）→ Anime-Skip GraphQL** 五层保底链路；MAL ID 映射升级为 `relations.yuna.moe → AniList GraphQL → Jikan v4` 三级解析并走 OkHttp 连接池，同时透传 `siteKey` 并输出诊断日志。

### 2. 统一详情页元数据来源，根治海报 / 艺术字错配与留空
- `TvV17DetailScreen` 与 `ImmersivePoster` 统一绑定完整 `Cms.Video` 元数据与同一套 TMDB 匹配结果，升级封面缓存键版本号（`tv_wide_v6`）自动清理旧版误缓存，解决《黄金神威 第四季》等动漫艺术字正确但海报误配真人版的问题。
- 补齐长标题常见错别字回退（如「转身 → 转生」史莱姆）与多级兜底链路（TMDB 横版 Backdrop → 当前季专属 Poster → 主剧集 Poster → 片源原图），并将 `fetchMdbListRatings` 命中的 Logo 与海报实时回填详情页，解决部分剧集海报与艺术字留空问题。

### 3. 各季独立命名番剧自动识别与选季（鬼灭之刃 / 石纪元）
- `DetailScreen.discoverTvRelatedSeasons` 新增公共主标题前缀聚合与 TMDB `seasonSpans` 篇章名联动归季，自动将同片源内的《鬼灭之刃 刀匠村篇》《石纪元 NEW WORLD / SCIENCE FUTURE》等按真实季号归类并在详情页「选季」中直接展示切换。

### 4. 恢复「连按 3 下向上键返回片库 / 分类」快捷操作
- 在 `KinoMainNavigationController` 与 `HomeScreen` 中恢复 TV 遥控器 `KEYCODE_DPAD_UP` 三连击返回逻辑（屏蔽长按重复，仅在短时间窗内 3 次连按触发），无论在分类海报墙还是首页推荐栏均可一键平滑回到顶部片库 / 分类栏。

### 5. 设置界面与播放界面图标全量重绘
- **设置界面（`SettingIconView`）**：新增 18 个语义一对一专属矢量图标（云同步、弹幕、工具条排序、导入还原、历史时钟、清缓存星芒、恢复默认、环境柔光、内核预热闪电、色彩三环、缓冲沙漏、并发线程、超时秒表、去广告盾牌、自动播放、音效均衡器、TMDB 密钥、遥控器），彻底消除不同设置项图标重复。
- **播放界面（`KinoPlaybackToolbarController`）**：按 tvOS 极简液态玻璃风格重绘全部播放控制图标（光学居中播放/暂停、2×2 选集网格、叠层线路画质、双箭头跳过片头/片尾、流光弹幕框、实心声波音轨、精准倍速表盘、IC 解码芯片、睡眠弯月等）。
