## Kino v0.0.79

### 蓝光圆盘 `.ISO` 内封音轨与 PGS 图形字幕全量提取
- **补齐蓝光 HDMV 音轨流提取**：新增 `BluRayTsPayloadReaderFactory`，在 32 位电视 Media3 播放引擎内原生识别蓝光原盘 PMT 的 `0x83`（Dolby TrueHD / Atmos 提取内嵌 AC-3 5.1 核心）、`0x84` / `0xA1`（蓝光 HDMV E-AC-3）与 `0x85` / `0x86` / `0xA2`（DTS-HD HR / MA / Express）音轨，告别蓝光圆盘丢音轨或仅剩单轨的问题。
- **原生支持蓝光内封 PGS 图形字幕**：新增 `BluRayPgsElementaryStreamReader` 解析蓝光 `0x90` HDMV PGS 字幕流，按显示集（Display Set）重组后直连 Media3 内置 `PgsParser` 渲染，并修复 `ExtractorsFactory` 包装器透传 `SubtitleParser.Factory` 与文本转码配置的问题，同时放宽 7.1 / 高码率环绕声音轨在双声道电视上的菜单可见性，配合 MPLS 语言/编码标签完整展示全部内封音轨与字幕。
- **在线字幕入口文案同步**：将播放器字幕菜单中的在线搜索入口文案同步更新为 `在线搜索字幕…（伪射手 / OpenSub）`。
