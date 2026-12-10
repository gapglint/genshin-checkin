package kr.sumi.checkin

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.Rule
import org.junit.Test

/** 가로 화면의 여러 기기·바 위치. 메뉴·패널·말풍선이 바와 구멍을 피하고 서로 겹치지 않는다. */
class LobbyEdgeCaseSnapshotTest {
    init { TestText.install() }
    private val base = DeviceConfig.PIXEL_5
    @get:Rule val paparazzi = Paparazzi(deviceConfig = land(2340, 1080), theme = "Theme.HoyoCheckin")
    private fun land(w: Int, h: Int, dpi: Int = 440) = base.copy(screenWidth = w, screenHeight = h, orientation = ScreenOrientation.LANDSCAPE, locale = "ko",
        density = Density.create(dpi), xdpi = dpi, ydpi = dpi)
    private val actions = object : LobbyView.Actions {
        override fun onResin() {}; override fun onCheckIn() {}; override fun onDockButton() {}
        override fun onMenu(key: String) {}; override fun onSettings() {}; override fun onAccount() {}; override fun onBubble() {}
    }
    private fun art(w: Int = 720, h: Int = 1280): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(Color.rgb(120, 170, 220))
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.rgb(60, 60, 140); c.drawRect(w * 0.3f, h * 0.33f, w * 0.7f, h.toFloat(), p)
        p.color = Color.rgb(230, 80, 80); c.drawCircle(w / 2f, h * 0.25f, w * 0.15f, p)
        p.color = Color.WHITE; c.drawRect(0f, 0f, 6f, h.toFloat(), p); c.drawRect(w - 6f, 0f, w.toFloat(), h.toFloat(), p)
        return b
    }
    private fun ui(quote: String? = null) = LobbyUi(name = "라이덴 쇼군", element = "electro", meta = "번개 · Lv.90 · 호감도 10 · 운명의 자리 2",
        greeting = "레진이 가득 찼어요! 출석은 받아 뒀어요.", resin = 200, totalDays = 11, dockTitle = "오늘 출석 완료",
        dockSub = "원석 x20 · 다음 자동 출석 내일 01:02", dockBig = "가득", dockBigLabel = "레진", dockButton = "원신 켜기",
        rewardsDot = true, eventsDot = true, credit = true, quote = quote, account = "여행자")

    private fun shot(w: Int, h: Int, l: Int, t: Int, r: Int, b: Int, cutL: Int = 0, cutR: Int = 0, view: (FrameLayout) -> View) {
        val bars = WindowInsets.Builder()
            .setInsets(WindowInsets.Type.systemBars(), android.graphics.Insets.of(l, t, r, b))
            .setInsets(WindowInsets.Type.displayCutout(), android.graphics.Insets.of(cutL, 0, cutR, 0)).build()
        val frame = object : FrameLayout(paparazzi.context) {
            override fun dispatchApplyWindowInsets(insets: WindowInsets) = super.dispatchApplyWindowInsets(bars)
        }
        frame.addView(view(frame))
        frame.dispatchApplyWindowInsets(bars) // 앱에서는 붙을 때 requestApplyInsets로 받는다.
        frame.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, w, h)
        paparazzi.snapshot(frame)
    }
    private fun lobby(w: Int, h: Int, ui: LobbyUi, art: Bitmap?) = LobbyView(paparazzi.context).apply {
        measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        layout(0, 0, w, h)
        bind(ui, art, actions)
    }

    @Test fun navLeft() = shot(2340, 1080, 132, 63, 0, 0, cutR = 80) { lobby(2340, 1080, ui(), art()) }
    @Test fun longQuoteNavRight() = shot(2340, 1080, 0, 63, 132, 0, cutL = 80) {
        lobby(2340, 1080, ui("「ふふん、たかが宝探しゲームだろ。」 그리고 아주 긴 대사가 이어져서 말풍선이 여러 줄로 넘어가고 전체 보기가 필요할 만큼 길어지는 경우를 본다."), art())
    }
    @Test fun noArtNavRight() = shot(2340, 1080, 0, 63, 132, 0) { lobby(2340, 1080, ui(), null) }
    @Test fun widePhotoNavRight() = shot(2340, 1080, 0, 63, 132, 0) { lobby(2340, 1080, ui(), art(1920, 1080)) }
    @Test fun smallPhone() {
        paparazzi.unsafeUpdateConfig(land(1280, 720, 320))
        shot(1280, 720, 0, 48, 96, 0) { lobby(1280, 720, ui(), art()) }
    }
    @Test fun tablet() {
        paparazzi.unsafeUpdateConfig(land(2560, 1600, 320))
        shot(2560, 1600, 0, 48, 0, 96) { lobby(2560, 1600, ui("「ふふん、たかが宝探しゲームだろ。」"), art()) }
    }
    @Test fun menuNavRight() = shot(2340, 1080, 0, 63, 132, 0, cutL = 80) {
        val t = LobbyTheme(paparazzi.context.getColor(R.color.element_electro))
        LobbyMenu(paparazzi.context, "출석", t, null, "라이덴 쇼군", "electro") {}.also { menu ->
            menu.card { with(menu) { head("12월 출석 보상 · 11 / 31"); calendar((1..31).map { CalendarSlot(if (it % 7 == 0) "원석" else "모라", if (it % 7 == 0) 20 else 2000) }, 11, 12, 31) } }
            menu.card { with(menu) { head("오늘"); row(R.drawable.ic_item_primogem, "출석 완료", "원석 ×20") } }
            MainActivity.applySystemBarInsets(menu)
        }
    }
}
