## Kino Android TV v0.0.98

### 1. 分季识别加强与「选季」年份/评分严格隔离
- 扩展 `TvSeriesScraper.parseScrapeQuery` 季数解析：新增识别 `第X期`、`Part X`、`2nd/3rd/4th Season`、罗马数字（`Ⅱ`–`Ⅷ`、`II`–`IV`）及安全的片尾续作数字（如 `鬼灭之刃 2`）。
- 强化 `SeriesScrapeStore.load` 跨季/跨年防火墙，避免同源切换「选季」时错误复用上一季的年份、评分、简介或海报缓存。
- `TvTmdbArtworkClient` 解析 `/tv/{id}` 的 `seasons[]` 分季元数据（分季播出年份 `seasonYear` 与分季 TMDB 评分 `seasonVoteAverage`），并在 `TvV17DetailScreen` 切换季数时实时同步对应季的年份与评分，防止第一季信息覆盖后续季。

### 2. 长标题日漫自动识别优化
- `TvTmdbArtworkClient` 自动补齐剥离季号的基础片名与标点前缀（`～`/`~`/`：`/`—`/`（`/`【`）多路检索，解决长副标题日漫首次打开识别失败需手动纠偏的问题。
- 新增 `cjkBigramSimilarity`（Dice ≥ 62%，仅对 ≥5 字长标题生效）与 ≥4 字清洁前缀匹配，兼容中日译名细微差异，同时继续严格拦截短标题近形错配。

### 3. 手动刮削精简为纯 TMDB 快速检索
- 依据实测网络环境移除手动刮削中的豆瓣与 Bangumi 数据源，筛选栏精简为 `[全部] [剧集] [电影]` 与 `[第 N 季 ×]`，保留片名智能去季号、长标题前缀回退与点击一键定位对应季。
