# Kino v0.1.77 (Build 186)

## 安全加固与凭据保护
- 移除 `Spider` 中放行任意证书与弱 TLS 协议（TLSv1.0/1.1）的逻辑，API < 24 复用组合 ISRG SSL 工厂与 TrustManager；`TvTmdbArtworkClient` 同步复用并修复 `RedirectCookie` 的 `Secure` 属性校验
- 手机伴侣页 `companion.html` 为 `#routeFrame` 增加 `sandbox`，新增同源路由校验并移除内联事件拼装；线路超过 120 条时显示截断提示
- `RemoteInputServer` 与 `WallpaperUploadServer` 校验内部代理密钥或同源来源；`KinoCompanionServer` 拒绝非 `identity` 的 `Transfer-Encoding`（415）、补齐隐私模式锁定与导出 TTL/容量限制，并在 `stop()` 时完整释放引用与路由映射
- `CatPaw` 局域网中继拒绝回环 `Host`、校验 `Origin`/`Sec-Fetch-Site`，并在响应超 512 KiB 时返回 `502` 而非截断；`ProxyAddress` 改为无 DNS 阻塞回环解析与恒定时间 Token 比较
- UC TV OpenAPI Token 交换升级为 HTTPS；远程控制台隐藏并保护 `tmdb_api_key`，`webdav_pass` 改走 `SecureStorage`；未声明 MD5 校验的 Spider 插件不再展开第三方 GitHub 镜像；`UpdatePolicy` 仅保留精确镜像域名
- `DanmakuView` 限制本地弹幕读取在应用沙盒目录内；隐私空间 PIN 错误锁定改用单调时钟；JS 引擎限制存储键/值长度并阻止覆写受管凭据保留键；`host.cjs` 与 `utils-lib.mjs` 过滤原型链敏感键

## 原生内核与运行时稳定性
- `node_bridge.c` 修复栈缓冲越界与空指针检查；`python_bridge.c` 改为原子状态标记并完整转义 JSON 控制字符；`quickjs_deadline.c` 补齐局部引用释放与异常检查
- `kino-stream-core`（Rust）加固并发连接上限、恒定时间 Token 校验、跨源敏感头剥离、206/EOF 探测边界、缓存覆写顺序、JNI 分块有界读取与异常清理，并限制 M3U/JSONC/HLS/XMLTV/弹幕/NFO/字幕/像素处理边界以防畸形输入 DoS
- 修复 `MpvPlayer` 生命周期调度、`http-header-fields` CRLF 注入与 `referrer` 残留；`WebViewJsEngine` 复用 `OkHttpClient` 与资产缓存并在关闭时解绑 JS 接口；`NativePythonEngine` 串行释放；`NodeRuntime` 在原生库加载成功后再写入崩溃保护哨兵；修复 `EmbyAccounts` Activity 泄漏、`GlassworkSurface` 错误复位、低内存图床收缩比例与 `android_runner.py` 8 MiB 解压上限

## 构建门禁与文档对齐
- `build-kino-tv.yml` 新增标签/版本号/`RELEASE_NOTES.md`/签名密钥一致性校验与退出密钥清理；`build_android_tv.py` 打包 `THIRD_PARTY_NOTICES.md` 并在发布模式下强制校验签名指纹
- 扩展 `kino_ci_gate.py` 与 `run_api23_callback_checks.py` 覆盖范围；同步 `media-dependencies.json`、第三方声明与 `README.md`；移除 19 个已弃用的 `shared/script-host/*` 重复文件；`EmbyLibrary` 客户端标识统一为 `Kino`
