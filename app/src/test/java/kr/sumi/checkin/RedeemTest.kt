package kr.sumi.checkin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RedeemTest {
    init { TestText.install() }

    @Test fun parsesRoles() {
        val roles = Redeem.parseRoles(JSONObject("""{"retcode":0,"data":{"list":[
            {"game_biz":"hk4e_global","region":"os_asia","game_uid":"800000000","nickname":"여행자","level":60,"region_name":"Asia Server"},
            {"game_biz":"hk4e_global","region":"os_usa","game_uid":"600000000","nickname":"Traveler","level":35,"region_name":"America Server"}]}}"""))
        assertEquals(2, roles.size)
        assertEquals("아시아 서버 · 여행자 (Lv.60) · UID 800000000", roles[0].label())
        assertEquals(roles[0], GameRole.representative(roles, chosen = null))
        assertEquals(roles[1], GameRole.representative(roles, chosen = roles[1]))
        assertEquals("os_usa", roles[1].region)
    }

    @Test fun findsCodesInPostLinks() {
        val post = JSONObject().put("data", JSONObject().put("post", JSONObject().put("post", JSONObject()
            .put("content", """<p><a href="https://genshin.hoyoverse.com/ko/gift?code=OKTCV81F9H8D"><strong>OKTCV81F9H8D</strong></a></p>
                <a href="https://genshin.hoyoverse.com/gift?code=genshingift">x</a>""")
            .put("structured_content", """[{"insert":"OKTCV81F9H8D","attributes":{"link":"https://genshin.hoyoverse.com/ko/gift?code=OKTCV81F9H8D"}}]"""))))
        assertEquals(listOf("OKTCV81F9H8D", "GENSHINGIFT"), Redeem.parseCodesInPost(post))
    }

    @Test fun splitsLinksGluedTogether() {
        val post = JSONObject().put("data", JSONObject().put("post", JSONObject().put("post", JSONObject()
            .put("content", "https://genshin.hoyoverse.com/ko/gift?code=PFY1S40I88T9https://genshin.hoyoverse.com/ko/gift?code=MageNicolesPuzzlehttps://genshin.hoyoverse.com/ko/gift?code=OHOHONICOLE\\n"))))
        assertEquals(listOf("PFY1S40I88T9", "MAGENICOLESPUZZLE", "OHOHONICOLE"), Redeem.parseCodesInPost(post))
    }

    @Test fun keepsOnlyRecentPostsNewestFirst() {
        val search = JSONObject("""{"data":{"list":[
            {"post":{"post_id":"1","created_at":1000}},
            {"post":{"post_id":"2","created_at":3000}},
            {"post":{"post_id":"3","created_at":2000}}]}}""")
        assertEquals(listOf("2", "3"), Redeem.recentPostIds(search, since = 1500))
    }

    @Test fun officialCodesOnlyWhenActive() {
        val material = JSONObject("""{"data":{"modules":[{"module_type":1},{"exchange_group":{"bonuses":[
            {"exchange_code":"live2026","code_status":"ON"},{"exchange_code":"OLDCODE","code_status":"OFF"}]}}]}}""")
        assertEquals(listOf("LIVE2026"), Redeem.parseOfficialCodes(material))
    }

    /** 2026-10-18에 받아 둔 위키 원문으로 확인한다. */
    private fun wiki() = JSONObject(javaClass.getResource("/wiki_promotional_code.json")!!.readText())

    @Test fun wikiActiveCodesForAsia() {
        val groups = Redeem.parseWikiCodes(wiki(), "os_asia", java.time.LocalDate.of(2026, 10, 18))
        val all = groups.flatten()
        assertEquals("6LS3F3LS5K87", groups.first().single())
        // 글로벌 코드는 들어가고, 중국 서버 전용(YuanShen)은 빠진다
        assert("BALLETCOLLAB" in all && "VESNAONPATROL" in all)
        assert("YUANSHEN" !in all)
        // 하나만 쓸 수 있는 묶음 코드는 한 묶음으로
        assertEquals(listOf("GS71XAVWDS", "GS71XDYGEO", "GS71XYNSYJ", "GS71XOXYLG"), groups.first { it.size > 1 })
        assertEquals(12, groups.size)
    }

    @Test fun codeGroupsAddExtraCodesOncePerServer() {
        val today = java.time.LocalDate.of(2026, 10, 18)
        val asia = Redeem.codeGroups(wiki(), listOf("VESNAONPATROL", "NEWCODE", "NEWCODE"), "os_asia", today)
        assertEquals(13, asia.size)
        assertEquals(listOf("NEWCODE"), asia.last())
        // 서버마다 따로 구하므로 다른 서버도 같은 글로벌 코드와 추가 코드를 받는다
        val usa = Redeem.codeGroups(wiki(), listOf("NEWCODE"), "os_usa", today).flatten()
        assert("VESNAONPATROL" in usa && "NEWCODE" in usa && "YUANSHEN" !in usa)
        // 위키를 못 받아도 추가 코드는 입력한다
        assertEquals(listOf(listOf("NEWCODE")), Redeem.codeGroups(null, listOf("NEWCODE"), "os_asia", today))
    }

    @Test fun wikiSkipsExpired() {
        // VesnaOnPatrol은 2026-10-22 만료
        val all = Redeem.parseWikiCodes(wiki(), "os_asia", java.time.LocalDate.of(2026, 10, 23)).flatten()
        assert("VESNAONPATROL" !in all)
    }

    @Test fun wikiRewardsInKorean() {
        val raw = Redeem.wikiRewards(wiki())["6LS3F3LS5K87"]
        assertEquals("Primogem*20;Geode of Replication*160", raw)
        assertEquals(listOf("원석" to 20, "Geode of Replication" to 160), Redeem.rewardItems(raw!!))
        assertEquals(listOf("모라" to 10000, "영웅의 경험" to 2), Redeem.rewardItems("[[Mora]]*10,000;Hero's Wit*2"))
    }

    @Test fun mapsRetcodes() {
        assertEquals(RedeemStatus.REDEEMED, Redeem.statusOf(0))
        assertEquals(RedeemStatus.EXPIRED, Redeem.statusOf(-2001))
        assertEquals(RedeemStatus.USED, Redeem.statusOf(-2017))
        assertEquals(RedeemStatus.NOT_LOGGED_IN, Redeem.statusOf(-1071))
        assertEquals(RedeemStatus.TOO_FAST, Redeem.statusOf(-2016))
    }
}

