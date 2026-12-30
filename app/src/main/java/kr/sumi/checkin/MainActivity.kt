package kr.sumi.checkin

import android.Manifest
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import android.view.View
import android.view.Window
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.app.Activity
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.Date

class MainActivity : Activity() {
    // 앱 안에서 고른 언어로(Android 12까지. 13부터는 시스템이 한다).
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    private lateinit var settings: AppSettings
    private lateinit var screen: MainScreen
    private lateinit var editor: MainEditor
    /** 지금 화면에 보이는 계정. 없으면 로그인 전 화면. */
    private val store: Store? get() = settings.current()
    private var busy: String? = null
    /** 진행률을 아는 작업(리딤)이면 0~1. 모르면 null(막대가 왔다 갔다 한다). */
    private var busyProgress: Float? = null
    private var loadingNickname = false
    private var countingRewards = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        drawBehindSystemBars(window)
        setContentView(R.layout.activity_main)
        settings = AppSettings(this)
        screen = MainScreen(findViewById(R.id.root))
        applySystemBarInsets(findViewById(R.id.content))
        applySystemBarInsets(screen.settingsPanel)
        editor = MainEditor(
            screen,
            onOptions = { card, anchor -> openCardOptions(card, anchor) },
            onHide = { settings.setShown(it, false); cardOptionsChanged() },
            onShow = { card, index ->
                // 놓은 자리(보이는 카드 중 index번째)에 끼워 넣는다. 서랍의 다른 카드는 원래 자리를 지킨다.
                val visible = settings.cardOrder.filter { settings.isShown(it) }.toMutableList()
                visible.add((index ?: visible.size).coerceIn(0, visible.size), card)
                settings.setShown(card, true)
                val queue = ArrayDeque(visible)
                settings.cardOrder = settings.cardOrder.map { if (settings.isShown(it)) queue.removeFirst() else it }
                cardOptionsChanged()
                loadNotes()
            },
            onOrder = { visible ->
                // 보이는 카드만 새 순서로, 서랍의 카드는 원래 자리를 지킨다.
                val queue = ArrayDeque(visible)
                settings.cardOrder = settings.cardOrder.map { if (settings.isShown(it)) queue.removeFirst() else it }
                refresh()
            },
        )
        screen.settingsButton.setOnClickListener { showSettings(true) }
        screen.settingsBack.setOnClickListener { if (screen.settingsOnNotifications) showSettingsMain() else showSettings(false) }
        screen.setupBanner.setOnClickListener { showSettings(true) }
        screen.rerunCard.setOnClickListener { startActivity(RerunActivity.intent(this)) }
        screen.faceFor = { ko -> Lobby.cachedFace(this, ko) }
        screen.facePending = { ko -> Lobby.officialArtAllowed(this) && ko !in failedFaces }
        screen.eventsButton.setOnClickListener { startActivity(EventsActivity.intent(this)) }
        screen.tileHistory.setOnClickListener {
            store?.let { startActivity(RewardHistoryActivity.intent(this, it.accountId)) }
        }
        screen.tileRedeem.setOnClickListener {
            when {
                !settings.redeemEnabled -> showSettings(true)
                store?.redeemRole == null -> chooseRedeemRole()
                else -> redeemNow()
            }
        }

