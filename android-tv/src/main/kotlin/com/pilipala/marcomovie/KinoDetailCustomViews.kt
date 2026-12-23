/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

/**
 * Custom detail-page views and cast strip adapter extracted from [TvV17DetailScreen].
 */
object KinoDetailCustomViews {
    private val RATING_SCORE_TYPEFACE: Typeface =
        Typeface.create("sans-serif-medium", Typeface.BOLD)
    private val AVATAR_ACCENTS =
        intArrayOf(
            0xff2b4c6f.toInt(),
            0xff4b3a69.toInt(),
            0xff28544b.toInt(),
            0xff6b4431.toInt(),
            0xff3b4c63.toInt(),
            0xff5a374b.toInt(),
        )

    private val OVAL_OUTLINE: ViewOutlineProvider =
        object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setOval(0, 0, v.width, v.height)
            }
        }

    @JvmStatic
    fun castAvatarAccent(name: String?): Int {
        val safe = name ?: ""
        return AVATAR_ACCENTS[(safe.hashCode() and 0x7fffffff) % AVATAR_ACCENTS.size]
    }

    @JvmStatic
    fun createRatingItem(
        host: MainActivity,
        brand: Int,
        scoreText: String,
        tag: String?,
    ): LinearLayout {
        val item = host.row()
        item.tag = tag
        item.gravity = Gravity.CENTER_VERTICAL

        val icon = KinoDetailRatingBrandView(host, brand)
        val iconH = host.dp(19f)
        val iconW =
            when (brand) {
                TvV17DetailScreen.RATING_IMDB -> host.dp(34f)
                TvV17DetailScreen.RATING_TMDB -> host.dp(36f)
                TvV17DetailScreen.RATING_MC -> host.dp(24f)
                else -> host.dp(19f)
            }
        val iconLp = LinearLayout.LayoutParams(iconW, iconH)
        iconLp.rightMargin = host.dp(5f)
        item.addView(icon, iconLp)

        val score = host.text(scoreText, 14.5f, 0xfff5f7fa.toInt())
        score.typeface = RATING_SCORE_TYPEFACE
        score.isSingleLine = true
        score.includeFontPadding = false
        if (!TvGlassTier.isWeakTvGpu()) {
            UiCompat.setShadowLayer(score, host.dp(4f).toFloat(), 0f, host.dp(1f).toFloat(), 0x99000000.toInt())
        }
        item.addView(score, LinearLayout.LayoutParams(-2, -2))
        return item
    }

    @JvmStatic
    fun createVectorSearchIcon(sizePx: Int, color: Int): Drawable {
        val d =
            object : Drawable() {
                private val p = Paint(Paint.ANTI_ALIAS_FLAG)

                override fun draw(canvas: Canvas) {
                    val b = bounds
                    val s = minOf(b.width(), b.height()).toFloat()
                    if (s <= 0f) return
                    val stroke = maxOf(1.6f, s * 0.13f)
                    p.color = color
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = stroke
                    p.strokeCap = Paint.Cap.ROUND
                    val r = s * 0.31f
                    val cx = b.left + s * 0.43f
                    val cy = b.top + s * 0.43f
                    canvas.drawCircle(cx, cy, r, p)
                    val hStart = r * 0.72f
                    canvas.drawLine(
                        cx + hStart,
                        cy + hStart,
                        b.left + s * 0.88f,
                        b.top + s * 0.88f,
                        p,
                    )
                }

                override fun setAlpha(alpha: Int) {
                    p.alpha = alpha
                }

                override fun setColorFilter(cf: ColorFilter?) {
                    p.colorFilter = cf
                }

                @Deprecated("Deprecated in Java")
                override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

                override fun getIntrinsicWidth(): Int = sizePx

                override fun getIntrinsicHeight(): Int = sizePx
            }
        d.setBounds(0, 0, sizePx, sizePx)
        return d
    }

    internal fun ovalOutline(): ViewOutlineProvider = OVAL_OUTLINE
}

/**
 * Zero-allocation native rating brand icon (IMDb / TMDB / Douban / Metacritic / RT / Popcorn).
 * Reuses a single [Path] and width-cached TMDB [LinearGradient] so detail scrolling triggers
 * zero per-frame allocations.
 */
