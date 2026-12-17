## Kino v0.1.60 (Build 169)

### 全面强化 TVBox / Wex / GitHub 代理源拉取、解密与插件容灾
- **UA 门控与防盗链回退修复**：修复 `Cms.fetchImportSingle` 在遇到防盗链 HTML 伪装页时过早中断回退循环的问题；新增 `okhttp/3.12.11` 经典 TVBox UA，并将 `403 / 406 / 412 / 418 / 429 / 503` 纳入统一 UA 切换重试范围，显著提升对 UA 校验源（如摸鱼、kstore 等）的导入成功率。
- **多层加密与图片隐写解包增强**：统一 `unwrapConfigPayload` 多层解包管线，支持 `**` Base64、WebP/BMP/JPEG/PNG 图片隐写、`2423` AES-CBC 十六进制加密与纯 Base64 的嵌套解包，并接入多仓 `Warehouse.resolve` 子仓解码，避免加密子仓解析报错。
- **GitHub 代理全链路容灾（JSON + JAR + JS/PY/EXT）**：将 `KinoSourceResilience` 多镜像自动故障转移从主配置扩展至 `Cms.fetch`（覆盖 DRPY/JS/Python 规则与远程 `ext`）以及 `CspEngine.obtain`（覆盖 `spider` JAR 插件下载），同时扩展 `http://` 代理前缀、`gist` 与 `raw.gitmirror.com` 识别。
- **Spider JAR 与 `ext` 路径解析加固**：`Cms.resolveConfigJar` 支持大小写不敏感 `;md5;` 解析；`CspEngine.obtain` 支持 `;md5;` 尾随参数容错、下载前多 UA 防盗链回退及 ZIP/`classes.dex` 前置校验；`Cms.resolveConfigExt` 扩展对 `site` / `file` / `config` / `ext` 相对路径的自动补全。
