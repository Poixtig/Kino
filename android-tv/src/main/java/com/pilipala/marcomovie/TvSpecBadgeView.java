package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import java.util.Locale;

/**
 * Monochrome dark-frosted vector spec capsule for the TV player HUD.
 *
 * <p>Matches {@link MediaBadgeView} and Apple TV / Infuse typography: clean dark-frosted capsule
 * with hairline rim, crisp white vector glyphs (authentic Double-D Dolby mark, acoustic speaker
 * icon), and restrained typographic hierarchy without neon glow or rainbow underlines.
 */
final class TvSpecBadgeView extends View {
    private static final java.util.regex.Pattern RX_CHANNEL_LAYOUT = java.util.regex.Pattern.compile("^[0-9]+\\.[0-9]+(CH)?$");
    private static final int STYLE_PLAIN = 0;
    private static final int STYLE_DOLBY_STACKED = 1;
    private static final int STYLE_CHANNEL = 2;

    private final float u;
    private final int style;
    private final String primaryText;
    private final String secondaryText;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glyphStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint primaryPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint secondaryPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF capsuleRect = new RectF();
    private final Paint.FontMetrics primaryFm = new Paint.FontMetrics();
    private final Path tempPath = new Path();

    private final float padH;
    private final float capsuleH;
    private final float cornerR;
    private final float iconW;
    private final float iconGap;
    private final float textBlockW;
    private final int measuredW;
    private final int measuredH;

    TvSpecBadgeView(Context context, String rawLabel, float unit) {
        super(context);
        this.u = Math.max(0.7f, unit);
        String raw = rawLabel == null ? "" : rawLabel.trim();
        String upper = raw.toUpperCase(Locale.ROOT);

        int resolvedStyle = STYLE_PLAIN;
        String top = raw;
        String sub = "";

        if (upper.equals("DV") || upper.contains("DOLBY VISION")) {
            resolvedStyle = STYLE_DOLBY_STACKED;
            top = "Dolby";
            sub = "VISION";
        } else if (upper.contains("TRUEHD") && upper.contains("ATMOS")) {
            resolvedStyle = STYLE_DOLBY_STACKED;
            top = "Dolby";
            sub = "TRUEHD · ATMOS";
        } else if (upper.contains("TRUEHD")) {
            resolvedStyle = STYLE_DOLBY_STACKED;
            top = "Dolby";
            sub = "TRUEHD";
        } else if (upper.contains("ATMOS")
                && (upper.contains("DD+")
                        || upper.contains("DDP")
                        || upper.contains("EAC3")
                        || upper.contains("DIGITAL+"))) {
            resolvedStyle = STYLE_DOLBY_STACKED;
            top = "Dolby";
            sub = "DIGITAL+ · ATMOS";
        } else if (upper.contains("ATMOS")) {
            resolvedStyle = STYLE_DOLBY_STACKED;
            top = "Dolby";
            sub = "ATMOS";
        } else if (upper.equals("DD+")
                || upper.equals("DDP")
                || upper.equals("EAC3")
                || upper.equals("E-AC3")
                || upper.contains("DOLBY DIGITAL+")) {
            resolvedStyle = STYLE_DOLBY_STACKED;
            top = "Dolby";
            sub = "DIGITAL+";
        } else if (upper.equals("DD")
                || upper.equals("AC3")
                || upper.equals("AC-3")
                || upper.contains("DOLBY DIGITAL")) {
            resolvedStyle = STYLE_DOLBY_STACKED;
            top = "Dolby";
            sub = "DIGITAL";
        } else if (RX_CHANNEL_LAYOUT.matcher(upper).matches()) {
            resolvedStyle = STYLE_CHANNEL;
            top = upper.replace("CH", "");
        } else if (upper.contains("BLURAY") || upper.contains("BLU-RAY")) {
            top = "Blu-ray";
        } else if (upper.equals("2160P") || upper.equals("UHD")) {
            top = "4K";
        } else if (upper.equals("H.265") || upper.equals("H265")) {
            top = "HEVC";
        } else if (upper.equals("H.264") || upper.equals("H264")) {
            top = "AVC";
        } else {
            top = raw;
        }

        this.style = resolvedStyle;
        this.primaryText = top;
        this.secondaryText = sub;

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(0xDC1E222A);

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(Math.max(1f, u * 0.9f));
        strokePaint.setColor(0x42FFFFFF);

        glyphPaint.setStyle(Paint.Style.FILL);
        glyphPaint.setColor(0xF2FFFFFF);

        glyphStrokePaint.setStyle(Paint.Style.STROKE);
        glyphStrokePaint.setStrokeCap(Paint.Cap.ROUND);
        glyphStrokePaint.setStrokeWidth(Math.max(1.1f, u * 1.15f));
        glyphStrokePaint.setColor(0xE6FFFFFF);

        primaryPaint.setColor(0xF5FFFFFF);
        primaryPaint.setTypeface(
                Typeface.create(
                        "sans-serif-medium",
                        style == STYLE_DOLBY_STACKED ? Typeface.NORMAL : Typeface.BOLD));

        secondaryPaint.setColor(0xD8FFFFFF);
        secondaryPaint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        secondaryPaint.setLetterSpacing(0.06f);

        this.capsuleH = u * 23.0f;
        this.cornerR = u * 6.0f;
        this.padH = u * (style == STYLE_DOLBY_STACKED ? 8.5f : 8.0f);

        if (style == STYLE_DOLBY_STACKED) {
            primaryPaint.setTextSize(u * 9.8f);
            secondaryPaint.setTextSize(u * 6.4f);
            this.iconW = u * 11.5f;
            this.iconGap = u * 4.0f;
            float w1 = primaryPaint.measureText(primaryText);
            float w2 = secondaryPaint.measureText(secondaryText);
            this.textBlockW = Math.max(w1, w2);
        } else if (style == STYLE_CHANNEL) {
            primaryPaint.setTextSize(u * 11.0f);
            this.iconW = u * 11.5f;
            this.iconGap = u * 4.0f;
            this.textBlockW = primaryPaint.measureText(primaryText);
        } else {
            primaryPaint.setTextSize(u * 10.8f);
            primaryPaint.setLetterSpacing(0.03f);
            this.iconW = 0f;
            this.iconGap = 0f;
            this.textBlockW = primaryPaint.measureText(primaryText);
        }

        float totalW = padH * 2f + iconW + (iconW > 0f ? iconGap : 0f) + textBlockW;
        this.measuredW = Math.max(Math.round(u * 26f), Math.round(totalW + u * 1.5f));
        this.measuredH = Math.max(Math.round(u * 20f), Math.round(capsuleH + u * 1.0f));
        setContentDescription(raw);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(measuredW, measuredH);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float inset = strokePaint.getStrokeWidth() * 0.5f;
        capsuleRect.set(inset, inset, getWidth() - inset, getHeight() - inset);
        canvas.drawRoundRect(capsuleRect, cornerR, cornerR, fillPaint);
        canvas.drawRoundRect(capsuleRect, cornerR, cornerR, strokePaint);

        float cy = getHeight() * 0.5f;
        float x = padH;

        if (style == STYLE_DOLBY_STACKED) {
            float topBaseline = cy - u * 0.8f;
            float subBaseline = cy + u * 6.8f;
            float topW = iconW + iconGap + primaryPaint.measureText(primaryText);
            float subW = secondaryPaint.measureText(secondaryText);
            float contentW = Math.max(topW, subW);
            float blockLeft = (getWidth() - contentW) * 0.5f;
            float topLeft = blockLeft + (contentW - topW) * 0.5f;
            drawDoubleD(canvas, topLeft, cy - u * 7.8f, iconW, u * 7.4f);
            canvas.drawText(primaryText, topLeft + iconW + iconGap, topBaseline, primaryPaint);
            float subLeft = blockLeft + (contentW - subW) * 0.5f;
            canvas.drawText(secondaryText, subLeft, subBaseline, secondaryPaint);
            return;
        }

        if (style == STYLE_CHANNEL) {
            drawSpeaker(canvas, x, cy, iconW, u * 10.5f);
            x += iconW + iconGap;
        }

        primaryPaint.getFontMetrics(primaryFm);
        float baseline = cy - (primaryFm.ascent + primaryFm.descent) * 0.5f;
        canvas.drawText(primaryText, x, baseline, primaryPaint);
    }