class RewardHistoryTest {
    @Test fun parsesAwardHistory() {
        val json = JSONObject("""{"retcode":0,"data":{"total":2,"list":[
            {"id":"11","name":"원석","cnt":20,"created_at":"2026-10-18 01:02:03"},
            {"id":"","name":"모라","cnt":5000,"created_at":"1792249323"}]}}""")
        val entries = RewardHistory.parseAwards(json)
        assertEquals(RewardEntry("11", "원석", 20, "2026-10-18"), entries[0])
        assertEquals("모라", entries[1].name)
        assertEquals("1792249323|모라|5000", entries[1].key)
        assertEquals(10, entries[1].date.length)
        assertEquals("2026년 10월", RewardHistory.monthLabel("2026-10"))
        assertEquals("10월 8일", RewardHistory.dayLabel("2026-10-08"))
    }

    private fun e(key: String) = RewardEntry(key, "원석", 20, "2026-10-18")

    @Test fun unseenAreThoseAboveTheSeenMarker() {
        val newestFirst = listOf(e("5"), e("4"), e("3"), e("2"))
        assertEquals(2, RewardHistory.unseenAwards(newestFirst, seenKey = "3"))
        assertEquals(0, RewardHistory.unseenAwards(newestFirst, seenKey = "5"))
        // 확인 표시가 목록 밖이면(그 뒤로 많이 받음) 전부 새것, 기준이 없으면(처음) 0
        assertEquals(4, RewardHistory.unseenAwards(newestFirst, seenKey = "1"))
        assertEquals(4, RewardHistory.unseenAwards(newestFirst, seenKey = ""))
        assertEquals(0, RewardHistory.unseenAwards(newestFirst, seenKey = null))
    }

    @Test fun unseenCodesAfterSeenTime() {
        assertEquals(1, RewardHistory.unseenCodes(listOf(RedeemedCode("A", 300L, null), RedeemedCode("B", 100L, null)), seenAt = 200L))
    }

    @Test fun monthSummaryCountsRedeemedCodes() {
        fun at(month: Int, day: Int) = java.time.LocalDate.of(2026, month, day).atTime(12, 0).atZone(ServerClock.ZONE).toInstant().toEpochMilli()
        val entries = listOf(RewardEntry("2", "모라", 5000, "2026-12-02"), RewardEntry("1", "영웅의 경험", 2, "2026-12-01"),
            RewardEntry("0", "원석", 20, "2026-11-30"))
        val codes = listOf(
            RedeemedCode("TSARITSA", at(12, 29), "Primogem*30;Mora*20000;Hero's Wit*2"),
            RedeemedCode("QIZSPTZEZGVG", at(12, 20), null),
            RedeemedCode("OLDCODE", at(11, 30), "Primogem*60"),
        )
        val s = RewardHistory.monthSummary(entries, codes, "2026-12")
        // 리딤 원석 30이 들어가고, 지난달 출석·코드는 빠진다.
        assertEquals(30, s.primogems)
        assertEquals(25000, s.mora)
        assertEquals(1, s.otherKinds)
        assertEquals(listOf("영웅의 경험" to 4), s.totals.filter { it.first == "영웅의 경험" })
        assertEquals(2, s.attendance)
        assertEquals(2, s.codes)
        assertEquals(1, s.unknownCodes)
    }