class KinoDetailRatingBrandView(
    private val host: MainActivity,
    private val brand: Int,
) : View(host) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val reusablePath = Path()
    private var cachedTmdbShader: LinearGradient? = null
    private var cachedTmdbShaderWidth: Float = -1f

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val rad = host.dp(4f).toFloat()
        r.set(0f, 0f, w, h)
        p.shader = null
        when (brand) {
            TvV17DetailScreen.RATING_IMDB -> {
                p.style = Paint.Style.FILL
                p.color = 0xfff5c518.toInt()
                c.drawRoundRect(r, rad, rad, p)
                drawCenteredText(c, "IMDb", 0xff0b0d12.toInt(), h * 0.62f, w, h)
            }
            TvV17DetailScreen.RATING_TMDB -> {
                p.style = Paint.Style.FILL
                if (cachedTmdbShader == null || cachedTmdbShaderWidth != w) {
                    cachedTmdbShaderWidth = w
                    cachedTmdbShader =
                        LinearGradient(
                            0f,
                            0f,
                            w,
                            0f,
                            0xff90cea1.toInt(),
                            0xff01b4e4.toInt(),
                            Shader.TileMode.CLAMP,
                        )
                }
                p.shader = cachedTmdbShader
                c.drawRoundRect(r, rad, rad, p)
                p.shader = null
                drawCenteredText(c, "TMDB", 0xff0d253f.toInt(), h * 0.56f, w, h)
            }
            TvV17DetailScreen.RATING_DOUBAN -> {
                p.style = Paint.Style.FILL
                p.color = 0xff00b51d.toInt()
                c.drawRoundRect(r, rad, rad, p)
                drawCenteredText(c, "豆", 0xffffffff.toInt(), h * 0.66f, w, h)
            }
            TvV17DetailScreen.RATING_MC -> {
                p.style = Paint.Style.FILL
                p.color = 0xffffcc34.toInt()
                c.drawRoundRect(r, rad, rad, p)
                drawCenteredText(c, "MC", 0xffffffff.toInt(), h * 0.60f, w, h)
            }
            TvV17DetailScreen.RATING_RT -> {
                p.style = Paint.Style.FILL
                // Official Fresh Tomato body (deep crimson-red with glossy highlight)
                p.color = 0xfffa320a.toInt()
                c.drawOval(w * 0.06f, h * 0.24f, w * 0.94f, h * 0.96f, p)
                p.color = 0x55ffffff
                c.drawOval(w * 0.22f, h * 0.34f, w * 0.44f, h * 0.52f, p)
                // 5-point green tomato calyx & stem
                p.color = 0xff16a34a.toInt()
                reusablePath.reset()
                reusablePath.moveTo(w * 0.50f, h * 0.04f)
                reusablePath.lineTo(w * 0.58f, h * 0.20f)
                reusablePath.lineTo(w * 0.78f, h * 0.18f)
                reusablePath.lineTo(w * 0.62f, h * 0.30f)
                reusablePath.lineTo(w * 0.68f, h * 0.40f)
                reusablePath.lineTo(w * 0.50f, h * 0.32f)
                reusablePath.lineTo(w * 0.32f, h * 0.40f)
                reusablePath.lineTo(w * 0.38f, h * 0.30f)
                reusablePath.lineTo(w * 0.22f, h * 0.18f)
                reusablePath.lineTo(w * 0.42f, h * 0.20f)
                reusablePath.close()
                c.drawPath(reusablePath, p)
            }
            TvV17DetailScreen.RATING_POPCORN -> {
                p.style = Paint.Style.FILL
                // Official Popcornmeter fluffy buttered popcorn crown
                p.color = 0xfffef08a.toInt()
                c.drawCircle(w * 0.28f, h * 0.30f, w * 0.16f, p)
                c.drawCircle(w * 0.46f, h * 0.20f, w * 0.18f, p)
                c.drawCircle(w * 0.66f, h * 0.24f, w * 0.17f, p)
                c.drawCircle(w * 0.76f, h * 0.34f, w * 0.14f, p)
                p.color = 0xfffacc15.toInt()
                c.drawCircle(w * 0.38f, h * 0.34f, w * 0.11f, p)
                c.drawCircle(w * 0.58f, h * 0.33f, w * 0.11f, p)
                // Tapered classic red-and-white striped cinema bucket
                p.color = 0xffdc2626.toInt()
                reusablePath.reset()
                reusablePath.moveTo(w * 0.16f, h * 0.38f)
                reusablePath.lineTo(w * 0.84f, h * 0.38f)
                reusablePath.lineTo(w * 0.74f, h * 0.96f)
                reusablePath.lineTo(w * 0.26f, h * 0.96f)
                reusablePath.close()
                c.drawPath(reusablePath, p)
                // Crisp tapered white stripes matching bucket geometry
                p.color = 0xfff8fafc.toInt()
                reusablePath.reset()
                reusablePath.moveTo(w * 0.32f, h * 0.39f)
                reusablePath.lineTo(w * 0.44f, h * 0.39f)
                reusablePath.lineTo(w * 0.45f, h * 0.95f)
                reusablePath.lineTo(w * 0.35f, h * 0.95f)
                reusablePath.close()
                c.drawPath(reusablePath, p)
                reusablePath.reset()
                reusablePath.moveTo(w * 0.56f, h * 0.39f)
                reusablePath.lineTo(w * 0.68f, h * 0.39f)
                reusablePath.lineTo(w * 0.65f, h * 0.95f)
                reusablePath.lineTo(w * 0.55f, h * 0.95f)
                reusablePath.close()
                c.drawPath(reusablePath, p)
                // Red rim lip
                p.color = 0xffb91c1c.toInt()
                c.drawRect(w * 0.14f, h * 0.36f, w * 0.86f, h * 0.43f, p)
            }
        }
    }

    private fun drawCenteredText(
        c: Canvas,
        txt: String,
        color: Int,
        sizePx: Float,
        w: Float,
        h: Float,
    ) {
        p.style = Paint.Style.FILL
        p.color = color
        p.textSize = sizePx
        p.typeface = Typeface.DEFAULT_BOLD
        p.textAlign = Paint.Align.CENTER
        val fm = p.fontMetrics
        val cy = h * 0.5f - (fm.ascent + fm.descent) * 0.5f
        c.drawText(txt, w * 0.5f, cy, p)
    }
}

