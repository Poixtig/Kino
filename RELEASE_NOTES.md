# Kino v0.1.40

## 全局焦点自救与播放器释放收尾
- **全局 TV 失焦自救兜底**：在 `KinoMainNavigationController.dispatchKeyEventBeforeSuper` 中新增焦点蒸发检测，当动态隐藏控件、筛选栏收起或弹窗关闭导致 `currentFocus` 丢失或不可见时，按下任意方向键自动调用 `restore()` 精准找回当前页面焦点，杜绝遥控器偶发失灵。
- **ExoPlayer 释放彻底清空主线程延迟任务**：在 `MoviePlayer.release()` 中补充 `main.removeCallbacksAndMessages(null)`，确保快速切集或秒退播放页后不会有残留定时回调继续触发。
