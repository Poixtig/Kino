# Kino v0.1.46 (Build 155)

## 蓝光原盘 ISO 第二阶段核心优化

- **CLPI `EP_map` 原生 O(1) 关键帧直达跳转**：在 `KinoIsoEngine` 中新增 `BDMV/CLIPINF/*.clpi` `CPI/EP_map` 粗表解析器，并通过 `BluRaySeekMapExtractor` / `BluRayEpSeekMap` 注入 Media3 `SeekMap`。拖动进度条与切换音轨时直接通过 1 次 HTTP Range 请求精确定位关键帧，彻底消除 4K 蓝光原盘此前 5～9 次二分探测引发的网盘限流与反复缓冲卡顿；非标准碟片自动无感回退默认探测。
- **PGS 图形字幕零解码二进制特征嗅探**：在 `BluRayTsPayloadReaderFactory` 中以纯头部字节解析方式扫描每条 PGS 轨道前 16 组 Display Set 的 `0x16 PCS`、`0x17 WDS` 与 `0x14 PDS` 段（零位图解码开销），自动识别并在字幕菜单中标注 `(强制)`、`(特效)`、`(多行/双语)` 等实用特征标签，搭配多轨编号清晰区分同语言 DIY 字幕。
- **CI 稳定性不变量门禁加固**：在 `scripts/kino_ci_gate.py` 中新增 9 项蓝光 ISO 与 TV 体验永久防回归门禁（锁定 PGS 延迟解析、`CLPI EP_map`、HDMV `0x80` LPCM、`0x1B` AVC 去重、PGS 特征嗅探、延迟多线程拉流、608dp 加载横幅及软解音轨自动切换）。