        screen.onAccountChip = { id ->
            if (id == null) {
                startActivity(LoginActivity.loginIntent(this))
            } else {
                settings.currentId = id
                refresh()
            }
        }
        screen.primaryButton.setOnClickListener {
            if (store == null) startActivity(LoginActivity.loginIntent(this)) else checkInNow()
        }
        screen.codesLogin.setOnClickListener { startActivity(LoginActivity.loginIntent(this)) }
        screen.codesAlert.setOnCheckedChangeListener { _, on ->
            if (on == settings.codeAlerts) return@setOnCheckedChangeListener
            settings.codeAlerts = on
            PublicCodes.schedule(this)
            if (on && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            }
            Toast.makeText(this, getString(if (on) R.string.main_code_alerts_on else R.string.main_code_alerts_off), Toast.LENGTH_SHORT).show()
        }
        screen.onCodeOpen = { code ->
            PublicCodes.markOpened(this, code)
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PublicCodes.giftUrl(code))))
            } catch (e: android.content.ActivityNotFoundException) {
                Toast.makeText(this, PublicCodes.giftUrl(code), Toast.LENGTH_LONG).show()
            }
            refresh()
        }
        screen.onCodesMore = { codesExpanded = true; refresh() }
        screen.onCodeCopy = { code ->
            getSystemService(android.content.ClipboardManager::class.java)
                .setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.main_redeem_code), code))
            Toast.makeText(this, getString(R.string.main_copied, code), Toast.LENGTH_SHORT).show()
        }
        screen.makeUpButton.setOnClickListener { makeUpNow() }
        screen.makeUpCard.setOnClickListener { explainMakeUp() }
        screen.settingsActions = object : SettingsView.Actions {
            override fun onExactAlarm() = openExactAlarmSettings()
            override fun onBattery() = requestBatteryExemption()
            override fun onHibernation() = openHibernationSettings()
            override fun onAccount() = accountMenu()
            override fun onLogin() { startActivity(LoginActivity.loginIntent(this@MainActivity)) }
            override fun onNotifications() = showNotificationsPage()
            override fun onDecorate() { startActivity(LobbyStyleActivity.intent(this@MainActivity)) }
            override fun onMainDisplay() { showSettings(false); setEditing(true) }
            override fun onLanguage() = openLanguageSettings()
            override fun onGameApp() = chooseGameApp()
            override fun onAbout() { AppDialog(this@MainActivity).setTitle(getString(R.string.main_how_it_works)).setMessage(getString(R.string.main_about_timing)).setPositiveButton(getString(R.string.main_ok)).show() }
            override fun onPrivacy() = openWeb(PRIVACY_URL)
            override fun onSource() = openWeb(SOURCE_URL)
        }
        screen.notesCard.setOnClickListener {
            if (store?.noteProblem == Notes.NOTES_OFF) return@setOnClickListener askEnableNotes()
            // 못 받았으면 다시 받고, 받았으면 펼치거나 접는다(펼칠 때 오래된 값이면 새로 받는다).
            if (store?.note == null) loadNotes(force = true) else if (settings.noteStats.isNotEmpty()) {
                settings.notesExpanded = !settings.notesExpanded
                refresh()
                if (settings.notesExpanded) loadNotes()
            }
        }
        screen.notesPlay.setOnClickListener { Game.launchIntent(this)?.let { startActivity(it) } }
        screen.decorateButton.setOnClickListener { settings.lobbyIntroDone = true; startActivity(LobbyStyleActivity.intent(this)) }
        screen.lobbyIntro.setOnClickListener { settings.lobbyIntroDone = true; startActivity(LobbyStyleActivity.intent(this)) }
        screen.lobbyIntroClose.setOnClickListener { settings.lobbyIntroDone = true; refresh() }
        screen.editButton.setOnClickListener { setEditing(true) }
        screen.editDone.setOnClickListener { setEditing(false) }

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        // 앱 업데이트 등으로 예약이 사라졌어도 다시 건다. 이미 있으면 그대로 둔다.
        if (settings.hasAccounts) CheckIn.schedule(this) else PublicCodes.schedule(this)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // 앱을 켤 때마다(홈·최근 앱에서 돌아올 때도) 새로 인사한다(음성을 켰으면 들려준다).
        // 앱 안의 다른 화면(복각표·꾸미기 등)을 보고 돌아온 것이면 지금 대사를 그대로 둔다.
        if (!openedOwnScreen) lobbyLineKey = null
        openedOwnScreen = false
        // 설정 화면에서 정확한 알람을 허용하고 돌아왔을 수 있으니 알람을 다시 건다.
        if (settings.hasAccounts) DailyAlarm.schedule(this)
        refresh()
        checkInIfNewLogin()
        loadNicknamesIfMissing()
        loadCalendarIfStale()
        loadNotes()
        loadRerunsIfStale()
        loadNamesIfStale()
        loadEventsIfStale()
        loadCodesIfStale()
        loadLobbyIfStale()
        loadPickupFaces()
    }

    private var loadingFaces = false

    /** 메인 복각표 카드의 픽업 캐릭터 얼굴 그림을 받아 둔다(없을 때만). */
    /** 받아 오지 못한 픽업 얼굴(원소 아이콘으로 둔다). */
    private val failedFaces = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun loadPickupFaces() {
        val chars = rerunCard()?.chars?.map { it.first }.orEmpty()
        val missing = chars.filter { Lobby.cachedFace(this, it) == null }
        if (loadingFaces || missing.isEmpty() || !Lobby.officialArtAllowed(this)) return
        loadingFaces = true
        Thread {
            for (ko in missing) if (Lobby.face(this, ko) == null) failedFaces += ko
            runOnUiThread { loadingFaces = false; refresh() }
        }.start()
    }

    private var loadingCodes = false
    private var codesExpanded = false

    /** 로그인 전에만: 지금 쓸 수 있는 리딤 코드를 6시간에 한 번 받아 온다(공개 목록, 로그인 정보 없음). */
    private fun loadCodesIfStale() {
        if (store != null || loadingCodes || PublicCodes.isFresh(this)) return
        loadingCodes = true
        Thread {
            val ok = try { PublicCodes.refresh(this); true } catch (e: IOException) { false }
            runOnUiThread {
                loadingCodes = false
                if (ok) refresh()
            }
        }.start()
    }

    private var loadingEvents = false

    /** 호요랩 이벤트 목록을 6시간에 한 번 조용히 받아 온다(새 이벤트가 있으면 아이콘에 점). */
    private fun loadEventsIfStale() {
        if (loadingEvents || Events.isFresh(this)) return
        loadingEvents = true
        Thread {
            val changed = try { Events.refresh(this) } catch (e: IOException) { false }
            runOnUiThread {
                loadingEvents = false
                if (changed) refresh()
            }
        }.start()
    }

    private var loadingReruns = false

    private var loadingNames = false

    /** 앱 언어가 한국어가 아니면 캐릭터 이름(위키 목록)을 일주일에 한 번 받아 둔다. 복각표·최애를 보일 때만. */
    private fun loadNamesIfStale() {
        if (loadingNames || !Lobby.localNamesStale(this)) return
        if (!settings.showReruns && Reruns.watched(this).isEmpty() && settings.favorite == null) return
        loadingNames = true
        Thread {
            Lobby.refreshLocalNames(this)
            runOnUiThread { loadingNames = false; refresh() }
        }.start()
    }

    /** 복각표 자료를 하루 한 번 조용히 받아 온다(작은 파일, 바뀌지 않았으면 받지 않는다). */
    private fun loadRerunsIfStale() {
        if ((!settings.showReruns && Reruns.watched(this).isEmpty()) || loadingReruns || Reruns.isFresh(this)) return
        loadingReruns = true
        Thread {
            val changed = try { Reruns.refresh(this) } catch (e: IOException) { false }
            Reruns.checkWatch(this)
            runOnUiThread {
                loadingReruns = false
                if (changed) refresh()
            }
        }.start()
    }

    /**
     * 로그인 전 리딤 코드 줄: 최근 3일 안에 올라왔으면 NEW, 만료일이 있으면 'M월 D일까지'(이틀 안이면 강조).
     * 오래된 코드, 다른 사이트에만 있는 확인 안 된 코드 순으로 맨 아래에 둔다.
     */
    private fun codeRows(codes: List<PublicCode>, opened: Set<String>, today: java.time.LocalDate) =
        codes.sortedBy { if (it.unverified) 2 else if (it.old) 1 else 0 }.map { c ->
        CodeRowUi(
            code = c.code,
            reward = PublicCodes.rewardText(c.reward),
            server = c.server,
            isNew = c.discovered?.let { !it.isBefore(today.minusDays(3)) } == true,
            until = c.expiry?.let {
                if (it == today) getString(R.string.main_until_today)
                else getString(R.string.main_until_date, it.monthValue, it.dayOfMonth, monthName(it.monthValue))
            }
                ?: getString(R.string.main_code_unverified).takeIf { c.unverified }
                ?: getString(R.string.main_code_old).takeIf { c.old },
            soon = c.expiry?.let { !it.isAfter(today.plusDays(2)) } == true,
            live = c.official,
            opened = c.code in opened,
        )
    }

    /** 복각표 카드: 지금 픽업(없으면 다음 픽업) 캐릭터와 기간, 그리고 가장 오래 기다린 캐릭터. */
    private fun rerunCard(): RerunCardUi? = Reruns.cached(this)?.card(ServerClock.today(), settings.rerunFours)

    /**
     * 방금 로그인한 계정은 출석 상태를 아직 모른다(0일로 보인다). 예약 작업은 시스템이 늦게 돌릴 수 있어서,
     * 화면에 돌아오면 바로 한 번 출석해 상태를 가져온다. 이미 출석했으면 서버가 그렇다고 알려 줄 뿐이다.
     */
    private fun checkInIfNewLogin() {
        val store = store ?: return
        if (busy == null && !store.signedToday && store.lastRunAt < store.loginAt) checkInNow()
    }

    /** 이 화면에서 다른 화면을 열었는지. 돌아왔을 때 새로 인사할지 정한다. */
    private var openedOwnScreen = false

    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        openedOwnScreen = true
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onPause() {
        super.onPause()
        voiceRequest++ // 받는 중이던 음성은 앱을 떠난 뒤에 재생하지 않는다
        voicePlayer?.release()
        voicePlayer = null
        lobby?.voicePlaying(false, ended = false)
        // 계정을 바꿨거나 메모를 새로 받았을 수 있으니 홈 화면 위젯도 맞춘다.
        AppWidgets.updateAll(this)
    }

    private var closePanel: Any? = null

    /** 설정은 같은 화면 위에 연다. 열려 있으면 뒤로 가기로 닫는다. */
    private fun showSettings(show: Boolean) {
        if (screen.settingsOnNotifications) showSettingsMain()
        screen.settingsPanel.visibility = if (show) View.VISIBLE else View.GONE
        if (show) screen.settingsPanel.findViewById<View>(R.id.settingsScroll).scrollTo(0, 0)
        updateBackCallback()
    }

    private var editing = false

    /** 메인 화면을 그 자리에서 편집한다. 뒤로 가기나 '완료'로 끝낸다. */
    private fun setEditing(on: Boolean) {
        editing = on
        refresh()
        if (on) screen.root.findViewById<View>(R.id.scroll).scrollTo(0, 0)
        updateBackCallback()
    }

    /** 위에 열린 것부터 닫는다. 닫을 게 있었으면 true. */
    private fun closeTopPanel(): Boolean = when {
        screen.settingsPanel.visibility == View.VISIBLE -> { if (screen.settingsOnNotifications) showSettingsMain() else showSettings(false); true }
        lobbyMenus.isNotEmpty() -> { closeLobbyMenu(); true }
        editing -> { setEditing(false); true }
        // 로비에서 '카드'로 카드 화면을 보던 중이면 로비로 돌아간다.
        lobbyHidden && lobbyEnabled() -> { lobbyHidden = false; refresh(); updateBackCallback(); true }
        else -> false
    }

    private fun updateBackCallback() {
        if (Build.VERSION.SDK_INT >= 33) setPanelBackCallback(
            editing || screen.settingsPanel.visibility == View.VISIBLE || lobbyMenus.isNotEmpty() || (lobbyHidden && lobbyEnabled())
        )
    }

    @TargetApi(33)
    private fun setPanelBackCallback(on: Boolean) {
        val current = closePanel as android.window.OnBackInvokedCallback?
        if (on && current == null) {
            val callback = android.window.OnBackInvokedCallback { closeTopPanel() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            closePanel = callback
        } else if (!on && current != null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(current)
            closePanel = null
        }
    }

    /** Android 12 이하용. 13 이상은 OnBackInvokedCallback이 처리한다(매니페스트에서 켜 둠). */
    @SuppressLint("GestureBackNavigation")
    @Deprecated("Android 13 미만용")
    override fun onBackPressed() {
        if (!closeTopPanel()) super.onBackPressed()
    }

    private var loadingCalendar = false
    /** 출석·보충을 했으면 달력(받은 칸, 놓친 날)을 다시 받아 온다. */
    @Volatile private var calendarDirty = false

    /** 지금 계정의 출석 보상 달력을 하루 한 번 조용히 받아 온다(화면을 막지 않는다). */
    private fun loadCalendarIfStale(force: Boolean = false) {
        val store = store ?: return
        if (loadingCalendar || (!force && CheckInCalendar.isFresh(store))) return
        loadingCalendar = true
        Thread {
            try {
                CheckInCalendar.refresh(store)
            } catch (e: Exception) {
            }
            runOnUiThread {
                loadingCalendar = false
                refresh()
                // 열려 있는 출석 메뉴도 새 달력(받은 칸·아이템 그림)으로 다시 그린다.
                val checkInTitle = getString(R.string.main_card_check_in)
                lobbyMenus.filterIsInstance<LobbyMenu>().filter { it.title == checkInTitle }.forEach { it.rebuild?.invoke() }
            }
        }.start()
    }

    private var loadingNotes = false

    /** 실시간 메모를 조용히 받아 온다. 5분 안에 받은 값이 있으면 그대로 쓴다. 받은 뒤 다음 알림 시각을 다시 건다. */
    private fun loadNotes(force: Boolean = false) {
        val store = store ?: return
        // 메인에 안 보이고 알림도 다 꺼져 있으면 받을 필요가 없다.
        if (!settings.showNotes && !Notes.enabled(settings)) return
        val note = store.note
        if (loadingNotes || (!force && note != null && ServerClock.now() - note.at < 5 * 60_000)) return
        loadingNotes = true
        refresh()
        Thread {
            try {
                Notes.refresh(this, store)
            } catch (e: Exception) {
                store.noteProblem = getString(R.string.main_notes_network)
            }
            Notes.schedule(this)
            runOnUiThread {
                loadingNotes = false
                refresh()
            }
        }.start()
    }

    /** 실시간 메모가 꺼져 있을 때: 앱이 몰래 켜지 않고, 무엇이 바뀌는지 알린 뒤 동의하면 켠다. */
    private fun askEnableNotes() {
        val store = store ?: return
        AppDialog(this)
            .setTitle(getString(R.string.main_notes_enable_title))
            .setMessage(getString(R.string.main_notes_enable_msg))
            .setNegativeButton(getString(R.string.main_later))
            .setPositiveButton(getString(R.string.main_notes_enable_ok)) {
                Thread {
                    val ok = try { Notes.enableNotes(store) } catch (e: IOException) { null }
                    runOnUiThread {
                        when (ok) {
                            true -> loadNotes(force = true)
                            false -> Toast.makeText(this, getString(R.string.main_notes_enable_failed), Toast.LENGTH_LONG).show()
                            null -> Toast.makeText(this, getString(R.string.main_notes_enable_network), Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
            .show()
    }

    /** 레진 알림을 켜고 끄거나 기준을 바꾸면 다음 알림 시각을 다시 건다. 처음 켰으면 메모를 받아 온다. */
    private fun notesSettingsChanged() {
        Notes.schedule(this)
        refresh()
        if (store?.note == null) loadNotes(force = true)
    }

    /** 원신이 둘 이상 깔렸을 때 '원신 켜기'로 열 쪽을 고른다. */
    private fun chooseGameApp() {
        val apps = Game.installed(this)
        AppDialog(this)
            .setTitle(getString(R.string.main_game_app_title))
            .setSingleChoiceItems(apps.map { it.label }.toTypedArray(), apps.indexOf(Game.chosen(this))) { dialog, which ->
                settings.gamePackage = apps[which].packageName
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton(getString(R.string.main_cancel))
            .show()
    }

    /** 카드 옵션을 바꾼 뒤: 알림 시각을 다시 걸고, 메인과 (열려 있으면) 편집 화면을 다시 그린다. */
    private fun cardOptionsChanged() {
        Notes.schedule(this)
        refresh()
    }

    /** 편집 중에 카드(또는 '⚙ 옵션')를 누르면 그 카드 바로 위에 말풍선으로 옵션을 띄운다. 바꾸면 바로 저장된다. */
    private fun openCardOptions(card: String, anchor: View) {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var popup: android.widget.PopupWindow? = null

        fun label(text: String, top: Int = 0) = body.addView(TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(getColor(R.color.ink_muted))
            setPadding(0, dp(top), 0, dp(6))
        })

        fun toggle(text: String, on: Boolean, set: (Boolean) -> Unit) {
            val switch = StarSwitch(this).apply {
                isChecked = on
                setOnCheckedChangeListener { _, checked -> set(checked); cardOptionsChanged() }
            }
            body.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = dp(52)
                setOnClickListener { switch.toggle() }
                addView(TextView(this@MainActivity).apply {
                    this.text = text
                    textSize = 15f
                    setTextColor(getColor(R.color.ink))
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(switch)
            })
        }

        /** 레진 알림 기준: 끄기 · 120 · 160 · 180 · 가득을 같은 폭의 버튼으로. 고른 것만 진하게. */
        fun resinChoice() {
            val options = listOf(-1 to getString(R.string.main_off), 120 to "120", 160 to "160", 180 to "180", 0 to getString(R.string.main_full))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun paint() {
                val current = if (!settings.resinAlert) -1 else settings.resinThreshold
                for (i in 0 until row.childCount) {
                    val picked = options[i].first == current
                    (row.getChildAt(i) as TextView).apply {
                        background = android.graphics.drawable.GradientDrawable().apply {
                            cornerRadius = dp(12).toFloat()
                            setColor(getColor(if (picked) R.color.action else R.color.item_tile))
                        }
                        setTextColor(getColor(if (picked) R.color.on_action else R.color.ink))
                        isSelected = picked
                    }
                }
            }
            options.forEachIndexed { i, (value, text) ->
                row.addView(TextView(this).apply {
                    this.text = text
                    textSize = 14f
                    gravity = android.view.Gravity.CENTER
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    contentDescription = if (value == -1) getString(R.string.main_resin_alert_off) else if (value == 0) getString(R.string.main_resin_alert_full) else getString(R.string.main_resin_alert_at, value)
                    setOnClickListener {
                        if (value == -1) settings.resinAlert = false else {
                            settings.resinAlert = true
                            settings.resinThreshold = value
                        }
                        paint()
                        cardOptionsChanged()
                    }
                }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (i > 0) marginStart = dp(6) })
            }
            paint()
            body.addView(row)
        }

        val title = when (card) {
            MainEditor.CARD_CHECK_IN -> {
                toggle(getString(R.string.main_opt_notify_check_in), settings.notifyCheckIn) { settings.notifyCheckIn = it }
                toggle(getString(R.string.main_opt_make_up), settings.makeUpAlerts) { settings.makeUpAlerts = it }
                // 모든 알림에 걸리는 설정이라, 항상 보이는 출석 카드에 둔다.
                toggle(getString(R.string.main_opt_quiet), settings.quietNight) { settings.quietNight = it }
                getString(R.string.main_card_check_in)
            }
            CARD_NOTES -> {
                label(getString(R.string.main_opt_resin_label))
                resinChoice()
                label("", top = 8)
                toggle(getString(R.string.main_opt_expedition), settings.expeditionAlert) { settings.expeditionAlert = it }
                toggle(getString(R.string.main_opt_coin), settings.coinAlert) { settings.coinAlert = it }
                label(getString(R.string.main_opt_expand_label), top = 12)
                for ((key, text) in listOf(
                    NOTE_EXPEDITIONS to getString(R.string.main_expeditions),
                    NOTE_COIN to getString(R.string.main_coin),
                    NOTE_COMMISSIONS to getString(R.string.main_commissions),
                )) {
                    toggle(text, key in settings.noteStats) { on ->
                        settings.noteStats = if (on) settings.noteStats + key else settings.noteStats - key
                    }
                }
                getString(R.string.main_card_notes)
            }
            CARD_TILES -> {
                body.addView(TextView(this).apply {
                    text = getString(R.string.main_enter_code_link)
                    textSize = 15f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(getColor(R.color.accent))
                    minHeight = dp(48)
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setOnClickListener { popup?.dismiss(); enterCode() }
                })
                toggle(getString(R.string.main_opt_auto_redeem), settings.redeemEnabled) { settings.redeemEnabled = it }
                toggle(getString(R.string.main_opt_notify_redeem), settings.notifyRedeem) { settings.notifyRedeem = it }
                body.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    minimumHeight = dp(52)
                    setOnClickListener { popup?.dismiss(); chooseRedeemRole() }
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        addView(TextView(this@MainActivity).apply {
                            text = getString(R.string.main_redeem_role)
                            textSize = 15f
                            setTextColor(getColor(R.color.ink))
                        })
                        addView(TextView(this@MainActivity).apply {
                            text = store?.redeemRole?.shortLabel() ?: getString(R.string.main_tap_to_pick)
                            textSize = 12f
                            setTextColor(getColor(if (store?.redeemRole == null) R.color.accent else R.color.ink_muted))
                        })
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(android.widget.ImageView(this@MainActivity).apply { setImageResource(R.drawable.ic_chevron) },
                        LinearLayout.LayoutParams(dp(20), dp(20)))
                })
                getString(R.string.main_opt_tiles_title)
            }
            CARD_RERUNS -> {
                label(getString(R.string.main_opt_reruns_info))
                getString(R.string.main_card_reruns)
            }
            else -> {
                label(getString(R.string.main_opt_calendar_info))
                getString(R.string.main_opt_calendar_title)
            }
        }
        if (card != MainEditor.CARD_CHECK_IN) body.addView(TextView(this).apply {
            text = getString(R.string.main_put_in_drawer)
            textSize = 14f
            setTextColor(getColor(R.color.warn))
            gravity = android.view.Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            setOnClickListener {
                popup?.dismiss()
                settings.setShown(card, false)
                cardOptionsChanged()
            }
        })
        popup = Popover.show(anchor, title, body)
    }

    /** 닉네임을 아직 모르는 계정이 있으면 조용히 불러온다(화면을 막지 않는다). */
    private fun loadNicknamesIfMissing() {
        val missing = settings.accounts().filter { it.accountRole == null }
        if (missing.isEmpty() || loadingNickname) return
        loadingNickname = true
        Thread {
            for (account in missing) {
                try {
                    Redeem.refreshAccount(account)
                } catch (e: Exception) {
                }
            }
            runOnUiThread {
                loadingNickname = false
                refresh()
            }
        }.start()
    }

    /** 알림을 눌러 들어왔으면 그 계정을 띄우고, 보충 출석 알림이면 바로 보충한다. */
    private fun handleIntent(intent: Intent?) {
        intent?.getStringExtra(EXTRA_ACCOUNT)?.let {
            settings.currentId = it
            intent.removeExtra(EXTRA_ACCOUNT)
        }
        if (intent?.getBooleanExtra(EXTRA_MAKE_UP, false) == true) {
            intent.removeExtra(EXTRA_MAKE_UP)
            makeUpNow()
        }
    }

    private fun refresh() {
        val store = store
        val today = Store.checkInDay()
        val signedToday = store?.signedToday == true
        // 지난달 기록이면 이번 달 누적은 0부터 다시 센다.
        val sameMonth = store?.signedDay?.startsWith(today.toString().substring(0, 7)) == true
        val state = MainUiState(
                loggedIn = store != null,
                accounts = settings.accounts().map { AccountChip(it.accountId, it.displayName, it.signedToday) },
                currentId = store?.accountId,
                uid = store?.accountId,
                nickname = store?.accountRole?.nickname,
                server = store?.accountRole?.serverName,
                signedToday = signedToday,
                totalDays = if (sameMonth) store?.signedTotal ?: 0 else 0,
                month = today.monthValue,
                reward = if (signedToday) store?.lastReward else null,
                makeUpToday = store?.takeIf { it.makeUpDoneDay == Store.checkInDay().toString() }?.let { MakeUp.todaySummary(it.makeUpRewards) },
                lastChecked = store?.lastRunAt?.takeIf { it > 0 }
                    ?.let { DateFormat.format(getString(R.string.main_fmt_date_time), Date(it)).toString() },
                loginExpiry = store?.loginExpiresAt?.let { DateFormat.format(getString(R.string.main_fmt_date_long), Date(it)).toString() },
                nextRun = settings.nextRunAt.takeIf { store != null && it > 0 }?.let { describeNextRun(it) },
                needsExactAlarm = !DailyAlarm.canRunExactly(this),
                needsBatteryExemption = !getSystemService(PowerManager::class.java)
                    .isIgnoringBatteryOptimizations(packageName),
                needsHibernationExemption = Build.VERSION.SDK_INT >= 30 && !packageManager.isAutoRevokeWhitelisted,
                note = store?.lastProblem?.takeIf { !signedToday && store.lastProblemDay == today.toString() },
                makeUpMissed = store?.makeUpMissed?.takeIf { store.makeUpDay == today.toString() },
                notificationsSummary = notificationsSummary(),
                redeemEnabled = settings.redeemEnabled,
                redeemRole = store?.redeemRole?.label(),
                redeemSummary = store?.lastRedeemSummary?.let { summary ->
                    val at = DateFormat.format(getString(R.string.main_fmt_date_time), Date(store.lastRedeemAt))
                    "$at · $summary"
                },
                redeemShort = store?.lastRedeemSummary?.substringBefore(":")?.trim(),
                redeemNew = store?.lastRedeemNew?.coerceAtLeast(0) ?: 0,
                monthPrimos = store?.let { monthPrimos(it) },
                redeemWhen = store?.lastRedeemSummary?.let { DateFormat.format(getString(R.string.main_fmt_date_time), Date(store.lastRedeemAt)).toString() },
                busy = busy,
                busyProgress = busyProgress,
                historyUnseen = store?.historyUnseen ?: 0,
                calendar = store?.takeIf { it.calendarDay?.take(7) == today.toString().take(7) }?.calendarAwards.orEmpty(),
                calendarMissed = store?.calendarMissed ?: 0,
                // 남은 날(오늘 아직 출석 전이면 오늘 포함)만큼 더 받을 수 있다.
                calendarReachable = (store?.signedTotal ?: 0) + today.lengthOfMonth() - today.dayOfMonth + (if (signedToday) 0 else 1),
                notes = store?.note?.let { Notes.ui(it) },
                notesProblem = store?.noteProblem,
                notesLoading = loadingNotes && store?.note == null,
                resinAlert = settings.resinAlert,
                resinThreshold = settings.resinThreshold,
                showNotes = settings.showNotes,
                notesExpanded = settings.notesExpanded,
                noteStats = settings.noteStats,
                gameInstalled = Game.launchIntent(this) != null,
                gameApp = Game.chosen(this)?.label,
                gameAppCount = Game.installed(this).size,
                showTiles = settings.showTiles,
                showCalendar = settings.showCalendar,
                showReruns = settings.showReruns,
                reruns = rerunCard(),
                publicCodes = if (store != null) emptyList() else codeRows(PublicCodes.cached(this), PublicCodes.opened(this), ServerClock.today()),
                codesExpanded = codesExpanded,
                codeAlerts = settings.codeAlerts,
                eventsUnseen = Events.unseen(this),
                cardOrder = settings.cardOrder,
                editing = editing,
                lobbyIntro = lobbyIntroDue(),
                notifyOn = listOf(settings.notifyCheckIn, settings.makeUpAlerts, settings.notifyRedeem, settings.resinAlert, settings.expeditionAlert, settings.coinAlert).count { it },
                quietNight = settings.quietNight,
                homeStyleLabel = if (settings.homeStyle == Lobby.STYLE_LOBBY && settings.favorite != null)
                    getString(R.string.main_tile_home_lobby, CharNames.of(settings.favorite!!.name)) else getString(R.string.lobby_style_card),
                language = AppLocale.label(this, AppLocale.chosen(this)),
                appVersion = appVersion,
                cardCount = settings.cardOrder.count { settings.isShown(it) },
            )
        screen.render(state)
        renderLobby(state)
        editor.show(editing, settings.cardOrder.filter { !settings.isShown(it) })
        store?.let { countUnseenRewards(it) }
        offerLobbyOnce()
    }

    private var lobbyOfferShown = false

    /**
     * 처음 로그인하고 첫 출석이 끝나면 한 번: 로비형 홈을 써 볼지 묻는다(모르고 지나치지 않게).
     * 그림·대사를 받는 기능이라 고른 사람만 받는다. 어느 쪽을 눌러도 다시 묻지 않고, 나중에는 꾸미기에서 바꾼다.
     * 출석 중이거나 다른 창(알림 권한 요청 등)이 떠 있으면 다음 기회에.
     */
    private fun offerLobbyOnce() {
        val store = store ?: return
        if (lobbyOfferShown || settings.lobbyIntroDone || settings.homeStyle == Lobby.STYLE_LOBBY) return
        if (!store.signedToday || busy != null || editing || !hasWindowFocus() || isFinishing) return
        if (!Lobby.officialArtAllowed(this)) return
        lobbyOfferShown = true
        settings.lobbyIntroDone = true
        AppDialog(this)
            .setTitle(getString(R.string.main_lobby_offer_title))
            .setMessage(getString(R.string.main_lobby_offer_body))
            .setPositiveButton(getString(R.string.main_lobby_offer_yes)) { startActivity(LobbyStyleActivity.intent(this)) }
            .setNegativeButton(getString(R.string.main_lobby_offer_no)) { refresh() }
            .show()
    }

    /** 새 보상 수를 조용히 센다. 첫 페이지 한 번만 받고, 같은 계정은 10분에 한 번까지. */
    private fun countUnseenRewards(store: Store) {
        if (ServerClock.now() - store.historyCountedAt < 10 * 60_000 || countingRewards) return
        countingRewards = true
        Thread {
            try {
                RewardHistory.countUnseen(store)
            } catch (e: Exception) {
            }
            runOnUiThread {
                countingRewards = false
                if (settings.currentId == store.accountId) refresh()
            }
        }.start()
    }

    /** 고른 계정의 로그인이 아직 유효한지 호요랩에 물어보고 알려 준다. 풀렸으면 다시 로그인하게 한다. */
    private fun checkLogin() {
        val store = store ?: return
        val cookie = store.cookie ?: return
        loadWithDialog(getString(R.string.main_checking_login), { CheckInClient(cookie).isLoggedIn() }) { valid ->
            val who = store.accountRole?.let { "${it.nickname} (${it.serverName})\n" } ?: ""
            AppDialog(this)
                .setTitle(getString(if (valid) R.string.main_login_valid_title else R.string.main_login_expired_title))
                .setMessage(getString(if (valid) R.string.main_login_valid_msg else R.string.main_login_expired_msg, who, store.accountId))
                .setPositiveButton(getString(if (valid) R.string.main_ok else R.string.main_login_again)) {
                    if (!valid) startActivity(LoginActivity.loginIntent(this))
                }
                .apply {
                    if (valid) {
                        setNeutralButton(getString(R.string.main_login_again)) { startActivity(LoginActivity.loginIntent(this@MainActivity)) }
                        setNegativeButton(getString(R.string.main_check_in_page)) {
                            startActivity(LoginActivity.checkInPageIntent(this@MainActivity, store.accountId))
                        }
                    }
                }
                .show()
        }
    }

    /**
     * 금방 끝나는 확인(로그인 확인, 캐릭터 불러오기)은 메인의 진행 표시(출석·리딤용)를 쓰지 않고 작은 창으로 기다린다.
     * 기다리다 창을 닫으면 결과를 버린다. 네트워크 오류는 토스트로 알린다.
     */
    private fun <T> loadWithDialog(label: String, work: () -> T, then: (T) -> Unit) {
        var cancelled = false
        val waiting = AppDialog(this).setMessage(label).setOnCancelListener { cancelled = true }.setNegativeButton(getString(R.string.main_cancel)) { cancelled = true }.show()
        Thread {
            val result = try {
                Result.success(work())
            } catch (e: IOException) {
                Result.failure(e)
            }
            runOnUiThread {
                if (cancelled || isFinishing || isDestroyed) return@runOnUiThread
                waiting.dismiss()
                result.fold(then) { Toast.makeText(this, getString(R.string.main_network_error, it.message), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    /**
     * 다음 자동 출석 시각을 사람이 읽는 문장으로. 서버 기준 시각을 폰 시간대로 보여 준다.
     * 폰 시계가 틀려도 실제 시각으로 보이도록 폰 시계 대신 서버 시각과의 차이로 '오늘/내일'을 정한다.
     */
    private fun describeNextRun(serverMs: Long): String {
        val zone = ZoneId.systemDefault()
        val at = Instant.ofEpochMilli(serverMs).atZone(zone)
        val today = Instant.ofEpochMilli(ServerClock.now()).atZone(zone).toLocalDate()
        val day = when (at.toLocalDate()) {
            today -> getString(R.string.main_today_cap)
            today.plusDays(1) -> getString(R.string.main_tomorrow)
            else -> getString(R.string.main_month_day, at.monthValue, at.dayOfMonth, monthName(at.monthValue))
        }
        return "%s %02d:%02d".format(day, at.hour, at.minute)
    }

    private fun openWeb(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, url, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * '사용하지 않는 앱 일시중지'를 끄는 화면(앱 정보). 안드로이드 버전·제조사에 따라 '사용하지 않는 앱 권한 삭제'로도 불린다.
     * 이 앱은 사용자가 거의 열지 않으므로 꺼 두어야 계속 돈다.
     */
    private fun openHibernationSettings() {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            startActivity(Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, Uri.fromParts("package", packageName, null)))
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < 31) return
        startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
    }

    @SuppressLint("BatteryLife") // 정해진 시각에 출석하는 것이 이 앱의 핵심 기능이라 예외를 요청한다.
    private fun requestBatteryExemption() {
        val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        try {
            startActivity(request)
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    /** 이 계정의 서버별 캐릭터를 불러와 리딤 보상을 받을 캐릭터를 고르게 한다. */
    private fun chooseRedeemRole() {
        val store = store ?: return
        val cookie = store.cookie ?: return
        loadWithDialog(getString(R.string.main_loading_roles), { Redeem.roles(CheckInClient(cookie)) }) { showRoleChoice(store, it) }
    }

    private fun showRoleChoice(store: Store, roles: List<GameRole>) {
        if (roles.isEmpty()) {
            AppDialog(this)
                .setTitle(getString(R.string.main_no_roles_title))
                .setMessage(getString(R.string.main_no_roles_msg))
                .setPositiveButton(getString(R.string.main_ok))
                .show()
            return
        }
        val current = roles.indexOfFirst { it.uid == store.redeemRole?.uid }
        AppDialog(this)
            .setTitle(getString(R.string.main_redeem_role))
            .setSingleChoiceItems(roles.map { it.label() }.toTypedArray(), current) { dialog, which ->
                store.redeemRoles = listOf(roles[which])
                store.accountRole = roles[which]
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton(getString(R.string.main_cancel))
            .show()
    }

    private fun redeemNow() {
        val store = store ?: return
        // 로그인 직후 등에 예약 실행이 이미 돌고 있으면, 끝날 때까지 막혀 멈춘 것처럼 보이지 않게 그 진행을 보여 준다.
        if (Redeem.running != null) return watchRedeem(store)
        runInBackground(getString(R.string.main_finding_codes)) { redeemFor(store) }
    }

    /** 백그라운드에서 도는 리딤의 진행을 0.5초마다 옮겨 보여 주고, 끝나면 결과 요약을 띄운다. */
    private fun watchRedeem(store: Store) {
        if (busy != null) return
        val root = screen.root
        val tick = object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                val now = Redeem.running
                if (now != null) {
                    // 바뀐 게 있을 때만 다시 그린다(코드 사이 6초 동안은 그대로다).
                    if (busy != now.first || busyProgress != now.second) {
                        busy = now.first
                        busyProgress = now.second
                        refresh()
                    }
                    root.postDelayed(this, 500)
                    return
                }
                busy = null
                busyProgress = null
                refresh()
                AppDialog(this@MainActivity)
                    .setTitle(getString(R.string.main_card_tiles))
                    .setMessage(store.lastRedeemSummary ?: getString(R.string.main_check_done))
                    .setPositiveButton(getString(R.string.main_ok))
                    .show()
            }
        }
        tick.run()
    }

    private fun redeemFor(store: Store): String? {
        val report = Redeem.run(store) { step, done ->
            runOnUiThread {
                // 끝난 뒤 늦게 도착한 진행 소식은 버린다.
                if (busy != null) { busy = step; busyProgress = done; refresh() }
            }
        }
        runOnUiThread {
            AppDialog(this)
                .setTitle(
                    if (report.redeemed.isNotEmpty()) resources.getQuantityString(R.plurals.main_redeemed_title, report.redeemed.size, report.redeemed.size)
                    else getString(R.string.main_card_tiles)
                )
                .setMessage(Redeem.details(report))
                .setPositiveButton(getString(R.string.main_ok))
                .setNeutralButton(getString(R.string.main_enter_code)) { enterCode() }
                .show()
        }
        return null
    }

    /** 앱이 못 찾은 코드(친구에게 받은 코드 등)를 직접 적어 입력한다. */
    private fun enterCode() {
        val store = store ?: return
        if (store.redeemRole == null) return chooseRedeemRole()
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.main_redeem_code)
            isSingleLine = true
            typeface = android.graphics.Typeface.MONOSPACE
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        AppDialog(this)
            .setTitle(getString(R.string.main_enter_code))
            .setMessage(getString(R.string.main_enter_code_msg, store.redeemRole?.shortLabel()))
            .setView(input)
            .setNegativeButton(getString(R.string.main_cancel))
            .setPositiveButton(getString(R.string.main_enter)) {
                val code = input.text.toString()
                if (code.isBlank()) return@setPositiveButton
                runInBackground(getString(R.string.main_entering_code)) {
                    val attempt = Redeem.redeemOne(store, code)
                    runOnUiThread {
                        AppDialog(this).setTitle(getString(R.string.main_enter_code)).setMessage(Redeem.describeOne(attempt))
                            .setPositiveButton(getString(R.string.main_ok)).setNeutralButton(getString(R.string.main_one_more)) { enterCode() }.show()
                    }
                    null
                }
            }
            .show()
    }

    private fun checkInNow() {
        val store = store ?: return
        runInBackground(getString(R.string.main_checking_in)) {
            calendarDirty = true
            CheckIn.run(this, store)?.let { CheckIn.describe(it) }
        }
    }

    /** 알림 종류를 고른다. 로그인·캡차 같은 문제는 항상 알린다. */
    /** 설정 안의 알림 쪽: 묶음별 스위치(바꾸면 바로 저장). 뒤로 가기는 설정 첫 쪽으로. */
    private fun showNotificationsPage() {
        screen.settingsOnNotifications = true
        screen.settingsPanel.findViewById<TextView>(R.id.headerTitle).text = getString(R.string.main_notifications)
        screen.settingsPanel.findViewById<View>(R.id.settingsScroll).scrollTo(0, 0)
        renderNotificationsPage()
        updateBackCallback()
    }

    private fun renderNotificationsPage() {
        fun t(key: String, icon: Int, title: Int, on: Boolean) = NotifyToggle(key, icon, getString(title), on)
        screen.settingsView.showNotifications(listOf(
            getString(R.string.main_notify_group_check_in) to listOf(
                t("checkIn", R.drawable.ic_check_badge, R.string.main_notify_item_check_in, settings.notifyCheckIn),
                t("makeUp", R.drawable.ic_calendar, R.string.main_notify_item_make_up, settings.makeUpAlerts),
                t("redeem", R.drawable.ic_item_gift, R.string.main_notify_item_redeem, settings.notifyRedeem),
            ),
            getString(R.string.main_notify_group_game) to listOf(
                t("resin", R.drawable.ic_item_resin, R.string.main_notify_item_resin, settings.resinAlert),
                t("expedition", R.drawable.ic_note_expedition, R.string.main_notify_item_expedition, settings.expeditionAlert),
                t("coin", R.drawable.ic_note_teapot, R.string.main_notify_item_coin, settings.coinAlert),
            ),
            getString(R.string.main_notify_group_night) to listOf(
                t("quiet", R.drawable.ic_moon, R.string.main_notify_item_quiet, settings.quietNight),
            ),
        ), getString(R.string.main_notify_footer)) { key, on ->
            when (key) {
                "checkIn" -> settings.notifyCheckIn = on
                "makeUp" -> settings.makeUpAlerts = on
                "redeem" -> settings.notifyRedeem = on
                "resin" -> settings.resinAlert = on
                "expedition" -> settings.expeditionAlert = on
                "coin" -> settings.coinAlert = on
                "quiet" -> settings.quietNight = on
            }
            Notes.schedule(this)
            if (key in listOf("resin", "expedition", "coin") && on && store?.note == null) loadNotes(force = true)
        }
    }

    /** 알림 쪽에서 설정 첫 쪽으로. */
    private fun showSettingsMain() {
        screen.settingsOnNotifications = false
        screen.settingsPanel.findViewById<TextView>(R.id.headerTitle).text = getString(R.string.main_settings)
        refresh()
        updateBackCallback()
    }

    /** 계정 카드를 누르면: 로그인 상태 확인, 계정 추가, 이 계정 로그아웃. */
    private fun accountMenu() {
        val items = arrayOf(getString(R.string.main_account_check), getString(R.string.main_add_account), getString(R.string.main_logout_this))
        AppDialog(this)
            .setTitle(store?.displayName ?: getString(R.string.main_account))
            .setSingleChoiceItems(items, -1) { dialog, which ->
                dialog.dismiss()
                when (which) {
                    0 -> checkLogin()
                    1 -> startActivity(LoginActivity.loginIntent(this))
                    else -> confirmLogout()
                }
            }
            .show()
    }

    /** 앱 언어 고르기: 휴대전화 언어 · 한국어 · 日本語 · English. 고르면 화면을 그 언어로 다시 연다. */
    private fun openLanguageSettings() {
        val choices = AppLocale.CHOICES
        val current = choices.indexOf(AppLocale.chosen(this)).coerceAtLeast(0)
        AppDialog(this)
            .setTitle(getString(R.string.main_language))
            .setSingleChoiceItems(choices.map { AppLocale.label(this, it) }.toTypedArray(), current) { dialog, which ->
                dialog.dismiss()
                if (which == current) return@setSingleChoiceItems
                AppLocale.set(this, choices[which])
                // Android 13부터는 시스템이 화면을 다시 연다. 그 전에는 직접.
                if (Build.VERSION.SDK_INT < 33) recreate()
            }
            .show()
    }

    /**
     * 이번 달 받은 원석: 출석 보상 달력에서 받은 칸(누적 일수만큼, 보충 포함)의 원석 + 이 앱이 이번 달 받은 리딤 코드의 원석.
     * 이번 달 달력을 아직 못 받았으면 null(타일은 예전처럼 새 보상 수를 보인다).
     */
    private fun monthPrimos(store: Store): Int? {
        val month = Store.checkInDay().toString().take(7)
        val slots = store.calendarAwards.takeIf { store.calendarDay?.take(7) == month && it.isNotEmpty() } ?: return null
        val signed = if (store.signedDay?.startsWith(month) == true) store.signedTotal else 0
        val fromCheckIn = slots.take(signed).filter { ItemIcons.isPrimogem(it.name) }.sumOf { it.count }
        val monthStart = java.time.LocalDate.parse("$month-01")
        val fromCodes = store.redeemLog.filter { ServerClock.dayOf(it.at) >= monthStart }
            .sumOf { c -> c.reward?.let { Redeem.rewardItems(it, DataLang.KO) }.orEmpty().filter { (name, _) -> ItemIcons.isPrimogem(name) }.sumOf { it.second } }
        return fromCheckIn + fromCodes
    }

    private val appVersion by lazy { try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" } }

    private fun notificationsSummary(): String {
        val kinds = listOfNotNull(
            getString(R.string.main_sum_check_in).takeIf { settings.notifyCheckIn },
            getString(R.string.main_sum_make_up).takeIf { settings.makeUpAlerts },
            getString(R.string.main_sum_redeem).takeIf { settings.notifyRedeem },
            (if (settings.resinThreshold <= 0) getString(R.string.main_sum_resin_full) else getString(R.string.main_sum_resin_at, settings.resinThreshold))
                .takeIf { settings.resinAlert },
            getString(R.string.main_expeditions).takeIf { settings.expeditionAlert },
            getString(R.string.main_sum_coin).takeIf { settings.coinAlert },
        )
        val what = if (kinds.isEmpty()) getString(R.string.main_sum_problems) else kinds.joinToString(" · ")
        return if (settings.quietNight) getString(R.string.main_sum_quiet, what) else what
    }

    /** 보충권이 무엇이고 어떻게 받는지. 보충 카드를 누르면 보여 준다. */
    private fun explainMakeUp() {
        AppDialog(this)
            .setTitle(getString(R.string.main_make_up))
            .setMessage(getString(R.string.main_make_up_explain))
            .setNegativeButton(getString(R.string.main_close))
            .setPositiveButton(getString(R.string.main_make_up_button)) { makeUpNow() }
            .show()
    }

    private fun makeUpNow() {
        val store = store ?: return
        runInBackground(getString(R.string.main_make_up_preparing)) {
            val result = MakeUp.perform(store) { step -> runOnUiThread { busy = step; refresh() } }
            calendarDirty = true
            runOnUiThread { showMakeUpResult(result) }
            null
        }
    }

    /** 네트워크 작업을 백그라운드에서 돌리는 동안 버튼을 막고 진행 안내를 보여 준다. 반환한 문장은 토스트로. */
    private fun runInBackground(label: String, work: () -> String?) {
        busy?.let {
            Toast.makeText(this, getString(R.string.main_wait, it), Toast.LENGTH_SHORT).show()
            return
        }
        busy = label
        refresh()
        Thread {
            val message = try {
                work()
            } catch (e: IOException) {
                getString(R.string.main_network_error, e.message)
            }
            runOnUiThread {
                busy = null
                busyProgress = null
                refresh()
                if (calendarDirty) {
                    calendarDirty = false
                    loadCalendarIfStale(force = true)
                }
                if (message != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun showMakeUpResult(result: MakeUpResult) {
        val title = getString(if (result is MakeUpResult.Done) R.string.main_make_up_done else R.string.main_make_up)
        AppDialog(this)
            .setTitle(title)
            .setMessage(MakeUp.describe(result))
            .setPositiveButton(getString(R.string.main_ok))
            .apply {
                if (result == MakeUpResult.LoginExpired) {
                    setNeutralButton(getString(R.string.main_log_in)) { startActivity(LoginActivity.loginIntent(this@MainActivity)) }
                }
            }
            .show()
    }

    private fun confirmLogout() {
        val store = store ?: return
        AppDialog(this)
            .setTitle(getString(R.string.main_logout_title, store.displayName))
            .setMessage(getString(R.string.main_logout_msg))
            .setPositiveButton(getString(R.string.main_logout)) {
                settings.remove(store.accountId)
                if (!settings.hasAccounts) {
                    CheckIn.cancel(this)
                    PublicCodes.schedule(this)
                }
                refresh()
            }
            .setNegativeButton(getString(R.string.main_cancel))
            .show()
    }

    // ---------- 로비형 홈(고르는 기능) ----------

    private var lobby: LobbyView? = null
    private val lobbyMenus = mutableListOf<View>()
    /** 로비에서 '카드'를 눌러 카드 화면을 보는 중. 뒤로 가기로 로비에 돌아간다. */
    private var lobbyHidden = false
    private var lobbyArt: android.graphics.Bitmap? = null
    private var lobbyArtKey: String? = null
    private var lobbyBust: android.graphics.Bitmap? = null
    private var lobbyBustUrl: String? = null
    private var loadingLobbyArt = false
    private var loadingLobby = false
    private var dockAction: () -> Unit = {}

    /** 로비형 소개 카드: 카드형을 쓰고, 처음 로그인하고 2일이 지났고, 아직 닫거나 눌러 보지 않았을 때 한 번. */
    private fun lobbyIntroDue(): Boolean {
        if (store == null || settings.lobbyIntroDone || settings.homeStyle == Lobby.STYLE_LOBBY) return false
        if (settings.firstAccountAt == 0L) { settings.firstAccountAt = System.currentTimeMillis(); return false }
        return System.currentTimeMillis() - settings.firstAccountAt >= 2 * 24 * 60 * 60_000L
    }

    private fun lobbyEnabled() = settings.homeStyle == Lobby.STYLE_LOBBY && store != null && settings.favorite != null

    /** 사이트 설정(공식 그림 스위치), 내 캐릭터 목록, 알림용 최애 그림을 가끔 받아 둔다. 로비형을 쓸 때만. */
    private fun loadLobbyIfStale() {
        val store = store ?: return
        if (settings.homeStyle != Lobby.STYLE_LOBBY || loadingLobby) return
        loadingLobby = true
        Thread {
            Lobby.refreshConfig(this)
            try { Lobby.refreshCharacters(this, store) } catch (e: Exception) {}
            settings.favorite?.let { Lobby.loadNotifArt(this, it.name) }
            runOnUiThread { loadingLobby = false; refresh() }
        }.start()
    }

    /** 로비에서 '카드'로 연 카드 화면의 머리(로비 메뉴와 같은 모양)와, 그때의 원래 바탕. */
    private var lobbyCardHeader: View? = null
    private var lobbyCardHeaderKey: String? = null
    private var cardPageBackground: android.graphics.drawable.Drawable? = null

    /**
     * 로비에서 '카드'를 누르면 카드 화면을 로비 메뉴처럼 보여 준다: 위에 원소 색 머리('‹ 로비', 최애 그림)와
     * 옅은 원소 색 바탕. 로비로 돌아가거나 카드형을 쓰면 원래대로.
     */
    private fun updateLobbyReturn() {
        val fav = settings.favorite
        val content = screen.root.findViewById<android.view.ViewGroup>(R.id.content)
        val on = lobbyHidden && lobbyEnabled() && !editing && fav != null
        if (!on || fav == null) {
            lobbyCardHeader?.let { content.removeView(it); content.clipToPadding = true }
            lobbyCardHeader = null
            lobbyCardHeaderKey = null
            cardPageBackground?.let { screen.root.background = it }
            cardPageBackground = null
            return
        }
        val t = LobbyTheme(getColor(Lobby.elementColorRes(fav.element)))
        if (cardPageBackground == null) cardPageBackground = screen.root.background
        screen.root.setBackgroundColor(LobbyMenu.pageColor(this, t))
        val key = "${fav.name}|${fav.element}|${lobbyBust != null}"
        if (lobbyCardHeader != null && key == lobbyCardHeaderKey) return
        lobbyCardHeader?.let { content.removeView(it) }
        val d = resources.displayMetrics.density
        val header = LobbyMenu.header(this, getString(R.string.main_lobby_cards), t, lobbyBust, fav.name, fav.element) { lobbyHidden = false; refresh(); updateBackCallback() }
        // 목록의 좌우·위 여백을 넘어 화면 폭에 맞게(위 상태 바 여백은 그대로 둔다).
        content.addView(header, 0, android.widget.LinearLayout.LayoutParams(-1, (LobbyMenu.HEADER_DP * d).toInt()).apply {
            setMargins(-content.paddingStart, -(12 * d).toInt(), -content.paddingEnd, (12 * d).toInt())
        })
        // 머리가 목록 여백(좌우·위) 밖까지 보이게.
        content.clipToPadding = false
        lobbyCardHeader = header
        lobbyCardHeaderKey = key
    }

    private fun renderLobby(s: MainUiState) {
        updateLobbyReturn()
        val fav = settings.favorite
        val store = store
        // 카드 화면을 보다가 카드형으로 바꿨으면 '로비로 돌아가기' 상태를 지운다(뒤로 가기가 막히지 않게).
        if (lobbyHidden && !lobbyEnabled()) { lobbyHidden = false; updateBackCallback() }
        if (!lobbyEnabled() || editing || lobbyHidden || fav == null || store == null) {
            lobby?.visibility = View.GONE
            return
        }
        val view = lobby ?: LobbyView(this).also { v ->
            val root = screen.root as android.widget.FrameLayout
            // 상태바·내비게이션 바는 로비가 스스로 피한다(그림은 화면 끝까지).
            root.addView(v, root.indexOfChild(screen.settingsPanel), android.widget.FrameLayout.LayoutParams(-1, -1))
            lobby = v
        }
        view.visibility = View.VISIBLE
        // 이름·대사·메뉴 제목용 글꼴(구글 글꼴 제공자에서 한 번 받는다. 받으면 다시 그린다).
        LobbyFont.load(this) { refresh() }
        // 세로 화면 폭 기준으로 읽는다(가로 화면은 그림을 높이에 맞춰 더 작게 그린다). 가로 폭으로 읽으면 세로 그림이 몇 배로 커진다.
        val width = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        // 배경 그림: 방식·최애·스위치·사진이 바뀌었을 때만 다시 읽는다. 공식 그림이 아직 없으면 받아 온다.
        val key = listOf(settings.lobbyBackground, fav.name, Lobby.officialArtAllowed(this), Lobby.photoFile(this).lastModified()).joinToString("|")
        if (key != lobbyArtKey) {
            lobbyArtKey = key
            lobbyArt = Lobby.cachedBackground(this, settings, width)
            if (lobbyArt == null && settings.lobbyBackground == Lobby.BG_OFFICIAL && Lobby.officialArtAllowed(this) && !loadingLobbyArt) {
                loadingLobbyArt = true
                Thread {
                    val art = Lobby.background(this, settings, width)
                    runOnUiThread {
                        loadingLobbyArt = false
                        // 받는 사이 최애·배경을 바꿨으면 이 그림은 버리고 지금 것으로 다시.
                        if (key != lobbyArtKey) { lobbyArtKey = null; refresh() } else if (art != null) { lobbyArt = art; refresh() }
                    }
                }.start()
            }
        }
        if (lobbyBustUrl != fav.image) {
            lobbyBustUrl = fav.image
            Thread { val b = Lobby.bust(this, fav.image); runOnUiThread { lobbyBust = b; if (lobbyHidden) updateLobbyReturn() } }.start()
        }
        val owned = Lobby.cachedCharacters(this, store).firstOrNull { it.name == fav.name }
        // 기다리던 최애를 뽑았으면 전적의 내 캐릭터 정보로 바꾼다(그림·번호).
        if (owned != null && fav.id == 0) settings.favorite = Favorite(owned.name, owned.element, owned.image, owned.id)
        val elementEn = fav.element.replaceFirstChar { it.uppercase() }
        // 원소 이름은 지금 언어로(한국어는 '불', 일본어는 '炎').
        val elementKo = RerunActivity.elementName(this, elementEn).takeIf { it != elementEn } ?: Lobby.ELEMENT_KO[fav.element] ?: ""
        val meta = when {
            owned != null -> getString(R.string.main_lobby_meta_owned, elementKo, elementEn, owned.level, owned.fetter, owned.constellation)
            fav.id == 0 -> Lobby.waitingLine(this, fav.name, ServerClock.today())
            else -> getString(R.string.main_lobby_meta_element, elementKo, elementEn)
        }
        val usingOfficial = lobbyArt != null && settings.lobbyBackground == Lobby.BG_OFFICIAL
        view.bind(lobbyUi(s, fav, meta, usingOfficial), lobbyArt, lobbyActions)
        // 로비가 앞에 보일 때만(메뉴·다른 화면 위에서는 아니고).
        greetingToPlay?.let { line ->
            greetingToPlay = null
            // 새 인사는 말풍선을 다시 띄운다(잠깐 보였다가 사라진다).
            view.showBubble()
            if (lobbyMenus.isEmpty() && Lobby.officialVoicesAllowed(this)) {
                playVoice(line.audioFor(settings.voiceLanguage), "${fav.name}|${settings.voiceLanguage}")
            }
        }
    }

    /** 지금 상태로 로비에 보일 것(말풍선·아래 패널)을 정한다. 문제가 있으면 아래 패널이 경고로 바뀐다. */
    private fun lobbyUi(s: MainUiState, fav: Favorite, meta: String, credit: Boolean): LobbyUi {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val hello = getString(when (hour) {
            in 5..10 -> R.string.main_hello_morning
            in 11..16 -> R.string.main_hello_afternoon
            in 17..21 -> R.string.main_hello_evening
            else -> R.string.main_hello_night
        })
        val who = s.nickname ?: getString(R.string.main_traveler)
        val notes = s.notes
        val resinFull = notes != null && notes.resin >= notes.maxResin
        val redeemedToday = store?.lastRedeemAt?.let { it > 0 && ServerClock.dayOf(it) == ServerClock.today() } == true &&
            (store?.lastRedeemNew?.takeIf { it >= 0 }?.let { it > 0 } ?: (s.redeemShort?.startsWith("새 코드") == true))
        val note = s.note
        val problemKind = store?.lastProblemKind
        // 앱이 한 일 한 줄. 최애 대사가 있으면 대사 아래에 작게, 없으면 인사와 함께 보인다.
        val status = when {
            s.busy != null -> getString(R.string.main_status_busy, s.busy.trimEnd('.', ' '))
            note != null -> getString(R.string.main_status_problem)
            s.signedToday && resinFull -> getString(R.string.main_status_resin_full)
            s.signedToday && s.totalDays >= Store.checkInDay().dayOfMonth && s.totalDays >= 7 -> getString(R.string.main_status_perfect)
            s.signedToday && redeemedToday -> getString(R.string.main_status_redeemed)
            s.signedToday -> getString(R.string.main_status_signed)
            else -> getString(R.string.main_status_soon)
        }
        val quote = lobbyQuote(fav, hour, note != null, s.signedToday && (redeemedToday || s.historyUnseen > 0))
        val greeting = if (quote != null) status else if (note != null) status.replace(". ", ".\n") else getString(R.string.main_lobby_greeting, hello, who, status)
        // 오늘 가득 차면 시각만 크게("3:20")와 오전/오후 설명, 내일 이후면 날짜가 붙은 문장 그대로.
        val zone = java.time.ZoneId.systemDefault()
        val fullAt = notes?.fullAt?.takeIf { it > 0 && !resinFull && notes.fullTime.isNotEmpty() }?.let { java.time.Instant.ofEpochMilli(it).atZone(zone) }
        val fullToday = fullAt != null && fullAt.toLocalDate() == java.time.Instant.ofEpochMilli(ServerClock.now()).atZone(zone).toLocalDate()
        val big = when {
            fullAt == null -> null
            fullToday -> "${(fullAt.hour % 12).let { if (it == 0) 12 else it }}:${"%02d".format(fullAt.minute)}"
            else -> notes.fullTime
        }
        val bigLabel = when {
            big == null -> null
            fullToday && fullAt!!.hour < 12 -> getString(R.string.main_lobby_full_am)
            else -> getString(R.string.main_sum_resin_full)
        }
        val gameButton = if (s.gameInstalled) getString(R.string.main_launch_game) else null
        val launchGame = { Game.launchIntent(this)?.let { startActivity(it) }; Unit }
        val base = LobbyUi(
            name = CharNames.of(fav.name), element = fav.element, meta = meta, greeting = greeting,
            resin = notes?.resin, maxResin = notes?.maxResin ?: 200, totalDays = s.totalDays,
            dockTitle = "", redeemDot = false, rewardsDot = s.historyUnseen > 0, eventsDot = s.eventsUnseen > 0, credit = credit,
            face = if (credit) Lobby.portraitFace(this, fav.name) else null,
            account = s.accounts.takeIf { it.size > 1 }?.firstOrNull { it.id == s.currentId }?.label,
            quote = quote?.text, voice = Lobby.officialVoicesAllowed(this) && quote?.audioFor(settings.voiceLanguage) != null,
        )
        return when {
            s.busy != null -> { dockAction = {}; base.copy(dockTone = DockTone.BUSY, dockTitle = s.busy, busyProgress = s.busyProgress) }
            // 문제 종류는 저장한 값으로(언어와 관계없이). 종류를 저장하기 전 기록이면 예전처럼 문구로 본다.
            note != null && (problemKind == "login" || problemKind == null && note.startsWith("로그인이 풀려")) -> {
                dockAction = { startActivity(LoginActivity.loginIntent(this)) }
                base.copy(dockTone = DockTone.WARN, dockTitle = getString(R.string.main_login_expired_title),
                    dockSub = getString(R.string.main_dock_relogin_sub), dockButton = getString(R.string.main_login_again))
            }
            note != null && (problemKind == "captcha" || problemKind == null && note.contains("캡차")) -> {
                dockAction = { store?.let { startActivity(LoginActivity.checkInPageIntent(this, it.accountId)) } }
                base.copy(dockTone = DockTone.WARN, dockTitle = getString(R.string.main_dock_captcha_title),
                    dockSub = getString(R.string.main_dock_captcha_sub), dockButton = getString(R.string.main_open_check_in_page))
            }
            note != null -> {
                dockAction = { checkInNow() }
                base.copy(dockTone = DockTone.WARN, dockTitle = getString(R.string.main_dock_failed),
                    dockSub = note.lineSequence().first().take(40), dockButton = getString(R.string.main_retry))
            }
            !s.signedToday -> {
                dockAction = { checkInNow() }
                base.copy(dockTone = DockTone.WAIT, dockTitle = getString(R.string.main_dock_waiting),
                    dockSub = s.nextRun?.let { getString(R.string.main_dock_auto, it) }, dockBig = big, dockBigLabel = bigLabel,
                    dockButton = getString(R.string.main_dock_check_in))
            }
            else -> {
                dockAction = launchGame
                val sub = listOfNotNull(s.reward, s.makeUpToday ?: s.nextRun?.let { getString(R.string.main_dock_next, it) }).joinToString(" · ").ifEmpty { null }
                base.copy(dockTone = DockTone.DONE, dockTitle = getString(R.string.main_chip_done), dockSub = sub,
                    dockBig = big ?: if (resinFull) getString(R.string.main_full) else null,
                    dockBigLabel = bigLabel ?: if (resinFull) getString(R.string.main_card_notes) else null, dockButton = gameButton)
            }
        }
    }

    private val lobbyActions = object : LobbyView.Actions {
        override fun onResin() = openLobbyMenu(getString(R.string.main_card_notes)) { resinMenu() }
        override fun onCheckIn() = openLobbyMenu(getString(R.string.main_card_check_in)) { checkInMenu() }
        override fun onDockButton() = dockAction()
        override fun onSettings() = showSettings(true)
        override fun onVoice() {
            val fav = settings.favorite ?: return
            playVoice(lobbyLine?.audioFor(settings.voiceLanguage), "${fav.name}|${settings.voiceLanguage}")
        }
        override fun onBubble() {
            val fav = settings.favorite ?: return
            // 평소 이야기 대사 중 하나(지금 것과 다르게, 게임에서 열린 것만). 음성이 있으면 들려준다.
            val pool = Lobby.talk(Lobby.unlockedVoices(this@MainActivity, fav.name), fav.name)
                .filter { it.text != lobbyLine?.text }
            val line = pool.randomOrNull() ?: return
            lobbyLine = line
            lobbyLineKey = "tap"
            refresh()
            lobby?.showBubble()
            playVoice(line.audioFor(settings.voiceLanguage), "${fav.name}|${settings.voiceLanguage}")
        }
        override fun onAccount() {
            val accounts = settings.accounts()
            val names = accounts.map { it.displayName } + getString(R.string.main_add_account)
            AppDialog(this@MainActivity)
                .setTitle(getString(R.string.main_switch_account))
                .setSingleChoiceItems(names.toTypedArray(), accounts.indexOfFirst { it.accountId == store?.accountId }) { dialog, which ->
                    dialog.dismiss()
                    if (which == accounts.size) startActivity(LoginActivity.loginIntent(this@MainActivity))
                    else { settings.currentId = accounts[which].accountId; lobbyArtKey = null; refresh() }
                }
                .show()
        }
        override fun onMenu(key: String) {
            when (key) {
                LobbyView.MENU_REDEEM, LobbyView.MENU_REWARDS -> openLobbyMenu(getString(R.string.main_lobby_rewards)) { redeemMenu() }
                LobbyView.MENU_PICKUP -> startActivity(RerunActivity.intent(this@MainActivity))
                LobbyView.MENU_EVENTS -> startActivity(EventsActivity.intent(this@MainActivity))
                LobbyView.MENU_CARDS -> { lobbyHidden = true; refresh(); updateBackCallback() }
                LobbyView.MENU_CHECKIN -> openLobbyMenu(getString(R.string.main_card_check_in)) { checkInMenu() }
                LobbyView.MENU_DECORATE -> startActivity(LobbyStyleActivity.intent(this@MainActivity))
            }
        }
    }

    /** 로비 메뉴 화면을 오른쪽에서 밀어 넣는다. 내용은 연 시점의 상태로 그린다. */
    private fun openLobbyMenu(title: String, build: LobbyMenu.() -> Unit) {
        val fav = settings.favorite ?: return
        val theme = LobbyTheme(getColor(Lobby.elementColorRes(fav.element)))
        val menu = LobbyMenu(this, title, theme, lobbyBust, fav.name, fav.element) { closeLobbyMenu() }
        menu.build()
        menu.rebuild = { menu.body.removeAllViews(); menu.build() }
        val root = screen.root as android.widget.FrameLayout
        root.addView(menu, root.indexOfChild(screen.settingsPanel), android.widget.FrameLayout.LayoutParams(-1, -1))
        applySystemBarInsets(menu)
        menu.requestApplyInsets() // 화면이 뜬 뒤에 붙이므로 바 높이를 다시 받는다.
        menu.translationX = resources.displayMetrics.widthPixels * 0.3f
        menu.alpha = 0f
        menu.animate().translationX(0f).alpha(1f).setDuration(220).start()
        lobbyMenus += menu
        updateBackCallback()
    }

    private fun closeLobbyMenu() {
        val menu = lobbyMenus.removeLastOrNull() ?: return
        menu.animate().translationX(menu.width * 0.3f).alpha(0f).setDuration(180)
            .withEndAction { (menu.parent as? android.view.ViewGroup)?.removeView(menu) }.start()
        updateBackCallback()
    }

    private fun closeAllLobbyMenus() {
        for (menu in lobbyMenus) (menu.parent as? android.view.ViewGroup)?.removeView(menu)
        lobbyMenus.clear()
        updateBackCallback()
    }

    /** 지금 말풍선의 대사와, 그 대사를 고른 상황. 상황이 바뀔 때만 새로 고른다(새로 그릴 때마다 바뀌지 않게). */
    private var lobbyLine: Lobby.VoiceLine? = null
    private var lobbyLineKey: String? = null
    private var loadingVoices: String? = null

    /**
     * 상황에 맞는 최애 대사: 문제가 있으면 걱정하는 대사, 오늘 새 보상이 있으면 보물상자 대사, 아니면 시간대 인사.
     * 대사가 아직 없으면 받아 오고, 없으면 null(기본 인사).
     */
    private fun lobbyQuote(fav: Favorite, hour: Int, problem: Boolean, newReward: Boolean): Lobby.VoiceLine? {
        // 앱 언어 대사가 아직 없으면 받아 온다(그동안은 받아 둔 한국어 대사를 쓴다).
        val loadKey = "${fav.name}|${DataLang.code()}"
        if (Lobby.needsVoices(this, fav.name) && loadingVoices != loadKey) {
            loadingVoices = loadKey
            Thread { Lobby.loadVoices(this, fav.name); runOnUiThread { if (!Lobby.needsVoices(this, fav.name)) { lobbyLineKey = null; refresh() } } }.start()
        }
        if (Lobby.voices(this, fav.name).isEmpty()) return null
        val all = Lobby.unlockedVoices(this, fav.name)
        // 저절로 바뀌는 인사는 접지 않고 보이는 길이만(긴 대사는 사용자가 눌러서 들을 때).
        val voices = all.filter { it.text.length <= Lobby.BUBBLE_MAX }
        val key = when {
            problem -> "problem"
            newReward -> "reward"
            else -> Lobby.timeGreeting(hour)
        }
        val fullKey = "${fav.name}|$key|${Store.checkInDay()}"
        // 말풍선이나 캐릭터를 눌러 고른 대사는 길어도 상황이 바뀌기 전까지 그대로 둔다(재생 중인 음성과 글이 어긋나지 않게).
        if (lobbyLineKey == "tap" && lobbyLine != null && lobbyLine in all) return lobbyLine
        if (fullKey == lobbyLineKey && lobbyLine != null) return lobbyLine
        lobbyLineKey = fullKey
        lobbyLine = when {
            problem -> Lobby.pick(voices, "HP 부족", "동료 HP 감소").randomOrNull()
            newReward -> Lobby.pick(voices, "보물상자 오픈").randomOrNull()
            else -> null
        } ?: Lobby.greetingLine(voices, fav.name, hour)
        // 새 인사가 정해지면 음성을 켠 사람에게 한 번 들려준다(같은 인사는 다시 그려도 되풀이하지 않는다).
        greetingToPlay = lobbyLine
        return lobbyLine
    }

    /** 로비를 그린 뒤 들려줄 새 인사(음성). */
    private var greetingToPlay: Lobby.VoiceLine? = null

    private var voicePlayer: android.media.MediaPlayer? = null

    /** 같은 대사를 연달아 눌렀을 때 앞 것만 재생하지 않게 셈한다. */
    private var voiceRequest = 0

    /**
     * 대사 음성(말풍선이나 캐릭터를 눌렀을 때만). 공식 서버에서 한 번 받아 임시 저장 공간에 두고([Lobby.voiceFile]) 그 파일을 재생한다.
     * [owner]는 지금 최애·음성 언어(바뀌면 이전 음성은 지운다).
     */
    private fun playVoice(url: String?, owner: String) {
        voicePlayer?.release()
        voicePlayer = null
        lobby?.voicePlaying(false, ended = false)
        val request = ++voiceRequest
        if (url == null) return
        Thread {
            val file = Lobby.voiceFile(this, url, owner)
            runOnUiThread { if (file != null && request == voiceRequest && !isDestroyed) startVoice(file.path) }
        }.start()
    }

    private fun startVoice(path: String) {
        voicePlayer?.release()
        voicePlayer = android.media.MediaPlayer().apply {
            setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            setOnPreparedListener { it.start(); lobby?.voicePlaying(true) }
            setOnCompletionListener { it.release(); if (voicePlayer === it) { voicePlayer = null; lobby?.voicePlaying(false) } }
            setOnErrorListener { mp, _, _ -> mp.release(); if (voicePlayer === mp) { voicePlayer = null; lobby?.voicePlaying(false) }; true }
            try { setDataSource(path); prepareAsync() } catch (e: Exception) { release(); voicePlayer = null }
        }
    }

    private fun LobbyMenu.resinMenu() {
        val n = store?.note?.let { Notes.ui(it) }
        if (n == null) {
            val problem = store?.noteProblem
            card {
                head(getString(R.string.main_card_notes))
                row(R.drawable.ic_item_resin, problem ?: getString(R.string.main_resin_loading))
                if (problem == Notes.NOTES_OFF) row(R.drawable.ic_note_commission, getString(R.string.main_notes_enable_link)) { askEnableNotes() }
            }
            return
        }
        card { head(getString(R.string.main_resin_now)); meter(n.resin, n.maxResin, listOf(n.fullLabel, n.fullTime).filter { it.isNotEmpty() }.joinToString("\n"), R.drawable.ic_item_resin) }
        card {
            head(getString(R.string.main_today_tasks))
            iconStats(
                Triple(R.drawable.ic_note_expedition, n.expeditions, getString(R.string.main_expeditions)),
                Triple(R.drawable.ic_note_teapot, n.coin, getString(R.string.main_coin)),
                Triple(R.drawable.ic_note_commission, n.commissions, getString(R.string.main_commissions)),
            )
            line(n.updated)
        }
        if (Game.launchIntent(this@MainActivity) != null) card { row(R.drawable.ic_item_resin, getString(R.string.main_launch_game_link)) { Game.launchIntent(this@MainActivity)?.let { startActivity(it) } } }
    }

    private fun LobbyMenu.checkInMenu() {
        val store = store ?: return
        val today = Store.checkInDay()
        val signed = store.signedToday
        val total = if (store.signedDay?.startsWith(today.toString().substring(0, 7)) == true) store.signedTotal else 0
        val slots = store.takeIf { it.calendarDay?.take(7) == today.toString().take(7) }?.calendarAwards.orEmpty()
        card {
            head(getString(R.string.main_menu_calendar_head, today.monthValue, monthName(today.monthValue), total,
                slots.size.takeIf { it > 0 } ?: today.lengthOfMonth()))
            if (slots.isEmpty()) line(getString(R.string.main_calendar_loading))
            else calendar(slots, total, total + 1, total + today.lengthOfMonth() - today.dayOfMonth + (if (signed) 0 else 1))
        }
        card {
            head(getString(R.string.main_today_cap))
            // 오늘 받은 칸의 게임 아이템 그림(누적 출석 일수째 칸). 아직이면 다음에 받을 칸.
            val todaySlot = slots.getOrNull(if (signed) total - 1 else total)
            row(ItemIcons.of(store.lastReward), getString(if (signed) R.string.main_signed_done else R.string.main_dock_waiting), if (signed) store.lastReward else null,
                art = todaySlot?.icon)
            settings.nextRunAt.takeIf { it > 0 }?.let { row(R.drawable.ic_calendar, getString(R.string.main_next_auto), describeNextRun(it)) }
            row(R.drawable.ic_check_badge, getString(R.string.main_open_check_in_page_link)) { startActivity(LoginActivity.checkInPageIntent(this@MainActivity, store.accountId)) }
        }
        // 보충 출석: 카드형의 보충 카드처럼 늘 보인다(할 수 있으면 버튼, 오늘 받은 것, 아니면 지금 상태).
        card {
            head(getString(R.string.main_lobby_make_up_head))
            val canMakeUp = store.makeUpMissed.takeIf { store.makeUpDay == today.toString() && it > 0 }
            val doneToday = store.takeIf { it.makeUpDoneDay == today.toString() }?.let { MakeUp.todaySummary(it.makeUpRewards) }
            when {
                canMakeUp != null -> {
                    row(R.drawable.ic_item_gift, resources.getQuantityString(R.plurals.main_make_up_link, canMakeUp, canMakeUp)) { closeLobbyMenu(); makeUpNow() }
                    line(getString(R.string.main_lobby_make_up_note))
                }
                doneToday != null -> row(R.drawable.ic_check_badge, getString(R.string.main_lobby_make_up_done), doneToday)
                // 호요랩은 오늘 출석을 먼저 해야 보충을 허락한다. 출석 뒤에는 보충권·이번 달 횟수가 없으면 못 한다.
                store.calendarMissed > 0 -> row(R.drawable.ic_item_gift, resources.getQuantityString(R.plurals.main_lobby_missed_month, store.calendarMissed, store.calendarMissed),
                    getString(if (signed) R.string.main_lobby_make_up_unavailable else R.string.main_lobby_make_up_after_check_in))
                else -> row(R.drawable.ic_check_badge, getString(R.string.main_lobby_missed_none))
            }
        }
        // 계정: 카드형 화면의 계정 칩 대신. 누르면 그 계정으로 바꾸고, 계정이 하나여도 여기서 더할 수 있다.
        card {
            head(getString(R.string.main_lobby_accounts_head))
            for (a in settings.accounts()) {
                val current = a.accountId == store.accountId
                row(R.drawable.ic_account, a.displayName, getString(if (current) R.string.main_lobby_account_current else if (a.signedToday) R.string.main_signed_done else R.string.main_lobby_account_not_signed)) {
                    if (!current) { settings.currentId = a.accountId; lobbyArtKey = null; closeLobbyMenu(); refresh() }
                }
            }
            row(R.drawable.ic_account, getString(R.string.main_lobby_account_add)) { startActivity(LoginActivity.loginIntent(this@MainActivity)) }
        }
    }

    /**
     * 로비 테마의 보상 내역(카드형의 보상 내역 화면으로 넘어가면 갑자기 다른 앱처럼 보여서).
     * 이번 달 출석·보충 보상(호요랩 기록)과 이 앱이 받은 리딤 코드. 더 지난 기록은 원래 보상 내역 화면에서.
     * 원래 화면처럼 열면 확인한 것으로 친다.
     */
    private fun openHistoryMenu() {
        val store = store ?: return
        val cookie = store.cookie ?: return
        openLobbyMenu(getString(R.string.main_history)) { historyBody(store, null, null) }
        val menu = lobbyMenus.lastOrNull() as? LobbyMenu ?: return
        store.historySeenRedeemAt = ServerClock.now()
        Thread {
            val month = ServerClock.today().toString().take(7)
            val entries = mutableListOf<RewardEntry>()
            val error = try {
                // 이번 달 합계가 맞도록, 받아 온 목록이 아직 이번 달에서 끝나면 더 받는다.
                for (page in 1..RewardHistory.MONTH_PAGES) {
                    val json = CheckInClient(cookie).awardHistory(page, RewardHistory.PAGE_SIZE)
                    if (json.optInt("retcode", -1) in CheckInClient.NOT_LOGGED_IN) throw IOException(getString(R.string.main_relogin_needed))
                    val got = RewardHistory.parseAwards(json)
                    if (page == 1) {
                        RewardHistory.ensureBaseline(store, got)
                        got.firstOrNull()?.let { store.historySeenAwardKey = it.key }
                        store.historyUnseen = 0
                    }
                    entries += got
                    val total = json.optJSONObject("data")?.optInt("total") ?: entries.size
                    if (got.isEmpty() || !RewardHistory.needsMorePages(entries, total, month, page)) break
                    Thread.sleep(CheckInClient.REQUEST_GAP_MS)
                }
                null
            } catch (e: Exception) { // 네트워크·응답 형식 오류
                getString(R.string.main_history_failed, e.message ?: "").trim()
            }
            runOnUiThread {
                if (menu.parent == null) return@runOnUiThread
                menu.body.removeAllViews()
                menu.historyBody(store, entries, error)
                refresh()
            }
        }.start()
    }

    private fun LobbyMenu.historyBody(store: Store, entries: List<RewardEntry>?, error: String?) {
        val month = ServerClock.today().toString().take(7)
        val thisMonth = entries.orEmpty().filter { it.date.startsWith(month) }
        // 출석·보충 + 이 앱으로 받은 리딤 코드(카드형 보상 내역 화면과 같은 합계).
        val summary = RewardHistory.monthSummary(thisMonth, store.redeemLog, month)
        card {
            head(month.takeLast(2).toInt().let { getString(R.string.main_month_rewards, it, monthName(it)) })
            when {
                entries == null -> line(getString(R.string.main_loading))
                error != null -> line(error)
                else -> {
                    iconStats(
                        Triple(R.drawable.ic_item_primogem, "%,d".format(summary.primogems), getString(R.string.main_primogems)),
                        Triple(R.drawable.ic_item_mora, "%,d".format(summary.mora), getString(R.string.main_mora)),
                        summary.otherKinds.let { kinds ->
                            Triple(R.drawable.ic_item_gift, resources.getQuantityString(R.plurals.main_item_kinds, kinds, kinds), getString(R.string.main_other_items))
                        },
                    )
                    if (summary.unknownCodes > 0) line(resources.getQuantityString(R.plurals.home_history_unknown, summary.unknownCodes, summary.unknownCodes))
                }
            }
        }
        card {
            head(getString(R.string.main_card_tiles))
            val log = store.redeemLog
            if (log.isEmpty()) row(R.drawable.ic_item_gift, getString(R.string.main_no_codes))
            for (r in log.take(10)) codeLine(store, r).let { (icon, right, art) -> row(icon, r.code, right, art = art) }
        }
        if (thisMonth.isNotEmpty()) card {
            head(getString(R.string.main_month_history, RewardHistory.monthLabel(month)))
            for (e in thisMonth) row(ItemIcons.of(e.name), "${e.name} ×${"%,d".format(e.count)}", RewardHistory.dayLabel(e.date), art = e.icon)
        }
        card {
            row(R.drawable.ic_item_book, getString(R.string.main_older_history)) {
                startActivity(RewardHistoryActivity.intent(this@MainActivity, store.accountId))
            }
        }
    }

    /**
     * 받은 리딤 코드 한 줄의 아이콘·오른쪽 글자·게임 그림: '대표 보상 외 N종 · 날짜'. 위키의 날것 보상 글(Mora*10000;...)은 아이템 이름으로 바꾼다.
     * 그림은 대표 보상의 게임 아이템 그림(출석 달력에 같은 아이템이 있으면 그 주소), 없으면 앱 아이콘만.
     */
    private fun codeLine(store: Store, r: RedeemedCode): Triple<Int, String, String?> {
        val items = RewardHistory.totals(r.reward?.let { Redeem.rewardItems(it) }.orEmpty())
        val first = items.firstOrNull()?.first
        val art = first?.let { name -> store.calendarAwards.firstOrNull { it.name == name }?.icon?.takeIf { it.isNotEmpty() } }
        val right = listOfNotNull(RewardHistory.formatTotals(items, max = 1), DateFormat.format("M/d", Date(r.at)).toString()).joinToString(" · ")
        // 보상을 모르는 코드는 선물 상자(원석을 받은 것처럼 보이지 않게, 카드형 보상 내역 화면과 같이).
        return Triple(first?.let { ItemIcons.of(it) } ?: R.drawable.ic_item_gift, right, art)
    }

    private fun LobbyMenu.redeemMenu() {
        val store = store ?: return
        card {
            head(getString(R.string.main_history))
            row(R.drawable.ic_item_primogem, getString(R.string.main_view_month_rewards),
                store.historyUnseen.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.main_new_rewards, it, it) },
                art = store.calendarAwards.firstOrNull { ItemIcons.isPrimogem(it.name) }?.icon) {
                openHistoryMenu()
            }
        }
        card {
            head(getString(R.string.main_recent_codes))
            val log = store.redeemLog.take(5)
            if (log.isEmpty()) row(R.drawable.ic_item_gift, getString(R.string.main_no_codes))
            for (r in log) codeLine(store, r).let { (icon, right, art) -> row(icon, r.code, right, art = art) }
            store.lastRedeemSummary?.let {
                line(getString(R.string.main_redeem_checked, DateFormat.format(getString(R.string.main_fmt_date_time), Date(store.lastRedeemAt)).toString(), it.substringBefore(":")))
            }
        }
        card {
            head(getString(R.string.main_auto_redeem))
            line(getString(if (settings.redeemEnabled) R.string.main_auto_redeem_on else R.string.main_auto_redeem_off))
            row(R.drawable.ic_item_gift, getString(R.string.main_check_new_codes)) {
                closeAllLobbyMenus()
                when {
                    !settings.redeemEnabled -> showSettings(true)
                    store.redeemRole == null -> chooseRedeemRole()
                    else -> redeemNow()
                }
            }
            row(R.drawable.ic_edit, getString(R.string.main_enter_code_link)) { enterCode() }
        }
    }

    /** 영어 문구용 달 이름(Oct 등). 한국어 문구는 숫자를 쓴다. */
    private fun monthName(month: Int) =
        java.time.Month.of(month).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)

    companion object {
        private const val EXTRA_MAKE_UP = "make_up"
        private const val EXTRA_ACCOUNT = "account"
        private const val PRIVACY_URL = "https://apps.sumi.kr/checkin/privacy/"
        private const val SOURCE_URL = "https://github.com/gapglint/genshin-checkin"

        /** 그 계정을 띄워 앱을 연다(알림용). */
        fun accountIntent(context: Context, accountId: String) = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_ACCOUNT, accountId)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        fun makeUpIntent(context: Context, accountId: String) = accountIntent(context, accountId)
            .putExtra(EXTRA_MAKE_UP, true)

        /** 내용을 상태 바·내비게이션 바 아래까지 그린다. */
        @Suppress("DEPRECATION")
        fun drawBehindSystemBars(window: Window) {
            if (Build.VERSION.SDK_INT >= 30) {
                window.setDecorFitsSystemWindows(false)
            } else {
                window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            }
        }

        /** 화면 구멍(카메라 등)을 피해야 하는 여백. Android 9(API 28)부터 있다. */
        @TargetApi(28)
        private fun cutoutInsets(insets: WindowInsets): Rect {
            val cutout = insets.displayCutout ?: return Rect()
            return Rect(cutout.safeInsetLeft, cutout.safeInsetTop, cutout.safeInsetRight, cutout.safeInsetBottom)
        }

        /** 화면을 시스템 바 아래까지 그리고, 내용은 상태 바·내비게이션 바(와 화면 구멍)를 피하게 한다. */
        @Suppress("DEPRECATION")
        fun applySystemBarInsets(view: View) {
            val start = Rect(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)
            view.setOnApplyWindowInsetsListener { v, insets ->
                val bars = if (Build.VERSION.SDK_INT >= 30) {
                    val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    Rect(i.left, i.top, i.right, i.bottom)
                } else {
                    val cutout = if (Build.VERSION.SDK_INT >= 28) cutoutInsets(insets) else Rect()
                    Rect(
                        maxOf(insets.systemWindowInsetLeft, cutout.left),
                        maxOf(insets.systemWindowInsetTop, cutout.top),
                        maxOf(insets.systemWindowInsetRight, cutout.right),
                        maxOf(insets.systemWindowInsetBottom, cutout.bottom),
                    )
                }
                v.setPadding(start.left + bars.left, start.top + bars.top, start.right + bars.right, start.bottom + bars.bottom)
                insets
            }
        }
    }
}