class KinoScrollCueArrowView(a: MainActivity) : View(a) {
    private val topPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bottomPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    init {
        val stroke = maxOf(1.5f, a.dp(1.6f).toFloat())
        topPaint.style = Paint.Style.STROKE
        topPaint.strokeCap = Paint.Cap.ROUND
        topPaint.strokeJoin = Paint.Join.ROUND
        topPaint.strokeWidth = stroke
        topPaint.color = 0x90ffffff.toInt()

        bottomPaint.style = Paint.Style.STROKE
        bottomPaint.strokeCap = Paint.Cap.ROUND
        bottomPaint.strokeJoin = Paint.Join.ROUND
        bottomPaint.strokeWidth = stroke
        bottomPaint.color = 0xf2ffffff.toInt()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val left = w * 0.16f
        val right = w * 0.84f
        val mid = w * 0.5f

        path.reset()
        path.moveTo(left, h * 0.16f)
        path.lineTo(mid, h * 0.44f)
        path.lineTo(right, h * 0.16f)
        canvas.drawPath(path, topPaint)

        path.reset()
        path.moveTo(left, h * 0.52f)
        path.lineTo(mid, h * 0.82f)
        path.lineTo(right, h * 0.52f)
        canvas.drawPath(path, bottomPaint)
    }
}

class KinoCastViewHolder(host: MainActivity, card: LinearLayout) : RecyclerView.ViewHolder(card) {
    val monogramBg: GradientDrawable = GradientDrawable()
    val monogram: TextView
    val photo: ImageView
    val nameTv: TextView
    val roleTv: TextView

