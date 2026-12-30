package kr.sumi.checkin

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * 레진 위젯 설정(위젯을 길게 눌러 '설정', 또는 위젯을 처음 놓을 때). 지금은 배경 불투명도 하나.
 * 위에 실제 위젯과 같은 미리보기를 두고, 막대를 움직이면 바로 바뀐다.
 * 뒤로 가기로 나가도 위젯은 그대로 둔다(처음 놓을 때 취소로 위젯이 사라지지 않게).
 */
class ResinWidgetConfigActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        MainActivity.drawBehindSystemBars(window)

        val manager = AppWidgetManager.getInstance(this)
        val widthDp = ResinWidget.widthDp(manager, id).takeIf { it > 0 } ?: 170
        var opacity = ResinWidget.opacity(this, id)

        // 미리보기: 홈 화면 바탕처럼 색을 깔고 그 위에 위젯을 실제 폭으로.
        val previewHolder = FrameLayout(this).apply {
            setBackgroundColor(0xFF9DB0D0.toInt())
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val preview = ResinWidget.build(this, widthDp, opacity).apply(this, previewHolder)
        previewHolder.addView(preview, FrameLayout.LayoutParams(dp(minOf(widthDp, 360)), dp(64), Gravity.CENTER))
        fun refresh() = ResinWidget.build(this, widthDp, opacity).reapply(this, preview)

        val value = TextView(this).apply {
            textSize = 15f
            setTextColor(getColor(R.color.ink))
            typeface = Typeface.DEFAULT_BOLD
        }
        fun showValue() { value.text = getString(R.string.widget_settings_percent, opacity) }
        showValue()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.color.bg)
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(TextView(context).apply {
                text = getString(R.string.widget_settings_title)
                textSize = 22f
                setTextColor(getColor(R.color.ink))
                typeface = Typeface.DEFAULT_BOLD
            })
            addView(previewHolder, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = getString(R.string.widget_settings_opacity)
                    textSize = 15f
                    setTextColor(getColor(R.color.ink))
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(value)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })
            // 0~100%를 10 단위로.
            addView(SeekBar(context).apply {
                max = 10
                progress = opacity / 10
                contentDescription = getString(R.string.widget_settings_opacity)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                        opacity = progress * 10
                        showValue()
                        refresh()
                    }
                    override fun onStartTrackingTouch(bar: SeekBar) {}
                    override fun onStopTrackingTouch(bar: SeekBar) {}
                })
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            addView(TextView(context).apply {
                text = getString(R.string.widget_settings_opacity_hint)
                textSize = 13f
                setTextColor(getColor(R.color.ink_muted))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
            addView(Button(context).apply {
                text = getString(R.string.widget_settings_done)
                setOnClickListener {
                    ResinWidget.setOpacity(this@ResinWidgetConfigActivity, id, opacity)
                    ResinWidget.updateAll(this@ResinWidgetConfigActivity)
                    finish()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        setContentView(root)
        MainActivity.applySystemBarInsets(root)
    }
}
