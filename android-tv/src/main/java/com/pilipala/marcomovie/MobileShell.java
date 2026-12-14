package com.pilipala.marcomovie;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * Pure Android TV build: mobile shell navigation & pages stripped; shared Liquid Glass UI
 * components (bindCardTouchFeedback, IosSwitchView, SettingIconView)
 * remain intact for TV Settings/Update screens.
 */
final class MobileShell {
    static void bindCardTouchFeedback(
            MainActivity a,
            View card,
            android.graphics.drawable.Drawable normalBg,
            android.graphics.drawable.Drawable pressedBg) {
        if (card == null) return;
        card.setOnTouchListener(
                (v, ev) -> {
                    int act = ev.getActionMasked();
                    if (act == android.view.MotionEvent.ACTION_DOWN) {
                        if (pressedBg != null) v.setBackground(pressedBg);
                        if (!a.reduced) {
                            v.animate().cancel();
                            v.animate().scaleX(0.986f).scaleY(0.986f).setDuration(80).start();
                        }
                    } else if (act == android.view.MotionEvent.ACTION_UP
                            || act == android.view.MotionEvent.ACTION_CANCEL) {
                        if (normalBg != null) v.setBackground(normalBg);
                        if (!a.reduced) {
                            v.animate().cancel();
                            v.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                        }
                    }
                    return false;
                });
    }

    /** iOS-style capsule toggle switch (`50dp × 30dp`, emerald/iOS-green track + sliding white thumb). */
    static final class IosSwitchView extends View {
        private final MainActivity a;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean checked;
        private float progress;
        private android.animation.ValueAnimator animator;

        IosSwitchView(MainActivity activity, boolean initialChecked) {
            super(activity);
            this.a = activity;
            this.checked = initialChecked;
            this.progress = initialChecked ? 1f : 0f;
            setClickable(false);
            setFocusable(false);
        }

        boolean isChecked() {
            return checked;
        }

        void setChecked(boolean next, boolean animate) {
            this.checked = next;
            float target = next ? 1f : 0f;
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            if (!animate || Math.abs(progress - target) < 0.01f) {
                progress = target;
                invalidate();
                return;
            }
            animator = android.animation.ValueAnimator.ofFloat(progress, target);
            animator.setDuration(160);
            animator.setInterpolator(new android.view.animation.DecelerateInterpolator());
            animator.addUpdateListener(
                    anim -> {
                        progress = (Float) anim.getAnimatedValue();
                        invalidate();
                    });
            animator.start();
        }

        private static int blendColor(int c1, int c2, float ratio) {
            float r = Math.max(0f, Math.min(1f, ratio));
            int a1 = (c1 >>> 24) & 0xff,
                    r1 = (c1 >> 16) & 0xff,
                    g1 = (c1 >> 8) & 0xff,
                    b1 = c1 & 0xff;
            int a2 = (c2 >>> 24) & 0xff,
                    r2 = (c2 >> 16) & 0xff,
                    g2 = (c2 >> 8) & 0xff,
                    b2 = c2 & 0xff;
            int oa = Math.round(a1 + (a2 - a1) * r);
            int or = Math.round(r1 + (r2 - r1) * r);
            int og = Math.round(g1 + (g2 - g1) * r);
            int ob = Math.round(b1 + (b2 - b1) * r);
            return (oa << 24) | (or << 16) | (og << 8) | ob;
        }

        private final RectF trackRect = new RectF();
        private final RectF strokeRect = new RectF();

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float radius = h / 2f;
            int trackColor = blendColor(0x58787880, 0xFF0A84FF, progress);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(trackColor);
            trackRect.set(0, 0, w, h);
            c.drawRoundRect(trackRect, radius, radius, paint);

