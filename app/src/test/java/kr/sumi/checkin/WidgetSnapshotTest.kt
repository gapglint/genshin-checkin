package kr.sumi.checkin

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import com.android.resources.NightMode
import org.junit.Rule
import org.junit.Test

/** 홈 화면 레진 위젯(작게·넓게, 밝게·어둡게). 위젯은 RemoteViews라 같은 레이아웃을 직접 채워 그린다. */
class WidgetSnapshotTest {
    init { TestText.install() }

    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6.copy(locale = "ko"), theme = "Theme.HoyoCheckin",
        renderingMode = SessionParams.RenderingMode.SHRINK, useDeviceResolution = true,
    )

    private fun snap(widthDp: Int, wide: Boolean, night: Boolean, opacity: Int = 100) {
        paparazzi.unsafeUpdateConfig(DeviceConfig.PIXEL_6.copy(locale = "ko").copy(nightMode = if (night) NightMode.NIGHT else NightMode.NOTNIGHT))
        val widget = paparazzi.inflate<View>(R.layout.widget_resin)
        widget.findViewById<TextView>(R.id.widgetResin).text = ResinWidget.resinText(142, 200, widthDp)
        widget.findViewById<TextView>(R.id.widgetFull).text = "오후 3:20 가득"
        widget.findViewById<TextView>(R.id.widgetExpeditions).text = "2/5"
        widget.findViewById<TextView>(R.id.widgetCoin).text = "1,840"
        widget.findViewById<TextView>(R.id.widgetCommissions).text = "3/4"
        widget.findViewById<TextView>(R.id.widgetCoinSmallValue).text = "1,840"
        // 위젯과 같은 설정(작으면 아이콘 빼고 주전자 동전)을 RemoteViews로 만들어 그대로 입힌다.
        android.widget.RemoteViews(paparazzi.context.packageName, R.layout.widget_resin)
            .also { ResinWidget.layout(it, widthDp, hasNote = true, density = paparazzi.context.resources.displayMetrics.density) }
            .also { it.setInt(R.id.widgetBg, "setImageAlpha", opacity * 255 / 100) }
            .reapply(paparazzi.context, widget)
        val density = paparazzi.context.resources.displayMetrics.density
        // 홈 화면처럼 바탕 위에 위젯 한 칸 높이로 놓는다.
        val frame = FrameLayout(paparazzi.context).apply {
            setBackgroundColor(if (night) 0xFF202432.toInt() else 0xFF9DB0D0.toInt())
            val pad = (16 * density).toInt()
            setPadding(pad, pad, pad, pad)
            addView(widget, FrameLayout.LayoutParams((widthDp * density).toInt(), (64 * density).toInt()))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        paparazzi.snapshot(frame)
    }

    @Test fun smallLight() = snap(170, wide = false, night = false)
    /** 2칸이 좁게 나오는 홈 화면(화면 크기 '중간' 이상). */
    @Test fun smallNarrow() = snap(140, wide = false, night = false)
    @Test fun smallDark() = snap(170, wide = false, night = true)
    /** 위젯 설정에서 배경 불투명도를 40%로 낮춘 것(바탕색이 비쳐 보인다). */
    @Test fun smallTranslucent() = snap(170, wide = false, night = false, opacity = 40)
    @Test fun wideLight() = snap(360, wide = true, night = false)
    @Test fun wideDark() = snap(360, wide = true, night = true)
}
