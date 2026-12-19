# Kino v0.1.72 (Build 181)

## 传输代理与 Rust 流媒体内核优化
- Rust `kino-stream-core` 引入线程局部零 GC JNI 临时缓冲、对齐 1 MiB 缓存块并修复 64 位 2 MiB 高码率分片环形缓存命中率、HTTP 206 `Content-Range` 校验、EOF 尾片误重试与同会话替换旧缓存驱逐
- 蓝光 ISO 播放新增 MPV 失败快速回退守卫，本地代理与磁盘缓存补齐未知大小 `content://` Range 防护、416 安全关闭与流泄漏修复
- 抽离 HLS 播放列表重写、本地文件端点与磁盘缓存支撑至独立 Kotlin 模块

## 播放控制、DoH 与网盘协议加固
- 修复 Rust 引擎码率读取死代码、MPV 音轨/字幕竞态与 `releasePlayer` 重入及迷你详情残留问题
- 修复 DoH DNS 响应解析中 RFC 1035 RR `CLASS` 偏移错位、截断/非查询响应过滤及 JSON 解析严格 IPv4/IPv6 校验，并限制缓存上限
- 网盘分享与夸克/UC 非 VIP 试看检测升级为完整同源（协议+主机+端口）重定向校验，防止跨域泄露 `Cookie` 与 `Authorization`；源自动更新与选源快照缓存补齐死锁恢复、陈旧配置防护与 `cacheGen` 失效代次校验

## TV 界面、备份还原与刮削性能提升
- 详情页线路切换修复含空项时的 Tier-2 高亮错位；沉浸式海报修复过期模糊位图回收与 `revision` 跨线程可见性；搜索页加固 `syncingInput` 异常复位
- 备份还原协调器修复线程池拒绝或主线程投递失败时的永久锁定风险并补齐主线程守卫；TMDB 刮削评分改为 `Int` 打包零子串 CJK Bigram 以降低搜索内存分配
- 弹窗样式与设置分类切换抽离为独立 Kotlin 模块，补齐空指针与 `isFinishing || isDestroyed` 生命周期守卫并清理不可达代码
