package kr.sumi.checkin

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** SharedPreferences를 고치고 저장한다(androidx.core의 edit { }와 같은 모양, 라이브러리 없이). */
internal inline fun SharedPreferences.edit(commit: Boolean = false, block: SharedPreferences.Editor.() -> Unit) {
    val editor = edit()
    editor.block()
    if (commit) editor.commit() else editor.apply()
}

/**
 * 계정 하나의 저장소: 쿠키, 출석 기록, 보충·리딤 상태.
 * 계정마다 다른 파일(hoyo_acc_<HoYoLAB UID>)에 두고, 다른 앱은 읽을 수 없다. 매니페스트에서 백업도 막아 두었다.
 */
class Store(private val context: Context, val accountId: String) {
    private val prefs = context.getSharedPreferences(fileName(accountId), Context.MODE_PRIVATE)

    /**
     * 호요랩 로그인 쿠키. [CookieVault]로 암호화해 저장한다.
     * 예전 버전이 평문으로 저장한 쿠키는 처음 읽을 때 암호화해 다시 저장한다(다시 로그인하지 않아도 되게).
     */
    var cookie: String?
        get() {
            val stored = prefs.getString("cookie", null) ?: return null
            val plain = CookieVault.open(stored)
            if (plain != null && !CookieVault.isSealed(stored)) CookieVault.seal(plain)?.let { sealed -> prefs.edit { putString("cookie", sealed) } }
            return plain
        }
        set(value) = prefs.edit { putString("cookie", value?.let { CookieVault.seal(it) ?: it }) }

    var lastResult: String?
        get() = prefs.getString("last_result", null)
        set(value) = prefs.edit { putString("last_result", value) }

    /** 오늘(서버 기준) 출석에서 생긴 문제 안내. 출석이 확인되면 지운다. */
    var lastProblem: String?
        get() = prefs.getString("last_problem", null)
        set(value) = prefs.edit { putString("last_problem", value) }

    /** 마지막 문제의 종류("login", "captcha", 그 밖은 null). 화면이 문구 대신 이것으로 안내를 고른다(언어와 관계없이). */
    var lastProblemKind: String?
        get() = prefs.getString("last_problem_kind", null)
        set(value) = prefs.edit { putString("last_problem_kind", value) }

    /** 마지막 리딤에서 새로 받은 코드 수. 로비가 '오늘 새 코드 받음'을 문구 대신 이것으로 안다. -1이면 모름(이 값을 저장하기 전). */
    var lastRedeemNew: Int
        get() = prefs.getInt("last_redeem_new", -1)
        set(value) = prefs.edit { putInt("last_redeem_new", value) }

    var lastProblemDay: String?
        get() = prefs.getString("last_problem_day", null)
        set(value) = prefs.edit { putString("last_problem_day", value) }

    var lastRunAt: Long
        get() = prefs.getLong("last_run_at", 0)
        set(value) = prefs.edit { putLong("last_run_at", value) }

    /** 서버에서 출첵을 확인한 날(UTC+8 기준)과 그때의 누적 일수. 그날은 더 묻지 않는다. */
    var signedDay: String?
        get() = prefs.getString("signed_day", null)
        set(value) = prefs.edit { putString("signed_day", value) }

    var signedTotal: Int
        get() = prefs.getInt("signed_total", 0)
        set(value) = prefs.edit { putInt("signed_total", value) }

    val signedToday get() = signedDay == checkInDay().toString()

    /** 오늘 받은 출첵 보상 이름. 화면에 보여 준다. */
    var lastReward: String?
        get() = prefs.getString("last_reward", null)
        set(value) = prefs.edit { putString("last_reward", value) }

    /** 보충 출석이 가능하다고 확인한 날과 그때 놓친 날 수. 화면의 보충 안내에 쓴다. */
    var makeUpDay: String?
        get() = prefs.getString("make_up_day", null)
        set(value) = prefs.edit { putString("make_up_day", value) }

