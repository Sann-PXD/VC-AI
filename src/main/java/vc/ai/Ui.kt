package vc.ai

import android.app.Activity
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.widget.*

class Ui(private val c: Activity) {
    val dark = c.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val base = Color.parseColor(if (dark) "#0D0B1A" else "#F2EFFA")
    val fg = Color.parseColor(if (dark) "#FFFFFF" else "#1B1530")
    fun dp(v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun glass(radius: Int, accent: Boolean = false) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        when {
            accent -> intArrayOf(Color.parseColor("#FF5FA2"), Color.parseColor("#8B5CF6"))
            dark -> intArrayOf(0x40FFFFFF, 0x12FFFFFF)
            else -> intArrayOf(0xE6FFFFFF.toInt(), 0x73FFFFFF)
        }
    ).apply {
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), if (dark) 0x55FFFFFF else 0xFFFFFFFF.toInt())
    }

    // latar gumpalan warna di balik kaca
    fun background() = object : Drawable() {
        override fun draw(canvas: Canvas) {
            canvas.drawColor(base)
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            fun blob(x: Float, y: Float, r: Float, color: Int) {
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.shader = RadialGradient(x, y, r, color, color and 0xFFFFFF, Shader.TileMode.CLAMP)
                canvas.drawCircle(x, y, r, p)
            }
            val a = if (dark) 0xAA000000.toInt() else 0x77000000
            blob(0f, h * 0.12f, w * 0.9f, a or 0x8B5CF6)
            blob(w, h * 0.45f, w * 0.8f, a or 0xFF5FA2)
            blob(w * 0.2f, h * 0.9f, w * 0.8f, a or 0x22D3EE)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(f: ColorFilter?) {}
        @Deprecated("") override fun getOpacity() = PixelFormat.OPAQUE
    }

    fun column() = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }

    fun card(parent: LinearLayout) = column().also {
        it.background = glass(28)
        it.setPadding(dp(18), dp(18), dp(18), dp(18))
        parent.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
    }

    fun text(parent: LinearLayout, s: String, size: Float = 15f) = TextView(c).also {
        it.text = s
        it.textSize = size
        it.setTextColor(fg)
        it.setPadding(0, dp(4), 0, dp(4))
        parent.addView(it)
    }

    fun press(v: View) = v.setOnTouchListener { view, e ->
        val s = if (e.action == MotionEvent.ACTION_DOWN) 0.95f else 1f
        view.animate().scaleX(s).scaleY(s).setDuration(100).start()
        false
    }

    fun button(parent: LinearLayout, s: String, accent: Boolean = false, f: () -> Unit) =
        TextView(c).also {
            it.text = s
            it.textSize = 15f
            it.gravity = android.view.Gravity.CENTER
            it.setTextColor(if (accent) Color.WHITE else fg)
            it.background = glass(22, accent)
            it.setPadding(dp(14), dp(14), dp(14), dp(14))
            it.setOnClickListener { f() }
            press(it)
            parent.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
}
