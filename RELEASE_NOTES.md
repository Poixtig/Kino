## Kino v0.1.59 (Build 168)

### 完整支持 CatPaw / MyCatPaw 节点源包导入与运行
- **本地源包直导（`dist.zip` / `index.js`）**：扩展 `LocalSourcePackage` 与 `TvLocalSourceImporter`，支持直接导入包含 `index.js` 与 `index.config.js` 的 CatPaw 压缩包（如 `dist.zip`）或独立打包脚本，自动识别并安装到内置 Node.js 宿主引擎（`catpaw://`）。
- **在线链接一键导入**：打通 `SourceController` 对 `.../index.js.md5`、`.../index.config.js` 及原始 `.../index.js` 在线源地址的识别与拉取，自动配对下载同目录 `index.config.js` 并启用 `CatPawEngine` 可用性路由。
- **配置注入与完整性校验**：升级 `shared/catpaw/host.cjs` 与 `CatPawHost`，在不破坏 `index.cjs` SHA-256 校验的前提下，原子写入并加载同目录 `index.config.cjs` 传递给 `bundle.start(config)`，确保自定义站点配置与颜色主题完整生效。
