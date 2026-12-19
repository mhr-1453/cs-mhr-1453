package com.mhr1453.mahsunsports

import com.lagradost.cloudstream3.app

// MahsunSports scraper: https://mahsunsports66.xyz/ sitesindeki mac ve kanal listesini toplar.
// Kaynak: sayfadaki "Original Data Source" script'i (ornek: https://chatang0.com/script4.js).
// Yayin adresi: /event.html?id=... -> <base>/checklist/<id>.m3u8 (base listesi event.html'den okunur).

const val MAHSUN_SITE = "https://mahsunsports66.xyz/"
const val MAHSUN_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

private val MAHSUN_SOURCES = listOf(
    "karsilasmalar" to "hepsi",
    "futbolMatches" to "futbol",
    "basketbolMatches" to "basketbol",
    "voleybolMatches" to "voleybol",
    "tenisMatches" to "tenis",
    "channels" to "tv"
)

data class MahsunEvent(
    val id: String,
    val title: String,
    val time: String,
    val league: String,
    val date: String,
    val live: Boolean,
    val category: String
) {
    val isChannel: Boolean get() = category == "tv"

    /** Eslesme bilgisi ve yayin kimligi sorgu parametrelerinde tasinir. */
    fun toUrl(): String =
        MAHSUN_SITE + "event.html?id=" + enc(id) +
            "&title=" + enc(title) +
            "&time=" + enc(time) +
            "&league=" + enc(league) +
            "&date=" + enc(date) +
            "&cat=" + enc(category) +
            "&live=" + (if (live) "1" else "0")
}

fun enc(s: String): String = try {
    java.net.URLEncoder.encode(s, "UTF-8")
} catch (_: Exception) {
    s
}

fun parseEventUrl(url: String): MahsunEvent? {
    val q = url.substringAfter('?', "")
    if (q.isEmpty()) return null
    val params = HashMap<String, String>()
    for (part in q.split("&")) {
        if (part.isEmpty()) continue
        val k = part.substringBefore('=')
        val v = part.substringAfter('=', "")
        params[k] = try {
            java.net.URLDecoder.decode(v, "UTF-8")
        } catch (_: Exception) {
            v
        }
    }
    val id = params["id"]?.takeIf { it.isNotBlank() } ?: return null
    return MahsunEvent(
        id = id,
        title = params["title"]?.takeIf { it.isNotBlank() } ?: id,
        time = params["time"] ?: "",
        league = params["league"] ?: "",
        date = params["date"] ?: "",
        live = params["live"] == "1",
        category = params["cat"] ?: "hepsi"
    )
}

object MahsunScraper {
    @Volatile
    private var cacheAt = 0L

    @Volatile
    private var cache: List<MahsunEvent> = emptyList()

    /** Tum mac ve kanallari dondurur; 60 saniye bellekte tutulur. */
    suspend fun events(): List<MahsunEvent> {
        val now = System.currentTimeMillis()
        if (cache.isNotEmpty() && now - cacheAt < 60_000L) return cache
        val page = httpGet(MAHSUN_SITE, MAHSUN_SITE) ?: return cache
        val script = findScript(page) ?: return cache
        val parsed = parseScript(script)
        if (parsed.isNotEmpty()) {
            cache = parsed
            cacheAt = now
            return parsed
        }
        return cache
    }

    /** Ana sayfa bolumu: all, futbol, basketbol, voleybol, tenis, tv. */
    fun eventsFor(section: String, all: List<MahsunEvent>): List<MahsunEvent> {
        val items = when (section) {
            "all" -> all.filter { it.category != "tv" }
            "tv" -> all.filter { it.category == "tv" }
            else -> all.filter { it.category == section }
        }
        val seen = HashSet<String>()
        return items.filter { e ->
            val key = if (section == "all") {
                fold(e.title) + "|" + e.time.trim()
            } else {
                e.id + "|" + e.title + "|" + e.time + "|" + e.league
            }
            seen.add(key)
        }
    }