            if (progress < 0.95f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, a.dp(0.8f)));
                paint.setColor(blendColor(0x2effffff, 0x00ffffff, progress));
                float inset = paint.getStrokeWidth() / 2f;
                strokeRect.set(inset, inset, w - inset, h - inset);
                c.drawRoundRect(strokeRect, radius, radius, paint);
            }

            float pad = a.dp(2f);
            float thumbRadius = (h - pad * 2f) / 2f;
            float minCx = pad + thumbRadius;
            float maxCx = w - pad - thumbRadius;
            float cx = minCx + (maxCx - minCx) * progress;
            float cy = h / 2f;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x33000000);
            c.drawCircle(cx, cy + a.dp(0.8f), thumbRadius, paint);

            paint.setColor(Color.WHITE);
            c.drawCircle(cx, cy, thumbRadius, paint);
        }
    }

    /**
     * Semantic vector icon badge for Settings cards (`38dp × 38dp` rounded-square tinted badge +
     * bespoke vector glyph per setting item).
     */
    static final class SettingIconView extends View {
        // Level-1 Primary Categories
        static final int ICON_SOURCES = 1;
        static final int ICON_NETDISK = 2;
        static final int ICON_PLAYBACK = 3;
        static final int ICON_APPEARANCE = 4;
        static final int ICON_SYSTEM = 5;

        // Subpage 1: 片源与直播配置
        static final int ICON_CLIPBOARD = 11;
        static final int ICON_LINK_CODE = 12;
        static final int ICON_FOLDER_FILE = 13;
        static final int ICON_LIVE_TV = 14;
        static final int ICON_SWITCH_SOURCE = 15;
        static final int ICON_PLUGIN_EXT = 16;

        // Subpage 2: 播放、解码与字幕
        static final int ICON_ENGINE_CORE = 21;
        static final int ICON_DECODER_CHIP = 22;
        static final int ICON_HDR_TUNNEL = 23;
        static final int ICON_AUTO_NEXT = 24;
        static final int ICON_SKIP_TIMELINE = 25;
        static final int ICON_SUBTITLE = 26;

        // Subpage 3: 界面外观与偏好
        static final int ICON_UI_SCALE = 31;
        static final int ICON_NAV_FONT = 32;
        static final int ICON_GLASS_BLUR = 33;
        static final int ICON_MOTION_SPARK = 34;
        static final int ICON_TRASH_CLEAR = 35;
        static final int ICON_HERO_CARD = 36;

        // Subpage 4: 备份、更新与诊断
        static final int ICON_UPDATE_CLOUD = 41;
        static final int ICON_DIAGNOSTIC_LOG = 42;
        static final int ICON_BACKUP_SAFE = 43;

        // Additional TV / Advanced Settings Icons
        static final int ICON_WALLPAPER = 51;
        static final int ICON_GRID_COLS = 52;
        static final int ICON_AUDIO_WAVE = 53;
        static final int ICON_ASPECT_RATIO = 54;
        static final int ICON_SPEED_GAUGE = 55;
        static final int ICON_REPEAT_LOOP = 56;

        // Distinct 1-to-1 Semantic Icons (v0.1.0 zero-duplication redraw)
        static final int ICON_CLOUD_SYNC = 61;
        static final int ICON_DANMAKU = 62;
        static final int ICON_TOOLBAR_ORDER = 63;
        static final int ICON_RESTORE_IMPORT = 64;
        static final int ICON_HISTORY_CLOCK = 65;
        static final int ICON_CACHE_BROOM = 66;
        static final int ICON_FACTORY_RESET = 67;
        static final int ICON_AMBIENT_GLOW = 68;
        static final int ICON_PREWARM_BOLT = 69;
        static final int ICON_COLOR_PALETTE = 70;
        static final int ICON_BUFFER_WAVES = 71;
        static final int ICON_THREADS_CPU = 72;
        static final int ICON_TIMEOUT_TIMER = 73;
        static final int ICON_AD_SCISSORS = 74;
        static final int ICON_AUTO_PLAY = 75;
        static final int ICON_AUDIO_BOOST = 76;
        static final int ICON_TMDB_KEY = 77;
        static final int ICON_REMOTE_KEY = 78;

        private final MainActivity a;
        private final int kind;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float focusProgress = 0f;

        SettingIconView(MainActivity activity, int kind) {
            super(activity);
            this.a = activity;
            this.kind = kind;
        }

        void setFocusProgress(float p) {
            float clamped = Math.max(0f, Math.min(1f, p));
            if (Math.abs(clamped - focusProgress) > 0.004f) {
                focusProgress = clamped;
                invalidate();
            }
        }

        static int kindForSetting(String key, String title) {
            String k = key == null ? "" : key;
            String t = title == null ? "" : title;
            if (k.contains("settings-appearance")) return ICON_APPEARANCE;
            if (k.contains("settings-subtitle-danmu")) return ICON_SUBTITLE;
            if (k.contains("setting-danmu") || k.contains(Prefs.DANMAKU_DEFAULT) || t.contains("弹幕"))
                return ICON_DANMAKU;
            if (k.contains("settings-playback")) return ICON_PLAYBACK;
            if (k.contains("settings-data-sync")) return ICON_BACKUP_SAFE;
            if (k.contains("settings-sources") || k.contains("settings-data")) return ICON_SOURCES;
            if (k.contains("settings-updates") || t.contains("更新")) return ICON_UPDATE_CLOUD;
            if (k.contains("tmdb") || t.contains("TMDB") || t.contains("刮削")) return ICON_TMDB_KEY;
            if (k.contains("settings-cloud-sync") || t.contains("同步") || t.contains("WebDAV"))
                return ICON_CLOUD_SYNC;
            if (k.contains("settings-accounts") || t.contains("网盘")) return ICON_NETDISK;
            if (k.contains("settings-live-import") || t.contains("直播")) return ICON_LIVE_TV;
            if (k.contains("settings-import") || t.contains("配置源") || t.contains("订阅"))
                return ICON_LINK_CODE;
            if (k.contains(Prefs.TV_PLAYER_TOOLBAR_ORDER)
                    || t.contains("工具条")
                    || t.contains("按钮顺序")) return ICON_TOOLBAR_ORDER;
            if (k.contains("settings-depots") || t.contains("线路") || t.contains("切换"))
                return ICON_SWITCH_SOURCE;
            if (k.contains(Prefs.EXPERIMENTAL_CSP) || t.contains("扩展")) return ICON_PLUGIN_EXT;
            if (k.contains("settings-restore") || t.contains("还原") || t.contains("导入"))
                return ICON_RESTORE_IMPORT;
            if (k.contains("settings-backup") || t.contains("备份") || t.contains("导出"))
                return ICON_BACKUP_SAFE;
            if (k.contains("settings-logs") || t.contains("日志") || t.contains("诊断"))
                return ICON_DIAGNOSTIC_LOG;
            if (k.contains("clear-images") || t.contains("缓存")) return ICON_CACHE_BROOM;
            if (k.contains("clear-history") || t.contains("清除") || t.contains("清空"))
                return ICON_TRASH_CLEAR;
            if (k.contains("settings-reset") || t.contains("恢复默认") || t.contains("重置"))
                return ICON_FACTORY_RESET;
            if (k.contains("settings-history") || t.contains("历史")) return ICON_HISTORY_CLOCK;
            if (k.contains(Prefs.REPEAT_MODE) || t.contains("循环")) return ICON_REPEAT_LOOP;
            if (k.contains(Prefs.SHOW_HERO_BANNER)
                    || t.contains("推荐卡片")
                    || t.contains("首推")
                    || t.contains("巨幕")) return ICON_HERO_CARD;
            if (k.contains(Prefs.UI_SCALE_PERCENT) || t.contains("界面大小") || t.contains("缩放"))
                return ICON_UI_SCALE;
            if (k.contains(Prefs.NAV_SCALE_PERCENT) || t.contains("导航栏")) return ICON_NAV_FONT;
            if (k.contains(Prefs.HOME_COLUMNS) || t.contains("每行海报") || t.contains("片库视图"))
                return ICON_GRID_COLS;
            if (k.contains(Prefs.HOME_AMBIENT) || t.contains("柔光") || t.contains("压暗"))
                return ICON_AMBIENT_GLOW;
            if (k.contains("wallpaper") || t.contains("壁纸") || t.contains("图片"))
                return ICON_WALLPAPER;
            if (k.contains(Prefs.REDUCED_TRANSPARENCY) || t.contains("透明") || t.contains("玻璃"))
                return ICON_GLASS_BLUR;
            if (k.contains(Prefs.REDUCED)
                    || k.contains(Prefs.STARTUP_ANIMATION)
                    || t.contains("动画")
                    || t.contains("动态")) return ICON_MOTION_SPARK;
            if (k.contains(Prefs.VIDEO_OUTPUT)
                    || k.contains(Prefs.TUNNELED_PLAYBACK)
                    || t.contains("HDR")
                    || t.contains("画面输出")) return ICON_HDR_TUNNEL;
            if (k.contains(Prefs.PLAYER_PREWARM) || t.contains("预热") || t.contains("加速"))
                return ICON_PREWARM_BOLT;
            if (k.contains(Prefs.PLAYER_ENGINE) || t.contains("播放器")) return ICON_ENGINE_CORE;
            if (k.contains(Prefs.DECODER_MODE) || k.contains("decoders") || t.contains("解码"))
                return ICON_DECODER_CHIP;
            if (k.contains(Prefs.AUDIO_EFFECT) || k.contains(Prefs.LOUDNESS_BOOST) || t.contains("音效") || t.contains("响度"))
                return ICON_AUDIO_BOOST;
            if (k.contains(Prefs.SOFTWARE_AUDIO)
                    || k.contains(Prefs.PREFER_AAC)
                    || t.contains("音轨")
                    || t.contains("音频")) return ICON_AUDIO_WAVE;
            if (k.contains(Prefs.PICTURE_EFFECT) || t.contains("色彩") || t.contains("画质"))
                return ICON_COLOR_PALETTE;
            if (k.contains(Prefs.ASPECT) || t.contains("画面比例")) return ICON_ASPECT_RATIO;
            if (k.contains(Prefs.BUFFER_SECONDS) || t.contains("缓冲")) return ICON_BUFFER_WAVES;
            if (k.contains(Prefs.SEARCH_THREADS) || t.contains("线程") || t.contains("并发"))
                return ICON_THREADS_CPU;
            if (k.contains(Prefs.SEARCH_TIMEOUT) || t.contains("超时")) return ICON_TIMEOUT_TIMER;
            if (k.contains(Prefs.PLAY_SPEED) || t.contains("倍速") || t.contains("速度"))
                return ICON_SPEED_GAUGE;
            if (k.contains(Prefs.AUTO_PLAY_DETAIL) || t.contains("自动播放")) return ICON_AUTO_PLAY;
            if (k.contains(Prefs.AUTO_NEXT) || t.contains("下一集") || t.contains("连播"))
                return ICON_AUTO_NEXT;
            if (k.contains(Prefs.HLS_AD_STRIP) || t.contains("m3u8") || t.contains("广告"))
                return ICON_AD_SCISSORS;
            if (k.contains(Prefs.SKIP_INTRO) || k.contains(Prefs.SKIP_OUTRO) || t.contains("跳过片"))
                return ICON_SKIP_TIMELINE;
            if (k.contains(Prefs.SUBTITLE_SIZE)
                    || k.contains(Prefs.SUBTITLE_STYLE)
                    || t.contains("字幕")) return ICON_SUBTITLE;
            if (t.contains("遥控") || t.contains("按键") || t.contains("快捷"))
                return ICON_REMOTE_KEY;
            return ICON_SOURCES;
        }

        int iconKind() {
            return kind;
        }

        private final RectF tmpRect = new RectF();
        private final Path tmpPath = new Path();
        private final Path tmpPath2 = new Path();

        private RectF rect(float left, float top, float right, float bottom) {
            tmpRect.set(left, top, right, bottom);
            return tmpRect;
        }

        private Path path1() {
            tmpPath.rewind();
            return tmpPath;
        }

        private Path path2() {
            tmpPath2.rewind();
            return tmpPath2;
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float cx = w / 2f, cy = h / 2f;
            // Unified Apple tvOS frost-white monochrome glass squircle (adapts cleanly to focused white pill)
            int badgeBg = FocusMotion.lerpColor(0x1affffff, 0x14101013, focusProgress);
            int badgeBorder = FocusMotion.lerpColor(0x28ffffff, 0x24101013, focusProgress);
            int strokeColor = FocusMotion.lerpColor(0xfff2f4f8, 0xff101013, focusProgress);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(badgeBg);
            c.drawRoundRect(rect(0.5f, 0.5f, w - 0.5f, h - 0.5f), a.dp(10), a.dp(10), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(badgeBorder);
            paint.setStrokeWidth(Math.max(1f, a.dp(1)));
            c.drawRoundRect(rect(0.5f, 0.5f, w - 0.5f, h - 0.5f), a.dp(10), a.dp(10), paint);

            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(strokeColor);
            paint.setStrokeWidth(a.dp(1.65f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);

            switch (kind) {
                case ICON_SOURCES:
                    {
                        // 3D stacked layers
                        Path top = path1();
                        top.moveTo(cx, cy - a.dp(8f));
                        top.lineTo(cx + a.dp(8f), cy - a.dp(3.2f));
                        top.lineTo(cx, cy + a.dp(1.6f));
                        top.lineTo(cx - a.dp(8f), cy - a.dp(3.2f));
                        top.close();
                        c.drawPath(top, paint);
                        c.drawLine(cx - a.dp(8f), cy + a.dp(0.8f), cx, cy + a.dp(5.2f), paint);
                        c.drawLine(cx + a.dp(8f), cy + a.dp(0.8f), cx, cy + a.dp(5.2f), paint);
                        c.drawLine(cx - a.dp(8f), cy + a.dp(4.4f), cx, cy + a.dp(8.8f), paint);
                        c.drawLine(cx + a.dp(8f), cy + a.dp(4.4f), cx, cy + a.dp(8.8f), paint);
                        break;
                    }
                case ICON_NETDISK:
                    {
                        // Cloud drive with upward sync arrow
                        RectF base =
                                rect(
                                        cx - a.dp(8.2f),
                                        cy - a.dp(1.5f),
                                        cx + a.dp(8.2f),
                                        cy + a.dp(6.8f));
                        c.drawRoundRect(base, a.dp(4.2f), a.dp(4.2f), paint);
                        c.drawArc(
                                rect(
                                        cx - a.dp(5.2f),
                                        cy - a.dp(7.5f),
                                        cx + a.dp(5.2f),
                                        cy + a.dp(2.5f)),
                                185,
                                170,
                                false,
                                paint);
                        c.drawLine(cx, cy + a.dp(4.2f), cx, cy - a.dp(1.2f), paint);
                        c.drawLine(cx - a.dp(2.3f), cy + a.dp(1f), cx, cy - a.dp(1.4f), paint);
                        c.drawLine(cx + a.dp(2.3f), cy + a.dp(1f), cx, cy - a.dp(1.4f), paint);
                        break;
                    }
                case ICON_PLAYBACK:
                    {
                        // Cinema play screen
                        RectF scr =
                                rect(
                                        cx - a.dp(8.5f),
                                        cy - a.dp(6.5f),
                                        cx + a.dp(8.5f),
                                        cy + a.dp(6.5f));
                        c.drawRoundRect(scr, a.dp(2.8f), a.dp(2.8f), paint);
                        paint.setStyle(Paint.Style.FILL);
                        Path tri = path1();
                        tri.moveTo(cx - a.dp(2.2f), cy - a.dp(3.2f));
                        tri.lineTo(cx + a.dp(3.4f), cy);
                        tri.lineTo(cx - a.dp(2.2f), cy + a.dp(3.2f));
                        tri.close();
                        c.drawPath(tri, paint);
                        break;
                    }
                case ICON_APPEARANCE:
                    {
                        // Dual tuning sliders
                        float x1 = cx - a.dp(8f), x2 = cx + a.dp(8f);
                        c.drawLine(x1, cy - a.dp(4.5f), x2, cy - a.dp(4.5f), paint);
                        c.drawLine(x1, cy + a.dp(4.5f), x2, cy + a.dp(4.5f), paint);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawCircle(cx - a.dp(2.8f), cy - a.dp(4.5f), a.dp(2.4f), paint);
                        c.drawCircle(cx + a.dp(2.8f), cy + a.dp(4.5f), a.dp(2.4f), paint);
                        break;
                    }
                case ICON_CLIPBOARD:
                    {
                        // Clipboard with top clip & lines
                        RectF board =
                                rect(
                                        cx - a.dp(6.8f),
                                        cy - a.dp(6.2f),
                                        cx + a.dp(6.8f),
                                        cy + a.dp(8.2f));
                        c.drawRoundRect(board, a.dp(2.2f), a.dp(2.2f), paint);
                        RectF clip =
                                rect(
                                        cx - a.dp(3.2f),
                                        cy - a.dp(8.4f),
                                        cx + a.dp(3.2f),
                                        cy - a.dp(4.8f));
                        paint.setStyle(Paint.Style.FILL);
                        c.drawRoundRect(clip, a.dp(1.4f), a.dp(1.4f), paint);
                        paint.setStyle(Paint.Style.STROKE);
                        c.drawLine(
                                cx - a.dp(3.6f),
                                cy - a.dp(0.8f),
                                cx + a.dp(3.6f),
                                cy - a.dp(0.8f),
                                paint);
                        c.drawLine(
                                cx - a.dp(3.6f),
                                cy + a.dp(3.4f),
                                cx + a.dp(2.2f),
                                cy + a.dp(3.4f),
                                paint);
                        break;
                    }
                case ICON_LINK_CODE:
                    {
                        // Code brackets </>
                        c.drawLine(cx - a.dp(3.8f), cy - a.dp(4.5f), cx - a.dp(8.2f), cy, paint);
                        c.drawLine(cx - a.dp(8.2f), cy, cx - a.dp(3.8f), cy + a.dp(4.5f), paint);
                        c.drawLine(cx + a.dp(3.8f), cy - a.dp(4.5f), cx + a.dp(8.2f), cy, paint);
                        c.drawLine(cx + a.dp(8.2f), cy, cx + a.dp(3.8f), cy + a.dp(4.5f), paint);
                        c.drawLine(
                                cx + a.dp(1.8f),
                                cy - a.dp(6.2f),
                                cx - a.dp(1.8f),
                                cy + a.dp(6.2f),
                                paint);
                        break;
                    }
                case ICON_FOLDER_FILE:
                    {
                        // Folder with top tab
                        Path folder = path1();
                        folder.moveTo(cx - a.dp(8.2f), cy - a.dp(6.8f));
                        folder.lineTo(cx - a.dp(2.2f), cy - a.dp(6.8f));
                        folder.lineTo(cx + a.dp(0.2f), cy - a.dp(4.2f));
                        folder.lineTo(cx + a.dp(8.2f), cy - a.dp(4.2f));
                        folder.lineTo(cx + a.dp(8.2f), cy + a.dp(7.2f));
                        folder.lineTo(cx - a.dp(8.2f), cy + a.dp(7.2f));
                        folder.close();
                        c.drawPath(folder, paint);
                        c.drawLine(
                                cx - a.dp(8f),
                                cy - a.dp(0.8f),
                                cx + a.dp(8f),
                                cy - a.dp(0.8f),
                                paint);
                        break;
                    }
                case ICON_LIVE_TV:
                    {
                        // TV monitor with dual antenna rabbit ears & live dot
                        RectF tv =
                                rect(
                                        cx - a.dp(8f),
                                        cy - a.dp(3.8f),
                                        cx + a.dp(8f),
                                        cy + a.dp(7.5f));
                        c.drawRoundRect(tv, a.dp(2.4f), a.dp(2.4f), paint);
                        c.drawLine(cx - a.dp(4.5f), cy - a.dp(8.5f), cx, cy - a.dp(3.8f), paint);
                        c.drawLine(cx + a.dp(4.5f), cy - a.dp(8.5f), cx, cy - a.dp(3.8f), paint);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawCircle(cx, cy + a.dp(1.8f), a.dp(2f), paint);
                        break;
                    }
                case ICON_SWITCH_SOURCE:
                    {
                        // Two opposite horizontal swap arrows
                        float lx = cx - a.dp(7.5f), rx = cx + a.dp(7.5f);
                        float ty = cy - a.dp(3.5f), by = cy + a.dp(3.5f);
                        c.drawLine(lx, ty, rx, ty, paint);
                        c.drawLine(rx - a.dp(3f), ty - a.dp(2.6f), rx, ty, paint);
                        c.drawLine(rx - a.dp(3f), ty + a.dp(2.6f), rx, ty, paint);
                        c.drawLine(rx, by, lx, by, paint);
                        c.drawLine(lx + a.dp(3f), by - a.dp(2.6f), lx, by, paint);
                        c.drawLine(lx + a.dp(3f), by + a.dp(2.6f), lx, by, paint);
                        break;
                    }
                case ICON_PLUGIN_EXT:
                    {
                        // 2x2 modular plugin grid with popped top-right module
                        float s = a.dp(5.6f), g = a.dp(1.4f);
                        c.drawRoundRect(
                                rect(cx - g - s, cy - g - s, cx - g, cy - g),
                                a.dp(1.5f),
                                a.dp(1.5f),
                                paint);
                        c.drawRoundRect(
                                rect(cx - g - s, cy + g, cx - g, cy + g + s),
                                a.dp(1.5f),
                                a.dp(1.5f),
                                paint);
                        c.drawRoundRect(
                                rect(cx + g, cy + g, cx + g + s, cy + g + s),
                                a.dp(1.5f),
                                a.dp(1.5f),
                                paint);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawRoundRect(
                                rect(
                                        cx + g + a.dp(0.8f),
                                        cy - g - s - a.dp(0.8f),
                                        cx + g + s + a.dp(0.8f),
                                        cy - g - a.dp(0.8f)),
                                a.dp(1.5f),
                                a.dp(1.5f),
                                paint);
                        break;
                    }
                case ICON_ENGINE_CORE:
                    {
                        // Play circle core
                        c.drawCircle(cx, cy, a.dp(8.5f), paint);
                        paint.setStyle(Paint.Style.FILL);
                        Path tri = path1();
                        tri.moveTo(cx - a.dp(2.2f), cy - a.dp(3.4f));
                        tri.lineTo(cx + a.dp(3.6f), cy);
                        tri.lineTo(cx - a.dp(2.2f), cy + a.dp(3.4f));
                        tri.close();
                        c.drawPath(tri, paint);
                        break;
                    }
                case ICON_DECODER_CHIP:
                    {
                        // Hardware CPU/GPU decoder chip with pins
                        RectF chip =
                                rect(
                                        cx - a.dp(5.5f),
                                        cy - a.dp(5.5f),
                                        cx + a.dp(5.5f),
                                        cy + a.dp(5.5f));
                        c.drawRoundRect(chip, a.dp(1.8f), a.dp(1.8f), paint);
                        float p = a.dp(2.4f), in = a.dp(5.5f), out = a.dp(8.5f);
                        c.drawLine(cx - p, cy - out, cx - p, cy - in, paint);
                        c.drawLine(cx + p, cy - out, cx + p, cy - in, paint);
                        c.drawLine(cx - p, cy + in, cx - p, cy + out, paint);
                        c.drawLine(cx + p, cy + in, cx + p, cy + out, paint);
                        c.drawLine(cx - out, cy - p, cx - in, cy - p, paint);
                        c.drawLine(cx - out, cy + p, cx - in, cy + p, paint);
                        c.drawLine(cx + in, cy - p, cx + out, cy - p, paint);
                        c.drawLine(cx + in, cy + p, cx + out, cy + p, paint);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawRoundRect(
                                rect(
                                        cx - a.dp(2.2f),
                                        cy - a.dp(2.2f),
                                        cx + a.dp(2.2f),
                                        cy + a.dp(2.2f)),
                                a.dp(0.8f),
                                a.dp(0.8f),
                                paint);
                        break;
                    }
                case ICON_HDR_TUNNEL:
                    {
                        // HDR display with sun & rays
                        RectF scr =
                                rect(
                                        cx - a.dp(8.5f),
                                        cy - a.dp(6.5f),
                                        cx + a.dp(8.5f),
                                        cy + a.dp(6.5f));
                        c.drawRoundRect(scr, a.dp(2.5f), a.dp(2.5f), paint);
                        c.drawCircle(cx, cy, a.dp(2.4f), paint);
                        c.drawLine(cx, cy - a.dp(4.6f), cx, cy - a.dp(3.8f), paint);
                        c.drawLine(cx, cy + a.dp(3.8f), cx, cy + a.dp(4.6f), paint);
                        c.drawLine(cx - a.dp(4.8f), cy, cx - a.dp(3.8f), cy, paint);
                        c.drawLine(cx + a.dp(3.8f), cy, cx + a.dp(4.8f), cy, paint);
                        break;
                    }
                case ICON_AUTO_NEXT:
                    {
                        // Fast-forward double-triangle + vertical bar (⏭)
                        paint.setStyle(Paint.Style.FILL);
                        Path t1 = path1();
                        t1.moveTo(cx - a.dp(7.5f), cy - a.dp(4.5f));
                        t1.lineTo(cx - a.dp(1.2f), cy);
                        t1.lineTo(cx - a.dp(7.5f), cy + a.dp(4.5f));
                        t1.close();
                        c.drawPath(t1, paint);
                        Path t2 = path2();
                        t2.moveTo(cx - a.dp(1.2f), cy - a.dp(4.5f));
                        t2.lineTo(cx + a.dp(5.2f), cy);
                        t2.lineTo(cx - a.dp(1.2f), cy + a.dp(4.5f));
                        t2.close();
                        c.drawPath(t2, paint);
                        paint.setStyle(Paint.Style.STROKE);
                        c.drawLine(
                                cx + a.dp(6.8f),
                                cy - a.dp(4.5f),
                                cx + a.dp(6.8f),
                                cy + a.dp(4.5f),
                                paint);
                        break;
                    }
                case ICON_SKIP_TIMELINE:
                    {
                        // Timeline bar with curved skip-over arc arrow
                        c.drawLine(
                                cx - a.dp(8f), cy + a.dp(5f), cx + a.dp(8f), cy + a.dp(5f), paint);
                        c.drawLine(
                                cx - a.dp(5f),
                                cy + a.dp(2.5f),
                                cx - a.dp(5f),
                                cy + a.dp(7.2f),
                                paint);
                        c.drawLine(
                                cx + a.dp(5f),
                                cy + a.dp(2.5f),
                                cx + a.dp(5f),
                                cy + a.dp(7.2f),
                                paint);
                        c.drawArc(
                                rect(
                                        cx - a.dp(6.5f),
                                        cy - a.dp(6.5f),
                                        cx + a.dp(6.5f),
                                        cy + a.dp(3.5f)),
                                195,
                                150,
                                false,
                                paint);
                        c.drawLine(
                                cx + a.dp(3.6f),
                                cy - a.dp(3.2f),
                                cx + a.dp(6.5f),
                                cy - a.dp(1f),
                                paint);
                        c.drawLine(
                                cx + a.dp(3.2f),
                                cy - a.dp(0.4f),
                                cx + a.dp(6.5f),
                                cy - a.dp(1f),
                                paint);
                        break;
                    }
                case ICON_SUBTITLE:
                    {
                        // Subtitle caption frame with bottom caption bars
                        RectF box =
                                rect(
                                        cx - a.dp(8.5f),
                                        cy - a.dp(6.5f),
                                        cx + a.dp(8.5f),
                                        cy + a.dp(6.5f));
                        c.drawRoundRect(box, a.dp(2.5f), a.dp(2.5f), paint);
                        c.drawLine(
                                cx - a.dp(5.2f),
                                cy + a.dp(0.5f),
                                cx + a.dp(5.2f),
                                cy + a.dp(0.5f),
                                paint);
                        c.drawLine(
                                cx - a.dp(3.6f),
                                cy + a.dp(3.5f),
                                cx + a.dp(3.6f),
                                cy + a.dp(3.5f),
                                paint);
                        break;
                    }
                case ICON_HERO_CARD:
                    {
                        // Featured showcase card with left poster thumbnail & right title lines
                        RectF card =
                                rect(
                                        cx - a.dp(8.5f),
                                        cy - a.dp(6.5f),
                                        cx + a.dp(8.5f),
                                        cy + a.dp(6.5f));
                        c.drawRoundRect(card, a.dp(2.4f), a.dp(2.4f), paint);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawRoundRect(
                                rect(
                                        cx - a.dp(6f),
                                        cy - a.dp(4f),
                                        cx - a.dp(1.2f),
                                        cy + a.dp(4f)),
                                a.dp(1.2f),
                                a.dp(1.2f),
                                paint);
                        paint.setStyle(Paint.Style.STROKE);
                        c.drawLine(
                                cx + a.dp(1.2f),
                                cy - a.dp(2.2f),
                                cx + a.dp(5.8f),
                                cy - a.dp(2.2f),
                                paint);
                        c.drawLine(
                                cx + a.dp(1.2f),
                                cy + a.dp(1.8f),
                                cx + a.dp(4.4f),
                                cy + a.dp(1.8f),
                                paint);
                        break;
                    }
                case ICON_UI_SCALE:
                    {
                        // Four outward expansion corners
                        float d = a.dp(7.5f), s = a.dp(3.4f);
                        c.drawLine(cx - d, cy - d, cx - d + s, cy - d, paint);
                        c.drawLine(cx - d, cy - d, cx - d, cy - d + s, paint);
                        c.drawLine(cx + d, cy - d, cx + d - s, cy - d, paint);
                        c.drawLine(cx + d, cy - d, cx + d, cy - d + s, paint);
                        c.drawLine(cx - d, cy + d, cx - d + s, cy + d, paint);
                        c.drawLine(cx - d, cy + d, cx - d, cy + d - s, paint);
                        c.drawLine(cx + d, cy + d, cx + d - s, cy + d, paint);
                        c.drawLine(cx + d, cy + d, cx + d, cy + d - s, paint);
                        c.drawLine(
                                cx - a.dp(3f),
                                cy - a.dp(3f),
                                cx - d + a.dp(0.6f),
                                cy - d + a.dp(0.6f),
                                paint);
                        c.drawLine(
                                cx + a.dp(3f),
                                cy + a.dp(3f),
                                cx + d - a.dp(0.6f),
                                cy + d - a.dp(0.6f),
                                paint);
                        break;
                    }
                case ICON_NAV_FONT:
                    {
                        // Typography 'A' + nav pill bar
                        c.drawLine(
                                cx - a.dp(3.5f),
                                cy - a.dp(6.5f),
                                cx - a.dp(7.2f),
                                cy + a.dp(3f),
                                paint);
                        c.drawLine(
                                cx - a.dp(3.5f),
                                cy - a.dp(6.5f),
                                cx + a.dp(0.2f),
                                cy + a.dp(3f),
                                paint);
                        c.drawLine(
                                cx - a.dp(6f),
                                cy - a.dp(0.2f),
                                cx - a.dp(1f),
                                cy - a.dp(0.2f),
                                paint);
                        c.drawCircle(cx + a.dp(4.8f), cy + a.dp(0.2f), a.dp(2.6f), paint);
                        c.drawLine(
                                cx + a.dp(7.4f),
                                cy - a.dp(2.4f),
                                cx + a.dp(7.4f),
                                cy + a.dp(3f),
                                paint);
                        c.drawLine(
                                cx - a.dp(7.5f),
                                cy + a.dp(7f),
                                cx + a.dp(7.5f),
                                cy + a.dp(7f),
                                paint);
                        break;
                    }
                case ICON_GLASS_BLUR:
                    {
                        // Overlapping translucent glass circles
                        c.drawCircle(cx - a.dp(2.6f), cy - a.dp(2.2f), a.dp(5.4f), paint);
                        paint.setAlpha(110);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawCircle(cx + a.dp(2.8f), cy + a.dp(2.4f), a.dp(5.4f), paint);
                        paint.setAlpha(255);
                        paint.setStyle(Paint.Style.STROKE);
                        c.drawCircle(cx + a.dp(2.8f), cy + a.dp(2.4f), a.dp(5.4f), paint);
                        break;
                    }
                case ICON_MOTION_SPARK:
                    {
                        // Lightning flash / dynamic animation
                        Path bolt = path1();
                        bolt.moveTo(cx + a.dp(1.2f), cy - a.dp(8.2f));
                        bolt.lineTo(cx - a.dp(5.2f), cy + a.dp(0.6f));
                        bolt.lineTo(cx + a.dp(0.2f), cy + a.dp(0.6f));
                        bolt.lineTo(cx - a.dp(1.2f), cy + a.dp(8.2f));
                        bolt.lineTo(cx + a.dp(5.2f), cy - a.dp(0.6f));
                        bolt.lineTo(cx - a.dp(0.2f), cy - a.dp(0.6f));
                        bolt.close();
                        c.drawPath(bolt, paint);
                        break;
                    }
                case ICON_TRASH_CLEAR:
                    {
                        // Trash can
                        c.drawLine(
                                cx - a.dp(7.2f),
                                cy - a.dp(5.2f),
                                cx + a.dp(7.2f),
                                cy - a.dp(5.2f),
                                paint);
                        c.drawLine(
                                cx - a.dp(2.4f),
                                cy - a.dp(7.5f),
                                cx + a.dp(2.4f),
                                cy - a.dp(7.5f),
                                paint);
                        RectF bin =
                                rect(
                                        cx - a.dp(5.2f),
                                        cy - a.dp(5.2f),
                                        cx + a.dp(5.2f),
                                        cy + a.dp(7.8f));
                        c.drawRoundRect(bin, a.dp(1.8f), a.dp(1.8f), paint);
                        c.drawLine(
                                cx - a.dp(1.8f),
                                cy - a.dp(1.8f),
                                cx - a.dp(1.8f),
                                cy + a.dp(4.5f),
                                paint);
                        c.drawLine(
                                cx + a.dp(1.8f),
                                cy - a.dp(1.8f),
                                cx + a.dp(1.8f),
                                cy + a.dp(4.5f),
                                paint);
                        break;
                    }
                case ICON_DIAGNOSTIC_LOG:
                    {
                        // Diagnostic pulse monitor
                        RectF box =
                                rect(
                                        cx - a.dp(8.5f),
                                        cy - a.dp(6.8f),
                                        cx + a.dp(8.5f),
                                        cy + a.dp(6.8f));
                        c.drawRoundRect(box, a.dp(2.4f), a.dp(2.4f), paint);
                        Path pulse = path1();
                        pulse.moveTo(cx - a.dp(5.8f), cy + a.dp(0.5f));
                        pulse.lineTo(cx - a.dp(2.6f), cy + a.dp(0.5f));
                        pulse.lineTo(cx - a.dp(1f), cy - a.dp(3.8f));
                        pulse.lineTo(cx + a.dp(1.2f), cy + a.dp(3.8f));
                        pulse.lineTo(cx + a.dp(2.8f), cy + a.dp(0.5f));
                        pulse.lineTo(cx + a.dp(5.8f), cy + a.dp(0.5f));
                        c.drawPath(pulse, paint);
                        break;
                    }
                case ICON_BACKUP_SAFE:
                    {
                        // Archive / backup box
                        RectF lid =
                                rect(
                                        cx - a.dp(8.2f),
                                        cy - a.dp(6.5f),
                                        cx + a.dp(8.2f),
                                        cy - a.dp(2.2f));
                        c.drawRoundRect(lid, a.dp(1.5f), a.dp(1.5f), paint);
                        RectF body =
                                rect(
                                        cx - a.dp(7f),
                                        cy - a.dp(2.2f),
                                        cx + a.dp(7f),
                                        cy + a.dp(7.5f));
                        c.drawRoundRect(body, a.dp(2f), a.dp(2f), paint);
                        c.drawLine(
                                cx - a.dp(2.4f),
                                cy + a.dp(1.8f),
                                cx + a.dp(2.4f),
                                cy + a.dp(1.8f),
                                paint);
                        break;
                    }
                case ICON_WALLPAPER:
                    {
                        // Landscape image frame with sun & mountains
                        RectF frame =
                                rect(
                                        cx - a.dp(8.5f),
                                        cy - a.dp(6.5f),
                                        cx + a.dp(8.5f),
                                        cy + a.dp(6.5f));
                        c.drawRoundRect(frame, a.dp(2.4f), a.dp(2.4f), paint);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawCircle(cx - a.dp(3.8f), cy - a.dp(2.2f), a.dp(1.6f), paint);
                        paint.setStyle(Paint.Style.STROKE);
                        Path mtn = path1();
                        mtn.moveTo(cx - a.dp(6.5f), cy + a.dp(5.2f));
                        mtn.lineTo(cx - a.dp(1.5f), cy + a.dp(0.2f));
                        mtn.lineTo(cx + a.dp(1.8f), cy + a.dp(3.2f));
                        mtn.lineTo(cx + a.dp(4.2f), cy + a.dp(1f));
                        mtn.lineTo(cx + a.dp(6.8f), cy + a.dp(5.2f));
                        c.drawPath(mtn, paint);
                        break;
                    }
                case ICON_GRID_COLS:
                    {
                        // 2x2 poster grid
                        float s = a.dp(5.8f), g = a.dp(1.4f);
                        c.drawRoundRect(
                                rect(cx - g - s, cy - g - s, cx - g, cy - g),
                                a.dp(1.4f),
                                a.dp(1.4f),
                                paint);
                        c.drawRoundRect(
                                rect(cx + g, cy - g - s, cx + g + s, cy - g),
                                a.dp(1.4f),
                                a.dp(1.4f),
                                paint);
                        c.drawRoundRect(
                                rect(cx - g - s, cy + g, cx - g, cy + g + s),
                                a.dp(1.4f),
                                a.dp(1.4f),
                                paint);
                        c.drawRoundRect(
                                rect(cx + g, cy + g, cx + g + s, cy + g + s),
                                a.dp(1.4f),
                                a.dp(1.4f),
                                paint);
                        break;
                    }
                case ICON_AUDIO_WAVE:
                    {
                        // Equalizer sound wave bars
                        c.drawLine(
                                cx - a.dp(6.8f),
                                cy - a.dp(3f),
                                cx - a.dp(6.8f),
                                cy + a.dp(3f),
                                paint);
                        c.drawLine(
                                cx - a.dp(3.4f),
                                cy - a.dp(7f),
                                cx - a.dp(3.4f),
                                cy + a.dp(7f),
                                paint);
                        c.drawLine(cx, cy - a.dp(4.5f), cx, cy + a.dp(4.5f), paint);
                        c.drawLine(
                                cx + a.dp(3.4f),
                                cy - a.dp(8f),
                                cx + a.dp(3.4f),
                                cy + a.dp(8f),
                                paint);
                        c.drawLine(
                                cx + a.dp(6.8f),
                                cy - a.dp(3.5f),
                                cx + a.dp(6.8f),
                                cy + a.dp(3.5f),
                                paint);
                        break;
                    }
                case ICON_ASPECT_RATIO:
                    {
                        // 16:9 frame with inner corner brackets
                        RectF frame =
                                rect(
                                        cx - a.dp(8.8f),
                                        cy - a.dp(6f),
                                        cx + a.dp(8.8f),
                                        cy + a.dp(6f));
                        c.drawRoundRect(frame, a.dp(2.2f), a.dp(2.2f), paint);
                        c.drawLine(
                                cx - a.dp(5.8f),
                                cy - a.dp(3.2f),
                                cx - a.dp(2.8f),
                                cy - a.dp(3.2f),
                                paint);
                        c.drawLine(
                                cx - a.dp(5.8f),
                                cy - a.dp(3.2f),
                                cx - a.dp(5.8f),
                                cy - a.dp(0.4f),
                                paint);
                        c.drawLine(
                                cx + a.dp(5.8f),
                                cy + a.dp(3.2f),
                                cx + a.dp(2.8f),
                                cy + a.dp(3.2f),
                                paint);
                        c.drawLine(
                                cx + a.dp(5.8f),
                                cy + a.dp(3.2f),
                                cx + a.dp(5.8f),
                                cy + a.dp(0.4f),
                                paint);
                        break;
                    }
                case ICON_SPEED_GAUGE:
                    {
                        // Speedometer gauge
                        c.drawArc(
                                rect(
                                        cx - a.dp(8f),
                                        cy - a.dp(6.5f),
                                        cx + a.dp(8f),
                                        cy + a.dp(9.5f)),
                                155,
                                230,
                                false,
                                paint);
                        c.drawLine(cx, cy + a.dp(2f), cx + a.dp(4.2f), cy - a.dp(3.2f), paint);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawCircle(cx, cy + a.dp(2f), a.dp(1.6f), paint);
                        break;
                    }
                case ICON_REPEAT_LOOP:
                    {
                        // Circular history / repeat arrow
                        c.drawArc(
                                rect(
                                        cx - a.dp(7.5f),
                                        cy - a.dp(7.5f),
                                        cx + a.dp(7.5f),
                                        cy + a.dp(7.5f)),
                                -45,
                                290,
                                false,
                                paint);
                        c.drawLine(
                                cx + a.dp(2.5f),
                                cy - a.dp(7.5f),
                                cx + a.dp(6f),
                                cy - a.dp(4.5f),
                                paint);
                        c.drawLine(
                                cx + a.dp(6.5f),
                                cy - a.dp(8.2f),
                                cx + a.dp(6f),
                                cy - a.dp(4.5f),
                                paint);
                        c.drawLine(cx, cy - a.dp(3.5f), cx, cy + a.dp(0.5f), paint);
                        c.drawLine(cx, cy + a.dp(0.5f), cx + a.dp(2.8f), cy + a.dp(2.2f), paint);
                        break;
                    }
                case ICON_CLOUD_SYNC:
                    {
                        // Cloud with opposing sync arcs
                        c.drawArc(rect(cx - a.dp(7.5f), cy - a.dp(6.5f), cx + a.dp(2.5f), cy + a.dp(2.5f)), 170, 175, false, paint);
                        c.drawArc(rect(cx - a.dp(1.5f), cy - a.dp(4.5f), cx + a.dp(7.8f), cy + a.dp(4.8f)), -80, 175, false, paint);
                        c.drawLine(cx - a.dp(6.2f), cy + a.dp(4.8f), cx + a.dp(5.5f), cy + a.dp(4.8f), paint);
                        c.drawLine(cx - a.dp(3.2f), cy + a.dp(1.2f), cx + a.dp(3.2f), cy + a.dp(1.2f), paint);
                        c.drawLine(cx + a.dp(1.2f), cy - a.dp(0.8f), cx + a.dp(3.2f), cy + a.dp(1.2f), paint);
                        c.drawLine(cx + a.dp(1.2f), cy + a.dp(3.2f), cx + a.dp(3.2f), cy + a.dp(1.2f), paint);
                        break;
                    }
                case ICON_DANMAKU:
                    {
                        // Floating screen frame with 3 staggered danmaku streaks
                        c.drawRoundRect(rect(cx - a.dp(8.2f), cy - a.dp(6f), cx + a.dp(8.2f), cy + a.dp(6f)), a.dp(2.8f), a.dp(2.8f), paint);
                        c.drawLine(cx - a.dp(5.2f), cy - a.dp(2.5f), cx + a.dp(1.8f), cy - a.dp(2.5f), paint);
                        c.drawLine(cx - a.dp(1.2f), cy, cx + a.dp(5.4f), cy, paint);
                        c.drawLine(cx - a.dp(4.5f), cy + a.dp(2.5f), cx + a.dp(0.5f), cy + a.dp(2.5f), paint);
                        break;
                    }
                case ICON_TOOLBAR_ORDER:
                    {
                        // Horizontal pill toolbar with 3 reorder slots
                        c.drawRoundRect(rect(cx - a.dp(8.5f), cy - a.dp(4.2f), cx + a.dp(8.5f), cy + a.dp(4.2f)), a.dp(4.2f), a.dp(4.2f), paint);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawCircle(cx - a.dp(4.2f), cy, a.dp(1.5f), paint);
                        c.drawCircle(cx, cy, a.dp(1.5f), paint);
                        c.drawCircle(cx + a.dp(4.2f), cy, a.dp(1.5f), paint);
                        paint.setStyle(Paint.Style.STROKE);
                        c.drawLine(cx - a.dp(3.5f), cy - a.dp(7.2f), cx + a.dp(3.5f), cy - a.dp(7.2f), paint);
                        c.drawLine(cx + a.dp(1.8f), cy - a.dp(8.6f), cx + a.dp(3.5f), cy - a.dp(7.2f), paint);
                        break;
                    }
                case ICON_RESTORE_IMPORT:
                    {
                        // Tray with downward import arrow
                        c.drawLine(cx - a.dp(7.5f), cy + a.dp(2.5f), cx - a.dp(7.5f), cy + a.dp(6.8f), paint);
                        c.drawLine(cx - a.dp(7.5f), cy + a.dp(6.8f), cx + a.dp(7.5f), cy + a.dp(6.8f), paint);
                        c.drawLine(cx + a.dp(7.5f), cy + a.dp(6.8f), cx + a.dp(7.5f), cy + a.dp(2.5f), paint);
                        c.drawLine(cx, cy - a.dp(7.5f), cx, cy + a.dp(2.8f), paint);
                        c.drawLine(cx - a.dp(3.4f), cy - a.dp(0.6f), cx, cy + a.dp(2.8f), paint);
                        c.drawLine(cx + a.dp(3.4f), cy - a.dp(0.6f), cx, cy + a.dp(2.8f), paint);
                        break;
                    }
                case ICON_HISTORY_CLOCK:
                    {
                        // Minimalist clock face with hands
                        c.drawCircle(cx, cy, a.dp(7.5f), paint);
                        c.drawLine(cx, cy, cx, cy - a.dp(4.2f), paint);
                        c.drawLine(cx, cy, cx + a.dp(3.4f), cy + a.dp(2.2f), paint);
                        break;
                    }
                case ICON_CACHE_BROOM:
                    {
                        // Sparkle clean star + twin dust specks
                        Path star = path1();
                        star.moveTo(cx - a.dp(1.2f), cy - a.dp(7.8f));
                        star.quadTo(cx - a.dp(1.2f), cy - a.dp(1.2f), cx + a.dp(5.4f), cy - a.dp(1.2f));
                        star.quadTo(cx - a.dp(1.2f), cy - a.dp(1.2f), cx - a.dp(1.2f), cy + a.dp(5.4f));
                        star.quadTo(cx - a.dp(1.2f), cy - a.dp(1.2f), cx - a.dp(7.8f), cy - a.dp(1.2f));
                        star.quadTo(cx - a.dp(1.2f), cy - a.dp(1.2f), cx - a.dp(1.2f), cy - a.dp(7.8f));
                        c.drawPath(star, paint);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawCircle(cx + a.dp(5.8f), cy + a.dp(4.8f), a.dp(1.5f), paint);
                        c.drawCircle(cx + a.dp(6.5f), cy - a.dp(6.2f), a.dp(1.1f), paint);
                        break;
                    }
                case ICON_FACTORY_RESET:
                    {
                        // Counter-clockwise reset ring + center origin dot
                        c.drawArc(rect(cx - a.dp(7.2f), cy - a.dp(7.2f), cx + a.dp(7.2f), cy + a.dp(7.2f)), -150, 285, false, paint);
                        c.drawLine(cx - a.dp(6.8f), cy - a.dp(3.5f), cx - a.dp(3.5f), cy - a.dp(3.5f), paint);
                        c.drawLine(cx - a.dp(6.8f), cy - a.dp(3.5f), cx - a.dp(6.8f), cy - a.dp(6.8f), paint);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawCircle(cx, cy, a.dp(2f), paint);
                        break;
                    }
                case ICON_AMBIENT_GLOW:
                    {
                        // Soft ambient halo sun
                        c.drawCircle(cx, cy, a.dp(3.6f), paint);
                        for (int deg = 0; deg < 360; deg += 45) {
                            double rad = Math.toRadians(deg);
                            float r1 = a.dp(5.8f), r2 = a.dp(8.2f);
                            c.drawLine(cx + (float) (Math.cos(rad) * r1), cy + (float) (Math.sin(rad) * r1),
                                    cx + (float) (Math.cos(rad) * r2), cy + (float) (Math.sin(rad) * r2), paint);
                        }
                        break;
                    }
                case ICON_PREWARM_BOLT:
                    {
                        // Crisp lightning bolt
                        Path bolt = path1();
                        bolt.moveTo(cx + a.dp(1.2f), cy - a.dp(8.2f));
                        bolt.lineTo(cx - a.dp(5.2f), cy + a.dp(0.6f));
                        bolt.lineTo(cx - a.dp(0.4f), cy + a.dp(0.6f));
                        bolt.lineTo(cx - a.dp(1.6f), cy + a.dp(8.2f));
                        bolt.lineTo(cx + a.dp(5.2f), cy - a.dp(0.8f));
                        bolt.lineTo(cx + a.dp(0.4f), cy - a.dp(0.8f));
                        bolt.close();
                        c.drawPath(bolt, paint);
                        break;
                    }
                case ICON_COLOR_PALETTE:
                    {
                        // Venn triad circles (RGB / color tuning)
                        c.drawCircle(cx, cy - a.dp(3f), a.dp(4.4f), paint);
                        c.drawCircle(cx - a.dp(3.2f), cy + a.dp(2.6f), a.dp(4.4f), paint);
                        c.drawCircle(cx + a.dp(3.2f), cy + a.dp(2.6f), a.dp(4.4f), paint);
                        break;
                    }
                case ICON_BUFFER_WAVES:
                    {
                        // Hourglass buffer
                        Path hg = path1();
                        hg.moveTo(cx - a.dp(5.5f), cy - a.dp(7.5f));
                        hg.lineTo(cx + a.dp(5.5f), cy - a.dp(7.5f));
                        hg.lineTo(cx - a.dp(5.5f), cy + a.dp(7.5f));
                        hg.lineTo(cx + a.dp(5.5f), cy + a.dp(7.5f));
                        hg.close();
                        c.drawPath(hg, paint);
                        break;
                    }
                case ICON_THREADS_CPU:
                    {
                        // 3 parallel speed arrows (concurrency)
                        for (float dy : new float[] {-a.dp(4.6f), 0f, a.dp(4.6f)}) {
                            c.drawLine(cx - a.dp(7.2f), cy + dy, cx + a.dp(6.5f), cy + dy, paint);
                            c.drawLine(cx + a.dp(4.2f), cy + dy - a.dp(2f), cx + a.dp(6.5f), cy + dy, paint);
                            c.drawLine(cx + a.dp(4.2f), cy + dy + a.dp(2f), cx + a.dp(6.5f), cy + dy, paint);
                        }
                        break;
                    }
                case ICON_TIMEOUT_TIMER:
                    {
                        // Stopwatch with top crown
                        c.drawCircle(cx, cy + a.dp(1.2f), a.dp(6.6f), paint);
                        c.drawLine(cx - a.dp(2.4f), cy - a.dp(7.8f), cx + a.dp(2.4f), cy - a.dp(7.8f), paint);
                        c.drawLine(cx, cy - a.dp(7.8f), cx, cy - a.dp(5.4f), paint);
                        c.drawLine(cx, cy + a.dp(1.2f), cx + a.dp(2.8f), cy - a.dp(2f), paint);
                        break;
                    }
                case ICON_AD_SCISSORS:
                    {
                        // Shield with diagonal cut (ad strip filter)
                        Path sh = path1();
                        sh.moveTo(cx, cy - a.dp(8f));
                        sh.lineTo(cx + a.dp(6.8f), cy - a.dp(4.8f));
                        sh.lineTo(cx + a.dp(6.8f), cy + a.dp(1.2f));
                        sh.quadTo(cx + a.dp(6.8f), cy + a.dp(6.2f), cx, cy + a.dp(8.4f));
                        sh.quadTo(cx - a.dp(6.8f), cy + a.dp(6.2f), cx - a.dp(6.8f), cy + a.dp(1.2f));
                        sh.lineTo(cx - a.dp(6.8f), cy - a.dp(4.8f));
                        sh.close();
                        c.drawPath(sh, paint);
                        c.drawLine(cx - a.dp(3.4f), cy + a.dp(3.4f), cx + a.dp(3.4f), cy - a.dp(3.4f), paint);
                        break;
                    }
                case ICON_AUTO_PLAY:
                    {
                        // Play triangle inside circular ring
                        c.drawCircle(cx, cy, a.dp(7.6f), paint);
                        paint.setStyle(Paint.Style.FILL);
                        Path pl = path1();
                        pl.moveTo(cx - a.dp(2.2f), cy - a.dp(3.6f));
                        pl.lineTo(cx + a.dp(4.2f), cy);
                        pl.lineTo(cx - a.dp(2.2f), cy + a.dp(3.6f));
                        pl.close();
                        c.drawPath(pl, paint);
                        break;
                    }
                case ICON_AUDIO_BOOST:
                    {
                        // 4-band equalizer bars
                        c.drawLine(cx - a.dp(5.8f), cy + a.dp(5.5f), cx - a.dp(5.8f), cy - a.dp(1.5f), paint);
                        c.drawLine(cx - a.dp(2f), cy + a.dp(5.5f), cx - a.dp(2f), cy - a.dp(6.8f), paint);
                        c.drawLine(cx + a.dp(2f), cy + a.dp(5.5f), cx + a.dp(2f), cy - a.dp(3.8f), paint);
                        c.drawLine(cx + a.dp(5.8f), cy + a.dp(5.5f), cx + a.dp(5.8f), cy - a.dp(5.5f), paint);
                        break;
                    }
                case ICON_TMDB_KEY:
                    {
                        // Key icon (API / metadata binding)
                        c.drawCircle(cx - a.dp(3.6f), cy, a.dp(3.8f), paint);
                        c.drawLine(cx + a.dp(0.2f), cy, cx + a.dp(8f), cy, paint);
                        c.drawLine(cx + a.dp(4.5f), cy, cx + a.dp(4.5f), cy + a.dp(3.2f), paint);
                        c.drawLine(cx + a.dp(7.5f), cy, cx + a.dp(7.5f), cy + a.dp(2.5f), paint);
                        break;
                    }
                case ICON_REMOTE_KEY:
                    {
                        // Sleek TV remote silhouette
                        c.drawRoundRect(rect(cx - a.dp(4.6f), cy - a.dp(8.2f), cx + a.dp(4.6f), cy + a.dp(8.2f)), a.dp(3.2f), a.dp(3.2f), paint);
                        c.drawCircle(cx, cy - a.dp(3f), a.dp(2.2f), paint);
                        paint.setStyle(Paint.Style.FILL);
                        c.drawCircle(cx - a.dp(1.6f), cy + a.dp(3.2f), a.dp(1f), paint);
                        c.drawCircle(cx + a.dp(1.6f), cy + a.dp(3.2f), a.dp(1f), paint);
                        break;
                    }
                case ICON_SYSTEM:
                case ICON_UPDATE_CLOUD:
                default:
                    {
                        // Circular update ring + arrow
                        c.drawArc(
                                rect(a.dp(9.5f), a.dp(9.5f), w - a.dp(9.5f), h - a.dp(9.5f)),
                                -30,
                                300,
                                false,
                                paint);
                        c.drawLine(cx, a.dp(13f), cx, cy + a.dp(3.5f), paint);
                        c.drawLine(cx - a.dp(2.8f), cy + a.dp(0.8f), cx, cy + a.dp(3.6f), paint);
                        c.drawLine(cx + a.dp(2.8f), cy + a.dp(0.8f), cx, cy + a.dp(3.6f), paint);
                        break;
                    }
            }
        }
    }

}