    /** 출석 보상 달력: 이번 달 보상 목록, 놓친 날 수, 받아 온 날(서버 날짜). */
    var calendarAwards: List<CalendarSlot>
        get() = prefs.getString("calendar_awards", null)?.let { CheckInCalendar.fromJson(it) } ?: emptyList()
        set(value) = prefs.edit { putString("calendar_awards", CheckInCalendar.toJson(value)) }
    var calendarMissed: Int
        get() = prefs.getInt("calendar_missed", 0)
        set(value) = prefs.edit { putInt("calendar_missed", value) }
    var calendarDay: String?
        get() = prefs.getString("calendar_day", null)
        set(value) = prefs.edit { putString("calendar_day", value) }
    /** 달력 보상 이름의 언어(앱 언어가 바뀌면 다시 받는다). 예전 버전에서 받은 것은 한국어. */
    var calendarLang: String
        get() = prefs.getString("calendar_lang", null) ?: DataLang.KO
        set(value) = prefs.edit { putString("calendar_lang", value) }

    var makeUpMissed: Int
        get() = prefs.getInt("make_up_missed", 0)
        set(value) = prefs.edit { putInt("make_up_missed", value) }

    /** 보충 출석을 한 날(서버 날짜)과 그날 받은 보상들. 그날만 출석 카드에 보여 준다. */
    var makeUpDoneDay: String?
        get() = prefs.getString("make_up_done_day", null)
        set(value) = prefs.edit { putString("make_up_done_day", value) }
    var makeUpRewards: List<String>
        get() = prefs.getString("make_up_rewards", null)?.split("\n")?.filter { it.isNotEmpty() }.orEmpty()
        set(value) = prefs.edit { putString("make_up_rewards", value.joinToString("\n")) }

    /** 같은 알림을 하루에 여러 번 보내지 않으려고 마지막으로 보낸 알림의 키를 기억한다. */
    var lastNotified: String?
        get() = prefs.getString("last_notified", null)
        set(value) = prefs.edit { putString("last_notified", value) }

    var lastMakeUpNotified: String?
        get() = prefs.getString("last_make_up_notified", null)
        set(value) = prefs.edit { putString("last_make_up_notified", value) }

    /** 리딤 보상을 받을 캐릭터. */
    /**
     * 리딤 보상을 받을 캐릭터들. 서버가 여러 개면 여러 명을 고를 수 있고, 새 코드는 캐릭터마다 입력한다.
     * 예전 버전에서 하나만 골랐으면 그 캐릭터 하나로 시작한다.
     */
    var redeemRoles: List<GameRole>
        get() = prefs.getString("redeem_roles", null)?.let { raw ->
            val array = JSONArray(raw)
            (0 until array.length()).map { roleOf(array.getJSONObject(it)) }
        } ?: listOfNotNull(getRole("redeem_role"))
        set(value) = prefs.edit { putString("redeem_roles", JSONArray(value.map { roleJson(it) }).toString()) }

    /** 첫 번째로 고른 캐릭터(하나만 필요한 곳용). */
    val redeemRole: GameRole? get() = redeemRoles.firstOrNull()

    /** 화면에 닉네임을 보여 줄 대표 캐릭터. */
    var accountRole: GameRole?
        get() = getRole("account_role")
        set(value) = putRole("account_role", value)

    /**
     * 그 캐릭터로 한 번 입력해 본 코드. 다시 입력하지 않는다. 코드는 서버(UID)마다 따로 쓸 수 있어 캐릭터별로 기억한다.
     * 예전 버전은 계정 하나에 목록 하나였으므로, 그때 고른 캐릭터는 그 목록을 이어 쓴다.
     */
    fun redeemTried(role: GameRole): Set<String> {
        val key = "redeem_tried_${role.uid}"
        if (prefs.contains(key)) return prefs.getStringSet(key, emptySet())!!.toSet()
        return if (role.uid == getRole("redeem_role")?.uid) prefs.getStringSet("redeem_tried", emptySet())!!.toSet() else emptySet()
    }

    fun setRedeemTried(role: GameRole, codes: Set<String>) = prefs.edit { putStringSet("redeem_tried_${role.uid}", codes) }

