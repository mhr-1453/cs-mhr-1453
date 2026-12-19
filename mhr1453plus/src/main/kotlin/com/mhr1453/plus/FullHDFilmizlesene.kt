package com.mhr1453.plus

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mapper
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup

/**
 * FullHDFilmizlesene (https://www.fullhdfilmizlesene.now) - sadece film.
 * Arama: /autocomplete/q.php (JSONP) + /arama/ yedegi
 * Oynatici: var scx / ajax-data / iframe -> RapidVid, TurboImgz, TRPlayer, VidMoxy, Generic
 */
class FullHDFilmizleseneProvider : MhrBaseProvider() {
    override var name = "FullHDFilmizlesene"
    override var mainUrl = BASE
    override val movieOnly = true

    companion object {
        private const val BASE = "https://www.fullhdfilmizlesene.now"
        private const val SITE_HOST = "fullhdfilmizlesene.now"
    }

    // ------------------------------------------------------------------ veri siniflari

    private data class Resp(val code: Int, val body: String)
    private data class SiteCard(
        val title: String,
        val originalTitle: String?,
        val slug: String,
        val url: String,
        val year: Int?,
        val poster: String?
    )

    private data class SiteDetail(
        val url: String,
        val slug: String?,
        val title: String,
        val originalTitle: String?,
        val description: String,
        val year: Int?,
        val poster: String?
    )

    private data class ScxPart(val kind: String, val index: Int, val url: String)
    private data class ScxSource(val id: String, val name: String, val order: Int?, val parts: List<ScxPart>)
    private data class EmbedSource(
        val provider: String,
        val providerId: String,
        val kind: String,
        val part: Int,
        val embed: String
    )

    private data class JwSource(val file: String, val label: String, val type: String, val lang: String)
    private data class JwTrack(val file: String, val label: String, val lang: String)
    private data class JwSetup(val sources: List<JwSource>, val tracks: List<JwTrack>)

    private class ScanResult {
        var stream: String? = null
        var raw: String? = null
        val subtitles = ArrayList<SubInfo>()
        val alternates = ArrayList<String>()

        fun addSub(url: String, label: String) {
            if (url.isBlank()) return
            if (subtitles.none { it.url == url }) subtitles.add(SubInfo(url, label))
        }
    }

    private class ResolvedEmbed(
        val provider: String,
        var embed: String,
        var stream: String? = null,
        val subtitles: MutableList<SubInfo> = ArrayList(),
        var alternates: List<String> = emptyList(),
        var streamReferer: String? = null
    )

    // ------------------------------------------------------------------ HTTP

    private fun isSiteHostUrl(url: String): Boolean {
        val host = originOf(url).substringAfter("://").lowercase().removePrefix("www.")
        val site = SITE_HOST.lowercase()
        return host == site || host.endsWith(".$site")
    }

    private fun translateProxyUrl(url: String): String? {
        if (!isSiteHostUrl(url)) return null
        val origin = originOf(url)
        val host = origin.substringAfter("://").removePrefix("www.").lowercase()
        val path = url.substring(origin.length).ifEmpty { "/" }
        val trParams = "_x_tr_sl=tr&_x_tr_tl=en&_x_tr_hl=en"
        return "https://" + host.replace(".", "-") + ".translate.goog" + path +
            (if (path.contains("?")) "&" else "?") + trParams
    }

    private suspend fun rawRequest(
        url: String,
        method: String,
        body: String?,
        hdrs: Map<String, String>,
        referer: String?
    ): Resp {
        return try {
            if (method == "POST") {
                val ct = "text/plain;charset=UTF-8".toMediaTypeOrNull()
                val r = app.post(
                    url,
                    headers = hdrs,
                    referer = referer,
                    requestBody = (body ?: "").toRequestBody(ct)
                )
                Resp(r.code, r.text)
            } else {
                val r = app.get(url, headers = hdrs, referer = referer)
                Resp(r.code, r.text)
            }
        } catch (_: Exception) {
            Resp(0, "")
        }
    }

    private suspend fun siteGet(
        url: String,
        referer: String? = "$BASE/",
        accept: String? = null,
        method: String = "GET",
        body: String? = null,
        extra: Map<String, String> = emptyMap(),
        viaProxy: Boolean = false,
        attempt: Int = 0
    ): Resp {
        val hdrs = LinkedHashMap<String, String>()
        hdrs["User-Agent"] = DEFAULT_UA
        hdrs["Accept"] = accept ?: "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        hdrs["Accept-Language"] = "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7"
        hdrs["Cache-Control"] = "no-cache"
        hdrs["Referer"] = referer ?: "$BASE/"
        hdrs.putAll(extra)

        val r = rawRequest(url, method, body, hdrs, referer)
        val head = r.body.take(2000).lowercase()
        val challenge = head.contains("just a moment") || head.contains("cf_chl") ||
            head.contains("challenge-platform") || head.contains("cf-browser-verification")
        if ((r.code == 404 || r.code == 403 || challenge) && !viaProxy && isSiteHostUrl(url)) {
            val proxied = translateProxyUrl(url)
            if (proxied != null) {
                val pr = siteGet(proxied, referer, accept, method, body, extra, true, 0)
                if (pr.code == 200) return pr
            }
        }
        if ((r.code == 429 || r.code >= 500) && attempt < 2) {
            Thread.sleep(if (attempt == 0) 1500L else 3000L)
            return siteGet(url, referer, accept, method, body, extra, viaProxy, attempt + 1)
        }
        return r
    }

    private suspend fun getPage(url: String): String? {
        val r = siteGet(url)
        return if (r.code == 200) r.body else null
    }

    // ------------------------------------------------------------------ sifre cozuculer

    /** "v2...." degerini cozer: ters -> base64 -> XOR((hostname|fmx)). */
    private fun decodeDataQ(value: String, host: String = SITE_HOST): String {
        val t = value
        if (t.isEmpty()) return ""
        if (!t.startsWith("v2.")) return b64DecodeText(t)
        var e = reverseString(t.substring(3)).replace('-', '+').replace('_', '/')
        val pad = (4 - (e.length % 4)) % 4
        e += "=".repeat(pad)
        val raw = b64Decode(e)
        val keyStr = host.replace("www.", "") + "|fmx"
        val kb = keyStr.map { it.code and 0xFF }
        val out = ByteArray(raw.size)
        for (j in raw.indices) {
            val b = raw[j].toInt() and 0xFF
            out[j] = (b xor kb[(7 * j + raw.size) % kb.size] xor (13 * j + 31) and 255).toByte()
        }
        return String(out, Charsets.UTF_8)
    }