    fun search(query: String, all: List<MahsunEvent>): List<MahsunEvent> {
        val q = fold(query.trim())
        if (q.isEmpty()) return emptyList()
        val tokens = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val seen = HashSet<String>()
        val out = ArrayList<MahsunEvent>()
        for (e in all) {
            val hay = fold(e.title + " " + e.league + " " + e.time + " " + categoryLabel(e.category))
            if (!tokens.all { hay.contains(it) }) continue
            if (seen.add(e.id + "|" + e.title + "|" + e.time)) out.add(e)
        }
        return out
    }

    fun categoryLabel(category: String): String = when (category) {
        "futbol" -> "Futbol"
        "basketbol" -> "Basketbol"
        "voleybol" -> "Voleybol"
        "tenis" -> "Tenis"
        "tv" -> "TV"
        else -> "Öne Çıkanlar"
    }

    private fun fold(s: String): String = s
        .replace('İ', 'i').replace('I', 'i').replace('ı', 'i')
        .replace('Ş', 's').replace('ş', 's')
        .replace('Ğ', 'g').replace('ğ', 'g')
        .replace('Ü', 'u').replace('ü', 'u')
        .replace('Ö', 'o').replace('ö', 'o')
        .replace('Ç', 'c').replace('ç', 'c')
        .lowercase()

    // ------------------------------------------------------------ HTTP

