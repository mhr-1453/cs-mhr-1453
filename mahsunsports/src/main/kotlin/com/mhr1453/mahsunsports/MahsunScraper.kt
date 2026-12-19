package com.mhr1453.mahsunsports

import com.lagradost.cloudstream3.app

// MahsunSports scraper: https://mahsunsports66.xyz sitesindeki mac ve kanal listesini toplar.
// Kaynak: sayfadaki "Original Data Source" script'i (ornek: https://chatang0.com/script4.js).

const val MAHSUN_SITE = "https://mahsunsports66.xyz"
const val MAHSUN_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

private const val LOGO_BASE = "https://raw.githubusercontent.com/tv-logo/tv-logos/main/"

// TV kanali adi -> logo adresi (tv-logo/tv-logos deposu). Listede olmayan kanallar icin
// posterUrl() harfli bir gorsel uretir.
private val MAHSUN_LOGOLAR = mapOf(
    "BeIN Sports 1" to LOGO_BASE + "countries/international/beinsports/old/horizontal/bein-sports-1-hz-int.png",
    "BeIN Sports 2" to LOGO_BASE + "countries/international/beinsports/old/horizontal/bein-sports-2-hz-int.png",
    "BeIN Sports 3" to LOGO_BASE + "countries/international/beinsports/old/horizontal/bein-sports-3-hz-int.png",
    "BeIN Sports 4" to LOGO_BASE + "countries/international/beinsports/old/horizontal/bein-sports-4-hz-int.png",
    "BeIN Sports 5" to LOGO_BASE + "countries/international/beinsports/old/horizontal/bein-sports-5-hz-int.png",
    "BeIN Sports Max 1" to LOGO_BASE + "countries/international/beinsports/old/horizontal/bein-sports-1-max-hz-int.png",
    "BeIN Sports Max 2" to LOGO_BASE + "countries/international/beinsports/old/horizontal/bein-sports-2-max-hz-int.png",
    "S Sport" to LOGO_BASE + "countries/turkey/s-sport-tr.png",
    "S Sport 2" to LOGO_BASE + "countries/turkey/s-sport-2-tr.png",
    "S Sport Plus" to LOGO_BASE + "countries/turkey/s-sport-plus-tr.png",
    "Euro Sport 1" to LOGO_BASE + "countries/united-kingdom/eurosport-1-uk.png",
    "Euro Sport 2" to LOGO_BASE + "countries/united-kingdom/eurosport-2-uk.png",
    "iDMAN Tv" to LOGO_BASE + "countries/azerbaijan/idman-tv-tr.png",
    "Trt 1" to LOGO_BASE + "countries/turkey/trt-1-tr.png",
    "Trt Spor" to LOGO_BASE + "countries/turkey/trt-spor-tr.png",
    "Trt Spor Yıldız" to LOGO_BASE + "countries/turkey/trt-spor-yildiz-tr.png",
    "Atv" to LOGO_BASE + "countries/turkey/atv-tr.png",
    "A Spor" to LOGO_BASE + "countries/turkey/a-spor-tr.png",
    "A2" to LOGO_BASE + "countries/turkey/a2-tr.png",
    "Tjk Tv" to LOGO_BASE + "countries/turkey/tjk-tv-tr.png",
    "Nba Tv" to LOGO_BASE + "countries/united-states/nba-tv-us.png",
    "Tv8" to LOGO_BASE + "countries/turkey/tv8-tr.png",
    "Tv8,5" to LOGO_BASE + "countries/turkey/tv85-tr.png",
    "Fb Tv" to LOGO_BASE + "countries/turkey/fenerbahce-tv-tr.png",
    "Gs Tv" to LOGO_BASE + "countries/turkey/galatasaray-tv-tr.png",
    "Sports Tv" to LOGO_BASE + "countries/turkey/sports-tv-tr.png"
)

