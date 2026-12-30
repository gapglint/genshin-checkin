package kr.sumi.checkin

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews

/**
 * 홈 화면 레진 위젯. 호요랩에 따로 묻지 않고, 앱이 받아 둔 실시간 메모로 지금 레진을 계산해 보여 준다.
 * 시스템이 30분마다 다시 그리게 하고(레진 수만 바뀐다), 앱이 메모를 새로 받거나 앱을 나갈 때도 바로 다시 그린다.
 * 누르면 앱이 열리고, 앱은 5분 넘은 메모면 새로 받아 온다.
 */
class ResinWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) update(context, manager, id)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        update(context, manager, id)

    override fun onDeleted(context: Context, ids: IntArray) {
        val edit = context.getSharedPreferences("widgets", Context.MODE_PRIVATE).edit()
        for (id in ids) edit.remove("resin_opacity_$id")
        edit.apply()
    }

    companion object {
        /** 이 폭(dp) 이상이면 파견·주전자·의뢰도 보인다. */
        private const val WIDE_DP = 250

        /** 이보다 좁으면(2칸이 좁게 나오는 홈 화면) 글자와 여백을 한 단계 더 줄인다. */
        private const val TIGHT_DP = 160

        /**
         * 폭에 맞춘 모양. 작은 크기(기본 2칸): 레진 아이콘을 작게, 글자를 조금 줄여 주전자 동전까지 한 줄에 넣는다
         * (화면 크기를 '중간'으로 둬도 들어가게). 넓으면 아이콘과 파견·주전자·의뢰. 메모가 없으면(로그인 전 등) 숫자 칸은 숨긴다.
         */
        internal fun layout(views: RemoteViews, widthDp: Int, hasNote: Boolean, density: Float) {
            val wide = widthDp >= WIDE_DP
            val tight = widthDp < TIGHT_DP
            views.setViewVisibility(R.id.widgetIcon, if (wide) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widgetIconSmall, if (wide) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widgetCoinSmall, if (hasNote && !wide) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.widgetStats, if (hasNote && wide) View.VISIBLE else View.GONE)
            // 넓을 때는 레이아웃의 글자 크기·여백 그대로. RemoteViews는 그릴 때마다 새로 만들어 되돌릴 필요가 없다.
            if (wide) return
            val pad = ((if (tight) 10 else 14) * density).toInt()
            views.setViewPadding(R.id.widgetContent, pad, 0, pad, 0)
            views.setTextViewTextSize(R.id.widgetResin, TypedValue.COMPLEX_UNIT_SP, if (tight) 14f else 16f)
            views.setTextViewTextSize(R.id.widgetFull, TypedValue.COMPLEX_UNIT_SP, if (tight) 10f else 10.5f)
            views.setTextViewTextSize(R.id.widgetCoinSmallValue, TypedValue.COMPLEX_UNIT_SP, if (tight) 13f else 15f)
        }

        /**
         * '142 / 200'. 작은 크기에서는 띄어쓰기 없이 '142/200'으로, '/200'은 작게(좁은 칸에서 잘리지 않게).
         * 아주 좁으면 지금 레진 수만('142', 최대치는 거의 늘 같아서).
         */
        internal fun resinText(resin: Int, max: Int, widthDp: Int): CharSequence {
            if (widthDp >= WIDE_DP) return "$resin / $max"
            if (widthDp in 1 until TIGHT_DP) return "$resin"
            val text = android.text.SpannableString("$resin/$max")
            text.setSpan(android.text.style.RelativeSizeSpan(0.72f), "$resin".length, text.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return text
        }

        /** 위젯마다 고른 배경 불투명도(%, 10 단위). 위젯을 길게 눌러 '설정'에서 바꾼다. 기본은 불투명. */
        fun opacity(context: Context, id: Int) = widgetPrefs(context).getInt("resin_opacity_$id", 100)

        fun setOpacity(context: Context, id: Int, percent: Int) =
            widgetPrefs(context).edit().putInt("resin_opacity_$id", percent.coerceIn(0, 100)).apply()

        private fun widgetPrefs(context: Context) = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)

        /** 배경 불투명도와 게임 아이콘(받아 둔 것만). 미리보기(설정 화면)와 위젯이 같이 쓴다. */
        internal fun applyLook(context: Context, views: RemoteViews, opacityPercent: Int) {
            views.setInt(R.id.widgetBg, "setImageAlpha", opacityPercent * 255 / 100)
            Lobby.cachedWikiItemIcon(context, Lobby.WIKI_ITEM_RESIN)?.let(::forWidget)?.let {
                views.setImageViewBitmap(R.id.widgetIcon, it)
                views.setImageViewBitmap(R.id.widgetIconSmall, it)
            }
            Lobby.cachedWikiItemIcon(context, Lobby.WIKI_ITEM_REALM_CURRENCY)?.let(::forWidget)?.let { views.setImageViewBitmap(R.id.widgetCoinIcon, it) }
        }

        private val trimmed = java.util.WeakHashMap<android.graphics.Bitmap, android.graphics.Bitmap>()

        /**
         * 위키 그림은 둘레에 빈 여백이 넓어 작은 칸에서 아이콘이 작게 보인다. 투명한 가장자리를 잘라 내고,
         * 위젯에 보낼 그림이 크지 않게 128px 안으로 줄인다.
         */
        internal fun forWidget(source: android.graphics.Bitmap): android.graphics.Bitmap = synchronized(trimmed) {
            trimmed.getOrPut(source) {
                val bounds = opaqueBounds(source)
                val cut = if (bounds == null) source else android.graphics.Bitmap.createBitmap(source, bounds.left, bounds.top, bounds.width(), bounds.height())
                val scale = 128f / maxOf(cut.width, cut.height)
                if (scale >= 1f) cut else android.graphics.Bitmap.createScaledBitmap(cut, maxOf(1, (cut.width * scale).toInt()), maxOf(1, (cut.height * scale).toInt()), true)
            }
        }

        /** 거의 투명하지 않은 픽셀이 있는 범위(정사각형으로 넓혀 그림이 찌그러지지 않게). 다 투명하면 null. */
        internal fun opaqueBounds(b: android.graphics.Bitmap): android.graphics.Rect? {
            val w = b.width
            val h = b.height
            val px = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
            var left = w; var top = h; var right = -1; var bottom = -1
            for (y in 0 until h) for (x in 0 until w) if ((px[y * w + x] ushr 24) > 24) {
                if (x < left) left = x; if (x > right) right = x; if (y < top) top = y; if (y > bottom) bottom = y
            }
            if (right < 0) return null
            val side = maxOf(right - left + 1, bottom - top + 1)
            val cx = (left + right + 1) / 2
            val cy = (top + bottom + 1) / 2
            val l = (cx - side / 2).coerceIn(0, maxOf(0, w - side))
            val t = (cy - side / 2).coerceIn(0, maxOf(0, h - side))
            return android.graphics.Rect(l, t, minOf(w, l + side), minOf(h, t + side))
        }

        /** 게임 아이콘을 아직 안 받았으면 한 번 받아 두고 위젯을 다시 그린다(실패하면 직접 그린 아이콘 그대로). */
        @Volatile private var fetchingArt = false

        private fun fetchArtOnce(context: Context) {
            if (fetchingArt || !Lobby.officialArtAllowed(context)) return
            if (Lobby.cachedWikiItemIcon(context, Lobby.WIKI_ITEM_RESIN) != null &&
                Lobby.cachedWikiItemIcon(context, Lobby.WIKI_ITEM_REALM_CURRENCY) != null) return
            fetchingArt = true
            val app = context.applicationContext ?: context
            Thread {
                val got = listOf(Lobby.WIKI_ITEM_RESIN, Lobby.WIKI_ITEM_REALM_CURRENCY).map { Lobby.wikiItemIcon(app, it) != null }
                if (got.any { it }) updateAll(app)
                // 받지 못했으면 다음에 앱이 다시 그릴 때(프로세스가 새로 뜰 때) 또 해 본다.
            }.start()
        }

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            for (id in manager.getAppWidgetIds(ComponentName(context, ResinWidget::class.java))) update(context, manager, id)
        }

        private fun update(context: Context, manager: AppWidgetManager, id: Int) {
            fetchArtOnce(context)
            manager.updateAppWidget(id, build(context, widthDp(manager, id), opacity(context, id)))
        }

        /** 위젯 폭(dp). 홈 화면이 알려 주지 않으면 0(작은 크기로 그린다). */
        internal fun widthDp(manager: AppWidgetManager, id: Int) =
            manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)

        /** 위젯 한 개의 모양. 설정 화면의 미리보기도 이것으로 그린다. */
        internal fun build(context: Context, widthDp: Int, opacityPercent: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_resin)
            applyLook(context, views, opacityPercent)
            val store = AppSettings(context).current()
            val note = store?.note
            if (note == null) {
                views.setTextViewText(R.id.widgetResin, context.getString(R.string.home_widget_resin))
                views.setTextViewText(R.id.widgetFull, context.getString(if (store == null) R.string.home_widget_login_hint else R.string.home_widget_open_to_load))
            } else {
                val ui = Notes.ui(note)
                views.setTextViewText(R.id.widgetResin, resinText(ui.resin, ui.maxResin, widthDp))
                views.setTextViewText(R.id.widgetFull, if (ui.fullLabel.isEmpty()) ui.fullTime else context.getString(R.string.home_widget_full_at, ui.fullTime))
                views.setTextViewText(R.id.widgetExpeditions, ui.expeditions.substringBefore(" ")) // '3/4 완료'에서 숫자만
                views.setTextViewText(R.id.widgetCoin, ui.coin)
                views.setTextViewText(R.id.widgetCommissions, ui.commissions)
            }
            layout(views, widthDp, hasNote = note != null, density = context.resources.displayMetrics.density)
            if (note != null) views.setTextViewText(R.id.widgetCoinSmallValue, Notes.ui(note).coin)
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(android.R.id.background, open)
            return views
        }
    }
}