    /** 12월 출석 달력 순서(호요랩 실제 값). 4·11·18일째가 원석 20. */
    private val december = listOf("모험가의\u00A0경험" to 3, "정제용\u00A0광물" to 3, "모라" to 5000, "원석" to 20, "달콤달콤 닭고기 스튜" to 3,
        "모험가의\u00A0경험" to 2, "모라" to 8000, "모험가의\u00A0경험" to 3, "정제용\u00A0광물" to 3, "모라" to 5000, "원석" to 20, "무완자 튀김" to 3,
        "모험가의\u00A0경험" to 2, "모라" to 8000, "모험가의\u00A0경험" to 5, "정제용\u00A0광물" to 5, "모라" to 5000, "원석" to 20, "어부 토스트" to 3,
        "모험가의\u00A0경험" to 3, "모라" to 8000, "모험가의\u00A0경험" to 5, "정제용\u00A0광물" to 5, "모라" to 5000, "영웅의\u00A0경험" to 3, "행인두부" to 3,
        "모험가의\u00A0경험" to 3, "영웅의\u00A0경험" to 3, "모라" to 5000)

    /** 12월 1일부터 29일까지 매일 출석한 기록(최신순), 호요랩처럼 한 쪽에 10건씩. */
    private fun decemberPage(page: Int): JSONObject {
        val newestFirst = december.mapIndexed { i, (name, cnt) -> Triple(i + 1, name, cnt) }.reversed()
        val list = newestFirst.drop((page - 1) * 10).take(10).joinToString(",") { (day, name, cnt) ->
            """{"id":"$day","name":"$name","cnt":$cnt,"created_at":"2026-12-${"%02d".format(day)} 00:10:00"}"""
        }
        return JSONObject("""{"retcode":0,"data":{"total":412,"list":[$list]}}""")
    }

    @Test fun monthTotalsReadEveryPageEvenWhenPagesHoldTen() {
        val entries = mutableListOf<RewardEntry>()
        for (page in 1..RewardHistory.MONTH_PAGES) {
            val json = decemberPage(page)
            val got = RewardHistory.parseAwards(json)
            entries += got
            if (got.isEmpty() || !RewardHistory.needsMorePages(entries, json.getJSONObject("data").getInt("total"), "2026-12", page)) break
        }
        // 예전에는 첫 쪽(10건, 20~29일째)만 읽어 원석 0, 모라 18,000이 됐다.
        val s = RewardHistory.monthSummary(entries, emptyList(), "2026-12")
        assertEquals(29, s.attendance)
        assertEquals(60, s.primogems)
        assertEquals(49000, s.mora)
    }

    @Test fun nonBreakingSpacesMergeWithRedeemItemNames() {
        assertEquals("영웅의 경험", RewardHistory.itemName("영웅의\u00A0경험"))
        val entry = RewardHistory.parseAwards(JSONObject("""{"data":{"list":[{"id":"1","name":"영웅의\u00A0경험","cnt":3,"created_at":"2026-12-25 00:10:00"}]}}"""))
        val code = RedeemedCode("TSARITSA", java.time.LocalDate.of(2026, 12, 29).atTime(12, 0).atZone(ServerClock.ZONE).toInstant().toEpochMilli(), "Hero's Wit*2")
        val s = RewardHistory.monthSummary(entry, listOf(code), "2026-12")
        assertEquals(listOf("영웅의 경험" to 5), s.totals)
        assertEquals("모험가의 경험", CheckInCalendar.parseAwards(JSONObject("""{"data":{"awards":[{"name":"모험가의\u00A0경험","cnt":3}]}}"""))[0].name)
    }

    @Test fun totalsPutPrimogemFirstAndFormat() {
        val totals = RewardHistory.totals(listOf("모라" to 5000, "원석" to 20, "모라" to 5000, "영웅의 경험" to 2, "원석" to 40))
        assertEquals(listOf("원석" to 60, "모라" to 10000, "영웅의 경험" to 2), totals)
        assertEquals("원석 ×60 · 모라 ×10,000 외 1종", RewardHistory.formatTotals(totals, max = 2))
        assertEquals(null, RewardHistory.formatTotals(emptyList()))
    }
}

class CheckInCalendarTest {
    @Test fun compactCounts() {
        assertEquals("20", CheckInCalendar.compact(20))
        assertEquals("5천", CheckInCalendar.compact(5000))
        assertEquals("1만", CheckInCalendar.compact(10000))
        assertEquals("1.5만", CheckInCalendar.compact(15000))
    }