private val MAHSUN_SOURCES = listOf(
    "karsilasmalar" to "hepsi",
    "futbolMatches" to "futbol",
    "basketbolMatches" to "basketbol",
    "voleybolMatches" to "voleybol",
    "tenisMatches" to "tenis",
    "channels" to "tv"
)

private val FALLBACK_BASES = listOf(
    "https://andro.lordy263.click/checklist/",
    "https://andro.lordy265.click/checklist/",
    "https://andro.lordy267.click/checklist/",
    "https://andro.lordy299.click/checklist/",
    "https://andro.evrenesoglu257.click/checklist/",
    "https://andro.lordy257.click/checklist/",
    "https://andro.lordy259.click/checklist/",
    "https://andro.lordy261.click/checklist/"
)

data class MahsunEvent(
    val category: String,
    val date: String,
    val time: String,
    val league: String,
    val title: String,
    val live: Boolean,
    val url: String
) {
    val isChannel: Boolean get() = category == "tv"
    val id: String get() = urlParam(url, "id") ?: ""

    /** Eslesme bilgisi ve yayin kimligi sorgu parametrelerinde tasinir. */
    fun toUrl(): String {
        val ayirac = if (url.contains("?")) "&" else "?"
        return url + ayirac + "title=" + enc(title) + "&live=" + live
    }
}

fun enc(s: String): String = try {
    java.net.URLEncoder.encode(s, "UTF-8")
} catch (_: Exception) {
    s
}

fun urlParam(url: String, ad: String): String? =
    Regex("""[?&#]${Regex.escape(ad)}=([^&#]*)""").find(url)?.groupValues?.get(1)

object MahsunScraper {
    @Volatile
    private var cacheAt = 0L

    @Volatile
    private var cache: List<MahsunEvent> = emptyList()

    /** Tum mac ve kanallari dondurur; 60 saniye bellekte tutulur. */
    suspend fun events(): List<MahsunEvent> {
        val now = System.currentTimeMillis()
        if (cache.isNotEmpty() && now - cacheAt < 60_000L) return cache
        val page = httpGet("$MAHSUN_SITE/", MAHSUN_SITE) ?: return cache
        val script = findScript(page) ?: return cache
        val parsed = parseScript(script)
        if (parsed.isNotEmpty()) {
            cache = parsed
            cacheAt = now
            return parsed
        }
        return cache
    }

    /** Ana sayfa bolumu: hepsi, futbol, basketbol, voleybol, tenis, tv. */
    fun eventsFor(section: String, all: List<MahsunEvent>): List<MahsunEvent> =
        all.filter { it.category == section }

    fun search(query: String, all: List<MahsunEvent>): List<MahsunEvent> {
        if (query.isBlank()) return emptyList()
        return all.filter {
            it.title.contains(query, ignoreCase = true) || it.league.contains(query, ignoreCase = true)
        }
    }

    /** TV kanallari icin logo; bilinmeyen kanalda adin harfleriyle gorsel uretir. */
    fun posterUrl(title: String, category: String, time: String = "", league: String = ""): String {
        if (category == "tv") {
            MAHSUN_LOGOLAR[title]?.let { return yatayLogo(it) }
            return yatayPoster(title, "TV")
        }
        val alt = listOf(time, league).filter { it.isNotBlank() }.joinToString(" - ")
        return yatayPoster(title, alt)
    }

    fun yatayLogo(logo: String): String =
        "https://images.weserv.nl/?url=" + enc(logo) + "&w=640&h=360&fit=contain&cbg=1f2937&output=png"

    fun yatayPoster(ust: String, alt: String): String {
        val metin = if (alt.isBlank()) ust else "$ust\n$alt"
        return "https://placehold.co/640x360/1f2937/ffffff.png?text=" + enc(metin)
    }

    fun posterForLoad(title: String): String {
        MAHSUN_LOGOLAR[title]?.let { return yatayLogo(it) }
        return yatayPoster(title, "Canlı Yayın")
    }

