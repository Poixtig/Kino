# Kino v0.1.49 (Build 158)

## 优化与修复
- **取消首帧后的起播超时误切**（`PlaybackController`）：在首帧渲染（`onFirstFrameRendered`）与准备完成（`onPrepared`）时立即取消 VOD 起播超时任务，并在超时回调入口增加首帧、播放状态与播放进度守卫；已确认视频轨但正在等待 4K 硬解出首帧时自动宽限 5 秒，彻底解决夸克 SVIP 已出画却被静默切走到其他线路的问题。
- **夸克 `kaiser` 代理直连解包接入 `kcache`**（`NetdiskRangeReadAhead` / `PlaybackController`）：普通点播遇到爬虫本地 `/kaiser?url=https://...drive.quark.cn` 代理时，自动提取真实夸克直链并附带当前夸克 Cookie 执行 2 字节轻量探测；通过即直连切入 Kino 自研 `kcache` 滑窗并发预读，探测遇 `401/403` 或超时则静默回退原 `kaiser` 代理兜底。
- **MP4 尾部 `moov` 索引单连快读**（`MediaDiskCache`）：大文件末尾 8 MiB 元数据探测跳过多线程并发扇出，单连接一跳完成索引读取，加快 4K MP4 首帧起播与拖动恢复。