    /** 이미 코드를 찾아본 커뮤니티 글 ID. */
    var redeemScannedPosts: Set<String>
        get() = prefs.getStringSet("redeem_scanned_posts", emptySet())!!.toSet()
        // 글 번호는 커지기만 하니 최근 것 300개만 둔다(오래된 글은 다시 찾아보지 않는 나이를 넘는다).
        set(value) = prefs.edit { putStringSet("redeem_scanned_posts", value.sortedByDescending { it.toLongOrNull() ?: 0 }.take(300).toSet()) }

    var lastRedeemAt: Long
        get() = prefs.getLong("last_redeem_at", 0)
        set(value) = prefs.edit { putLong("last_redeem_at", value) }

    var lastRedeemSummary: String?
        get() = prefs.getString("last_redeem_summary", null)
        set(value) = prefs.edit { putString("last_redeem_summary", value) }

    /** 이 앱이 받은 리딤 코드 기록(최신이 앞). 호요랩에는 리딤 내역 조회가 없어 직접 남긴다. */
    var redeemLog: List<RedeemedCode>
        get() = prefs.getString("redeem_log", null)?.let { raw ->
            val array = JSONArray(raw)
            (0 until array.length()).map { array.getJSONObject(it) }.map {
                RedeemedCode(it.optString("code"), it.optLong("at"), it.optString("reward").ifEmpty { null }, it.optString("role").ifEmpty { null })
            }
        } ?: emptyList()
        set(value) = prefs.edit {
            putString("redeem_log", JSONArray(value.map {
                JSONObject().put("code", it.code).put("at", it.at).apply {
                    it.reward?.let { r -> put("reward", r) }
                    it.role?.let { r -> put("role", r) }
                }
            }).toString())
        }

    /** 보상 내역에서 '모두 확인'을 누를 때 가장 최근이던 출석·보충 보상의 키. 이보다 앞(최신)이면 새 보상. */
    var historySeenAwardKey: String?
        get() = prefs.getString("history_seen_award", null)
        set(value) = prefs.edit { putString("history_seen_award", value) }

    /** '모두 확인'을 누른 시각. 이후에 받은 리딤 코드가 새 보상. */
    var historySeenRedeemAt: Long
        get() = prefs.getLong("history_seen_redeem", 0)
        set(value) = prefs.edit { putLong("history_seen_redeem", value) }

    /** 메인 화면에 보일 새 보상 수(마지막으로 센 값)와 센 시각. */
    var historyUnseen: Int
        get() = prefs.getInt("history_unseen", 0)
        set(value) = prefs.edit { putInt("history_unseen", value) }

    var historyCountedAt: Long
        get() = prefs.getLong("history_counted_at", 0)
        set(value) = prefs.edit { putLong("history_counted_at", value) }

    var lastRedeemNotified: String?
        get() = prefs.getString("last_redeem_notified", null)
        set(value) = prefs.edit { putString("last_redeem_notified", value) }

    /** 이 앱에서 마지막으로 로그인한 시각. 0.9.6 전에 로그인했으면 0(모름). */
    var loginAt: Long
        get() = prefs.getLong("login_at", 0)
        set(value) = prefs.edit { putLong("login_at", value) }

    /** 로그인 만료 예정 시각. 로그인 시각을 모르면 null. */
    val loginExpiresAt: Long? get() = loginAt.takeIf { it > 0 }?.plus(LOGIN_LIFETIME_MS)

    /** 만료 예고 알림을 보낸 로그인(그때의 loginAt). 같은 로그인에는 한 번만 알린다. */
    var loginExpiryNotifiedFor: Long
        get() = prefs.getLong("login_expiry_notified", 0)
        set(value) = prefs.edit { putLong("login_expiry_notified", value) }

    /** 마지막으로 받은 실시간 메모(레진·파견 등). */
    var note: DailyNote?
        get() = prefs.getString("note", null)?.let { DailyNote.fromJson(it) }
        set(value) = prefs.edit { putString("note", value?.toJson()) }

    /** 실시간 메모를 못 받은 이유(화면 안내용). 받으면 지운다. */
    var noteProblem: String?
        get() = prefs.getString("note_problem", null)
        set(value) = prefs.edit { putString("note_problem", value) }