    fun categoryLabel(category: String): String = when (category) {
        "futbol" -> "Futbol"
        "basketbol" -> "Basketbol"
        "voleybol" -> "Voleybol"
        "tenis" -> "Tenis"
        "tv" -> "TV"
        else -> "Öne Çıkanlar"
    }

    // ------------------------------------------------------------ HTTP

    suspend fun httpGet(url: String, referer: String? = null, retries: Int = 2): String? {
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

    suspend fun getText(url: String, referer: String): String? {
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

    private fun nesneOku(t: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val limit = t.length - 1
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

    private fun kayitYap(kategori: String, o: Map<String, String>): MahsunEvent? {
        val ad = htmlCoz(o["title"] ?: o["name"] ?: o["mac"] ?: "")
        if (ad.isEmpty()) return null
        val tv = kategori == "tv"
        val saat = htmlCoz(o["time"] ?: o["saat"] ?: "").ifEmpty { if (tv) "CANLI" else "" }
        val lig = htmlCoz(o["league"] ?: o["lig"] ?: "").ifEmpty { if (tv) "7/24" else "" }
        val tarih = htmlCoz(o["tarih"] ?: o["date"] ?: "").ifEmpty { if (tv) "7/24" else "" }
        val canli = tv || (o["live"] ?: "").trim().equals("true", ignoreCase = true)
        val yol = o["url"] ?: o["href"] ?: return null
        return MahsunEvent(kategori, tarih, saat, lig, ad, canli, yol)
    }

    private fun parseScript(script: String): List<MahsunEvent> {
        val tumu = ArrayList<MahsunEvent>()
        for ((degisken, kategori) in MAHSUN_SOURCES) {
            val dizi = diziMetni(script, degisken) ?: continue
            for (nesne in nesneleriAyir(dizi)) {
                kayitYap(kategori, nesneOku(nesne))?.let { tumu.add(it) }
            }
        }
        return tumu
    }

    // ------------------------------------------------------------ bases

    @Volatile
    private var basesCache: List<String> = emptyList()

    @Volatile
    private var basesAt = 0L

    suspend fun bases(eventUrl: String?): List<String> {
        val now = System.currentTimeMillis()
        if (basesCache.isNotEmpty() && now - basesAt < 10 * 60_000L) return basesCache
        val hedef = eventUrl ?: (MAHSUN_SITE + "/event.html?id=androstreamlivebs1")
        val html = getText(hedef, MAHSUN_SITE)
        val parsed = parseBases(html)
        val liste = (parsed + FALLBACK_BASES).distinct()
        if (parsed.isNotEmpty()) {
            basesCache = liste
            basesAt = now
        }
        return if (basesCache.isNotEmpty()) basesCache else liste
    }

    private fun parseBases(html: String?): List<String> {
        if (html.isNullOrBlank()) return emptyList()
        return Regex("""https?://[A-Za-z0-9.\-]+/checklist/""").findAll(html)
            .map { it.value }
            .distinct()
            .toList()
    }
}

data class MahsunStream(val url: String, val referer: String)

object MahsunStreams {
    private const val STREAMSPORT = "https://streamsport365.com"
    private const val PRIME = "https://prime.yalandunya453.cfd"

    suspend fun resolve(id: String, eventUrl: String? = null): List<MahsunStream> {
        val out = ArrayList<MahsunStream>()

        if (id.startsWith("androstreamlivech")) {
            val videoId = id.removePrefix("androstreamlivech").removePrefix("stream")
            if (videoId.isNotEmpty()) {
                val primeRef = "$PRIME/"
                val cinemaRef = "$STREAMSPORT/"
                val adaylar = ArrayList<Pair<String, String>>()
                val primeOnce = Regex("^[1348]").containsMatchIn(videoId)
                suspend fun cinemaEkle() {
                    cinemaApi(videoId)?.takeIf { it.isNotBlank() }?.let { adaylar.add(it to cinemaRef) }
                }
                suspend fun primeEkle() {
                    primeApi(videoId)?.takeIf { it.isNotBlank() }?.let { adaylar.add(it to primeRef) }
                }
                if (primeOnce) {
                    primeEkle()
                    cinemaEkle()
                } else {
                    cinemaEkle()
                    primeEkle()
                }
                sec(adaylar, out)
            }
        }

        if (out.isEmpty() && (id.startsWith("androstreamlive") || id.startsWith("facebooklive"))) {
            val baseList = MahsunScraper.bases(eventUrl)
            val yollar = ArrayList<String>()
            if ((id == "androstreamlivebs1" || id == "facebooklivebs1") && urlParam(eventUrl ?: "", "real") != "1") {
                yollar.add("mahsuntok.m3u8")
            }
            yollar.add("$id.m3u8")
            if (id.startsWith("androstreamlive")) {
                yollar.add("facebooklive" + id.removePrefix("androstreamlive") + ".m3u8")
            }
            val adaylar = ArrayList<Pair<String, String>>()
            for (base in baseList) {
                for (yol in yollar) {
                    adaylar.add((base + yol) to MAHSUN_SITE)
                }
            }
            sec(adaylar, out)
        }

        return out
    }

    private suspend fun sec(adaylar: List<Pair<String, String>>, out: ArrayList<MahsunStream>) {
        if (adaylar.isEmpty()) return
        for ((url, ref) in adaylar) {
            if (calisiyorMu(url, ref)) {
                out.add(MahsunStream(url, ref))
                return
            }
        }
        val (url, ref) = adaylar.first()
        out.add(MahsunStream(url, ref))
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
            Regex("""\"URL\"\s*:\s*\"([^\"]+)\"""").find(govde)?.groupValues?.get(1)?.replace("\\/", "/")
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Bazi kimlikler prime.yalandunya453.cfd uzerinden oynatilir.
     * Sayfadaki MEDIA_BOOTSTRAP bilgisiyle /api/play adresinden HLS adresini alir.
     */
    private suspend fun primeApi(videoId: String): String? {
        return try {
            val sayfaUrl = "$PRIME/stream/$videoId"
            val html = app.get(sayfaUrl, referer = MAHSUN_SITE, headers = mapOf("User-Agent" to MAHSUN_UA)).text
            val m = Regex("""window\.MEDIA_BOOTSTRAP\s*=\s*(\{.*?\})\s*;""", RegexOption.DOT_MATCHES_ALL).find(html)
                ?: return null
            val boot = org.json.JSONObject(m.groupValues[1])
            val base = boot.optString("baseUrl").trimEnd('/')
            val streamId = boot.optString("stream_id")
            val token = boot.optString("auth_token")
            val cid = boot.optString("cid").ifEmpty { "prime" }
            if (base.isEmpty() || streamId.isEmpty() || token.isEmpty()) return null

            val parametreler = StringBuilder()
                .append("id=").append(enc(streamId))
                .append("&auth_token=").append(enc(token))
                .append("&cid=").append(enc(cid))
                .append("&locale=en")
            boot.optJSONObject("groupPlayback")?.optString("grant")?.takeIf { it.isNotBlank() }?.let {
                parametreler.append("&group_grant=").append(enc(it))
            }

            val govde = app.get(
                "$base/api/play?$parametreler",
                referer = sayfaUrl,
                headers = mapOf("Accept" to "application/json", "User-Agent" to MAHSUN_UA)
            ).text
            val json = org.json.JSONObject(govde)
            if (json.optString("delivery").equals("flv", ignoreCase = true)) return null
            var pu = json.optString("playback_url")
            if (pu.isBlank()) return null
            if (!pu.startsWith("http")) {
                pu = base + (if (pu.startsWith("/")) pu else "/$pu")
            }
            pu
        } catch (_: Exception) {
            null
        }
    }

    // Verilen adresin gercek bir m3u8 listesi dondurdugunu kontrol eder.
    private suspend fun calisiyorMu(url: String, refererUrl: String): Boolean {
        val body = MahsunScraper.getText(url, refererUrl) ?: return false
        return body.contains("#EXTM3U")
    }
}
