# Kino Release Notes

## v0.1.6 (versionCode 115)
- **扫码推送超时防挂起修复**：`PhoneConfigDialog` 主线程同步等待（`applied.await`）补齐 12 秒超时保护与 `isFinishing() || isDestroyed()` 预检，彻底消除退出瞬间手机端连接永久阻塞的隐患。
- **剩余弹窗黑白灰液态玻璃清零**：
  - `TvNavCustomizeDialog`（导航栏自定义弹窗）：清理二维码地址亮蓝与抓取态薄荷绿文字，统一为柔和银白。
  - `TvCacheManager`（缓存管理弹窗）：清理容量徽章与占用进度条的亮蓝/青蓝/亮红/亮黄残留色，统一为黑白灰渐变液态玻璃。
- **云端自动化质量门禁扩充**：`scripts/kino_ci_gate.py` 同步纳管导航栏自定义与缓存管理弹窗，全库 7 大核心 TV UI 模块永久受 GitHub Actions 零彩色泄漏锁保护。

## v0.1.5 (versionCode 114)
- 局域网安全白名单与隐私模式隔离、1 MB 请求体上限、手机伴侣轮询防误关与触摸拖拽、源管理分组筛选与遥控一键置顶/置底、全局黑白灰统一及清零全部残留 Emoji 与禁用文案。
