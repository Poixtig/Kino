# Kino v0.1.73 (Build 182)

## Rust 流媒体与蓝光原盘二进制解析升级
- 新增纯安全 Rust 蓝光元数据解析器（`bluray_meta.rs`，零 `unsafe`/零 `panic`），接管 MPLS 播放列表与 CLPI 节目流/EP-Map 二进制解析并通过 JNI 桥接至 Kotlin，同时修复原 Kotlin 端大文件 32 位有符号整数溢出隐患并保留透明降级回退
- `kino-stream-core` 将 BDAV 192→188 拆包切分为 L2 缓存友好的 1,024 包窗口、线程局部缓冲上限降至 256 KiB 并在 JNI 异常路径及时回收；环形缓存改用嵌套 `Arc<str>` 会话桶实现零分配读取与 O(1) 会话淘汰；修复并发拉流取消竞态与对冲等待期间占槽问题
- `KinoHlsPlaylistRewriter` 缓存基础 URL 并消除双重字符串拷贝，减少大 M3U8 重写内存抖动

## 弹幕、EPG 节目单与刮削内存峰值优化
- 弹幕解析（`DandanplayProvider`）以流式 `XmlPullParser` 替代 DOM 树构建并消除逐条弹幕 `split` 数组分配，显著降低高弹幕量剧集内存占用
- 直播 EPG（`LiveEpgService`）修复大型 XMLTV 文本全量 `trim()` 与 UTF-8 校验触发的 20–80 MiB 瞬时内存翻倍问题，改为 64 KiB 零分配前缀探测
- 建立共享预编译正则与文本归一化注册表（`KinoScraperTextNormalizer`），全量消除刮削器、台标、TMDB、弹幕、源配置（`Cms`）与网盘 Cookie 同步（`NetdiskCookieSync`）热点路径中的内联 `Pattern.compile` 与 `replaceAll`/`matches` 分配

## 伴侣控制台与播放工具栏模块化重构
- 将 Companion 伴侣导出页 HTML/JS 从 Kotlin 代码抽离至独立资产 `assets/companion/export.html`，并修复 HTTP `Content-Length` 超 2 GiB 时的 `Int` 溢出绕过风险
- 将 1,598 行 `KinoPlaybackToolbarController` 拆分为矢量图标按钮 `KinoModernIconButton`、悬浮提示控制器 `KinoToolbarTooltipController` 与精简主控制器，清理不可达移动端死分支与冗余绘制代码
