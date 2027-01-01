package kr.sumi.checkin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** 호요랩 전적의 내 캐릭터 하나. image는 전적이 주는 256px 얼굴 그림. */
data class OwnedCharacter(
    val id: Int,
    val name: String,
    /** 원소 영문 이름(소문자), 예: "dendro". */
    val element: String,
    val rarity: Int,
    val level: Int,
    val fetter: Int,
    val constellation: Int,
    val image: String,
)

/**
 * 로비형 홈(고르는 기능). 최애 캐릭터를 정하면 그 원소 색으로 화면이 바뀌고, 배경으로
 * 공식 그림(호요랩 위키의 세로 그림, 공식 서버에서 받아 폰에만 저장) · 내 사진 · 원소 무늬 중 하나를 쓴다.
 *
 * 저작권 위험을 줄이려고: 기본은 카드형이고 로비형은 사용자가 켤 때만, 공식 그림은 앱에 넣지 않고 받아만 보여 주며,
 * 사이트 설정(config.json)으로 앱 업데이트 없이 공식 그림을 모두 끌 수 있다(끄면 내 사진이나 원소 무늬로 바뀐다).
 * 스토어·아이콘·홍보 이미지에는 쓰지 않는다.
 */
object Lobby {
    const val STYLE_CARD = "card"
    const val STYLE_LOBBY = "lobby"
    const val BG_OFFICIAL = "official"
    const val BG_PHOTO = "photo"
    const val BG_PATTERN = "pattern"

    /** 공식 그림 끄기 스위치 등 앱 설정. 사이트에 두어 앱 업데이트 없이 바꾼다. */
    private const val CONFIG_URL = "https://apps.sumi.kr/checkin/data/config.json"
    private const val INDEX_URL = "https://bbs-api-os.hoyolab.com/game_record/genshin/api/index"
    private const val WIKI_LIST = "https://sg-wiki-api.hoyolab.com/hoyowiki/genshin/wapi/get_entry_page_list"
    private const val WIKI_PAGE = "https://sg-wiki-api-static.hoyolab.com/hoyowiki/genshin/wapi/entry_page?entry_page_id="
    private const val PREFS = "lobby"
    private const val DAY_MS = 24 * 60 * 60_000L

