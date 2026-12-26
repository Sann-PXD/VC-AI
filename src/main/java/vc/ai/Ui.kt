package vc.ai

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.*
import kotlin.math.sin

class Ui(private val c: Activity) {
    val dark = c.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val base = Color.parseColor(if (dark) "#0E0C16" else "#F6F4FC")
    val fg = Color.parseColor(if (dark) "#F5F2FF" else "#221C38")
    val pink = Color.parseColor("#FF7AB6")
    val violet = Color.parseColor("#8B6CFF")
    fun dp(v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun glass(radius: Int, accent: Boolean = false) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        when {
            accent -> intArrayOf(pink, violet)
            dark -> intArrayOf(0x24FFFFFF, 0x12FFFFFF)
            else -> intArrayOf(0xF2FFFFFF.toInt(), 0xB3FFFFFF.toInt())
        }
    ).apply {
        cornerRadius = dp(radius).toFloat()
        setStroke(1, if (dark) 0x33FFFFFF else 0x22000000)
    }

    fun column() = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }

    fun card(parent: LinearLayout) = column().also {
        it.background = glass(32)
        it.setPadding(dp(20), dp(18), dp(20), dp(20))
        parent.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
    }

    fun text(parent: LinearLayout, s: String, size: Float = 14f) = TextView(c).also {
        it.text = s
        it.textSize = size
        it.setTextColor(fg)
        it.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        it.setPadding(0, dp(3), 0, dp(3))
        parent.addView(it)
    }

    fun press(v: View) = v.setOnTouchListener { view, e ->
        val down = e.action == MotionEvent.ACTION_DOWN
        if (down || e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL)
            view.animate().scaleX(if (down) 0.93f else 1f).scaleY(if (down) 0.93f else 1f)
                .setInterpolator(OvershootInterpolator(3f)).setDuration(220).start()
        false
    }

    fun button(parent: LinearLayout, s: String, accent: Boolean = false, f: () -> Unit) =
        TextView(c).also {
            it.text = s
            it.textSize = 15f
            it.gravity = Gravity.CENTER
            it.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            it.setTextColor(if (accent) Color.WHITE else fg)
            it.background = glass(50, accent)
            it.setPadding(dp(16), dp(15), dp(16), dp(15))
            it.setOnClickListener { f() }
            press(it)
            parent.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }

    // bola rekam dengan gelombang bergerak
    inner class Orb(ctx: Context) : View(ctx) {
        var active = false
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val x = width / 2f
            val y = height / 2f
            val t = System.currentTimeMillis() / if (active) 160.0 else 700.0
            for (i in 3 downTo 1) {
                p.shader = null
                p.color = if (i % 2 == 0) violet else pink
                p.alpha = 70 - i * 14
                val wave = sin(t + i).toFloat() * dp(if (active) 9 else 3)
                canvas.drawCircle(x, y, dp(58 + i * 14) + wave, p)
            }
            p.alpha = 255
            p.shader = LinearGradient(x - dp(60), y - dp(60), x + dp(60), y + dp(60),
                pink, violet, Shader.TileMode.CLAMP)
            canvas.drawCircle(x, y, dp(60).toFloat(), p)
            p.shader = null
            p.color = Color.WHITE
            val r = dp(if (active) 18 else 24).toFloat()
            canvas.drawRoundRect(x - r, y - r, x + r, y + r,
                if (active) dp(6).toFloat() else r, if (active) dp(6).toFloat() else r, p)
            postInvalidateDelayed(33)
        }
    }
}
