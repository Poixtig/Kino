# Kino TV v0.1.20

## 播放稳定性与 IPTV 1080i 抗撕裂
- **修复长播放缓冲死锁**：将 `TvExoLoadControl` 的高水位破死锁保护统一至 `targetBufferBytes()`，覆盖非 UHD 长视频与剧集，杜绝中途永久卡在缓冲态。
- **修复 MPV 切集阻塞主线程**：将 `MpvPlayer` 切集时的 `loadfile` 与属性写入迁至单线程串行命令队列，避免弱网切集导致界面假死。
- **IPTV 直播 1080i 抗撕裂与换台提速**：新增「直播 1080i 隔行抗撕裂优化」开关（默认开启，设置页即时联动），直播模式下自动启用 `deinterlace=yes` 并收紧首帧缓冲等待，消除央视/卫视 1080i 隔行横纹撕裂；同步收紧直播多线路竞速超时。
- **系统跳转安全兜底**：为 `MainActivity.startActivity` 补充异常捕获，避免精简电视 ROM 缺少目标应用时闪退。

## 32 位并发防饥饿与精简源引擎拦截
- **线程池隔离与超时收敛**：在 `KinoExecutors` 中新增独立 `netdiskPool`（4 线程）并将通用 `ioPool` 提升至 6 线程，避免多路网盘预读与搜源/界面 I/O 互相饥饿；为 `NetdiskResolveCache` 预解析汇合加上 8 秒超时上限。
- **CatPaw / Drpy / Guard 显式拦截**：继续保持 35 MB 纯净 TV 版体积，全局搜源自动跳过未内置的 `catpaw://` / `csp_Drpy` / `Guard` 源以提速，手动选择时给出明确中文提示而非静默转圈。

## 构建与供应链加固
- **CI 校验增强**：在 `build-kino-tv.yml` 中为 `kotlinc 2.5.0` 编译包接入 SHA-256 校验，并自动运行网盘账号隔离回归测试；同步清理 `AndroidManifest.xml` 残留版本号。
