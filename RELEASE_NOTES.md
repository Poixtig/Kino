# Kino v0.1.75 (Build 184)

## Rust 像素渲染与弹幕解析下沉
- `libkino_stream_core.so` 新增 `pixel_ops.rs` 与 `jni_pixel.rs`（零 `unsafe` / 零 `unwrap` / 零 `panic!`），将海报 ARGB 盒式模糊（`box_blur_argb`）、磨砂玻璃材质合成（`render_glasswork`）与主色调提取（`extract_ambient_color`）下沉至 Rust 原生层，显著降低首页与详情页切换时的 JVM 堆分配与 GC 抖动，同时保留 Kotlin 自动回退路径
- 扩展 `danmaku_scan.rs` 新增 Dandanplay JSON 弹幕原生解析（复用 `DMK1` 紧凑二进制协议），打通弹幕 XML 与 JSON 双快路径，减少大体积弹幕加载的瞬时内存峰值

## 全仓库 100% 纯 Kotlin + Rust 架构收口
- 完成最后 39 个自研、共享模块与外部 ABI 兼容层（HUD、Emby/CatPaw/Glasswork、`shared/kotlin`、Media3 FFmpeg 解码与渲染、`TvSubtitleSource`、Sardine WebDAV、CatVod `Spider` 反射层、SMTT X5 垫片）及 CI 活跃测试夹具的 Kotlin 迁移，完整保持 JVM/JNI/Spider JAR 字节码兼容
- 清理 117 个未接入 CI 的历史旧 Java 测试夹具与 76 个孤立旧测试脚本，并精简全部构建与 CI 门禁脚本至纯 Kotlin 路径，全仓库正式达成 **607 个 `.kt` + 21 个 `.rs` + 0 个 `.java`** 的干净基线
