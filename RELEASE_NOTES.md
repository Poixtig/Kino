## v0.0.85

- **Android 13/14 单色主题图标统一为方案 3A**：重写 `drawable-anydpi-v33/mm_monochrome.xml` 为方案 3A 单色矢量路径，解决高版本系统主题图标仍显示旧版「M」胶片的问题。
- **修复列表复用海报骨架微光失效**：`KinoPosterShimmerDrawable` 在卡片复用清空旧图时自动重置 6 秒微光计时，兼顾坏链防 60fps 空转与复用加载微光体验。
- **清理剩余旧品牌残留资源与死代码**：删除已无引用的 `mm_brand_horizontal.png` 与 `tv_start_wordmark.xml`（17.8 KB），精简 `HomeDock` 顶部品牌死分支与 `StartupIntro` 废弃闪屏动画。
