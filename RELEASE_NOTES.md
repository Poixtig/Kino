# Kino v0.1.81 (Build 190)

### 彻底移除旧加载/快进组件并全面替换为原生 60fps B · A · A 动效
- **删除旧版快进退胶囊与重复预览层**：彻底删除 `FastForwardScrubCapsule.kt` 及 `PlayerChrome`、`TvSeekFramePreview` 中的旧浮层残留，消除双套 UI 冲突。
- **原生 60fps 扫光进度条与光学细环**：重构 `BrandLogoLoaderView`，零内存分配绘制 4dp 圆角纯白扫光进度条（方案 B 起播胶囊）与单弧旋转光学细环（方案 A 右上缓冲微胶囊）。
- **消除低算力电视 GPU 阴影掉帧**：移除起播与缓冲胶囊的高开销 `elevation` 动态阴影（归零为 `0f`），并在快进预览 `onPreDraw()` 中加入布局坐标缓存，消除无变化帧的冗余重排。

### 快进/快退悬浮预览全面修复
- **修复预览框首帧丢失与连续按键闪烁**：改用进度条轨道比例直接计算游标 X 坐标并在首帧同步测量卡片尺寸，彻底消除 `no_thumb` / `await_layout` 导致的预览框不显示问题；修复连续按遥控器左右键时误触发 `cancelSeekPreview()` 导致预览框反复消失、帧解码中断的问题。
- **修复 Rust 代理流与网盘直链预览白名单**：`TvPreviewRangeFile.isPlaybackFile` 新增 `/rstream/` 及主流网盘直链路径支持，使代理加速流也能正常提取视频缩略帧。
- **剧照兜底与平滑渐显**：视频缩略帧尚未解码完成或封装不支持抽帧时，预览框自动以影片剧照/海报柔和兜底，解码就绪后无缝切换为真实视频帧，不再出现纯黑空框。

### 扩展源兼容性增强
- **补齐 `com.github.catvod.spider.Spider` 兼容基类**：解决部分第三方扩展源因继承旧包名基类触发 `NoClassDefFoundError` 无法初始化的问题。
- **多 JAR 链式类加载兜底**：当站点独立 JAR 缺少公共依赖类（如 `XBPQPlay`）时，自动拼接配置主 JAR 链式加载并支持回退主 JAR，显著提升 `csp_XBPQ` 等扩展源兼容性。
- **JSON 响应容错清洗**：自动剔除部分扩展源返回的 UTF-8 BOM 头与非 JSON 前后缀杂项字符，减少误报 `JSONException`。
