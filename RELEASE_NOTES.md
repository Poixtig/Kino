# Kino v0.0.35（Android TV 专版 · P0 紧急修复版）

面向大屏 Android TV（`armeabi-v7a`）的纯净高码率影音播放器。本版本为 **P0 稳定性与更新机制紧急修复版**，彻底解决片库/历史/搜索列表闪退问题，并正式启用永久固定发布签名证书。

## 本次修复内容
- **彻底修复列表页面闪退（`NoClassDefFoundError: DifferentialMotionFlingTarget`）**：
  - 将 `androidx.core:core` 与 `core-ktx` 同步升级至 `1.13.1`，配套升级 `androidx.annotation`（`1.8.1`）、`annotation-experimental`（`1.4.0`）、`androidx.collection` / `collection-jvm`（`1.4.2`）、`androidx.lifecycle`（`2.6.2`）、`androidx.arch.core`（`2.2.0`）并补齐 `androidx.interpolator`（`1.0.0`），与 `RecyclerView 1.4.0` 完整对齐。
  - 在构建脚本 `scripts/build_android_tv.py` 中新增**关键运行时类完整性自检**，编译打包阶段自动校验核心 AndroidX 类存在于最终依赖集合，彻底杜绝后续依赖升级引入缺类崩溃。
- **正式启用永久固定发布签名证书（彻底解决无法覆盖安装）**：
  - CI 构建流水线接入固定发布签名密钥并启用 SHA-256 证书指纹强校验。
  - **安装提示**：由于 `v0.0.34` 及以前版本使用临时随机签名，**安装 `v0.0.35` 时需要最后一次卸载旧版后安装**；从 `v0.0.35` 起，后续所有版本均支持**直接覆盖安装与应用内无缝更新**，片源配置与观看历史永久保留。

## 下载与校验
- 安装包：`Kino-v0.0.35-armeabi-v7a-tv.apk`
- 校验文件：`Kino-v0.0.35-armeabi-v7a-tv.apk.sha256`