    private fun decodeAjaxData(id: String, no: String): String {
        return try {
            val key = no + "ajax"
            val mask = key[0].code xor key.length and 255
            var a = reverseString(id.replace("=", "")).replace('-', '+').replace('_', '/')
            val pad = (4 - (a.length % 4)) % 4
            a += "=".repeat(pad)
            val bytes = b64Decode(a)
            for (i in bytes.indices) bytes[i] = ((bytes[i].toInt() and 0xFF) xor mask).toByte()
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    private fun mintToken(secret: String, g: Int, ttlSeconds: Int = 3600): String {
        val payload = mapper.writeValueAsString(
            mapOf(
                "e" to (System.currentTimeMillis() / 1000 + ttlSeconds),
                "t" to "g",
                "v" to 2,
                "g" to g,
                "s" to secret
            )
        )
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        val suffix = (1..10).map { chars[(Math.random() * chars.length).toInt()] }.joinToString("")
        return b64Encode(payload.toByteArray(Charsets.UTF_8)) + "." + suffix
    }

    private fun decodeHexish(value: String): String {
        val s = value.trim()
        if (s.isEmpty()) return ""
        val marker = "\\x"
        if (s.contains(marker)) {
            val bytes = java.io.ByteArrayOutputStream()
            var i = s.indexOf(marker)
            while (i != -1) {
                val code = s.substring(i + 2, Math.min(s.length, i + 4)).toIntOrNull(16)
                if (code != null) bytes.write(code)
                i = s.indexOf(marker, i + 2)
            }
            val head = s.replace(marker, "")
            return head + String(bytes.toByteArray(), Charsets.UTF_8)
        }
        if (s.length >= 20 && s.length % 2 == 0 && Regex("^[0-9a-fA-F]+$").matches(s)) {
            return String(hexToBytes(s), Charsets.UTF_8)
        }
        return s
    }

    // ------------------------------------------------------------------ site aramasi

    private suspend fun searchSite(query: String): List<SiteCard> {
        val url = "$BASE/autocomplete/q.php?q=${enc(query.trim())}&callback=x"
        val r = siteGet(url, accept = "*/*")
        val out = ArrayList<SiteCard>()
        if (r.code == 200) {
            val text = r.body.trim()
            val p1 = text.indexOf('(')
            val p2 = text.lastIndexOf(')')
            if (p1 != -1 && p2 > p1) {
                val arr = jsonLooseParse(text.substring(p1 + 1, p2))
                if (arr != null && arr.isArray) {
                    for (it in arr) {
                        val slug = it.str("dizilink") ?: continue
                        val prefix = it.str("prefix") ?: "film"
                        out.add(
                            SiteCard(
                                title = it.str("baslik") ?: "",
                                originalTitle = it.str("altbaslik"),
                                slug = slug,
                                url = "$BASE/$prefix/$slug/",
                                year = it.intVal("yil"),
                                poster = it.str("vidresim")
                            )
                        )
                    }
                }
            }
        }
        if (out.isNotEmpty()) return out
        // Yedek: /arama/<kelimeler>
        val words = query.trim().split(" ").filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val r2 = siteGet("$BASE/arama/${enc(words.joinToString("+"))}")
        if (r2.code != 200) return emptyList()
        return try {
            parseFilmList(r2.body)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun rankCandidates(list: List<SiteCard>, names: List<String>, year: Int?): List<SiteCard> {
        data class Scored(val card: SiteCard, val score: Int)
        val scored = ArrayList<Scored>()
        for (c in list) {
            var best = 0
            for (n in names) {
                val qn = normalizeForCompare(n)
                if (qn.isEmpty()) continue
                val tn = normalizeForCompare(c.title)
                val on = normalizeForCompare(c.originalTitle)
                val sn = normalizeForCompare(c.slug)
                var score = 0
                if (tn == qn || (on.isNotEmpty() && on == qn) || sn == qn) score = 100
                else if (tn.contains(qn) || (qn.contains(tn) && tn.isNotEmpty())) score = 60
                else score = Math.round(diceSimilarity(c.title, n) / 2.0).toInt()
                if (on.isNotEmpty() && on != tn) {
                    if (on == qn) score = Math.max(score, 100)
                    else score = Math.max(score, Math.round(diceSimilarity(c.originalTitle, n) / 2.0).toInt())
                }
                if (score > best) best = score
            }
            var total = best
            if (c.year != null && year != null) {
                val diff = Math.abs(c.year - year)
                total += when {
                    diff == 0 -> 25
                    diff == 1 -> 12
                    else -> -15
                }
            }
            scored.add(Scored(c, total))
        }
        scored.sortByDescending { it.score }
        return scored.take(2).map { it.card }
    }

    private fun jsonLdBlocks(html: String): List<JsonNode> {
        val out = ArrayList<JsonNode>()
        val re = Regex("""<script[^>]*application/ld\+json[^>]*>([\s\S]*?)</script>""", RegexOption.IGNORE_CASE)
        for (m in re.findAll(html)) {
            val j = jsonLooseParse(decodeEntities(m.groupValues[1].trim()))
            if (j != null) out.add(j)
        }
        return out
    }

    private fun ldYear(blocks: List<JsonNode>): Int? {
        for (b in blocks) {
            val cands = ArrayList<JsonNode>()
            val graph = b.get("@graph")
            if (graph != null && graph.isArray) for (g in graph) cands.add(g)
            cands.add(b)
            for (c in cands) {
                val date = c.str("dateCreated") ?: c.str("datePublished") ?: continue
                yearOf(date)?.let { return it }
            }
        }
        return null
    }

    private fun metaContent(html: String, prop: String): String? {
        val re = Regex("""<meta[^>]+(?:name|property)=["']${Regex.escape(prop)}["'][^>]*>""", RegexOption.IGNORE_CASE)
        val tag = re.find(html)?.value ?: return null
        return attrValue(tag, "content")
    }

    private fun attrValue(tag: String, name: String): String? {
        val re = Regex("""(?:^|\s)${Regex.escape(name)}\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
        val m = re.find(tag) ?: return null
        return decodeEntities(m.groupValues[1].ifEmpty { m.groupValues[2] })
    }

    private fun filmSlugFromUrl(url: String): String? {
        val parts = url.split("/film/")
        if (parts.size < 2) return null
        return parts[1].split("/").firstOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun parseDetail(html: String, url: String): SiteDetail {
        val doc = Jsoup.parse(html)
        val blocks = jsonLdBlocks(html)
        val ld = blocks.firstOrNull {
            !it.str("name").isNullOrBlank() || !it.str("description").isNullOrBlank()
        }
        val h1 = doc.selectFirst("h1")?.text()?.trim() ?: ""
        var h2 = ""
        val iz = html.indexOf("izle-titles")
        if (iz != -1) {
            val h2i = html.indexOf("<h2", iz)
            if (h2i != -1) {
                val o = html.indexOf('>', h2i)
                val c = html.indexOf("</h2>", o)
                if (o != -1 && c != -1) h2 = stripTags(html.substring(o + 1, c))
            }
        }
        val title = h1.ifEmpty { ld?.str("name") ?: "" }.ifEmpty { metaContent(html, "og:title") ?: "" }
        val altTitle = h2.ifEmpty { ld?.str("alternateName") ?: "" }

        var poster = doc.selectFirst("img.ic-afis")?.let { el ->
            el.attr("src").ifBlank { el.attr("data-src") }
        }?.takeIf { it.isNotBlank() }
        if (poster == null) poster = ld?.let { if (it.get("image")?.isTextual == true) it.str("image") else null }
        if (poster == null) poster = metaContent(html, "og:image")

        var description = doc.selectFirst(".ozet-ic")?.text()?.trim() ?: ""
        if (description.isEmpty()) description = stripTags(ld?.str("description") ?: "")

        return SiteDetail(
            url = url,
            slug = filmSlugFromUrl(url),
            title = title.trim(),
            originalTitle = altTitle.trim().takeIf { it.isNotEmpty() && it != title.trim() },
            description = description,
            year = ldYear(blocks),
            poster = poster
        )
    }

    private fun parseFilmList(html: String): List<SiteCard> {
        val doc = Jsoup.parse(html)
        val out = ArrayList<SiteCard>()
        for (li in doc.select("li.film")) {
            val a = li.selectFirst("a.tt") ?: continue
            val href = decodeEntities(a.attr("href"))
            val slug = filmSlugFromUrl(href) ?: continue
            val title = li.selectFirst("span.film-title")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                ?: a.text().trim()
            val kt = li.selectFirst("span.kt")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            val year = li.selectFirst("span.film-yil")?.text()?.trim()?.toIntOrNull()
            var poster = li.selectFirst("img.afis")?.let { img ->
                img.attr("data-src").ifBlank { img.attr("data-srcset").ifBlank { img.attr("src") } }
            }
            poster = poster?.takeIf { it.isNotBlank() }?.split(",")?.firstOrNull()?.trim()?.split(" ")?.firstOrNull()
            if (title.isNotEmpty()) {
                out.add(
                    SiteCard(
                        title = title,
                        originalTitle = kt,
                        slug = slug,
                        url = if (isHttpUrl(href)) href else "$BASE/film/$slug/",
                        year = year,
                        poster = poster
                    )
                )
            }
        }
        return out
    }

    private suspend fun tryCandidates(candidates: List<SiteCard>, names: List<String>, year: Int?): Pair<String, SiteDetail>? {
        for (c in candidates) {
            val html = getPage(c.url) ?: continue
            val d = try {
                parseDetail(html, c.url)
            } catch (_: Exception) {
                continue
            }
            var bestScore = 0
            for (n in names) {
                bestScore = Math.max(bestScore, diceSimilarity(d.title, n))
                if (!d.originalTitle.isNullOrBlank()) bestScore = Math.max(bestScore, diceSimilarity(d.originalTitle, n))
            }
            val yearOk = year == null || d.year == null || Math.abs(d.year - year) <= 1
            if (bestScore >= 75 && yearOk) return Pair(c.url, d)
        }
        return null
    }

    private suspend fun slugAttempt(names: List<String>, year: Int?): String? {
        val slug = slugifyName(names[0])
        if (slug.isEmpty()) return null
        val url = "$BASE/film/$slug/"
        val html = getPage(url) ?: return null
        val d = try {
            parseDetail(html, url)
        } catch (_: Exception) {
            return null
        }
        val ok = diceSimilarity(d.title, names[0]) >= 70 ||
            diceSimilarity(d.originalTitle ?: "", names[0]) >= 70
        val yearOk = year == null || d.year == null || Math.abs(d.year - year) <= 1
        return if (ok && yearOk) url else null
    }

    override suspend fun resolveSiteUrl(meta: MediaMeta): String? {
        val names = listOfNotNull(meta.title, meta.originalTitle).filter { it.isNotBlank() }.distinct()
        if (names.isEmpty()) return null
        for (q in names) {
            val list = searchSite(q)
            if (list.isEmpty()) continue
            val candidates = rankCandidates(list, names, meta.year)
            val hit = tryCandidates(candidates, names, meta.year)
            if (hit != null) return hit.first
        }
        return slugAttempt(names, meta.year)
    }

    // ------------------------------------------------------------------ oynatici config

    private fun parsePlayerConfig(html: String): JsonNode? {
        val i = html.indexOf("data-q=")
        if (i == -1) return null
        val tagStart = html.lastIndexOf("<script", i)
        val tagEnd = html.indexOf('>', i)
        if (tagStart == -1 || tagEnd == -1) return null
        val qv = attrValue(html.substring(tagStart, tagEnd + 1), "data-q") ?: return null
        val raw = decodeDataQ(qv, SITE_HOST)
        if (raw.isBlank()) return null
        return try {
            mapper.readTree(raw)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseScxRaw(html: String): JsonNode? {
        val i = html.indexOf("var scx")
        if (i == -1) return null
        val b = html.indexOf('{', i)
        if (b == -1) return null
        val e = matchBracket(html, b, '{', '}')
        if (e == -1) return null
        return jsonLooseParse(html.substring(b, e + 1))
    }

    private fun decodeScx(node: JsonNode?): List<ScxSource> {
        if (node == null || !node.isObject) return emptyList()
        val out = ArrayList<ScxSource>()
        val fields = node.fieldNames()
        while (fields.hasNext()) {
            val key = fields.next()
            val entry = node.get(key) ?: continue
            val name = b64DecodeText(entry.str("tt") ?: "")
            val order = entry.intVal("order")
            val sx = entry.get("sx")
            val parts = ArrayList<ScxPart>()
            val pArr = sx?.get("p")
            if (pArr != null && pArr.isArray) {
                var k = 0
                for (item in pArr) {
                    val raw = item.asText("")
                    val decoded = b64DecodeText(rot13(raw))
                    if (decoded.isNotBlank()) parts.add(ScxPart("part", k + 1, decoded))
                    k++
                }
            }
            val tArr = sx?.get("t")
            if (tArr != null && tArr.isArray) {
                for (item in tArr) {
                    val raw = item.asText("")
                    val decoded = b64DecodeText(rot13(raw))
                    if (decoded.isNotBlank()) parts.add(ScxPart("tek", 1, decoded))
                }
            }
            if (parts.isNotEmpty()) out.add(ScxSource(key, name.ifBlank { key }, order, parts))
        }
        out.sortBy { it.order ?: 9999 }
        return out
    }

    private fun normalizeTurboEmbed(sourceName: String, url: String): String {
        if (!sourceName.lowercase().contains("turbo")) return url
        val lower = url.lowercase()
        val marker = when {
            lower.contains("movie/") -> "movie/"
            lower.contains("watch/") -> "watch/"
            else -> return url
        }
        val rest = url.substring(lower.indexOf(marker) + marker.length)
        val id = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        return if (id.isNotEmpty()) "https://turbo.imgz.me/play/$id" else url
    }

    private fun scanQuotedUrls(text: String, cb: (String) -> Unit) {
        for (q in listOf('"', '\'')) {
            val marker = q + "http"
            var i = text.indexOf(marker)
            while (i != -1) {
                var k = i + 1
                val sb = StringBuilder()
                while (k < text.length) {
                    val ch = text[k]
                    if (ch == '\\') {
                        sb.append(ch).append(text.getOrNull(k + 1) ?: ' ')
                        k += 2
                        continue
                    }
                    if (ch == q) break
                    sb.append(ch)
                    k++
                }
                cb(sb.toString())
                i = text.indexOf(marker, k)
            }
        }
    }

    private fun scanFileValues(text: String, cb: (String, Int, Int) -> Unit) {
        var i = text.indexOf("\"file\"")
        while (i != -1) {
            var j = i + 6
            while (j < text.length && text[j].isWhitespace()) j++
            if (j < text.length && text[j] == ':') {
                j++
                while (j < text.length && text[j].isWhitespace()) j++
                if (j < text.length && text[j] == '"') {
                    var k = j + 1
                    val sb = StringBuilder()
                    while (k < text.length) {
                        val ch = text[k]
                        if (ch == '\\') {
                            sb.append(ch).append(text.getOrNull(k + 1) ?: ' ')
                            k += 2
                            continue
                        }
                        if (ch == '"') break
                        sb.append(ch)
                        k++
                    }
                    cb(sb.toString(), i, k + 1)
                }
            }
            i = text.indexOf("\"file\"", i + 1)
        }
    }

    private fun isSubtitleUrl(url: String): Boolean =
        endsWithAny(url, listOf(".vtt", ".srt", ".ttml", ".ass", ".ssa", ".sub"))

    private fun stripTrailingBS(s: String): String = s.trimEnd('\\')

    private fun stripSlashes(s: String): String = s.replace("\\/", "/")

    // ------------------------------------------------------------------ RapidVid / AV cozuculeri

    private fun shiftChars(text: String, key: String, sign: Int): String {
        val sb = StringBuilder()
        for (i in text.indices) {
            val off = (key[i % 3].code % 5) + 1
            sb.append(((text[i].code + sign * off) and 255).toChar())
        }
        return sb.toString()
    }

    private fun b64ToBin(s: String?): String = String(b64Decode(s), Charsets.ISO_8859_1)

    /** RapidVid "av()" sifrelemesi: ters -> base64 -> "K9L" kaydirma -> base64. */
    private fun decodeAvBlob(blob: String?, key: String = "K9L"): String? {
        var raw = (blob ?: "").trim()
        if (raw.length > 1 && (raw[0] == '"' || raw[0] == '\'') && raw.endsWith(raw[0].toString())) {
            raw = raw.substring(1, raw.length - 1).trim()
        }
        if (raw.length < 8) return null
        val variants = listOf(raw.reversed(), raw)
        for (v in variants) {
            val bin = b64ToBin(v)
            if (bin.isEmpty()) continue
            for (sign in listOf(1, -1)) {
                val shifted = shiftChars(bin, key, sign)
                val dec = b64ToBin(shifted)
                if (dec.isNotEmpty() && (isHttpUrl(dec) || dec.startsWith("{") || dec.startsWith("["))) return dec
                if (isHttpUrl(shifted) || shifted.startsWith("{") || shifted.startsWith("[")) return shifted
            }
        }
        return null
    }

    private fun parseRapidVidPayload(jsonText: String): Pair<List<String>, List<SubInfo>> {
        val streams = ArrayList<String>()
        val subtitles = ArrayList<SubInfo>()
        val t = jsonText.trim()
        if (!t.startsWith("{")) return Pair(streams, subtitles)
        val j = try {
            mapper.readTree(t)
        } catch (_: Exception) {
            return Pair(streams, subtitles)
        }
        for (k in listOf("cm", "tm", "m", "i")) {
            val u = j.str(k)
            if (!u.isNullOrBlank() && isHttpUrl(u) && !streams.contains(u)) streams.add(u)
        }
        val ct = j.get("ct")
        if (ct != null && ct is ArrayNode) {
            for (tr in ct) {
                val f = stripSlashes(tr.str("file") ?: "")
                if (isHttpUrl(f)) subtitles.add(SubInfo(f, tr.str("label") ?: "Türkçe"))
            }
        }
        return Pair(streams, subtitles)
    }

    private fun extractJsonAfter(src: String, key: String): JsonNode? {
        var i = src.indexOf(key)
        while (i != -1) {
            val prev = if (i > 0) src[i - 1] else ' '
            if (!(prev.isLetterOrDigit() || prev == '_' || prev == '$' || prev == '.')) {
                var j = i + key.length
                while (j < src.length && src[j].isWhitespace()) j++
                if (j < src.length && src[j] == '=') {
                    j++
                    while (j < src.length && src[j].isWhitespace()) j++
                    if (j < src.length && src[j] == '{') {
                        val end = matchBracket(src, j, '{', '}')
                        if (end > 0) {
                            val parsed = jsonLooseParse(src.substring(j, end + 1))
                            if (parsed != null) return parsed
                        }
                    }
                }
            }
            i = src.indexOf(key, i + 1)
        }
        return null
    }

    private fun parseJwSetup(page: String): JwSetup {
        val js = extractJsonAfter(page, "jwSetup") ?: return JwSetup(emptyList(), emptyList())
        val sources = ArrayList<JwSource>()
        val tracks = ArrayList<JwTrack>()
        fun listOfNodes(v: JsonNode?): List<JsonNode> = when {
            v == null || v.isNull -> emptyList()
            v.isArray -> v.toList()
            else -> listOf(v)
        }
        for (s in listOfNodes(js.get("sources"))) {
            val f = s.str("file") ?: s.str("url") ?: s.str("src") ?: ""
            sources.add(JwSource(f, s.str("label") ?: s.str("name") ?: "", s.str("type") ?: "", s.str("language") ?: s.str("lang") ?: ""))
        }
        for (t in listOfNodes(js.get("tracks"))) {
            val f2 = t.str("file") ?: t.str("url") ?: t.str("src") ?: ""
            tracks.add(JwTrack(f2, t.str("label") ?: t.str("name") ?: "", t.str("language") ?: t.str("lang") ?: ""))
        }
        return JwSetup(sources, tracks)
    }

    /** Tek bir "file" degerini m3u8 adresine cevirir. */
    private fun resolveStreamValue(value: String?): String? {
        var raw = (value ?: "").trim()
        if (raw.isEmpty()) return null
        if (raw.startsWith("av(") && raw.endsWith(")")) {
            var inner = raw.substring(3, raw.length - 1).trim()
            if (inner.length > 1 && (inner[0] == '"' || inner[0] == '\'') && inner.endsWith(inner[0].toString())) {
                inner = inner.substring(1, inner.length - 1)
            }
            raw = inner
        }
        val head = raw.lowercase()
        if (head.startsWith("function(") || head.startsWith("function (") || (head.startsWith("eval(") && head.contains("function"))) {
            val un = unpackPacked(raw)
            if (un != null) raw = un
        }
        val cands = listOf(raw, decodeHexish(raw))
        for (cand in cands) {
            val s = stripTrailingBS(stripSlashes(cand).trimStart('\\'))
            if (isHttpUrl(s)) return s
        }
        val blob = decodeAvBlob(raw)
        if (blob != null && isHttpUrl(blob)) return blob
        return null
    }

    private fun vidmoxyHexToString(value: String): String {
        val cleaned = value.replace("\\x", "").replace("\\", "").replace(" ", "")
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < cleaned.length) {
            val code = cleaned.substring(i, i + 2).toIntOrNull(16) ?: break
            sb.append(code.toChar())
            i += 2
        }
        return sb.toString()
    }

    private fun extractTokenText(body: String): String? {
        val t = body.trim()
        if (!t.startsWith("{")) return null
        val j = try {
            mapper.readTree(t)
        } catch (_: Exception) {
            return null
        }
        for (k in listOf("x", "token", "gate", "key")) {
            val v = j.str(k)
            if (!v.isNullOrBlank() && v != "1" && !v.lowercase().contains("error")) return v
        }
        return null
    }

    private fun extractStreamFromPlayer(page: String): ScanResult {
        val result = ScanResult()
        fun scan(text: String) {
            if (text.isEmpty()) return
            scanFileValues(text) { value, pos, after ->
                if (result.stream == null) {
                    val decoded = resolveStreamValue(value)
                    if (decoded != null && !isSubtitleUrl(decoded)) {
                        result.stream = decoded
                        result.raw = value
                    }
                }
                val before = text.substring(Math.max(0, pos - 80), pos)
                if (before.contains("captions") || before.contains("\"label\"")) {
                    val afterSeg = text.substring(after, Math.min(text.length, after + 300))
                    var label: String? = null
                    if (afterSeg.contains("\"label\"")) {
                        val li = afterSeg.indexOf("\"label\"")
                        label = extractQuotedAfter(afterSeg.substring(li), ":")
                    } else if (before.contains("\"label\"")) {
                        val lb = before.lastIndexOf("\"label\"")
                        label = extractQuotedAfter(before.substring(lb), ":")
                    }
                    val u2 = stripSlashes(value)
                    if (isHttpUrl(u2) && u2 != result.stream) result.addSub(u2, label ?: "Altyazı")
                }
            }
            if (result.stream == null) {
                scanQuotedUrls(text) { val0 ->
                    if (result.stream == null) {
                        val u2 = stripTrailingBS(stripSlashes(val0))
                        if (endsWithAny(u2, listOf(".m3u8"))) result.stream = u2
                    }
                }
            }
        }

        scan(page)

        if (result.stream == null) {
            val pi8 = page.indexOf("window._p8")
            if (pi8 != -1) {
                val segEnd = page.indexOf(';', pi8)
                val seg = page.substring(pi8, if (segEnd == -1) Math.min(page.length, pi8 + 500) else segEnd)
                val tok = extractQuotedAfter(seg, "=") ?: attrValue(seg, "_p8")
                val p8json = tok?.let { decodeAvBlob(it, "K9L") }
                if (p8json != null && isHttpUrl(p8json)) {
                    result.stream = p8json
                    result.raw = "window._p8"
                } else if (p8json != null) {
                    val (streams, subs) = parseRapidVidPayload(p8json)
                    if (streams.isNotEmpty()) {
                        result.stream = streams[0]
                        result.raw = "window._p8"
                        result.alternates.clear()
                        result.alternates.addAll(streams.drop(1))
                    }
                    for (ps in subs) result.addSub(ps.url, ps.label)
                }
            }
        }

        if (result.stream == null) {
            val unpacked = unpackPacked(page)
            if (unpacked != null) {
                scan(unpacked)
                if (result.raw == null) result.raw = "eval-unpacked"
            }
        }

        if (result.stream == null) {
            var ai = page.indexOf("av(")
            while (ai != -1 && result.stream == null) {
                val segClose = page.indexOf(')', ai)
                if (segClose == -1 || segClose - ai > 600) break
                val tok2 = extractQuotedAfter(page.substring(ai, segClose + 1), "(")
                if (tok2 != null && tok2.length >= 8) {
                    val avUrl = resolveStreamValue(tok2)
                    if (avUrl != null) {
                        result.stream = avUrl
                        result.raw = "av(" + tok2.take(24) + "...)"
                    }
                }
                ai = page.indexOf("av(", ai + 3)
            }
        }

        val js = parseJwSetup(page)
        if (result.stream == null) {
            for (s in js.sources) {
                val su = resolveStreamValue(s.file)
                if (su != null) {
                    result.stream = su
                    result.raw = "jwSetup:" + (s.label.ifBlank { s.type.ifBlank { "source" } })
                    break
                }
            }
        }
        for (t in js.tracks) {
            val tu = resolveStreamValue(t.file) ?: continue
            result.addSub(tu, t.label.ifBlank { t.lang.ifBlank { "Altyazı" } })
        }
        return result
    }

    // ------------------------------------------------------------------ embed cozuculer

    private suspend fun resolveRapidVid(embedUrl: String, cfg: JsonNode?): ResolvedEmbed {
        val out = ResolvedEmbed("RapidVid", embedUrl)
        val tokenParam = cfg?.str("p")?.takeIf { it.isNotBlank() } ?: "q7x"
        val deadline = System.currentTimeMillis() + 60000

        val candidates = ArrayList<String>()
        candidates.add(embedUrl)
        val origin = originOf(embedUrl)
        if (origin.isNotEmpty()) {
            val path = embedUrl.substring(origin.length).trimStart('/')
            val segs = path.split("/")
            val idPart = segs.lastOrNull() ?: ""
            if (idPart.isNotEmpty()) {
                for (pref in listOf("vx", "vod", "pt", "fl", "fastly")) {
                    if (!segs.contains(pref)) {
                        val alt = "$origin/$pref/$idPart"
                        if (!candidates.contains(alt)) candidates.add(alt)
                    }
                }
            }
        }
        if (embedUrl.lowercase().contains("rapidvid.org")) {
            for (h in listOf("rapidvid.net", "rapidvid.to")) {
                val altUrl = embedUrl.replace("rapidvid.org", h)
                if (!candidates.contains(altUrl)) candidates.add(altUrl)
            }
        }

        fun withToken(u: String, token: String?): String {
            return if (token.isNullOrBlank()) u
            else u + (if (u.contains("?")) "&" else "?") + tokenParam + "=" + enc(token)
        }

        suspend fun scanPage(page: String, cand: String): Boolean {
            val ex = extractStreamFromPlayer(page)
            if (ex.stream != null) {
                out.embed = cand
                out.stream = ex.stream
                out.subtitles.addAll(ex.subtitles)
                out.alternates = ex.alternates
                return true
            }
            return false
        }

        suspend fun tryCandidate(ci: Int, token: String?): Boolean {
            if (ci >= candidates.size) return false
            if (System.currentTimeMillis() > deadline) return false
            val cand = candidates[ci]
            val target = withToken(cand, token)
            val r = siteGet(target, referer = "$BASE/")
            val page = r.body
            val head = page.take(600).lowercase()
            val blocked = r.code != 200 || head.contains("404 not found") || head.contains("just a moment") ||
                head.contains("cf_chl") || head.contains("challenge-platform")
            if (blocked) return tryCandidate(ci + 1, token)
            if (scanPage(page, cand)) return true
            // Ic ice oynatici iframe'leri
            val inners = ArrayList<String>()
            var pf = page.indexOf("<iframe")
            while (pf != -1 && inners.size < 4) {
                val pfEnd = page.indexOf('>', pf)
                if (pfEnd == -1) break
                val src = attrValue(page.substring(pf, pfEnd + 1), "src")
                if (!src.isNullOrBlank() && isHttpUrl(src)) inners.add(src)
                pf = page.indexOf("<iframe", pfEnd)
            }
            for (inner in inners) {
                if (System.currentTimeMillis() > deadline) break
                val ir = siteGet(inner, referer = cand)
                if (ir.code == 200 && scanPage(ir.body, cand)) return true
            }
            return tryCandidate(ci + 1, token)
        }

        // 1) Jetonsuz dene
        if (tryCandidate(0, null)) return out

        // 2) Resmi jeton stratejileri
        val xrw = mapOf("X-Requested-With" to "XMLHttpRequest", "Content-Type" to "text/plain;charset=UTF-8")
        val strategies = ArrayList<Triple<String, String, Map<String, String>>>()
        val b = cfg?.str("b")
        if (!b.isNullOrBlank()) {
            strategies.add(Triple(b, "rbl", xrw))
            strategies.add(Triple(b, "", xrw))
            strategies.add(Triple(b, "rbl", xrw + ("Origin" to BASE)))
            strategies.add(Triple("$BASE/player/session-state.php", "rbl", xrw))
            strategies.add(Triple("$BASE/player/stats.php", "token=", xrw))
        }
        var token: String? = null
        for (st in strategies) {
            val r = siteGet(st.first, referer = embedUrl, method = "POST", body = st.second, extra = st.third)
            token = extractTokenText(r.body)
            if (token != null) break
        }
        // 3) Yerel jeton
        if (token == null && cfg != null) {
            val secret = cfg.str("s")
            val g = cfg.intVal("g")
            if (!secret.isNullOrBlank() && g != null) token = mintToken(secret, g, 3600)
        }
        if (token != null) tryCandidate(0, token)
        return out
    }

    private suspend fun resolveTurboImgz(embedUrl: String, referer: String): ResolvedEmbed {
        val out = ResolvedEmbed("TurboImgz", embedUrl)
        val r = siteGet(embedUrl, referer = referer)
        if (r.code != 200) return out
        val fi = r.body.indexOf("file:")
        if (fi == -1) return out
        val raw = extractQuotedAfter(r.body.substring(fi, Math.min(r.body.length, fi + 600)), ":") ?: return out
        val url = stripSlashes(raw)
        if (isHttpUrl(url)) out.stream = url
        return out
    }

    private fun extractJsonField(raw: String, name: String): String? {
        val needle = "\"$name\""
        val i = raw.indexOf(needle)
        if (i == -1) return null
        var j = i + needle.length
        while (j < raw.length && raw[j].isWhitespace()) j++
        if (j >= raw.length || raw[j] != ':') return null
        j++
        while (j < raw.length && raw[j].isWhitespace()) j++
        if (j >= raw.length) return null
        val q = raw[j]
        if (q == '"' || q == '\'') {
            val k = raw.indexOf(q, j + 1)
            if (k == -1) return null
            return raw.substring(j + 1, k)
        }
        var end = j
        while (end < raw.length && raw[end] != ',' && raw[end] != '}') end++
        return raw.substring(j, end).trim()
    }

    private suspend fun resolveTurkeyPlayer(embedUrl: String, referer: String): ResolvedEmbed {
        val out = ResolvedEmbed("TRPlayer", embedUrl)
        val r = siteGet(embedUrl, referer = referer)
        if (r.code != 200) return out
        val body = r.body
        var vi = body.indexOf("var video")
        if (vi == -1) {
            var vIdx = body.indexOf("var")
            while (vIdx != -1) {
                var k2 = vIdx + 3
                while (k2 < body.length && body[k2].isWhitespace()) k2++
                if (body.startsWith("video", k2)) { vi = vIdx; break }
                vIdx = body.indexOf("var", vIdx + 1)
            }
        }
        if (vi == -1) return out
        val brace = body.indexOf('{', vi)
        if (brace == -1) return out
        val braceEnd = matchBracket(body, brace, '{', '}')
        if (braceEnd == -1) return out
        val raw = body.substring(brace, braceEnd + 1)
        val uid = extractJsonField(raw, "uid") ?: return out
        val md5v = extractJsonField(raw, "md5") ?: return out
        val id = extractJsonField(raw, "id") ?: return out
        val org = originOf(embedUrl)
        out.stream = "$org/m3u8/$uid/$md5v/master.txt?s=1&id=$id&cache=1"
        out.streamReferer = "$org/"
        return out
    }

    private suspend fun resolveVidMoxy(embedUrl: String, referer: String): ResolvedEmbed {
        val out = ResolvedEmbed("VidMoxy", embedUrl)
        val r = siteGet(embedUrl, referer = referer)
        if (r.code != 200) return out
        val page = r.body
        var m3u8: String? = null
        scanFileValues(page) { value, _, _ ->
            if (m3u8 != null) return@scanFileValues
            if (value.contains("\\x")) {
                val dec = vidmoxyHexToString(value)
                if (isHttpUrl(dec)) m3u8 = dec
            } else {
                val u = stripTrailingBS(stripSlashes(value))
                if (isHttpUrl(u)) m3u8 = u
            }
        }
        if (m3u8 == null) {
            val ei = page.indexOf("eval(function")
            if (ei != -1) {
                val stop = page.indexOf("var played", ei)
                val seg = page.substring(ei, if (stop == -1) Math.min(page.length, ei + 20000) else stop)
                val un = unpackPacked(seg)
                val twice = if (un != null) (unpackPacked(un) ?: un) else ""
                scanFileValues(twice) { value, _, _ ->
                    if (m3u8 != null) return@scanFileValues
                    val dec = vidmoxyHexToString(value)
                    if (isHttpUrl(dec)) m3u8 = dec
                }
            }
        }
        val stream = m3u8
        if (stream == null || !isHttpUrl(stream)) return out
        out.stream = stream
        val org = originOf(embedUrl)
        out.streamReferer = "$org/"
        for (t in parseJwSetup(page).tracks) {
            if (isHttpUrl(t.file)) out.subtitles.add(SubInfo(t.file, t.label.ifBlank { t.lang.ifBlank { "Türkçe" } }))
        }
        return out
    }

    private suspend fun resolveGeneric(embedUrl: String, referer: String): ResolvedEmbed {
        val out = ResolvedEmbed("Generic", embedUrl)
        val r = siteGet(embedUrl, referer = referer)
        if (r.code != 200) return out
        val page = r.body
        val ex = extractStreamFromPlayer(page)
        out.stream = ex.stream
        out.subtitles.addAll(ex.subtitles)
        if (out.stream == null) {
            scanQuotedUrls(page) { val0 ->
                if (out.stream == null) {
                    val u2 = stripTrailingBS(stripSlashes(val0))
                    if (endsWithAny(u2, listOf(".m3u8", ".mpd", ".mp4"))) out.stream = u2
                }
            }
        }
        return out
    }

    private suspend fun fetchPlaylist(url: String, referer: String): MasterPlaylist? {
        val r = siteGet(url, referer = referer, accept = "*/*")
        if (r.code != 200) return null
        return parseMasterPlaylist(url, r.body)
    }

    private fun pickBestVariant(variants: List<PlaylistVariant>): PlaylistVariant? {
        if (variants.isEmpty()) return null
        fun score(v: PlaylistVariant): Int {
            var s = v.height ?: 0
            val c = v.codecs.lowercase()
            if (c.contains("avc1")) s += 100000
            if (c.contains("av01")) s -= 1000
            return s
        }
        return variants.sortedByDescending { score(it) }.firstOrNull()
    }

    private suspend fun resolveOne(src: EmbedSource, cfg: JsonNode?, pageUrl: String): List<StreamResult> {
        val embed = src.embed
        val lower = embed.lowercase()
        val res: ResolvedEmbed = when {
            lower.contains("rapidvid") -> resolveRapidVid(embed, cfg)
            lower.contains("turbo.imgz.me") || lower.contains("/play/") -> resolveTurboImgz(embed, pageUrl)
            lower.contains("trplayer") || lower.contains("turkeyplayer") || lower.contains("trstx") -> resolveTurkeyPlayer(embed, pageUrl)
            lower.contains("vidmoxy") -> resolveVidMoxy(embed, pageUrl)
            endsWithAny(embed, listOf(".m3u8", ".mpd", ".mp4")) -> ResolvedEmbed("Direct", embed, embed)
            else -> resolveGeneric(embed, pageUrl)
        }
        val stream = res.stream ?: return emptyList()
        if (stream.isBlank()) return emptyList()

        var quality = "auto"
        val subs = ArrayList<SubInfo>()
        val seen = HashSet<String>()
        for (s in res.subtitles) if (s.url.isNotBlank() && seen.add(s.url)) subs.add(s)

        val isM3u8 = endsWithAny(stream, listOf(".m3u8"))
        if (isM3u8) {
            val pl = fetchPlaylist(stream, res.streamReferer ?: embed)
            if (pl != null) {
                val best = pickBestVariant(pl.variants)
                quality = when {
                    best?.height != null && best.height > 0 -> "${best.height}p"
                    pl.isMaster -> "auto"
                    else -> "HLS"
                }
                for (t in pl.subtitles) if (t.url.isNotBlank() && seen.add(t.url)) subs.add(SubInfo(t.url, t.label, t.lang))
            } else {
                quality = "HLS"
            }
        } else if (endsWithAny(stream, listOf(".mp4"))) {
            quality = "MP4"
        } else {
            quality = "HLS"
        }

        val referer = res.streamReferer ?: embed
        val headers = mapOf("User-Agent" to DEFAULT_UA)
        val suffix = src.provider + (if (src.kind == "part" && src.part > 1) " | Kısım ${src.part}" else "") + " | " + quality
        val out = ArrayList<StreamResult>()
        out.add(StreamResult(suffix, stream, quality, referer, headers, subs, isM3u8 = isM3u8))
        for (alt in res.alternates) {
            if (alt.isNotBlank() && alt != stream) {
                out.add(StreamResult(src.provider + " Alternatif", alt, "HLS", referer, headers, subs, isM3u8 = true))
            }
        }
        return out
    }

    /** Site yedegi: POST /player/client.php -> items -> ajax-data cozumu. */
    private suspend fun resolveFallbackStreams(pageUrl: String, cfg: JsonNode?): List<StreamResult> {
        val r = siteGet(
            "$BASE/player/client.php",
            method = "POST",
            body = "rbl",
            extra = mapOf("X-Requested-With" to "XMLHttpRequest", "Content-Type" to "text/plain;charset=UTF-8"),
            referer = pageUrl
        )
        if (r.code != 200) return emptyList()
        val j = jsonLooseParse(r.body.trim()) ?: return emptyList()
        val items = j.get("items") ?: return emptyList()
        if (!items.isArray) return emptyList()
        val sources = ArrayList<EmbedSource>()
        val seen = HashSet<String>()
        fun push(embed: String) {
            if (embed.isBlank() || seen.contains(embed)) return
            seen.add(embed)
            sources.add(EmbedSource("Fallback", "fallback", "tek", 1, embed))
        }
        for (it in items) {
            val id = it.str("id") ?: continue
            val no = it.str("no") ?: "1"
            val inner = decodeAjaxData(id, no)
            if (inner.isEmpty()) continue
            val iframeRe = Regex("""<iframe[^>]*src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            for (m in iframeRe.findAll(inner)) {
                val src = decodeEntities(m.groupValues[1])
                if (isHttpUrl(src) && !src.contains("youtube")) push(src)
            }
            scanQuotedUrls(inner) { val0 ->
                val u2 = stripSlashes(val0)
                if (endsWithAny(u2, listOf(".m3u8", ".mpd", ".mp4"))) push(u2)
            }
        }
        val out = ArrayList<StreamResult>()
        for (s in sources) out.addAll(resolveOne(s, cfg, pageUrl))
        return out
    }

    private fun parseEmbeddedSources(html: String): List<EmbedSource> {
        val sources = ArrayList<EmbedSource>()
        val seen = HashSet<String>()
        fun pushSource(provider: String, providerId: String, kind: String, part: Int, embed: String) {
            if (embed.isBlank() || !seen.add(embed)) return
            sources.add(EmbedSource(provider, providerId, kind, part, embed))
        }

        for (s in decodeScx(parseScxRaw(html))) {
            for (p in s.parts) {
                pushSource(s.name, s.id, p.kind, p.index, normalizeTurboEmbed(s.name, p.url))
            }
        }

        var ax = html.indexOf("ajax-data")
        while (ax != -1) {
            val tagStart = html.lastIndexOf('<', ax)
            val tagEnd = html.indexOf('>', ax)
            if (tagStart != -1 && tagEnd != -1) {
                val blockTag = html.substring(tagStart, tagEnd + 1)
                val bId = attrValue(blockTag, "data-id")
                val bNo = attrValue(blockTag, "data-no")
                if (!bId.isNullOrBlank() && !bNo.isNullOrBlank()) {
                    val inner = decodeAjaxData(bId, bNo)
                    if (inner.isNotEmpty()) {
                        val iframeRe = Regex("""<iframe[^>]*src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                        for (m in iframeRe.findAll(inner)) {
                            val src = decodeEntities(m.groupValues[1])
                            if (isHttpUrl(src) && !src.contains("youtube")) pushSource("Ajax", "ajax", "tek", 1, src)
                        }
                        scanQuotedUrls(inner) { val0 ->
                            val u2 = stripSlashes(val0)
                            if (endsWithAny(u2, listOf(".m3u8", ".mpd", ".mp4"))) pushSource("Ajax", "ajax", "tek", 1, u2)
                        }
                    }
                }
            }
            ax = html.indexOf("ajax-data", tagEnd + 1)
        }

        val iframeRe = Regex("""<iframe[^>]*>""", RegexOption.IGNORE_CASE)
        for (m in iframeRe.findAll(html)) {
            val tag = m.value
            val src = attrValue(tag, "src") ?: attrValue(tag, "data-src") ?: continue
            val u = src.trim()
            if (isHttpUrl(u) && !u.contains("youtube")) pushSource("Iframe", "iframe", "tek", 1, u)
        }
        return sources
    }

    override suspend fun getStreams(pageUrl: String): List<StreamResult> {
        val html = getPage(pageUrl) ?: return emptyList()
        val cfg = parsePlayerConfig(html)
        val sources = parseEmbeddedSources(html)
        val out = ArrayList<StreamResult>()
        if (sources.isNotEmpty()) {
            for (s in sources) {
                try {
                    out.addAll(resolveOne(s, cfg, pageUrl))
                } catch (_: Exception) {
                }
            }
        }
        if (out.isEmpty()) {
            try {
                out.addAll(resolveFallbackStreams(pageUrl, cfg))
            } catch (_: Exception) {
            }
        }
        val seen = HashSet<String>()
        return out.filter { it.url.isNotBlank() && seen.add(it.url) }
    }
}
