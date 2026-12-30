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
            views.setViewPadding(android.R.id.background, pad, 0, pad, 0)
            views.setTextViewTextSize(R.id.widgetResin, TypedValue.COMPLEX_UNIT_SP, if (tight) 14f else 16f)
            views.setTextViewTextSize(R.id.widgetFull, TypedValue.COMPLEX_UNIT_SP, if (tight) 10f else 10.5f)
            views.setTextViewTextSize(R.id.widgetCoinSmallValue, TypedValue.COMPLEX_UNIT_SP, if (tight) 13f else 15f)
        }

        /** '142 / 200'. 작은 크기에서는 띄어쓰기 없이 '142/200'으로, '/200'은 작게(좁은 칸에서 잘리지 않게). */
        internal fun resinText(resin: Int, max: Int, widthDp: Int): CharSequence {
            if (widthDp >= WIDE_DP) return "$resin / $max"
            val text = android.text.SpannableString("$resin/$max")
            text.setSpan(android.text.style.RelativeSizeSpan(0.72f), "$resin".length, text.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            return text
        }

        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            for (id in manager.getAppWidgetIds(ComponentName(context, ResinWidget::class.java))) update(context, manager, id)
        }

        private fun update(context: Context, manager: AppWidgetManager, id: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_resin)
            val widthDp = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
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
            manager.updateAppWidget(id, views)
        }
    }
}
