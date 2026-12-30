package kr.sumi.checkin

import org.json.JSONObject
import java.io.IOException

/** 보상 한 건. date는 서버 기준 'yyyy-MM-dd'. key는 '어디까지 확인했는지' 표시에 쓰는 고유값. */
/** 출석·보충 보상 한 줄. [icon]은 호요랩이 주는 아이템 그림 주소(없으면 빈 문자열). */
data class RewardEntry(val key: String, val name: String, val count: Int, val date: String, val icon: String = "")

/**
 * 보상 내역과 '확인' 상태.
 * 알림함처럼 '모두 확인'을 누른 뒤에 받은 보상만 새 보상으로 친다.
 * 출석·보충 보상은 최신순 목록에서 확인 당시 맨 위였던 항목보다 앞에 있으면 새것이고,
 * 리딤 코드는 확인 시각 이후에 받았으면 새것이다.
 */
object RewardHistory {
    const val PAGE_SIZE = 20
    /**
     * 이번 달 합계를 낼 때 받아 볼 최대 쪽 수. 호요랩은 page_size를 20으로 보내도 한 쪽에 10건씩만 줘서,
     * 한 달(31일 + 보충)을 다 받으려면 4~5쪽이 든다.
     */
    const val MONTH_PAGES = 5

    /** 호요랩 아이템 이름의 줄바꿈 없는 공백(예: '영웅의\u00A0경험')을 보통 공백으로(리딤 보상 이름과 같은 아이템으로 합치게). */
    fun itemName(raw: String) = raw.replace('\u00A0', ' ').trim()

    /**
     * 이번 달 합계를 위해 다음 쪽을 더 받아야 하는지. 받은 것이 전체([total])보다 적고, 마지막 항목이 아직 이번 달이면.
     * 쪽 크기는 호요랩이 정하므로 '한 쪽이 꽉 찼는지'로 판단하지 않는다.
     */
    fun needsMorePages(entries: List<RewardEntry>, total: Int, month: String, pages: Int) =
        pages < MONTH_PAGES && entries.size < total && entries.lastOrNull()?.date?.startsWith(month) == true

    /** 출석 보상 기록 응답을 보상 목록으로. created_at은 '날짜 시각' 문자열이거나 초 단위 숫자다. */
    fun parseAwards(json: JSONObject): List<RewardEntry> {
        val array = json.optJSONObject("data")?.optJSONArray("list") ?: return emptyList()
        return (0 until array.length()).map { array.getJSONObject(it) }.map {
            val name = itemName(it.optString("name"))
            val count = it.optInt("cnt")
            val created = it.optString("created_at")
            RewardEntry(it.optString("id").ifEmpty { "$created|$name|$count" }, name, count, dateOf(created), it.optString("img"))
        }
    }

    /** 최신순 목록에서 새 보상 수. 확인 표시가 목록에 없으면(그 뒤로 많이 받음) 목록 전체가 새것. */
    fun unseenAwards(entries: List<RewardEntry>, seenKey: String?): Int {
        if (seenKey == null) return 0
        val index = entries.indexOfFirst { it.key == seenKey }
        return if (index < 0) entries.size else index
    }

    fun unseenCodes(log: List<RedeemedCode>, seenAt: Long) = log.count { it.at > seenAt }

    /** 아이템별 합계. 원석·모라를 앞에, 나머지는 처음 나온 순서대로. */
    fun totals(items: List<Pair<String, Int>>): List<Pair<String, Int>> {
        val sums = linkedMapOf<String, Int>()
        for ((name, count) in items) sums[name] = (sums[name] ?: 0) + count
        fun rank(name: String) = when { ItemIcons.isPrimogem(name) -> 0; ItemIcons.isMora(name) -> 1; else -> 2 }
        return sums.entries.sortedBy { rank(it.key) }.map { it.key to it.value }
    }