    private void drawDoubleD(Canvas canvas, float left, float top, float width, float height) {
        float gap = Math.max(1.2f, width * 0.12f);
        float halfW = (width - gap) * 0.5f;
        float r = height * 0.48f;

        // Left D (flat left edge, curved right edge)
        tempPath.reset();
        tempPath.moveTo(left, top);
        tempPath.lineTo(left + Math.max(0f, halfW - r), top);
        tempPath.arcTo(
                new RectF(left + halfW - r * 2f, top, left + halfW, top + height),
                -90f,
                180f,
                false);
        tempPath.lineTo(left, top + height);
        tempPath.close();
        canvas.drawPath(tempPath, glyphPaint);

        // Right mirrored D (curved left edge, flat right edge)
        float rightEdge = left + width;
        float rLeft = left + halfW + gap;
        tempPath.reset();
        tempPath.moveTo(rightEdge, top);
        tempPath.lineTo(rLeft + r, top);
        tempPath.arcTo(new RectF(rLeft, top, rLeft + r * 2f, top + height), -90f, -180f, false);
        tempPath.lineTo(rightEdge, top + height);
        tempPath.close();
        canvas.drawPath(tempPath, glyphPaint);
    }

    private void drawSpeaker(Canvas canvas, float left, float cy, float width, float height) {
        float bodyH = height * 0.36f;
        float bodyW = width * 0.24f;
        float coneRight = left + width * 0.56f;
        tempPath.reset();
        tempPath.moveTo(left, cy - bodyH * 0.5f);
        tempPath.lineTo(left + bodyW, cy - bodyH * 0.5f);
        tempPath.lineTo(coneRight, cy - height * 0.46f);
        tempPath.lineTo(coneRight, cy + height * 0.46f);
        tempPath.lineTo(left + bodyW, cy + bodyH * 0.5f);
        tempPath.lineTo(left, cy + bodyH * 0.5f);
        tempPath.close();
        canvas.drawPath(tempPath, glyphPaint);

        float waveX = coneRight + width * 0.08f;
        float r1 = height * 0.24f;
        canvas.drawArc(
                new RectF(waveX - r1, cy - r1, waveX + r1, cy + r1),
                -42f,
                84f,
                false,
                glyphStrokePaint);
        float r2 = height * 0.42f;
        canvas.drawArc(
                new RectF(waveX - r2 * 0.85f, cy - r2, waveX + r2 * 1.15f, cy + r2),
                -44f,
                88f,
                false,
                glyphStrokePaint);
    }
}