    private suspend fun httpGet(url: String, referer: String? = null, retries: Int = 2): String? {
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = MAHSUN_UA
        headers["Accept"] = "text/html,application/xhtml+xml,application/javascript,*/*;q=0.8"
        headers["Accept-Language"] = "tr-TR,tr;q=0.9,en;q=0.7"
        if (referer != null) headers["Referer"] = referer
        repeat(retries) {
            try {
                val r = app.get(url, headers = headers)
                if (r.code in 200..299) return r.text
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun mutlakUrl(taban: String, adres: String): String {
        val a = adres.trim()
        if (a.startsWith("http://") || a.startsWith("https://")) return a
        if (a.startsWith("//")) return "https:$a"
        if (a.startsWith("/")) return originOf(taban) + a
        val cut = taban.lastIndexOf('/')
        return if (cut == -1) a else taban.substring(0, cut + 1) + a
    }

    private fun originOf(url: String): String {
        val i = url.indexOf("://")
        if (i == -1) return ""
        val rest = url.substring(i + 3)
        var end = rest.length
        for (ch in listOf('/', '?', '#')) {
            val p = rest.indexOf(ch)
            if (p != -1 && p < end) end = p
        }
        return url.substring(0, i + 3) + rest.substring(0, end)
    }

    // ------------------------------------------------------------ Veri kaynagi

    // Sayfadaki "<!-- Original Data Source -->" yorumunun hemen ustundeki script'i bulur.
    private suspend fun findScript(sayfaHtml: String): String? {
        val anaDesen = Regex(
            """<script[^>]*\bsrc\s*=\s*["']([^"']+)["'][^>]*>\s*</script>\s*<!--\s*Original Data Source\s*-->""",
            RegexOption.IGNORE_CASE
        )
        anaDesen.find(sayfaHtml)?.let { m ->
            val url = mutlakUrl(MAHSUN_SITE, m.groupValues[1].trim())
            val icerik = httpGet(url, MAHSUN_SITE)
            if (icerik != null && icerik.contains("karsilasmalar")) return icerik
        }

        val yedekDesen = Regex("""<script[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val atla = listOf("jquery", "clappr", "cdn-cgi", "google", "autogram", "gtag", "cloudflare")
        val denenen = HashSet<String>()
        for (m in yedekDesen.findAll(sayfaHtml)) {
            val ham = m.groupValues[1].trim()
            if (atla.any { ham.contains(it, ignoreCase = true) }) continue
            val url = try {
                mutlakUrl(MAHSUN_SITE, ham)
            } catch (_: Exception) {
                continue
            }
            if (!denenen.add(url)) continue
            val icerik = httpGet(url, MAHSUN_SITE, 1) ?: continue
            if (icerik.contains("karsilasmalar") && icerik.contains("[")) return icerik
        }
        return null
    }

    // ------------------------------------------------------------ JS dizi ayristirici

    // "const/let/var <ad> = [ ... ]" blogundaki koseli parantezli diziyi metin olarak cikarir.
    private fun diziMetni(script: String, ad: String): String? {
        val m = Regex("""(?:const|let|var)\s+${Regex.escape(ad)}\s*=\s*""").find(script) ?: return null
        var i = m.range.last + 1
        while (i < script.length && script[i] != '[') i++
        if (i >= script.length) return null
        val bas = i
        var derinlik = 0
        var tirnak: Char? = null
        while (i < script.length) {
            val c = script[i]
            if (tirnak != null) {
                if (c == '\\') i++ else if (c == tirnak) tirnak = null
            } else when (c) {
                '"', '\'', '`' -> tirnak = c
                '[' -> derinlik++
                ']' -> {
                    derinlik--
                    if (derinlik == 0) return script.substring(bas, i + 1)
                }
            }
            i++
        }
        return null
    }

    // Dizi metnindeki ust seviye "{ ... }" nesnelerini dondurur.
    private fun nesneleriAyir(dizi: String): List<String> {
        val sonuc = ArrayList<String>()
        var derinlik = 0
        var tirnak: Char? = null
        var bas = -1
        var i = 0
        while (i < dizi.length) {
            val c = dizi[i]
            if (tirnak != null) {
                if (c == '\\') i++ else if (c == tirnak) tirnak = null
            } else when (c) {
                '"', '\'', '`' -> tirnak = c
                '{' -> {
                    derinlik++
                    if (derinlik == 1) bas = i
                }
                '}' -> {
                    derinlik--
                    if (derinlik == 0 && bas >= 0) {
                        sonuc.add(dizi.substring(bas, i + 1))
                        bas = -1
                    }
                }
            }
            i++
        }
        return sonuc
    }

    // Baslangicindaki tirnakli metni okur. Sonuc: (metin, sonraki indeks)
    private fun tirnakliOku(t: String, bas: Int, limit: Int): Pair<String, Int> {
        val q = t[bas]
        val sb = StringBuilder()
        var i = bas + 1
        while (i < limit) {
            val c = t[i]
            if (c == '\\' && i + 1 < limit) {
                when (val e = t[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        val kod = if (i + 6 <= limit) t.substring(i + 2, i + 6).toIntOrNull(16) else null
                        if (kod != null) { sb.append(kod.toChar()); i += 6 } else { sb.append(e); i += 2 }
                    }
                    else -> { sb.append(e); i += 2 }
                }
            } else if (c == q) {
                return sb.toString() to (i + 1)
            } else {
                sb.append(c); i++
            }
        }
        return sb.toString() to limit
    }

    // Tek bir JS nesnesini duz anahtar-deger haritasina cevirir (JSON ve JSON benzeri yazimi kabul eder).
    private fun nesneOku(t: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val limit = t.length - 1 // kapanis '}' indeksi
        var i = 1
        while (i < limit) {
            while (i < limit && (t[i].isWhitespace() || t[i] == ',')) i++
            if (i >= limit) break

            val anahtar: String
            if (t[i] == '"' || t[i] == '\'' || t[i] == '`') {
                val (k, yeni) = tirnakliOku(t, i, limit)
                anahtar = k; i = yeni
            } else {
                val bas = i
                while (i < limit && (t[i].isLetterOrDigit() || t[i] == '_' || t[i] == '$')) i++
                anahtar = t.substring(bas, i)
            }

            while (i < limit && t[i].isWhitespace()) i++
            if (i >= limit || t[i] != ':') {
                while (i < limit && t[i] != ',') i++
                continue
            }
            i++
            while (i < limit && t[i].isWhitespace()) i++
            if (i >= limit) break

            var deger: String
            when {
                t[i] == '"' || t[i] == '\'' || t[i] == '`' -> {
                    val (v, yeni) = tirnakliOku(t, i, limit)
                    deger = v; i = yeni
                }
                t[i] == '{' || t[i] == '[' -> {
                    var derinlik = 0
                    var tirnak: Char? = null
                    var j = i
                    while (j < limit) {
                        val c = t[j]
                        if (tirnak != null) {
                            if (c == '\\') j++ else if (c == tirnak) tirnak = null
                        } else when (c) {
                            '"', '\'', '`' -> tirnak = c
                            '{', '[' -> derinlik++
                            '}', ']' -> {
                                derinlik--
                                if (derinlik == 0) { j++; break }
                            }
                        }
                        j++
                    }
                    deger = t.substring(i, j); i = j
                }
                else -> {
                    val bas = i
                    while (i < limit && t[i] != ',') i++
                    deger = t.substring(bas, i).trim()
                }
            }
            if (anahtar.isNotEmpty()) map[anahtar] = deger
        }
        return map
    }

    // ------------------------------------------------------------ Normalizasyon

    private fun htmlCoz(s: String): String {
        var t = s
        t = Regex("""&#x([0-9a-fA-F]+);""").replace(t) {
            it.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: it.value
        }
        t = Regex("""&#(\d+);""").replace(t) {
            it.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: it.value
        }
        return t.replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&")
            .replace(Regex("\\s+"), " ").trim()
    }

    private fun eventId(url: String?): String? {
        val raw = url ?: return null
        val idx = raw.indexOf("id=")
        if (idx == -1) return null
        var id = raw.substring(idx + 3)
        val cut = id.indexOf('&').let { if (it == -1) id.indexOf('#') else it }
        if (cut != -1) id = id.substring(0, cut)
        return id.trim().ifEmpty { null }
    }

    private fun macYap(kategori: String, o: Map<String, String>): MahsunEvent? {
        val id = eventId(o["url"] ?: o["iframeUrl"]) ?: return null
        val ad = htmlCoz(o["title"] ?: o["name"] ?: o["mac"] ?: "")
        if (ad.isEmpty()) return null
        val tv = kategori == "tv"
        val saat = htmlCoz(o["time"] ?: o["saat"] ?: "").ifEmpty { if (tv) "CANLI" else "" }
        val lig = htmlCoz(o["league"] ?: o["lig"] ?: "").ifEmpty { if (tv) "7/24" else "" }
        var tarih = htmlCoz(o["tarih"] ?: o["date"] ?: "")
        if (tarih.isEmpty() && !tv) {
            tarih = Regex("\\d{4}-\\d{2}-\\d{2}").find(o["_sort_key"] ?: "")?.value ?: ""
        }
        if (tarih.isEmpty() && tv) tarih = "7/24"
        val canli = tv || (o["live"] ?: "").trim().equals("true", ignoreCase = true)
        return MahsunEvent(id, ad, saat, lig, tarih, canli, kategori)
    }

    private fun parseScript(script: String): List<MahsunEvent> {
        val tumu = ArrayList<MahsunEvent>()
        for ((degisken, kategori) in MAHSUN_SOURCES) {
            val dizi = diziMetni(script, degisken) ?: continue
            for (nesne in nesneleriAyir(dizi)) {
                macYap(kategori, nesneOku(nesne))?.let { tumu.add(it) }
            }
        }
        return tumu
    }
}

data class MahsunStream(val url: String, val referer: String)

object MahsunStreams {
    private const val STREAMSPORT = "https://streamsport365.com"

    private val FALLBACK_BASES = listOf(
        "https://andro.evrenesoglu257.click/checklist/",
        "https://andro.lordy253.click/checklist/",
        "https://andro.lordy255.click/checklist/",
        "https://andro.lordy257.click/checklist/"
    )

    @Volatile
    private var basesCache: List<String> = emptyList()

    @Volatile
    private var basesAt = 0L

    /** event.html'deki kural: yayin yolu <id>.m3u8. Bilinmeyen id icin yayin yok. */
    private fun streamPath(id: String): String? {
        val clean = id.trim()
        if (clean.isEmpty()) return null
        return when {
            clean.startsWith("androstreamlive") || clean.startsWith("facebooklive") -> "$clean.m3u8"
            else -> null
        }
    }

    private suspend fun bases(): List<String> {
        val now = System.currentTimeMillis()
        if (basesCache.isNotEmpty() && now - basesAt < 10 * 60_000L) return basesCache
        val html = getText(MAHSUN_SITE + "event.html?id=androstreamlivebs1", MAHSUN_SITE)
        val parsed = parseBases(html)
        if (parsed.isNotEmpty()) {
            basesCache = parsed
            basesAt = now
            return parsed
        }
        return if (basesCache.isNotEmpty()) basesCache else FALLBACK_BASES
    }

    private fun parseBases(html: String?): List<String> {
        if (html.isNullOrBlank()) return emptyList()
        return Regex("""https?://[A-Za-z0-9.\-]+/checklist/""").findAll(html)
            .map { it.value }
            .distinct()
            .toList()
    }

    /** Calisan HLS adresleri; ilk eleman calistigi dogrulanan ilk base'tir. */
    suspend fun resolve(id: String): List<MahsunStream> {
        // Spor maclari: androstreamlivech<id> -> streamsport365 cinema API.
        if (id.startsWith("androstreamlivech")) {
            val videoId = id.removePrefix("androstreamlivech").removePrefix("stream")
            if (videoId.isNotEmpty()) {
                val yayin = cinemaApi(videoId) ?: primeApi(videoId)
                if (!yayin.isNullOrBlank()) return listOf(MahsunStream(yayin, "$STREAMSPORT/"))
            }
        }

        val path = streamPath(id) ?: return emptyList()
        val out = ArrayList<MahsunStream>()
        for (base in bases()) {
            val url = base + path
            val body = getText(url, MAHSUN_SITE)
            if (!body.isNullOrBlank() && body.trimStart().startsWith("#EXTM3U")) {
                if (out.none { it.url == url }) out.add(MahsunStream(url, MAHSUN_SITE))
            }
        }
        if (out.isEmpty()) {
            // Kontrol basarisiz olsa da siteyi taklit et: ilk base'i oynaticiya ver.
            bases().firstOrNull()?.let { out.add(MahsunStream(it + path, MAHSUN_SITE)) }
        }
        return out
    }

    /** streamsport365.com API'sinden m3u8 adresini alir. */
    private suspend fun cinemaApi(videoId: String): String? {
        return try {
            val govde = app.post(
                "$STREAMSPORT/cinema",
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "Origin" to STREAMSPORT,
                    "Referer" to "$STREAMSPORT/",
                    "User-Agent" to MAHSUN_UA
                ),
                json = mapOf(
                    "AppId" to "5000",
                    "AppVer" to "1",
                    "VpcVer" to "1.0.12",
                    "Language" to "en",
                    "Token" to "",
                    "VideoId" to videoId
                )
            ).text
            Regex(""""URL"\s*:\s*"([^"]+)"""").find(govde)?.groupValues?.get(1)?.replace("\\/", "/")
        } catch (_: Exception) {
            null
        }
    }

    /** Bazi kimlikler prime.yalandunya453.cfd uzerinden oynatilir. */
    private suspend fun primeApi(videoId: String): String? {
        return try {
            val html = app.get("https://prime.yalandunya453.cfd/stream/$videoId", referer = MAHSUN_SITE).text
            Regex("""https?://[^"'\s\\]+\.m3u8[^"'\s\\]*""").find(html)?.value?.replace("\\/", "/")
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun getText(url: String, referer: String): String? {
        val headers = mapOf(
            "User-Agent" to MAHSUN_UA,
            "Referer" to referer,
            "Accept" to "application/vnd.apple.mpegurl,application/x-mpegURL,*/*"
        )
        return try {
            val r = app.get(url, headers = headers)
            if (r.code in 200..299) r.text else null
        } catch (_: Exception) {
            null
        }
    }
}