    /** 레진·파견·주전자를 이미 알렸는지. 같은 일을 두 번 알리지 않는다. */
    var noteFlags: NoteFlags
        get() = NoteFlags(prefs.getBoolean("note_flag_resin", false), prefs.getBoolean("note_flag_expeditions", false), prefs.getBoolean("note_flag_coin", false))
        set(value) = prefs.edit {
            putBoolean("note_flag_resin", value.resin)
            putBoolean("note_flag_expeditions", value.expeditions)
            putBoolean("note_flag_coin", value.coin)
        }

    /** 화면·알림에 쓸 이름: 닉네임, 없으면 UID. */
    val displayName get() = accountRole?.nickname ?: "UID $accountId"

    /** 알림 ID가 계정끼리 겹치지 않게 하는 값. */
    val notificationSalt get() = (accountId.hashCode() and 0x7fffffff) % 10_000

    private fun getRole(key: String) = prefs.getString(key, null)?.let { roleOf(JSONObject(it)) }

    private fun putRole(key: String, role: GameRole?) = prefs.edit { putString(key, role?.let { roleJson(it).toString() }) }

    private fun roleOf(j: JSONObject) =
        GameRole(j.optString("uid"), j.optString("region"), j.optString("regionName"), j.optString("nickname"), j.optInt("level"))

    private fun roleJson(role: GameRole) = JSONObject().put("uid", role.uid).put("region", role.region)
        .put("regionName", role.regionName).put("nickname", role.nickname).put("level", role.level)

    /** 이 계정의 모든 기록을 지운다. */
    fun wipe() {
        prefs.edit(commit = true) { clear() }
        context.deleteSharedPreferences(fileName(accountId))
    }

    companion object {
        private fun fileName(id: String) = "hoyo_acc_$id"

        /**
         * 호요랩 로그인 토큰(ltoken_v2)의 수명. 로그인한 때부터 1년이고, 페이지를 열어도 늘어나지 않는다(2026-10 실측).
         * 리딤 코드 입력도 같은 토큰을 쓰므로 만료되면 출석과 리딤이 함께 멈춘다.
         */
        const val LOGIN_LIFETIME_MS = 365L * 24 * 3600 * 1000

        /** 만료 며칠 전에 다시 로그인하라고 알릴지. */
        const val LOGIN_EXPIRY_WARN_MS = 14L * 24 * 3600 * 1000

        /** 지금 만료 예고 알림을 보낼 때인지. 로그인 시각을 모르거나 이 로그인에 이미 알렸으면 false. */
        internal fun loginExpiryDue(loginAt: Long, notifiedFor: Long, now: Long): Boolean =
            loginAt > 0 && notifiedFor != loginAt && now >= loginAt + LOGIN_LIFETIME_MS - LOGIN_EXPIRY_WARN_MS

        /** 서버 기준 출석 날짜. 호요랩 출첵 하루는 UTC+8 자정(한국 시간 새벽 1시)에 바뀐다. */
        fun checkInDay(): LocalDate = ServerClock.today()
    }
}

/** 메인 화면에서 순서를 바꾸고 숨길 수 있는 카드 이름. */
const val CARD_NOTES = "notes"
const val CARD_TILES = "tiles"
const val CARD_CALENDAR = "calendar"
const val CARD_RERUNS = "reruns"

/** 레진 카드를 펼치면 보일 수 있는 항목. 사용자가 고른 것만 보인다. */
const val NOTE_EXPEDITIONS = "expeditions"
const val NOTE_COIN = "coin"
const val NOTE_COMMISSIONS = "commissions"
val NOTE_STATS = listOf(NOTE_EXPEDITIONS, NOTE_COIN, NOTE_COMMISSIONS)
val CARDS = listOf(CARD_NOTES, CARD_TILES, CARD_RERUNS, CARD_CALENDAR)

/** 모든 계정이 함께 쓰는 설정과 계정 목록. */
/** 로비형 홈의 최애 캐릭터. element는 원소 영문 이름(소문자), image는 전적의 작은 얼굴 그림 주소. */
data class Favorite(val name: String, val element: String, val image: String, val id: Int)

