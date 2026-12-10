package kr.sumi.checkin

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.ScreenOrientation
import org.junit.Rule
import org.junit.Test

/** 홈 꾸미기 가로 화면: 미리보기가 낮아도 제목·말풍선·이름이 겹치지 않는다. */
class StyleScreenLandscapeSnapshotTest {
    private val p6 = DeviceConfig.PIXEL_6
    @get:Rule val paparazzi = Paparazzi(deviceConfig = p6.copy(screenWidth = p6.screenHeight, screenHeight = p6.screenWidth,
        orientation = ScreenOrientation.LANDSCAPE, locale = "ko"), theme = "Theme.HoyoCheckin")

    init { TestText.install() }

    @Test fun landscape() {
        // 화면 크기를 가로로(이 도구는 기기 설정을 돌려도 displayMetrics는 세로 그대로 둔다).
        paparazzi.context.resources.displayMetrics.apply { widthPixels = p6.screenHeight; heightPixels = p6.screenWidth }
        styleScreen(paparazzi, LobbyStyleActivity.TAB_BG, line = "アリス——隠れても無駄だ！いつか絶対に見つけ出してやるから、覚悟してろ！")
    }
}