    val ELEMENT_KO = mapOf(
        "anemo" to "바람", "geo" to "바위", "electro" to "번개", "dendro" to "풀",
        "hydro" to "물", "pyro" to "불", "cryo" to "얼음",
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun dir(context: Context) = File(context.filesDir, "lobby").apply { mkdirs() }
    fun photoFile(context: Context) = File(dir(context), "photo.jpg")

    // ---------- 공식 그림 끄기 스위치 ----------

    /** 공식 그림을 써도 되는지(사이트 설정). 받아 둔 값이 없으면 true. */
    fun officialArtAllowed(context: Context) = prefs(context).getBoolean("official_art", true)

    /** 캐릭터 음성을 써도 되는지: 공식 자료 전체 스위치와 음성만 따로 끄는 스위치(officialVoices) 둘 다 켜져 있을 때. */
    fun officialVoicesAllowed(context: Context) = officialArtAllowed(context) && prefs(context).getBoolean("official_voices", true)

    /** 사이트 설정을 12시간에 한 번 받아 둔다. 실패하면 받아 둔 값을 그대로 쓴다. */
    fun refreshConfig(context: Context) {
        val p = prefs(context)
        if (System.currentTimeMillis() - p.getLong("config_at", 0) < DAY_MS / 2) return
        try {
            val json = JSONObject(get(CONFIG_URL))
            p.edit().putBoolean("official_art", json.optBoolean("lobbyOfficialArt", true))
                .putBoolean("official_voices", json.optBoolean("officialVoices", true))
                .putLong("config_at", System.currentTimeMillis()).apply()
            // 음성이 꺼졌으면 폰에 둔 음성도 지운다.
            if (!officialVoicesAllowed(context)) clearVoiceCache(context)
        } catch (e: Exception) {
        }
    }

    // ---------- 내 캐릭터 ----------

    internal fun parseCharacters(json: JSONObject): List<OwnedCharacter> {
        val list = json.optJSONObject("data")?.optJSONArray("avatars") ?: return emptyList()
        return (0 until list.length()).map { list.getJSONObject(it) }.map {
            OwnedCharacter(
                id = it.optInt("id"),
                name = it.optString("name"),
                element = it.optString("element").lowercase(),
                rarity = it.optInt("rarity"),
                level = it.optInt("level"),
                fetter = it.optInt("fetter"),
                constellation = it.optInt("actived_constellation_num"),
                image = it.optString("image"),
            )
        }.filter { it.name.isNotEmpty() }
    }

    /** 받아 둔 내 캐릭터 목록(계정별). */
    fun cachedCharacters(context: Context, store: Store): List<OwnedCharacter> {
        val raw = prefs(context).getString("chars_${store.accountId}", null) ?: return emptyList()
        // 같은 글이면 다시 풀지 않는다(화면을 그릴 때마다 부른다).
        charsMemo[store.accountId]?.let { (k, v) -> if (k === raw || k == raw) return v }
        return parseCharacters(JSONObject(raw)).also { charsMemo[store.accountId] = raw to it }
    }

    private val charsMemo = java.util.concurrent.ConcurrentHashMap<String, Pair<String, List<OwnedCharacter>>>()

    /** 내 캐릭터 목록을 호요랩 전적에서 받는다(하루에 한 번까지). 네트워크 오류는 IOException. */
    @Throws(IOException::class)
    fun refreshCharacters(context: Context, store: Store, force: Boolean = false): List<OwnedCharacter> {
        val p = prefs(context)
        val key = "chars_${store.accountId}"
        if (!force && System.currentTimeMillis() - p.getLong("${key}_at", 0) < DAY_MS) return cachedCharacters(context, store)
        val client = CheckInClient(store.cookie ?: return emptyList())
        val role = store.redeemRole ?: store.accountRole ?: return emptyList()
        // 캐릭터 이름을 최애·위키 문서·복각표의 열쇠로 쓰므로 앱 언어와 상관없이 한국어로 받는다(보일 때는 CharNames).
        val json = client.get("$INDEX_URL?server=${role.region}&role_id=${role.uid}", Notes.headers(DataLang.KO))
        if (json.optInt("retcode", -1) != 0) throw IOException(json.optString("message"))
        // 캐릭터 목록에 쓰는 부분만 저장한다(전적 전체는 크다).
        val slim = JSONObject().put("data", JSONObject().put("avatars", json.optJSONObject("data")?.optJSONArray("avatars") ?: org.json.JSONArray()))
        p.edit().putString(key, slim.toString()).putLong("${key}_at", System.currentTimeMillis()).apply()
        return parseCharacters(json)
    }

    // ---------- 복각표 얼굴 그림 ----------

    private const val FACES_URL = "https://apps.sumi.kr/checkin/data/faces.json"
    private val faceMemory = android.util.LruCache<String, Bitmap>(128)

    // ---------- 출석 보상 아이템 그림 ----------

    private val itemMemory = android.util.LruCache<String, Bitmap>(64)
    private fun itemFile(context: Context, url: String) = File(File(context.cacheDir, "items").apply { mkdirs() }, "${url.hashCode().toUInt()}.png")

    /** 받아 둔 아이템 그림만(받지 않는다). 공식 그림이 꺼져 있거나 없으면 null. */
    fun cachedItemIcon(context: Context, url: String): Bitmap? {
        if (!url.startsWith("https://") || !officialArtAllowed(context)) return null
        itemMemory.get(url)?.let { return it }
        val file = itemFile(context, url)
        return if (file.exists()) BitmapFactory.decodeFile(file.path)?.also { itemMemory.put(url, it) } else null
    }

    private val itemLoader = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "item-icons").apply { isDaemon = true } }
    // 받는 중인 그림 주소 → 다 받으면 알려 줄 곳들. 받는 사이 화면을 다시 그려 같은 그림을 또 찾아도 새 화면에 그림이 들어간다.
    private val itemWaiting = mutableMapOf<String, MutableList<(Bitmap) -> Unit>>()

    /** 받아 두지 않은 아이템 그림을 배경에서 받아 [done]을 화면 스레드에서 부른다. 같은 그림은 한 번만 받는다. */
    fun itemIconAsync(context: Context, url: String, done: (Bitmap) -> Unit) {
        if (!url.startsWith("https://") || !officialArtAllowed(context)) return
        synchronized(itemWaiting) {
            itemWaiting[url]?.let { it += done; return }
            itemWaiting[url] = mutableListOf(done)
        }
        val app = context.applicationContext ?: context
        itemLoader.execute {
            val bmp = itemIcon(app, url)
            val waiting = synchronized(itemWaiting) { itemWaiting.remove(url) }.orEmpty()
            if (bmp != null) android.os.Handler(android.os.Looper.getMainLooper()).post { waiting.forEach { it(bmp) } }
        }
    }

    // ---------- 위키 아이템 그림(레진·선계 화폐 등, 출석 달력에 없는 것) ----------

    /** 호요랩 위키 항목 번호: 퓨어 레진(Original Resin), 선계 화폐(Realm Currency). */
    const val WIKI_ITEM_RESIN = "2970"
    const val WIKI_ITEM_REALM_CURRENCY = "3678"

    /** 받아 둔 위키 아이템 그림만(받지 않는다). 공식 그림이 꺼져 있거나 아직 없으면 null. */
    fun cachedWikiItemIcon(context: Context, entryId: String): Bitmap? =
        prefs(context).getString("wiki_item_$entryId", null)?.let { cachedItemIcon(context, it) }

    /**
     * 위키 항목의 그림 주소를 찾아(7일 동안 기억) 그림을 받아 둔다. 네트워크라 배경 스레드에서.
     * 공식 그림이 꺼져 있거나 받지 못하면 null(부르는 쪽은 직접 그린 아이콘을 쓴다).
     */
    fun wikiItemIcon(context: Context, entryId: String): Bitmap? {
        if (!officialArtAllowed(context)) return null
        val p = prefs(context)
        val known = p.getString("wiki_item_$entryId", null)
        val url = known?.takeIf { System.currentTimeMillis() - p.getLong("wiki_item_${entryId}_at", 0) < 7 * DAY_MS } ?: try {
            JSONObject(get(WIKI_PAGE + entryId)).optJSONObject("data")?.optJSONObject("page")?.optString("icon_url")
                ?.takeIf { it.startsWith("https://") }
                ?.also { p.edit().putString("wiki_item_$entryId", it).putLong("wiki_item_${entryId}_at", System.currentTimeMillis()).apply() }
        } catch (e: Exception) {
            null
        } ?: known ?: return null
        return itemIcon(context, url)
    }

    /** 호요랩 출석 보상 아이템 그림(작은 PNG)을 받아 임시 저장 공간에 둔다. 네트워크라 배경 스레드에서. */
    fun itemIcon(context: Context, url: String): Bitmap? {
        cachedItemIcon(context, url)?.let { return it }
        if (!url.startsWith("https://") || !officialArtAllowed(context)) return null
        return try {
            saveImage(itemFile(context, url), getBytes(url))
            cachedItemIcon(context, url)
        } catch (e: Exception) {
            null
        }
    }

    /** 저장해 둔 얼굴 그림만(받지 않는다). 공식 그림이 꺼져 있으면 null. 화면을 바로 그릴 때 쓴다. */
    fun cachedFace(context: Context, ko: String): Bitmap? {
        if (!officialArtAllowed(context)) return null
        faceMemory.get(ko)?.let { return it }
        val file = File(File(dir(context), "faces"), "${ko.hashCode().toUInt()}.webp")
        return if (file.exists()) BitmapFactory.decodeFile(file.path)?.also { faceMemory.put(ko, it) } else null
    }

    /**
     * 복각표 얼굴 그림(호요랩 위키의 공식 그림, 사이트의 faces.json에 주소). 받아서 128px로 줄여 폰에만 저장한다(장당 수 KB).
     * 공식 그림이 꺼져 있거나 주소가 없으면 null(원소 아이콘으로 보인다).
     */
    fun face(context: Context, ko: String): Bitmap? {
        cachedFace(context, ko)?.let { return it }
        if (!officialArtAllowed(context)) return null
        val url = faceUrls(context, ko)[ko] ?: return null
        return try {
            val bytes = getBytes(url)
            val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val small = Bitmap.createScaledBitmap(src, 128, 128 * src.height / src.width, true)
            val dir = File(dir(context), "faces").apply { mkdirs() }
            File(dir, "${ko.hashCode().toUInt()}.webp").outputStream().use {
                @Suppress("DEPRECATION")
                small.compress(if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP, 85, it)
            }
            faceMemory.put(ko, small)
            small
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 사이트의 얼굴 그림 주소 목록(일주일에 한 번 받는다). 찾는 캐릭터([want])가 목록에 없으면(새 캐릭터·새로 넣은 4성 등)
     * 받은 지 한 시간이 지났을 때 일찍 다시 받는다.
     */
    private fun faceUrls(context: Context, want: String? = null): Map<String, String> {
        val p = prefs(context)
        val cached = p.getString("faces", null)
        val age = System.currentTimeMillis() - p.getLong("faces_at", 0)
        val fresh = cached != null && age < 7 * DAY_MS && (want == null || JSONObject(cached).has(want) || age < 60 * 60_000L)
        val json = if (fresh) JSONObject(cached!!)
        else try {
            JSONObject(get(FACES_URL)).also { p.edit().putString("faces", it.toString()).putLong("faces_at", System.currentTimeMillis()).apply() }
        } catch (e: Exception) {
            cached?.let { JSONObject(it) } ?: return emptyMap()
        }
        return json.keys().asSequence().associateWith { json.optString(it) }
    }

    // ---------- 알림의 큰 최애 그림 ----------

    private const val PORTRAITS_URL = "https://apps.sumi.kr/checkin/data/portraits.json"

    /** 알림 그림 두 가지: 접힌 알림의 2:1 띠(머리 전체), 펼친 알림의 4:3(얼굴과 어깨). */
    class NotifArt(val small: Bitmap, val big: Bitmap)

    private fun notifArtFile(context: Context, kind: String) = File(dir(context), "notif_art_$kind.png")

    /** 알림에 붙일 최애 그림. 받아 둔 것만 쓴다(알림은 바로 만들어야 하니까). 없거나 공식 그림이 꺼져 있으면 null. */
    fun cachedNotifArt(context: Context, name: String): NotifArt? {
        if (!officialArtAllowed(context) || prefs(context).getString("notif_art_name", null) != name) return null
        val small = notifArtFile(context, "small").takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) } ?: return null
        val big = notifArtFile(context, "big").takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) } ?: return null
        return NotifArt(small, big)
    }

    /**
     * 최애의 공식 세로 그림을 받아 얼굴 둘레만 잘라 알림용으로 저장한다(최애 하나만, 수십 KB).
     * 얼굴 위치는 사이트가 매일 찾아 portraits.json에 둔다. 위치가 없는 캐릭터는 지우고 작은 얼굴 동그라미를 쓴다.
     */
    fun loadNotifArt(context: Context, name: String) {
        if (!officialArtAllowed(context)) return
        val p = prefs(context)
        val entry = (portraits(context) ?: return).optJSONObject(name)
        if (entry == null) {
            notifArtFile(context, "small").delete()
            notifArtFile(context, "big").delete()
            p.edit().remove("notif_art_name").remove("notif_art_pic").apply()
            return
        }
        val pic = entry.optString("pic")
        // 이미 만들어 둔 그림이면 그대로(파일이 있는지만 본다. 매번 풀어 보지 않는다).
        if (p.getString("notif_art_name", null) == name && p.getString("notif_art_pic", null) == pic &&
            notifArtFile(context, "small").exists() && notifArtFile(context, "big").exists()) return
        val face = entry.optJSONArray("face") ?: return
        try {
            val bytes = getBytes(pic)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 720) sample *= 2
            val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return
            val art = notifArts(src, FloatArray(4) { face.getDouble(it).toFloat() })
            notifArtFile(context, "small").outputStream().use { art.small.compress(Bitmap.CompressFormat.PNG, 100, it) }
            notifArtFile(context, "big").outputStream().use { art.big.compress(Bitmap.CompressFormat.PNG, 100, it) }
            p.edit().putString("notif_art_name", name).putString("notif_art_pic", pic).apply()
        } catch (e: Exception) {
        }
    }

    /** 세로 그림과 얼굴 상자로 알림 그림 두 가지를 만든다(여러 캐릭터 그림에서 머리가 잘리지 않게 맞춘 비율). */
    internal fun notifArts(src: Bitmap, face: FloatArray) =
        NotifArt(notifArt(src, face, 288, 144, 2.2f, 0.3f), notifArt(src, face, 384, 288, 2.7f, 0.2f))

    /**
     * 얼굴 상자(그림 크기에 대한 비율: 왼, 위, 오른, 아래) 둘레를 [outW]x[outH]로 자른다. 높이는 얼굴 높이의 [heightFaces]배,
     * 가운데는 얼굴 중심에서 얼굴 높이의 [up]배만큼 위(머리카락·모자가 잘리지 않게). 왼쪽은 글자 쪽으로 서서히 투명, 모서리는 둥글게.
     */
    private fun notifArt(src: Bitmap, face: FloatArray, outW: Int, outH: Int, heightFaces: Float, up: Float): Bitmap {
        val w = src.width.toFloat()
        val h = src.height.toFloat()
        val faceH = (face[3] - face[1]) * h
        var cropH = minOf(h, faceH * heightFaces)
        val cropW = minOf(w, cropH * outW / outH)
        cropH = cropW * outH / outW
        val cx = (face[0] + face[2]) / 2 * w
        val cy = (face[1] + face[3]) / 2 * h - faceH * up
        val x0 = (cx - cropW / 2).coerceIn(0f, w - cropW)
        val y0 = (cy - cropH / 2).coerceIn(0f, h - cropH)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        val dst = android.graphics.RectF(0f, 0f, outW.toFloat(), outH.toFloat())
        val radius = outH * 0.1f
        c.drawRoundRect(dst, radius, radius, paint)
        paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
        c.drawBitmap(src, android.graphics.Rect(x0.toInt(), y0.toInt(), (x0 + cropW).toInt(), (y0 + cropH).toInt()), dst, paint)
        paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        paint.shader = android.graphics.LinearGradient(0f, 0f, outW * 0.4f, 0f,
            intArrayOf(0x00000000, 0x99000000.toInt(), 0xFF000000.toInt()), floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(dst, paint)
        return out
    }

    /** 사이트의 얼굴 위치 목록(하루에 한 번 받는다). 못 받으면 지난 것, 그것도 없으면 null. */
    /** 받아 둔 얼굴 위치만(받지 않는다): 최애의 세로 그림에서 얼굴이 있는 곳(비율). 로비 말풍선이 얼굴을 피하는 데 쓴다. */
    fun portraitFace(context: Context, name: String): android.graphics.RectF? {
        val raw = prefs(context).getString("portraits", null) ?: return null
        val json = portraitsMemo?.takeIf { it.first == raw }?.second ?: try { JSONObject(raw) } catch (e: Exception) { return null }
        portraitsMemo = raw to json
        val f = json.optJSONObject(name)?.optJSONArray("face")?.takeIf { it.length() == 4 } ?: return null
        return android.graphics.RectF(f.optDouble(0).toFloat(), f.optDouble(1).toFloat(), f.optDouble(2).toFloat(), f.optDouble(3).toFloat())
    }

    private var portraitsMemo: Pair<String, JSONObject>? = null

    private fun portraits(context: Context): JSONObject? {
        val p = prefs(context)
        val cached = p.getString("portraits", null)
        if (cached != null && System.currentTimeMillis() - p.getLong("portraits_at", 0) < DAY_MS) return JSONObject(cached)
        return try {
            JSONObject(get(PORTRAITS_URL)).also { p.edit().putString("portraits", it.toString()).putLong("portraits_at", System.currentTimeMillis()).apply() }
        } catch (e: Exception) {
            cached?.let { JSONObject(it) }
        }
    }

    // ---------- 그림 ----------

    /** 로비 배경으로 쓸 그림. 정한 방식대로 받거나(캐시) 읽고, 쓸 수 없으면 null(원소 무늬로 그린다). */
    fun background(context: Context, settings: AppSettings, maxWidth: Int): Bitmap? {
        val photo = photoFile(context)
        return when {
            settings.lobbyBackground == BG_PHOTO && photo.exists() -> decode(photo, maxWidth)
            settings.lobbyBackground == BG_OFFICIAL && officialArtAllowed(context) ->
                settings.favorite?.let { fav -> portraitFile(context, fav.name)?.let { decode(it, maxWidth) } }
            else -> null
        }
    }

    /** 저장해 둔 공식 세로 그림만(받지 않는다). 화면을 바로 그릴 때 쓴다. */
    fun cachedBackground(context: Context, settings: AppSettings, maxWidth: Int): Bitmap? {
        val photo = photoFile(context)
        return when {
            settings.lobbyBackground == BG_PHOTO && photo.exists() -> decode(photo, maxWidth)
            settings.lobbyBackground == BG_OFFICIAL && officialArtAllowed(context) ->
                settings.favorite?.let { fav -> File(dir(context), portraitName(fav.name)).takeIf { it.exists() }?.let { decode(it, maxWidth) } }
            else -> null
        }
    }

    private fun portraitName(name: String) = "portrait_${name.hashCode().toUInt()}.jpg"

    /** 호요랩 위키 캐릭터 문서의 갤러리 세로 그림을 받아 저장한다(한 번만). 못 찾으면 null. */
    private fun portraitFile(context: Context, name: String): File? {
        val file = File(dir(context), portraitName(name))
        if (file.exists()) return file
        return try {
            val url = wikiPortraitUrl(context, name) ?: return null
            val bytes = getBytes(url)
            // 다른 캐릭터 그림은 지운다(최애 하나만 둔다).
            dir(context).listFiles { f -> f.name.startsWith("portrait_") }?.forEach { it.delete() }
            saveImage(file, bytes)
            file
        } catch (e: Exception) {
            null
        }
    }

    private fun wikiPortraitUrl(context: Context, name: String): String? = wikiPage(context, name)?.let { (id, page) ->
        // 같은 문서에 있는 대사도 이때 저장해 둔다(문서를 두 번 받지 않게).
        saveVoicesFrom(context, name, id, page)
        galleryPortrait(page)
    }

    /** 호요랩 위키의 캐릭터 한 명: 한국어 이름, 문서 번호, 원소(영문 소문자, 모르면 빈 문자열), 얼굴 그림 주소, 등급(5·4, 모르면 0). */
    data class WikiCharacter(val name: String, val id: String, val element: String, val icon: String, val rarity: Int = 0)

    /** 위키 목록 한 쪽의 항목들. 여행자·별인형처럼 기원에서 얻지 않는 캐릭터는 뺀다. */
    internal fun parseWikiList(items: org.json.JSONArray): List<WikiCharacter> = (0 until items.length()).map { items.getJSONObject(it) }.mapNotNull { o ->
        val name = o.optString("name")
        if (name.isEmpty() || name.startsWith("여행자") || name.startsWith("별인형")) return@mapNotNull null
        val element = o.optJSONObject("filter_values")?.optJSONObject("character_vision")?.optJSONArray("value_types")
            ?.optJSONObject(0)?.optString("enum_string").orEmpty().lowercase().takeIf { it in ELEMENT_KO } ?: ""
        val rarity = o.optJSONObject("filter_values")?.optJSONObject("character_rarity")?.optJSONArray("values")?.optString(0)
            ?.filter { it.isDigit() }?.toIntOrNull() ?: 0
        WikiCharacter(name, o.optString("entry_page_id"), element, o.optString("icon_url").takeIf { it.startsWith("https://") } ?: "", rarity)
    }

    /**
     * 호요랩 위키의 전체 캐릭터(최근 캐릭터가 앞). 일주일에 한 번 받고, 못 받으면 지난 목록.
     * 아직 없는 최애를 고를 때와, 캐릭터 문서를 찾을 때 쓴다.
     */
    fun wikiCharacters(context: Context): List<WikiCharacter> {
        val p = prefs(context)
        val cached = p.getString("wiki_chars2", null)
        fun decode(text: String) = org.json.JSONArray(text).let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { WikiCharacter(it.optString("n"), it.optString("i"), it.optString("e"), it.optString("c"), it.optInt("r")) }
        }
        if (cached != null && System.currentTimeMillis() - p.getLong("wiki_chars2_at", 0) < 7 * DAY_MS) return decode(cached)
        return try {
            val list = wikiListPages(DataLang.KO).flatMap { parseWikiList(it) }
            if (list.isEmpty()) throw IOException("위키 목록이 비어 있어요")
            p.edit().putString("wiki_chars2", org.json.JSONArray(list.map { JSONObject().put("n", it.name).put("i", it.id).put("e", it.element).put("c", it.icon).put("r", it.rarity) }).toString())
                .putLong("wiki_chars2_at", System.currentTimeMillis()).apply()
            list
        } catch (e: Exception) {
            cached?.let { decode(it) }.orEmpty()
        }
    }

    /** 위키 캐릭터 목록의 쪽들(50명씩, 8쪽까지). [lang]은 목록 언어. */
    private fun wikiListPages(lang: String): List<org.json.JSONArray> {
        val pages = mutableListOf<org.json.JSONArray>()
        for (page in 1..8) {
            val body = """{"filters":[],"menu_id":"2","page_num":$page,"page_size":50,"use_es":true}"""
            val items = JSONObject(get(WIKI_LIST, body, lang)).optJSONObject("data")?.optJSONArray("list") ?: break
            pages += items
            if (items.length() < 50) break
        }
        return pages
    }

    // ---------- 캐릭터 이름(앱 언어) ----------

    /** 받아 둔 한국어 이름 → [lang] 이름. 없으면 빈 것. */
    fun cachedLocalNames(context: Context, lang: String): Map<String, String> = CharNames.decode(prefs(context).getString("names_$lang", null))

    /**
     * 앱 언어가 한국어가 아니면 위키 캐릭터 목록을 그 언어로도 받아(일주일에 한 번) 한국어 이름 → 그 언어 이름을 저장한다([CharNames]가 쓴다).
     * 두 목록은 문서 번호로 맞춘다. 실패하면 다음에 다시. 네트워크라 배경 스레드에서.
     */
    fun refreshLocalNames(context: Context) {
        if (!localNamesStale(context)) return
        val lang = DataLang.code()
        val p = prefs(context)
        try {
            val ko = wikiCharacters(context).takeIf { it.isNotEmpty() } ?: return
            val names = localNames(ko, wikiListPages(lang).flatMap { parseWikiNames(it).toList() }.toMap())
            if (names.isEmpty()) return
            p.edit().putString("names_$lang", JSONObject(names).toString()).putLong("names_${lang}_at", System.currentTimeMillis()).apply()
            CharNames.set(lang, names)
        } catch (e: Exception) {
        }
    }

    /** 앱 언어 캐릭터 이름을 (다시) 받아야 하는지. 한국어면 늘 false. */
    fun localNamesStale(context: Context): Boolean {
        val lang = DataLang.code()
        if (lang == DataLang.KO) return false
        val p = prefs(context)
        return !p.contains("names_$lang") || System.currentTimeMillis() - p.getLong("names_${lang}_at", 0) >= 7 * DAY_MS
    }

    /** 위키 목록 한 쪽의 문서 번호 → 이름(거르지 않는다). */
    internal fun parseWikiNames(items: org.json.JSONArray): Map<String, String> = (0 until items.length()).map { items.getJSONObject(it) }
        .mapNotNull { o -> o.optString("entry_page_id").takeIf { it.isNotEmpty() }?.let { it to o.optString("name").trim() } }
        .filter { it.second.isNotEmpty() }.toMap()

    /** 한국어 목록과 다른 언어 목록(문서 번호 → 이름)을 문서 번호로 맞춘 한국어 이름 → 그 언어 이름. */
    internal fun localNames(ko: List<WikiCharacter>, local: Map<String, String>): Map<String, String> =
        ko.mapNotNull { c -> local[c.id]?.let { c.name to it } }.toMap()

    /** 아직 없는 최애를 복각표의 '기다리는 캐릭터'(픽업 알림)에 넣는다(5성·4성). 복각표에 없는 캐릭터는 그대로. */
    fun watchRerun(context: Context, name: String) {
        Reruns.cached(context)?.byKo(name)?.let { Reruns.setWatched(context, it.name, true) }
    }

    /** 아직 없는 최애의 로비 한 줄: 픽업 중이면 그 소식, 아니면 마지막 픽업 뒤 지난 버전 수(복각표 자료). */
    fun waitingLine(context: Context, name: String, today: java.time.LocalDate) = waitingLine(Reruns.cached(context), name, today)

    internal fun waitingLine(data: RerunData?, name: String, today: java.time.LocalDate): String {
        val unmet = Text.get(R.string.lobby_waiting_unmet)
        if (data == null) return unmet
        val c = data.byKo(name) ?: return unmet
        when (data.phase(c, today)) {
            RerunPhase.NOW -> return Text.get(R.string.lobby_waiting_now)
            RerunPhase.SECOND_HALF, RerunPhase.LATER -> return Text.get(R.string.lobby_waiting_soon)
            else -> {}
        }
        val since = data.since(c, today) ?: return unmet
        if (since == 0) return Text.get(R.string.lobby_waiting_this_version)
        return Text.plural(R.plurals.lobby_waiting_since, since, since)
    }

    /** 호요랩 위키 캐릭터 문서 번호와 한국어 문서(이름으로 찾는다). 못 찾으면 null. */
    private fun wikiPage(context: Context, name: String): Pair<String, JSONObject>? {
        val id = wikiCharacters(context).firstOrNull { it.name == name }?.id?.takeIf { it.isNotEmpty() } ?: return null
        return id to JSONObject(get(WIKI_PAGE + id))
    }

    // ---------- 캐릭터 대사 ----------

    /**
     * 캐릭터 대사 한 줄: 제목(예: "아침 인사…"), 한국어 대사, 한국어 음성 주소(없을 수 있음),
     * 게임에서 열리는 호감도(0이면 처음부터), 스토리를 깨야 열리는지, 여행자 성별 전용인지,
     * 다른 언어 음성 주소(ja·zh·en → 주소).
     */
    data class VoiceLine(
        val title: String, val text: String, val audio: String?,
        val fetter: Int = 0, val story: Boolean = false, val gendered: Boolean = false,
        val others: Map<String, String> = emptyMap(),
    ) {
        /** 고른 음성 언어(ko·ja·zh·en)의 주소. 없거나 음성을 껐으면 null. */
        fun audioFor(language: String): String? = if (language == "ko") audio else others[language]
    }

    /** 음성 언어: 앱 설정 값 → 위키 음성 이름. */
    val VOICE_LANGUAGES = linkedMapOf("ko" to "한국어", "ja" to "일본어", "zh" to "중국어", "en" to "영어")

    /** 위키 대사 칸의 개방 조건(예: "호감도 Lv.4 달성 후 개방", "「물의 아이」 스토리 클리어"). 문단 하나가 통째로 조건(뒤에 ※주의가 붙기도)이거나 대사 끝에 붙어 있다. */
    private val UNLOCK_TAIL = Regex("(호감도|돌파) Lv\\.?\\s*「?\\d+」?\\s*달성 후 개방$")
    private val UNLOCK_PARAGRAPH = Regex("^((호감도|돌파) Lv|※|.{0,40}(스토리 (클리어|완료)|후 개방)$)")
    private val FETTER = Regex("호감도 Lv\\.?\\s*(\\d+)")
    private val GENDERED = Regex("\\(「[^」]*」 전용 음성\\)")

    /** 대사 칸(HTML) 하나를 대사와 개방 조건으로 나눈다. 조건은 문단(또는 줄) 하나이거나 대사 끝에 붙어 있다. 남은 줄은 한 칸 띄워 잇는다. */
    internal fun voiceLine(title: String, desc: String, audio: String?, others: Map<String, String> = emptyMap()): VoiceLine? {
        var fetter = 0
        var story = false
        val kept = mutableListOf<String>()
        val paragraphs = desc.replace(Regex("<br\\s*/?>|</p>"), "\n").replace(Regex("<[^>]+>"), "").replace("&nbsp;", " ").split("\n")
        for (raw in paragraphs) {
            var p = raw.trim()
            val conditions = mutableListOf<String>()
            UNLOCK_TAIL.find(p)?.let { conditions += it.value; p = p.substring(0, it.range.first).trim() }
            if (UNLOCK_PARAGRAPH.containsMatchIn(p)) { conditions += p; p = "" }
            for (c in conditions) {
                FETTER.find(c)?.let { fetter = maxOf(fetter, it.groupValues[1].toInt()) }
                if (c.contains("스토리") || c.contains("임무") || c.contains("클리어")) story = true
            }
            p = p.replace(GENDERED, "").trim()
            if (p.isNotEmpty()) kept += p
        }
        val text = kept.joinToString(" ")
        return if (text.isEmpty()) null else VoiceLine(title, text, audio, fetter, story, GENDERED.containsMatchIn(desc), others)
    }

    /** 위키 문서의 음성 한 줄 그대로: 제목, 대사 칸(HTML), 음성 언어 이름(문서 언어로 적힘) → 주소. */
    internal class WikiVoice(val title: String, val desc: String, val audios: Map<String, String>)

    /** 위키 문서의 음성(voice) 목록 그대로(대사가 비어 있는 줄도 둔다. 다른 언어 문서와 줄을 맞출 때 쓴다). */
    internal fun wikiVoices(page: JSONObject): List<WikiVoice> {
        val modules = page.optJSONObject("data")?.optJSONObject("page")?.optJSONArray("modules") ?: return emptyList()
        for (i in 0 until modules.length()) {
            val comps = modules.getJSONObject(i).optJSONArray("components") ?: continue
            for (j in 0 until comps.length()) {
                val comp = comps.getJSONObject(j)
                if (comp.optString("component_id") != "voice") continue
                val list = try { JSONObject(comp.optString("data", "{}")).optJSONArray("list") } catch (e: Exception) { null } ?: return emptyList()
                return (0 until list.length()).map { list.getJSONObject(it) }.map { v ->
                    val audios = v.optJSONArray("audios")
                    val byName = (0 until (audios?.length() ?: 0)).map { audios!!.getJSONObject(it) }
                        .associate { it.optString("name") to it.optString("url") }.filterValues { it.startsWith("https://") }
                    WikiVoice(v.optString("title").trim(), v.optString("desc"), byName)
                }
            }
        }
        return emptyList()
    }

    /** 위키 문서의 음성(voice) 목록. */
    internal fun voiceLines(page: JSONObject): List<VoiceLine> = voiceLines(wikiVoices(page))

    /**
     * 한국어 문서의 음성 줄로 대사를 만든다(제목·개방 조건·성별 표시는 한국어로 읽는다).
     * [foreign]이 있으면(앱 언어 문서) 같은 대사를 찾은 줄만 보일 글을 그 언어로 바꾼다([localTexts]).
     */
    internal fun voiceLines(list: List<WikiVoice>, foreign: List<WikiVoice>? = null): List<VoiceLine> {
        val texts = foreign?.let { localTexts(list, it) }
        return list.mapIndexedNotNull { i, v ->
            val others = VOICE_LANGUAGES.filterKeys { it != "ko" }.mapNotNull { (code, name) -> v.audios[name]?.let { code to it } }.toMap()
            voiceLine(v.title, v.desc, v.audios["한국어"], others)?.let { line -> texts?.getOrNull(i)?.let { line.copy(text = it) } ?: line }
        }
    }

    /**
     * 한국어 문서의 줄마다 같은 대사의 다른 언어 글(못 찾으면 null).
     * 두 문서는 줄 수·순서가 다를 수 있어(한 언어 문서에만 있는 대사) 음성 파일로 맞춘다: 위키는 같은 음성을 언어 문서마다
     * 다른 주소에 두기도 하지만 파일 이름 앞부분(내용 해시)은 같다. 음성으로 못 맞춘 줄은, 두 문서의 줄 수가 같고
     * 맞춘 줄이 모두 같은 자리에 있을 때만(순서가 같다는 증거) 같은 자리의 글을 쓴다.
     */
    internal fun localTexts(ko: List<WikiVoice>, foreign: List<WikiVoice>): List<String?> {
        // 음성 해시 → 다른 언어 줄 번호(두 줄에 같은 해시가 있으면 -1, 쓰지 않는다).
        val owner = HashMap<String, Int>()
        foreign.forEachIndexed { j, v -> for (k in audioKeys(v)) owner[k] = if (owner[k] == null || owner[k] == j) j else -1 }
        val match = ko.map { v -> audioKeys(v).mapNotNull { owner[it] }.filter { it >= 0 }.distinct().singleOrNull() }
        val sameOrder = ko.size == foreign.size && match.any { it != null } && match.withIndex().all { (i, j) -> j == null || j == i }
        return match.mapIndexed { i, j -> (j ?: i.takeIf { sameOrder })?.let { foreignText(foreign[it].desc) } }
    }

    /** 음성 주소의 내용 해시(파일 이름의 '_' 앞, 예: 12579cafd5419f067e6910167a586b66). 모양이 다르면 null. */
    internal fun audioKey(url: String) = url.substringAfterLast('/').substringBefore('_').takeIf { it.length >= 16 && it.all { c -> c.isLetterOrDigit() } }

    private fun audioKeys(v: WikiVoice) = v.audios.values.mapNotNull { audioKey(it) }.toSet()

    /** 다른 언어 위키의 개방 조건 문단: 일본어 "解放条件：好感度Lv.4", 영어 "Unlocks at Friendship Lv. 4"·'Complete "True Moon"', ※ 주의. */
    private val FOREIGN_UNLOCK = Regex("^(解放条件|※|Unlocks? (at|after) |Complete \"[^\"]*\"\\.?$)")
    private val FOREIGN_UNLOCK_TAIL = Regex("\\s*Unlocks? at (Friendship Lv\\.|Ascension Phase) ?\\d+$")

    /** 다른 언어 대사 칸(HTML)의 대사 글만(개방 조건 문단은 뺀다). 남은 문단은 한 칸 띄워 잇는다. 비면 null. */
    internal fun foreignText(desc: String): String? {
        val text = desc.replace(Regex("<br\\s*/?>|</p>"), "\n").replace(Regex("<[^>]+>"), "")
            .replace("&nbsp;", " ").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")
            .replace(Regex("&#(\\d+);")) { it.groupValues[1].toInt().toChar().toString() }.replace("&amp;", "&")
        return text.split("\n").map { it.trim().replace(FOREIGN_UNLOCK_TAIL, "").trim() }
            .filter { it.isNotEmpty() && !FOREIGN_UNLOCK.containsMatchIn(it) }
            .joinToString(" ").takeIf { it.isNotEmpty() }
    }

    /** 음성 언어(앱 설정 값) → 위키 언어. */
    private val VOICE_WIKI_LANG = mapOf("ko" to DataLang.KO, "ja" to DataLang.JA, "zh" to "zh-cn", "en" to DataLang.EN)

    /**
     * 말풍선 대사 글의 언어. 기본은 앱 언어. '대사도 음성 언어로'를 켰고 음성을 쓰면 음성 언어(일본어 음성이면 일본어 대사).
     * 중국어 위키 대사도 개방 조건 없이 대사만 있어서 그대로 쓴다.
     */
    fun lineLang(context: Context): String {
        val settings = AppSettings(context)
        if (settings.quoteFollowsVoice) VOICE_WIKI_LANG[settings.voiceLanguage]?.let { return it }
        return DataLang.code()
    }

    /** 대사 파일. 한국어는 예전 이름 그대로, 다른 언어는 이름에 언어를 넣는다(언어마다 따로 둔다). */
    private fun voicesFile(context: Context, name: String, lang: String = lineLang(context)) =
        File(dir(context), if (lang == DataLang.KO) "voices_v4_${name.hashCode().toUInt()}.json" else "voices_v4_${lang}_${name.hashCode().toUInt()}.json")

    /**
     * 한국어 문서로 대사를 만들어 저장한다. 앱 언어가 한국어가 아니면 같은 문서를 그 언어로 한 번 더 받아 보일 글만 바꾼다.
     * 그 문서를 못 받으면 한국어 대사만 저장해 두고(그동안 보인다) 다음에 다시 받는다.
     */
    private fun saveVoicesFrom(context: Context, name: String, id: String, page: JSONObject) {
        val lang = lineLang(context)
        val ko = wikiVoices(page)
        if (lang == DataLang.KO || !voicesFile(context, name, DataLang.KO).exists()) saveVoices(context, name, voiceLines(ko), DataLang.KO)
        if (lang == DataLang.KO || voicesFile(context, name, lang).exists()) return
        val foreign = try { wikiVoices(JSONObject(get(WIKI_PAGE + id, lang = lang))) } catch (e: Exception) { return }
        saveVoices(context, name, voiceLines(ko, foreign), lang)
    }

    private fun saveVoices(context: Context, name: String, lines: List<VoiceLine>, lang: String) {
        if (lines.isEmpty()) return
        // 다른 캐릭터 대사(와 예전 형식 파일)는 지운다(최애 하나만 둔다, 언어별 파일은 남긴다).
        val tail = "_${name.hashCode().toUInt()}.json"
        dir(context).listFiles { f -> f.name.startsWith("voices_") && !(f.name.startsWith("voices_v4_") && f.name.endsWith(tail)) }?.forEach { it.delete() }
        voicesFile(context, name, lang).writeText(org.json.JSONArray(lines.map {
            JSONObject().put("t", it.title).put("x", it.text).put("a", it.audio ?: "").put("f", it.fetter).put("s", it.story).put("g", it.gendered)
                .put("o", JSONObject(it.others))
        }).toString())
    }

    /**
     * 저장해 둔 최애 대사 전부(잠긴 것 포함). 공식 자료가 꺼져 있으면 비어 있다. 보여 줄 때는 [unlockedVoices].
     * 앱 언어 대사를 아직 못 받았으면 한국어 대사.
     */
    fun voices(context: Context, name: String): List<VoiceLine> {
        if (!officialArtAllowed(context)) return emptyList()
        val file = voicesFile(context, name).takeIf { it.exists() } ?: voicesFile(context, name, DataLang.KO)
        if (!file.exists()) return emptyList()
        // 화면을 그릴 때마다 부르므로, 파일이 그대로면 읽어 둔 것을 쓴다.
        val stamp = "${file.path}|${file.lastModified()}|${file.length()}"
        voicesMemo?.let { (k, v) -> if (k == stamp) return v }
        return readVoices(file).also { voicesMemo = stamp to it }
    }

    private var voicesMemo: Pair<String, List<VoiceLine>>? = null

    private fun readVoices(file: File): List<VoiceLine> {
        return try {
            val a = org.json.JSONArray(file.readText())
            (0 until a.length()).map { a.getJSONObject(it) }.map {
                val o = it.optJSONObject("o")
                VoiceLine(it.optString("t"), it.optString("x"), it.optString("a").ifEmpty { null }, it.optInt("f"), it.optBoolean("s"), it.optBoolean("g"),
                    o?.keys()?.asSequence()?.associateWith { k -> o.optString(k) }.orEmpty())
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 게임에서 이미 열렸을 대사만: 내 호감도(전적, 계정 중 가장 높은 것. 없으면 0)까지 열리는 것.
     * 스토리를 깨야 열리는 대사는 진행도를 알 수 없어 늘 빼고(스포일러), 여행자 성별 전용 대사와 너무 긴 대사도 뺀다.
     */
    fun unlockedVoices(context: Context, name: String): List<VoiceLine> {
        val fetter = AppSettings(context).accounts().maxOfOrNull { store -> cachedCharacters(context, store).firstOrNull { it.name == name }?.fetter ?: 0 } ?: 0
        return unlocked(voices(context, name), fetter)
    }

    /** 로비 말풍선에 접지 않고 보이는 대사 길이(글자). 이보다 길면 네 줄만 보이고 '전체 보기'로 펼친다. 60자가 넘으면 글자를 조금 작게 쓴다. */
    const val BUBBLE_MAX = 90

    internal fun unlocked(lines: List<VoiceLine>, fetter: Int) =
        lines.filter { !it.story && !it.gendered && it.fetter <= fetter && it.text.length <= 300 }

    /**
     * 음성 파일. 들은 대사만 받아 앱 임시 저장 공간에 두고 다시 쓴다(같은 대사를 또 눌러도 공식 서버에서 다시 받지 않게).
     * 지금 최애·음성 언어([owner]) 것만 남기고, 최애나 언어가 바뀌면 이전 것은 지운다. 한도는 두지 않는다(듣는 만큼은 사용자의 선택).
     * 시스템이 공간이 모자라면 비울 수 있고, 그러면 다음에 다시 받는다. 네트워크에서 받으니 배경 스레드에서 부른다. 실패하면 null.
     */
    fun voiceFile(context: Context, url: String, owner: String): File? {
        if (!url.startsWith("https://") || !officialVoicesAllowed(context)) return null
        val root = File(context.cacheDir, "voices")
        val dir = File(root, owner.hashCode().toUInt().toString())
        root.listFiles()?.filter { it != dir }?.forEach { it.deleteRecursively() }
        dir.mkdirs()
        val file = File(dir, "${url.hashCode().toUInt()}.wav")
        if (file.exists() && file.length() > 0) return file
        return try {
            val tmp = File(dir, file.name + ".part")
            tmp.writeBytes(getBytes(url))
            tmp.renameTo(file)
            file
        } catch (e: Exception) {
            null
        }
    }

    /** 폰에 둔 음성 크기(바이트). */
    fun voiceCacheBytes(context: Context): Long = File(context.cacheDir, "voices").walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun clearVoiceCache(context: Context) { File(context.cacheDir, "voices").deleteRecursively() }

    /** 앱 언어 대사를 아직 받지 않았는지([loadVoices]를 부를지). */
    fun needsVoices(context: Context, name: String) = officialArtAllowed(context) && !voicesFile(context, name).exists()

    /** 대사가 아직 없으면 받아 둔다(공식 그림을 안 써도 대사는 쓴다). */
    fun loadVoices(context: Context, name: String) {
        if (!needsVoices(context, name)) return
        try { wikiPage(context, name)?.let { (id, page) -> saveVoicesFrom(context, name, id, page) } } catch (e: Exception) {}
    }

    /** 상황에 맞는 대사 묶음(제목 앞부분으로 고른다). */
    fun pick(lines: List<VoiceLine>, vararg prefixes: String): List<VoiceLine> =
        lines.filter { l -> prefixes.any { l.title.startsWith(it) } }

    /**
     * 평소 이야기 대사(잡담·하고 싶은 이야기·취미·고민·자기 이야기·우리에 대해 등). 위키가 캐릭터마다 같은 제목을 쓴다.
     * 날씨 대사(실제 날씨와 어긋남)와 다른 캐릭터 이야기(분위기가 무거운 것이 섞임), 전투 대사는 넣지 않는다.
     */
    fun talk(lines: List<VoiceLine>, name: String): List<VoiceLine> {
        val names = listOf(name, name.split(" ").last()).distinct()
        val own = names.flatMap { listOf("${it}의 취미", "${it}의 고민", "${it}에 대해 알기", "${it} 자신에 대해") }
        return pick(lines, "잡담", "하고 싶은 이야기", "흥미있는 일", "좋아하는 음식", "우리에 대해", "「신의 눈」에 대해", *own.toTypedArray())
    }

    /** 시간대 공식 인사 묶음의 제목. */
    fun timeGreeting(hour: Int) = when (hour) { in 5..10 -> "아침 인사"; in 11..16 -> "점심 인사"; in 17..21 -> "저녁 인사"; else -> "굿나잇" }

    /** 인사 대사 하나: 반쯤은 시간대 공식 인사, 반쯤은 평소 이야기(공식 인사가 없으면 평소 이야기만). */
    fun greetingLine(lines: List<VoiceLine>, name: String, hour: Int, random: kotlin.random.Random = kotlin.random.Random): VoiceLine? {
        val official = pick(lines, timeGreeting(hour))
        val chat = talk(lines, name)
        val pool = if (official.isNotEmpty() && (chat.isEmpty() || random.nextBoolean())) official else chat
        return pool.randomOrNull(random) ?: pick(lines, "첫 만남").firstOrNull()
    }

    /** 위키 문서에서 갤러리(gallery_character)의 세로 그림 주소. */
    internal fun galleryPortrait(page: JSONObject): String? {
        val modules = page.optJSONObject("data")?.optJSONObject("page")?.optJSONArray("modules") ?: return null
        for (i in 0 until modules.length()) {
            val comps = modules.getJSONObject(i).optJSONArray("components") ?: continue
            for (j in 0 until comps.length()) {
                val comp = comps.getJSONObject(j)
                if (comp.optString("component_id") != "gallery_character") continue
                return JSONObject(comp.optString("data", "{}")).optString("pic").takeIf { it.startsWith("http") }
            }
        }
        return null
    }

    /** 전적의 작은 얼굴 그림(메뉴 화면 머리용). 받아서 저장해 둔다. */
    fun bust(context: Context, url: String, keep: Boolean = true): Bitmap? {
        if (!url.startsWith("http") || !officialArtAllowed(context)) return null
        val name = "bust_${url.hashCode().toUInt()}.png"
        val kept = File(dir(context), name)
        val temp = File(File(context.cacheDir, "busts").apply { mkdirs() }, name)
        return try {
            if (keep) {
                // 최애 것만 앱 저장 공간에 둔다(알림·위젯이 바로 쓴다). 이전 최애 것은 지운다.
                if (!kept.exists()) { if (temp.exists()) temp.copyTo(kept, overwrite = true) else saveImage(kept, getBytes(url)) }
                dir(context).listFiles { f -> f.name.startsWith("bust_") && f != kept }?.forEach { it.delete() }
                BitmapFactory.decodeFile(kept.path)
            } else {
                // 최애 고르기 화면의 다른 캐릭터들은 임시 저장 공간에(시스템이 비울 수 있다).
                val file = if (kept.exists()) kept else temp.also { if (!it.exists()) saveImage(it, getBytes(url)) }
                BitmapFactory.decodeFile(file.path)
            }
        } catch (e: Exception) {
            null
        }
    }

    /** 저장해 둔 작은 얼굴 그림만(받지 않는다). 알림·위젯처럼 바로 그려야 할 때 쓴다. */
    fun cachedBust(context: Context, url: String): Bitmap? {
        if (!url.startsWith("http") || !officialArtAllowed(context)) return null
        val file = File(dir(context), "bust_${url.hashCode().toUInt()}.png")
        return if (file.exists()) BitmapFactory.decodeFile(file.path) else null
    }

    /** 얼굴 그림을 원소 색 테두리가 있는 동그라미로(알림 큰 아이콘·위젯용). */
    fun circle(src: Bitmap, ring: Int, size: Int = 144): Bitmap {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val r = size / 2f
        paint.color = ring
        c.drawCircle(r, r, r, paint)
        paint.color = LobbyTheme.blend(ring, android.graphics.Color.WHITE, 0.55f)
        c.drawCircle(r, r, r - size * 0.05f, paint)
        val inset = size * 0.05f
        val shader = android.graphics.BitmapShader(src, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
        val scale = (size - 2 * inset) / minOf(src.width, src.height)
        shader.setLocalMatrix(android.graphics.Matrix().apply { setScale(scale, scale); postTranslate(inset, inset) })
        paint.color = android.graphics.Color.WHITE
        paint.shader = shader
        c.drawCircle(r, r, r - inset, paint)
        return out
    }

    /**
     * 로비형을 쓰고 최애가 있으면 (원소 색, 얼굴 동그라미). 아니면 null. 알림·위젯이 쓴다.
     * 공식 자료가 꺼져 있으면 얼굴은 null이고 색만 쓴다.
     */
    fun favoriteLook(context: Context): Pair<Int, Bitmap?>? {
        val settings = AppSettings(context)
        val fav = settings.favorite ?: return null
        if (settings.homeStyle != STYLE_LOBBY) return null
        val color = context.getColor(elementColorRes(fav.element))
        return color to cachedBust(context, fav.image)?.let { circle(it, color) }
    }

    /** 고른 사진을 화면 크기에 맞게 줄여 앱 안에만 저장한다(원본 사진은 건드리지 않는다). */
    @Throws(IOException::class)
    fun savePhoto(context: Context, uri: Uri, maxWidth: Int) {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: throw IOException("사진을 열 수 없어요")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("사진을 읽을 수 없어요")
        val sample = sampleSize(bounds.outWidth, bounds.outHeight, maxWidth)
        // 메모리가 모자라 나는 오류는 Exception이 아니라서, 그대로 두면 안내 없이 앱이 꺼진다.
        val upright = try {
            val bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
                ?: throw IOException("사진을 읽을 수 없어요")
            // 폰 카메라 사진은 돌려 찍은 방향을 따로 적어 둔다. 그대로 저장하면 옆으로 누워 보인다.
            val degrees = try {
                resolver.openInputStream(uri)?.use { when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                } } ?: 0
            } catch (e: Exception) { 0 }
            if (degrees == 0) bmp else
                Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, android.graphics.Matrix().apply { postRotate(degrees.toFloat()) }, true)
                    .also { if (it !== bmp) bmp.recycle() }
        } catch (e: OutOfMemoryError) {
            throw IOException("사진이 너무 커요", e)
        }
        // 다 쓴 뒤에 바꿔 넣는다. 쓰다가 실패해도 쓰던 사진은 그대로 남는다.
        val file = photoFile(context)
        val part = File(file.parentFile, file.name + ".part")
        try {
            val ok = part.outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            if (!ok) throw IOException("사진을 저장하지 못했어요")
            if (!part.renameTo(file)) throw IOException("사진을 저장하지 못했어요")
        } finally {
            part.delete()
            upright.recycle()
        }
    }

    /**
     * 읽을 때 줄일 배수(2의 거듭제곱). 폭은 화면 폭의 두 배 아래로, 전체 픽셀은 화면 폭 제곱의 여덟 배 아래로 맞춘다.
     * 폭만 보면 세로로 아주 긴 캡처(1080×20000 같은)를 거의 그대로 읽어 메모리가 모자라진다.
     */
    internal fun sampleSize(width: Int, height: Int, maxWidth: Int): Int {
        val max = maxWidth.coerceAtLeast(1)
        val limit = max.toLong() * max * 8
        var sample = 1
        while (width / (sample * 2) >= max ||
            (width.toLong() / sample) * (height.toLong() / sample) > limit) sample *= 2
        return sample
    }

    /** 그림으로 읽히는 것만, 다 쓴 뒤에 이름을 바꿔 저장한다(오류 화면이나 끊긴 파일이 남아 계속 쓰이지 않게). */
    @Throws(IOException::class)
    private fun saveImage(file: File, bytes: ByteArray) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) throw IOException("그림이 아니에요")
        val part = File(file.parentFile, file.name + ".part")
        part.writeBytes(bytes)
        if (!part.renameTo(file)) { part.delete(); throw IOException("저장 실패") }
    }

    private fun decode(file: File, maxWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = sampleSize(bounds.outWidth, bounds.outHeight, maxWidth)
        val bmp = try {
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (e: OutOfMemoryError) { null } ?: return null
        // 2의 거듭제곱으로만 줄이면 화면의 두 배 가까이 남는다. 화면 폭에 맞춰 메모리를 줄인다.
        if (bmp.width <= maxWidth * 5 / 4) return bmp
        return try {
            Bitmap.createScaledBitmap(bmp, maxWidth, (bmp.height * maxWidth / bmp.width).coerceAtLeast(1), true).also { if (it !== bmp) bmp.recycle() }
        } catch (e: OutOfMemoryError) { bmp }
    }

    // ---------- 네트워크 ----------

    /** 주소에 한자 등이 섞여 있으면 그 글자만 인코딩한다(위키 그림 주소에 캐릭터 이름이 들어 있다). */
    internal fun ascii(url: String) = buildString {
        for (ch in url) if (ch.code < 128) append(ch) else append(URLEncoder.encode(ch.toString(), "UTF-8"))
    }

    /** [lang]: 위키 응답 언어. 대사 분류·캐릭터 열쇠가 한국어 위키 이름이라 기본은 한국어. */
    private fun open(url: String, lang: String = DataLang.KO): HttpURLConnection = (URL(ascii(url)).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 20_000
        setRequestProperty("User-Agent", "SumiLab-Checkin/1.0 (Android)")
        setRequestProperty("x-rpc-language", lang)
        setRequestProperty("Referer", "https://wiki.hoyolab.com/")
    }

    private fun get(url: String, postBody: String? = null, lang: String = DataLang.KO): String {
        val conn = open(url, lang)
        try {
            if (postBody != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(postBody.toByteArray()) }
            }
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun getBytes(url: String): ByteArray {
        val conn = open(url)
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /** 원소 영문 이름 → 원소 색 리소스. */
    fun elementColorRes(element: String) = when (element.lowercase()) {
        "anemo" -> R.color.element_anemo
        "geo" -> R.color.element_geo
        "electro" -> R.color.element_electro
        "dendro" -> R.color.element_dendro
        "hydro" -> R.color.element_hydro
        "pyro" -> R.color.element_pyro
        "cryo" -> R.color.element_cryo
        else -> R.color.hero
    }

    /** 원소 영문 이름 → 원소 아이콘. */
    fun elementIcon(element: String) = when (element.lowercase()) {
        "anemo" -> R.drawable.ic_element_anemo
        "geo" -> R.drawable.ic_element_geo
        "electro" -> R.drawable.ic_element_electro
        "dendro" -> R.drawable.ic_element_dendro
        "hydro" -> R.drawable.ic_element_hydro
        "pyro" -> R.drawable.ic_element_pyro
        "cryo" -> R.drawable.ic_element_cryo
        else -> R.drawable.ic_item_primogem
    }
}