class AppSettings(private val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("hoyo", Context.MODE_PRIVATE)

    init {
        migrateSingleAccount()
    }

    /** 메인 화면 모양: 카드형(기본) 또는 로비형(최애 캐릭터가 화면의 주인공). */
    var homeStyle: String
        get() = prefs.getString("home_style", Lobby.STYLE_CARD) ?: Lobby.STYLE_CARD
        set(value) = prefs.edit { putString("home_style", value) }

    /** 로비형 홈의 최애 캐릭터. 아직 안 골랐으면 null. */
    var favorite: Favorite?
        get() = prefs.getString("fav_name", null)?.let {
            Favorite(it, prefs.getString("fav_element", "") ?: "", prefs.getString("fav_image", "") ?: "", prefs.getInt("fav_id", 0))
        }
        set(value) = prefs.edit {
            if (value == null) { remove("fav_name"); remove("fav_element"); remove("fav_image"); remove("fav_id") }
            else { putString("fav_name", value.name); putString("fav_element", value.element); putString("fav_image", value.image); putInt("fav_id", value.id) }
        }

    /** 로비형 소개 카드를 닫았거나 눌렀는지(다시 안 보인다). */
    var lobbyIntroDone: Boolean
        get() = prefs.getBoolean("lobby_intro_done", false)
        set(value) = prefs.edit { putBoolean("lobby_intro_done", value) }

    /** 처음으로 로그인한 계정을 본 때(ms). 로비 소개를 며칠 뒤에 보이려고 쓴다. 0이면 아직 없음. */
    var firstAccountAt: Long
        get() = prefs.getLong("first_account_at", 0)
        set(value) = prefs.edit { putLong("first_account_at", value) }

    /** 로비 배경: 공식 그림(Lobby.BG_OFFICIAL) · 내 사진 · 원소 무늬. */
    var lobbyBackground: String
        get() = prefs.getString("lobby_bg", Lobby.BG_OFFICIAL) ?: Lobby.BG_OFFICIAL
        set(value) = prefs.edit { putString("lobby_bg", value) }

    /** 보충 출석이 가능할 때 알릴지. */
    var makeUpAlerts: Boolean
        get() = prefs.getBoolean("make_up_alerts", true)
        set(value) = prefs.edit { putBoolean("make_up_alerts", value) }

    /** 매일 출석했을 때 알릴지(로그인·캡차 같은 문제는 이 설정과 관계없이 알린다). */
    var notifyCheckIn: Boolean
        get() = prefs.getBoolean("notify_check_in", true)
        set(value) = prefs.edit { putBoolean("notify_check_in", value) }

    /** 리딤 코드를 받았을 때 알릴지. */
    var notifyRedeem: Boolean
        get() = prefs.getBoolean("notify_redeem", true)
        set(value) = prefs.edit { putBoolean("notify_redeem", value) }

    /** 밤(오후 10시~오전 8시, 폰 시각)에는 소리·진동 없이 알림만 남길지. */
    var quietNight: Boolean
        get() = prefs.getBoolean("quiet_night", true)
        set(value) = prefs.edit { putBoolean("quiet_night", value) }

    /** 리딤 코드 자동 입력. */
    var redeemEnabled: Boolean
        get() = prefs.getBoolean("redeem_enabled", true)
        set(value) = prefs.edit { putBoolean("redeem_enabled", value) }

    /** 레진이 정한 개수가 되면 알릴지. */
    var resinAlert: Boolean
        get() = prefs.getBoolean("resin_alert", true)
        set(value) = prefs.edit { putBoolean("resin_alert", value) }

    /** 레진 알림 기준 개수. 0이면 가득 찼을 때. */
    var resinThreshold: Int
        get() = prefs.getInt("resin_threshold", 180)
        set(value) = prefs.edit { putInt("resin_threshold", value) }

    /** 탐사 파견이 모두 끝나면 알릴지. */
    var expeditionAlert: Boolean
        get() = prefs.getBoolean("expedition_alert", false)
        set(value) = prefs.edit { putBoolean("expedition_alert", value) }

    /** 주전자 동전이 가득 차면 알릴지. */
    var coinAlert: Boolean
        get() = prefs.getBoolean("coin_alert", false)
        set(value) = prefs.edit { putBoolean("coin_alert", value) }

    /** 실시간 메모 알림 설정을 한 번에. */
    val noteAlerts get() = NoteAlertSettings(resinAlert, resinThreshold, expeditionAlert, coinAlert)

    /** '원신 켜기'로 열 원신(패키지 이름). 원신이 둘 이상 깔렸을 때만 고른다. */
    var gamePackage: String?
        get() = prefs.getString("game_package", null)
        set(value) = prefs.edit { putString("game_package", value) }

    /** 메인 카드 순서(출석 카드 아래). 모르는 이름은 버리고 빠진 카드는 뒤에 붙인다. */
    var cardOrder: List<String>
        get() {
            val saved = prefs.getString("card_order", null)?.split(",").orEmpty().filter { it in CARDS }.distinct()
            return saved + CARDS.filter { it !in saved }
        }
        set(value) = prefs.edit { putString("card_order", value.joinToString(",")) }

    fun isShown(card: String) = when (card) {
        CARD_NOTES -> showNotes
        CARD_TILES -> showTiles
        CARD_CALENDAR -> showCalendar
        CARD_RERUNS -> showReruns
        else -> true
    }

    fun setShown(card: String, shown: Boolean) = when (card) {
        CARD_NOTES -> showNotes = shown
        CARD_TILES -> showTiles = shown
        CARD_CALENDAR -> showCalendar = shown
        CARD_RERUNS -> showReruns = shown
        else -> Unit
    }

    /** 메인 화면에 보일 것. 출석 카드는 항상 보인다. */
    var showNotes: Boolean
        get() = prefs.getBoolean("show_notes", true)
        set(value) = prefs.edit { putBoolean("show_notes", value) }
    /** 레진 카드를 펼쳐 둘지(파견·주전자·일일 의뢰까지). 처음에는 접혀 있다. */
    var notesExpanded: Boolean
        get() = prefs.getBoolean("notes_expanded", false)
        set(value) = prefs.edit { putBoolean("notes_expanded", value) }
    /** 레진 카드를 펼치면 보일 항목(순서는 NOTE_STATS 그대로). 처음에는 모두. 비우면 펼치지 않는다. */
    var noteStats: List<String>
        get() = prefs.getString("note_stats", null)?.split(",")?.let { saved -> NOTE_STATS.filter { it in saved } } ?: NOTE_STATS
        set(value) = prefs.edit { putString("note_stats", NOTE_STATS.filter { it in value }.joinToString(",")) }
    var showTiles: Boolean
        get() = prefs.getBoolean("show_tiles", true)
        set(value) = prefs.edit { putBoolean("show_tiles", value) }
    var showCalendar: Boolean
        get() = prefs.getBoolean("show_calendar", true)
        set(value) = prefs.edit { putBoolean("show_calendar", value) }
    /** 기다리는 캐릭터의 픽업이 뜨면 알릴지. */
    var rerunAlert: Boolean
        get() = prefs.getBoolean("rerun_alert", true)
        set(value) = prefs.edit { putBoolean("rerun_alert", value) }
    /** 로비 캐릭터 음성 언어: ko·ja·zh·en, 또는 off(음성 없이 대사만, 기본값). 대사 글은 늘 한국어. */
    var voiceLanguage: String
        get() = prefs.getString("voice_language", "off") ?: "off"
        set(value) = prefs.edit { putString("voice_language", value) }
    /** 말풍선 대사 글도 음성 언어로 볼지(기본은 앱 언어). 일본어 음성을 고른 사람이 대사도 일본어로 보고 싶을 때. */
    var quoteFollowsVoice: Boolean
        get() = prefs.getBoolean("quote_follows_voice", false)
        set(value) = prefs.edit { putBoolean("quote_follows_voice", value) }
    /** 최애를 처음 고른 뒤 음성을 켤지 한 번 물어봤는지(아래쪽 설정을 모르고 지나치지 않게). */
    var voiceAsked: Boolean
        get() = prefs.getBoolean("voice_asked", false)
        set(value) = prefs.edit { putBoolean("voice_asked", value) }
    /** 복각표에 4성도 보일지(기본은 5성만). */
    var rerunFours: Boolean
        get() = prefs.getBoolean("rerun_fours", false)
        set(value) = prefs.edit { putBoolean("rerun_fours", value) }
    /** 로그인 전: 새 리딤 코드가 나오면 알림(공개 목록만 본다). 로그인하면 자동 입력으로 바뀐다. */
    var codeAlerts: Boolean
        get() = prefs.getBoolean("code_alerts", true)
        set(value) = prefs.edit { putBoolean("code_alerts", value) }
    var showReruns: Boolean
        get() = prefs.getBoolean("show_reruns", true)
        set(value) = prefs.edit { putBoolean("show_reruns", value) }

    /** 서버 시각 - 폰 시각(ms). 앱을 다시 켜도 서버 기준으로 계산하려고 남겨 둔다. */
    var clockOffset: Long
        get() = prefs.getLong("clock_offset", 0)
        set(value) = prefs.edit { putLong("clock_offset", value) }

    /** 다음 자동 출석 예정 시각(서버 기준 ms). 화면 표시용. */
    var nextRunAt: Long
        get() = prefs.getLong("next_run_at", 0)
        set(value) = prefs.edit { putLong("next_run_at", value) }

    /** 등록한 계정의 HoYoLAB UID, 추가한 순서대로. */
    var accountIds: List<String>
        get() = prefs.getString("account_ids", "")!!.split(",").filter { it.isNotEmpty() }
        private set(value) = prefs.edit { putString("account_ids", value.joinToString(",")) }

    /** 화면에 보이는 계정. */
    var currentId: String?
        get() = prefs.getString("current_account", null)?.takeIf { it in accountIds } ?: accountIds.firstOrNull()
        set(value) = prefs.edit { putString("current_account", value) }

    /** 로그인 정보가 있는 계정들. */
    fun accounts(): List<Store> = accountIds.map { Store(context, it) }.filter { it.cookie != null }

    fun current(): Store? = currentId?.let { Store(context, it) }?.takeIf { it.cookie != null }

    fun account(id: String): Store? = id.takeIf { it in accountIds }?.let { Store(context, it) }

    val hasAccounts get() = accounts().isNotEmpty()

    /** 계정을 추가하거나(처음 보는 UID) 다시 로그인한 쿠키로 갱신한다. 그 계정을 화면에 띄운다. */
    fun saveLogin(id: String, cookie: String): Store {
        if (id !in accountIds) accountIds = accountIds + id
        val store = Store(context, id)
        store.cookie = cookie
        store.loginAt = ServerClock.now()
        currentId = id
        return store
    }

    fun remove(id: String) {
        Store(context, id).wipe()
        accountIds = accountIds - id
        if (prefs.getString("current_account", null) == id) currentId = accountIds.firstOrNull()
    }

    /** 계정 하나만 쓰던 예전 버전의 저장소를 첫 번째 계정으로 옮긴다. */
    private fun migrateSingleAccount() {
        val oldCookie = prefs.getString("cookie", null) ?: return
        val id = LoginActivity.uidOf(oldCookie) ?: "account1"
        val shared = setOf("make_up_alerts", "redeem_enabled", "clock_offset", "next_run_at", "account_ids", "current_account")
        val target = context.getSharedPreferences("hoyo_acc_$id", Context.MODE_PRIVATE)
        target.edit(commit = true) {
            for ((key, value) in prefs.all) {
                if (key in shared) continue
                @Suppress("UNCHECKED_CAST")
                when (value) {
                    is String -> putString(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Set<*> -> putStringSet(key, value as Set<String>)
                }
            }
        }
        prefs.edit(commit = true) {
            for (key in prefs.all.keys) if (key !in shared) remove(key)
            putString("account_ids", id)
            putString("current_account", id)
        }
    }
}

/**
 * 이 앱이 받은 리딤 코드. reward는 위키의 보상 표기('Primogem*60;Mora*10000'), 모르면 null.
 * role은 받은 캐릭터('아시아 서버 · 여행자'). 예전 기록은 null.
 */
data class RedeemedCode(val code: String, val at: Long, val reward: String?, val role: String? = null)
