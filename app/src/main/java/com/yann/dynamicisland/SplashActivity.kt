package com.yann.dynamicisland

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Splash: pill kecil melebar jadi "Dynamic Island", lalu "By YannDep" muncul di bawahnya. */
class SplashActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val anims = ArrayList<ValueAnimator>()
    private var finished = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        val root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#0B0B14"), Color.BLACK)
            )
        }

        val pillBg = GradientDrawable().apply {
            setColor(Color.BLACK)
            setStroke(dp(1), Color.parseColor("#2C2C2E"))
            cornerRadius = dp(7).toFloat()
        }
        val title = TextView(this).apply {
            text = "Dynamic Island"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.02f
            gravity = Gravity.CENTER
            alpha = 0f
        }
        val wave = WaveView(this).apply { playing = true; alpha = 0f }
        val pill = FrameLayout(this).apply {
            background = pillBg
            addView(title, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            addView(wave, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER_VERTICAL or Gravity.END)
                .apply { rightMargin = dp(18) })
        }

        val byTv = TextView(this).apply {
            val full = "By YannDep"
            val sp = SpannableString(full)
            sp.setSpan(ForegroundColorSpan(Color.parseColor("#FF9F0A")), 3, full.length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            text = sp
            setTextColor(Color.parseColor("#8E8E93"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.12f
            alpha = 0f
            translationY = dp(12).toFloat()
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(pill, LinearLayout.LayoutParams(dp(14), dp(14)))
            addView(byTv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(26) })
        }
        root.addView(col, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)

        fun resize(toW: Int, toH: Int, dur: Long, ip: Interpolator, end: (() -> Unit)?) {
            val lp = pill.layoutParams
            val fromW = lp.width
            val fromH = lp.height
            val a = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = dur
                interpolator = ip
                addUpdateListener {
                    val f = it.animatedValue as Float
                    lp.width = (fromW + (toW - fromW) * f).toInt()
                    lp.height = (fromH + (toH - fromH) * f).toInt()
                    pillBg.cornerRadius = lp.height / 2f
                    pill.layoutParams = lp
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) { end?.invoke() }
                })
            }
            anims.add(a)
            a.start()
        }

        // 1) titik kecil -> pill biasa, 2) pill melebar, 3) teks muncul, 4) "By YannDep", 5) masuk ke app
        handler.postDelayed({
            resize(dp(120), dp(34), 450L, OvershootInterpolator(1.2f)) {
                handler.postDelayed({
                    resize(dp(280), dp(76), 650L, OvershootInterpolator(0.9f), null)
                    title.animate().alpha(1f).setStartDelay(250L).setDuration(400L).start()
                    wave.animate().alpha(1f).setStartDelay(450L).setDuration(400L).start()
                    byTv.animate().alpha(1f).translationY(0f).setStartDelay(700L).setDuration(500L)
                        .setInterpolator(DecelerateInterpolator()).start()
                }, 250L)
            }
        }, 350L)

        handler.postDelayed({ goMain(root) }, 3300L)
    }

    private fun goMain(root: View) {
        if (finished) return
        finished = true
        root.animate().alpha(0f).setDuration(300L).setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction {
                startActivity(Intent(this, MainActivity::class.java))
                @Suppress("DEPRECATION")
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                finish()
            }.start()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        anims.forEach { it.cancel() }
        super.onDestroy()
    }
}