    @Test fun parsesAwardsAndRoundTrips() {
        val home = JSONObject("""{"retcode":0,"data":{"month":10,"awards":[{"name":"원석","cnt":20},{"name":"모라","cnt":5000}]}}""")
        val slots = CheckInCalendar.parseAwards(home)
        assertEquals(listOf(CalendarSlot("원석", 20), CalendarSlot("모라", 5000)), slots)
        assertEquals(slots, CheckInCalendar.fromJson(CheckInCalendar.toJson(slots)))
    }

    @Test fun publicCodesForLoggedOutScreen() {
        val wiki = JSONObject(javaClass.getResource("/wiki_promotional_code.json")!!.readText())
        val codes = PublicCodes.from(wiki, listOf("OFFICIAL1"), java.time.LocalDate.of(2026, 10, 18))
        assertTrue(codes.isNotEmpty())
        assertEquals(codes.map { it.code }.distinct(), codes.map { it.code })
        assertTrue(codes.first().code == "OFFICIAL1" && codes.first().official)
        assertEquals("전 서버", PublicCodes.serverLabel(listOf("G")))
        assertEquals("아시아", PublicCodes.serverLabel(listOf("SEA")))
        assertEquals("미국·유럽", PublicCodes.serverLabel(listOf("NA", "EU")))
        assertEquals(null, PublicCodes.serverLabel(listOf("CN")))
        assertTrue(codes[1].reward!!.isNotEmpty())
        assertEquals("https://genshin.hoyoverse.com/m/ko/gift?code=OPERACOLLAB", PublicCodes.giftUrl("OPERACOLLAB"))
    }

    @Test fun newCodeAlertsSkipFirstCheck() {
        val codes = listOf(PublicCode("AAA111", null, "전 서버"), PublicCode("BBB222", null, "전 서버"))
        assertEquals(emptyList<PublicCode>(), PublicCodes.newCodes(codes, emptySet(), first = true))
        assertEquals(listOf("BBB222"), PublicCodes.newCodes(codes, setOf("AAA111"), first = false).map { it.code })
        // 다른 사이트에만 있는 확인 안 된 코드는 알리지 않는다.
        val unverified = listOf(PublicCode("CCC333", null, "전 서버", unverified = true))
        assertEquals(emptyList<PublicCode>(), PublicCodes.newCodes(unverified, emptySet(), first = false))
    }

    @Test fun siteCodesList() {
        val json = JSONObject("""{"codes":[
          {"code":"HOUROFRUIN","server":"전 서버","reward":"원석 ×100 · 정제용 마법 광석 ×10","discovered":"2026-10-23","expiry":"2026-10-26","live":true,"old":false},
          {"code":"OLDCODE1234","server":"아시아","reward":null,"discovered":"2026-08-01","expiry":null,"live":false,"old":true},
          {"code":"NOTONWIKI12","server":"전 서버","reward":"원석 ×60","discovered":null,"expiry":null,"live":false,"unverified":true,"old":false}]}""")
        val codes = PublicCodes.fromSite(json)
        assertEquals(listOf("HOUROFRUIN", "OLDCODE1234", "NOTONWIKI12"), codes.map { it.code })
        assertTrue(codes[2].unverified && !codes[0].unverified)
        assertTrue(codes[0].official && !codes[0].old)
        assertEquals(java.time.LocalDate.of(2026, 10, 26), codes[0].expiry)
        assertEquals("원석 ×100 · 정제용 마법 광석 ×10", PublicCodes.rewardText(codes[0].reward))
        assertTrue(codes[1].old && codes[1].reward == null && codes[1].expiry == null)
    }

    @Test fun siteCodesForAutoRedeem() {
        val json = JSONObject("""{"codes":[
          {"code":"QYJWQVRI39BE","server":"전 서버","unverified":false},
          {"code":"asiaonly123","server":"아시아"},
          {"code":"NOTONWIKI12","server":"전 서버","unverified":true}]}""")
        assertEquals(listOf("QYJWQVRI39BE", "NOTONWIKI12"), Redeem.siteCodes(json))
        assertEquals(emptyList<String>(), Redeem.siteCodes(JSONObject("{}")))
    }

    @Test fun summaryWhenNothingRedeemed() {
        val attempts = listOf(RedeemStatus.USED, RedeemStatus.EXPIRED, RedeemStatus.USED).mapIndexed { i, st -> RedeemAttempt("CODE$i", st, "", null) }
        val text = Redeem.summary(RedeemReport(3, attempts))
        assertEquals("받을 새 코드 없음: 3개 넣어 봄 (이미 받았거나 마감 2 · 만료 1)", text)
        assertEquals("받을 새 코드 없음", text.substringBefore(":"))
    }
}