    /**
     * 한 달 동안 받은 보상: 출석·보충 기록 + 이 앱으로 받은 리딤 코드(위키에 적힌 보상).
     * 보상을 모르는 코드(커뮤니티 글에서 찾은 것 등)는 합계에 넣지 못해 [unknownCodes]로 센다.
     */
    data class MonthSummary(val totals: List<Pair<String, Int>>, val attendance: Int, val codes: Int, val unknownCodes: Int) {
        val primogems get() = totals.filter { ItemIcons.isPrimogem(it.first) }.sumOf { it.second }
        val mora get() = totals.filter { ItemIcons.isMora(it.first) }.sumOf { it.second }
        val otherKinds get() = totals.count { !ItemIcons.isPrimogem(it.first) && !ItemIcons.isMora(it.first) }
    }

    /** [month]('yyyy-MM', 서버 기준)에 받은 보상 합계. */
    fun monthSummary(entries: List<RewardEntry>, codes: List<RedeemedCode>, month: String): MonthSummary {
        val attendance = entries.filter { it.date.startsWith(month) }
        val monthCodes = codes.filter { ServerClock.dayOf(it.at).toString().startsWith(month) }
        val codeItems = monthCodes.map { c -> c.reward?.let { Redeem.rewardItems(it) }.orEmpty() }
        return MonthSummary(
            totals = totals(attendance.map { it.name to it.count } + codeItems.flatten()),
            attendance = attendance.size,
            codes = monthCodes.size,
            unknownCodes = codeItems.count { it.isEmpty() },
        )
    }

    /** '원석 ×140 · 모라 ×20,000 외 3종'. 비어 있으면 null. */
    fun formatTotals(totals: List<Pair<String, Int>>, max: Int = 3): String? {
        if (totals.isEmpty()) return null
        val shown = totals.take(max).joinToString(" · ") { (name, count) -> "$name ×${"%,d".format(count)}" }
        return if (totals.size > max) Text.get(R.string.home_history_more_kinds, shown, totals.size - max) else shown
    }

    /**
     * 처음 보는 계정이면 지금까지의 내역을 확인한 것으로 기준을 잡는다(수백 개가 전부 새것으로 뜨지 않게).
     * 내역이 비어 있으면 빈 기준을 남겨, 앞으로 받는 보상은 모두 새것이 된다.
     */
    fun ensureBaseline(store: Store, firstPage: List<RewardEntry>) {
        if (store.historySeenAwardKey == null) store.historySeenAwardKey = firstPage.firstOrNull()?.key ?: ""
    }

    /** 첫 페이지만 받아 새 보상 수를 세어 저장한다(메인 화면용). 네트워크 오류는 IOException. */
    @Throws(IOException::class)
    fun countUnseen(store: Store): Int {
        store.historyCountedAt = ServerClock.now()
        val cookie = store.cookie ?: return 0
        val json = CheckInClient(cookie).awardHistory(1, PAGE_SIZE)
        if (json.optInt("retcode", -1) != 0) return store.historyUnseen
        val entries = parseAwards(json)
        ensureBaseline(store, entries)
        val count = unseenAwards(entries, store.historySeenAwardKey) + unseenCodes(store.redeemLog, store.historySeenRedeemAt)
        store.historyUnseen = count
        return count
    }

    /** '모두 확인': 지금 맨 위 보상과 지금 시각을 확인 표시로 남긴다. */
    fun markAllSeen(store: Store, newest: RewardEntry?) {
        newest?.let { store.historySeenAwardKey = it.key }
        store.historySeenRedeemAt = ServerClock.now()
        store.historyUnseen = 0
    }

    private fun dateOf(raw: String): String = raw.toLongOrNull()
        ?.let { ServerClock.dayOf(if (it < 10_000_000_000L) it * 1000 else it).toString() }
        ?: raw.take(10)

    fun monthLabel(yearMonth: String): String {
        val parts = yearMonth.split("-")
        return if (parts.size == 2) Text.get(R.string.home_history_month, parts[0], parts[1].toInt(), fullMonth(parts[1].toInt())) else yearMonth
    }

    fun dayLabel(date: String): String {
        val parts = date.split("-")
        return if (parts.size == 3) Text.get(R.string.core_date_month_day, parts[1].toInt(), parts[2].toInt(), Notes.shortMonth(parts[1].toInt())) else date
    }

    /** 영어 문구에 쓰는 달 이름(October). 한국어 문구는 쓰지 않는다. */
    internal fun fullMonth(month: Int): String =
        java.time.Month.of(month).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
}