    init {
        card.gravity = Gravity.CENTER_HORIZONTAL
        card.isFocusable = false
        card.isFocusableInTouchMode = false
        card.isClickable = false
        card.clipChildren = false
        card.clipToPadding = false
        card.setPadding(host.dp(4f), host.dp(4f), host.dp(4f), host.dp(4f))

        val avatarPx = host.dp(58f)
        val avatarFrame = FrameLayout(host)
        monogramBg.shape = GradientDrawable.OVAL
        avatarFrame.background = monogramBg
        avatarFrame.outlineProvider = KinoDetailCustomViews.ovalOutline()
        avatarFrame.clipToOutline = true

        monogram = host.text("?", 19f, 0xf0ffffff.toInt())
        monogram.setTypeface(null, Typeface.BOLD)
        monogram.gravity = Gravity.CENTER
        avatarFrame.addView(monogram, FrameLayout.LayoutParams(-1, -1))

        photo = ImageView(host)
        photo.scaleType = ImageView.ScaleType.CENTER_CROP
        avatarFrame.addView(photo, FrameLayout.LayoutParams(-1, -1))

        val ringWrap = FrameLayout(host)
        val ringPad = host.dp(2f)
        ringWrap.setPadding(ringPad, ringPad, ringPad, ringPad)
        val ring = GradientDrawable()
        ring.shape = GradientDrawable.OVAL
        ring.setColor(0x00000000)
        ring.setStroke(maxOf(1, host.dp(1f)), 0x36ffffff)
        ringWrap.background = ring
        ringWrap.addView(avatarFrame, FrameLayout.LayoutParams(avatarPx, avatarPx))
        card.addView(
            ringWrap,
            LinearLayout.LayoutParams(avatarPx + ringPad * 2, avatarPx + ringPad * 2),
        )

        nameTv = host.text("", 12.5f, 0xeeffffff.toInt())
        nameTv.isSingleLine = true
        nameTv.ellipsize = TextUtils.TruncateAt.END
        nameTv.gravity = Gravity.CENTER
        nameTv.setTypeface(null, Typeface.BOLD)
        val nameLp = LinearLayout.LayoutParams(-1, -2)
        nameLp.topMargin = host.dp(8f)
        card.addView(nameTv, nameLp)

        roleTv = host.text("", 11f, 0x9cd4d4dc.toInt())
        roleTv.isSingleLine = true
        roleTv.ellipsize = TextUtils.TruncateAt.END
        roleTv.gravity = Gravity.CENTER
        val roleLp = LinearLayout.LayoutParams(-1, -2)
        roleLp.topMargin = host.dp(2f)
        card.addView(roleTv, roleLp)
    }
}

class KinoCastStripAdapter(private val host: MainActivity) : RecyclerView.Adapter<KinoCastViewHolder>() {
    private val items = ArrayList<ImmersivePoster.CastMember>()

    fun submit(next: List<ImmersivePoster.CastMember?>?) {
        items.clear()
        if (next != null) {
            for (member in next) {
                if (member != null) items.add(member)
            }
        }
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): KinoCastViewHolder {
        val card = host.vertical()
        card.layoutParams = RecyclerView.LayoutParams(host.dp(88f), -2)
        return KinoCastViewHolder(host, card)
    }

    override fun onBindViewHolder(holder: KinoCastViewHolder, position: Int) {
        val member = items[position]
        val safeName = member.name ?: ""
        val safeAvatar = member.avatarUrl ?: ""
        holder.itemView.tag = "detail-cast:$position"
        val lp = holder.itemView.layoutParams as RecyclerView.LayoutParams
        lp.leftMargin = if (position > 0) host.dp(18f) else 0
        holder.itemView.layoutParams = lp

        holder.monogramBg.setColor(KinoDetailCustomViews.castAvatarAccent(safeName))
        holder.monogram.text = if (safeName.isEmpty()) "?" else safeName.substring(0, 1)
        holder.photo.setImageDrawable(null)
        if (safeAvatar.isNotEmpty()) {
            holder.photo.visibility = View.VISIBLE
            host.poster(safeAvatar, holder.photo, false)
        } else {
            holder.photo.visibility = View.GONE
        }
        holder.nameTv.text = safeName
        val role = member.role ?: ""
        if (role.isNotEmpty()) {
            holder.roleTv.text = role
            holder.roleTv.visibility = View.VISIBLE
        } else {
            holder.roleTv.text = ""
            holder.roleTv.visibility = View.GONE
        }
    }

    override fun getItemCount(): Int = items.size
}
