package com.mhr1453.plus

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mapper

/**
 * HDFilmDelisi (https://hdfilmdelisi1.com)
 * Arama: /api/search (403 olursa sitemap katalogu)  |  Oynatici: pl.vixolity.com embed -> ha.vixolity.com/vs/<videoId>
 */
class HDFilmDelisiProvider : MhrBaseProvider() {
    override var name = "HDFilmDelisi"
    override var mainUrl = BASE

    companion object {
        private const val BASE = "https://hdfilmdelisi1.com"

        @Volatile
        private var apiSearchBlocked = false

        @Volatile
        private var catalogCache: Catalog? = null

        private data class Catalog(val film: List<String>, val series: List<String>)
    }

    private data class SiteItem(
        val slug: String,
        val title: String,
        val originalTitle: String?,
        val year: Int?,
        val kind: String // "film" | "series"
    ) {
        val url: String get() = BASE + (if (kind == "film") "/film/" else "/dizi/") + slug
    }

    private data class EmbedSource(val key: String?, val title: String?, val url: String)

    private fun headers(referer: String? = null, accept: String? = null): Map<String, String> =
        htmlHeaders(referer ?: "$BASE/", accept)

    private suspend fun getPage(url: String, referer: String? = BASE + "/"): String? {
        return try {
            val r = app.get(url, headers = headers(referer))
            if (r.code == 200) r.text else null
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ arama (API)

    private suspend fun searchSite(query: String): List<SiteItem> {
        if (apiSearchBlocked) return emptyList()
        val code: Int
        val body: String
        try {
            val r = app.get("$BASE/api/search?q=${enc(query.trim())}", headers = headers(accept = "application/json"))
            code = r.code
            body = r.text
        } catch (_: Exception) {
            return emptyList()
        }
        if (code == 403) {
            apiSearchBlocked = true
            return emptyList()
        }
        if (code != 200) return emptyList()
        val j = jsonLooseParse(body) ?: return emptyList()
        val out = ArrayList<SiteItem>()
        val buckets = listOf(Pair(j.get("results"), "film"), Pair(j.get("series"), "series"))
        for ((arr, kind) in buckets) {
            if (arr == null || !arr.isArray) continue
            for (it in arr) {
                if (out.size >= 40) break
                val slug = it.str("slug") ?: continue
                val title = it.str("baslik") ?: it.str("orijinalBaslik") ?: ""
                out.add(
                    SiteItem(
                        slug = slug,
                        title = title,
                        originalTitle = it.str("orijinalBaslik"),
                        year = it.intVal("yayinYili"),
                        kind = kind
                    )
                )
            }
        }
        return out
    }

    // ------------------------------------------------------------------ arama (sitemap katalogu)

    private suspend fun loadCatalog(): Catalog {
        catalogCache?.let { return it }
        val res = try {
            app.get("$BASE/sitemap.xml", headers = headers(accept = "application/xml,text/xml,*/*")).let { Pair(it.code, it.text) }
        } catch (_: Exception) {
            Pair(0, "")
        }
        var locs = ArrayList<String>()
        if (res.first == 200) {
            Regex("<loc>([^<]*sitemap/(?:films|series)/[0-9]+)</loc>", RegexOption.IGNORE_CASE)
                .findAll(res.second).forEach { locs.add(it.groupValues[1]) }
        }
        if (locs.isEmpty()) {
            locs = arrayListOf("$BASE/sitemap/films/1", "$BASE/sitemap/series/1")
        }
        val bodies = ArrayList<Pair<String, String>>()
        for (loc in locs) {
            val text = try {
                val r = app.get(loc, headers = headers(accept = "application/xml,text/xml,*/*"))
                if (r.code == 200) r.text else ""
            } catch (_: Exception) {
                ""
            }
            bodies.add(Pair(loc, text))
        }
        val film = LinkedHashSet<String>()
        val series = LinkedHashSet<String>()
        val cre = Regex("<loc>https?://[^<]*?/(film|dizi)/([a-z0-9-]+)</loc>", RegexOption.IGNORE_CASE)
        for ((loc, body) in bodies) {
            if (body.isEmpty()) continue
            for (m in cre.findAll(body)) {
                if (m.groupValues[1] == "film") film.add(m.groupValues[2]) else series.add(m.groupValues[2])
            }
        }
        val cat = Catalog(film.toList(), series.toList())
        if (cat.film.isNotEmpty() || cat.series.isNotEmpty()) catalogCache = cat
        return cat
    }

    private fun scoreSlug(slug: String, names: List<String>): Int {
        val slugNorm = normalizeForCompare(slug.replace('-', ' '))
        if (slugNorm.isEmpty()) return 0
        var best = 0
        for (n in names) {
            val nb = normalizeForCompare(n)
            if (nb.isEmpty()) continue
            if (slugNorm == nb) return 100
            var s = 0
            val sim = diceSimilarity(slugNorm, nb)
            if (nb.length >= 6 && slugNorm.contains(nb)) s = 85
            else if (slugNorm.length >= 6 && nb.contains(slugNorm)) s = 80
            else if (sim >= 60) s = Math.round(sim * 0.9).toInt()
            if (s > best) best = s
        }
        return best
    }

    private fun extractJsonLd(html: String): JsonNode? {
        val needle = "application/ld+json"
        var i = 0
        while (true) {
            i = html.indexOf(needle, i)
            if (i == -1) return null
            val open = html.indexOf('{', i)
            if (open == -1) return null
            val close = matchBracket(html, open, '{', '}')
            if (close == -1) return null
            val j = jsonLooseParse(html.substring(open, close + 1))
            i = close + 1
            if (j != null && !j.str("name").isNullOrBlank() &&
                (!j.str("datePublished").isNullOrBlank() || !j.str("releaseDate").isNullOrBlank() || !j.str("startDate").isNullOrBlank())
            ) return j
        }
    }

    private suspend fun verifySitemapCandidate(kind: String, slug: String): SiteItem? {
        val html = getPage((if (kind == "film") "$BASE/film/" else "$BASE/dizi/") + slug) ?: return null
        val ld = extractJsonLd(html) ?: return null
        val title = ld.str("name") ?: return null
        return SiteItem(slug, title, ld.str("alternateName"), yearOf(ld.str("datePublished")), kind)
    }

    private fun slugToTitle(slug: String): String = slug.replace('-', ' ')

    private fun slugFromName(name: String): String? {
        val s = normalizeTitle(name).replace(Regex("[^a-z0-9]+"), "-").trim('-')
        return s.ifEmpty { null }
    }

    private suspend fun probeDirectSlug(kind: String, slug: String, names: List<String>): SiteItem? {
        val html = getPage((if (kind == "film") "$BASE/film/" else "$BASE/dizi/") + slug) ?: return null
        val ld = extractJsonLd(html) ?: return null
        val name = ld.str("name") ?: return null
        var best = 0
        for (n in names) {
            val s1 = diceSimilarity(name, n)
            if (s1 > best) best = s1
            val alt = ld.str("alternateName")
            if (!alt.isNullOrBlank()) {
                val s2 = diceSimilarity(alt, n)
                if (s2 > best) best = s2
            }
        }
        if (best < 60) return null
        return SiteItem(slug, name, ld.str("alternateName"), yearOf(ld.str("datePublished")), kind)
    }

    private suspend fun probeDirectNames(names: List<String>, wantType: String): SiteItem? {
        val kinds = if (wantType == "movie") listOf("film", "series") else listOf("series", "film")
        for (i in 0 until Math.min(2, names.size)) {
            val slug = slugFromName(names[i]) ?: continue
            for (kind in kinds) {
                val found = probeDirectSlug(kind, slug, names)
                if (found != null) return found
            }
        }
        return null
    }

    private suspend fun searchSitemap(names: List<String>, wantType: String): List<SiteItem> {
        val catalog = loadCatalog()
        val pools = if (wantType == "movie") {
            listOf(Pair("film", catalog.film))
        } else {
            listOf(Pair("series", catalog.series), Pair("film", catalog.film))
        }
        val scored = ArrayList<Triple<String, String, Int>>()
        for ((kind, list) in pools) {
            for (slug in list) {
                val sc = scoreSlug(slug, names)
                if (sc >= 60) scored.add(Triple(kind, slug, sc))
            }
        }
        scored.sortByDescending { it.third }
        val seen = HashSet<String>()
        val top = ArrayList<Triple<String, String, Int>>()
        for (s in scored) {
            if (top.size >= 5) break
            if (seen.add(s.first + ":" + s.second)) top.add(s)
        }
        val items = ArrayList<SiteItem>()
        for (cand in top) {
            verifySitemapCandidate(cand.first, cand.second)?.let { items.add(it) }
        }
        if (items.isEmpty() && top.isNotEmpty() && top[0].third >= 80) {
            val slug = top[0].second
            val kind = top[0].first
            return listOf(SiteItem(slug, slugToTitle(slug), null, null, kind))
        }
        return items
    }

    private fun pickBestItem(items: List<SiteItem>, names: List<String>, year: Int?, wantType: String): SiteItem? {
        var best: SiteItem? = null
        var bestScore = 0.0
        for (it in items) {
            if (it.title.isBlank() || it.slug.isBlank()) continue
            val itYear = it.year
            val yearKnown = year != null && itYear != null
            if (yearKnown && Math.abs(itYear!! - year!!) > 1) continue
            var score = 0.0
            val itNorm = normalizeForCompare(it.title)
            val origNorm = if (it.originalTitle != null) normalizeForCompare(it.originalTitle) else ""
            for (n in names) {
                if (n.isBlank()) continue
                val nb = normalizeForCompare(n)
                val eq = itNorm == nb || (origNorm.isNotEmpty() && origNorm == nb)
                val pfxOk = commonPrefixLen(itNorm, nb) >= 10 && (!yearKnown || itYear == year)
                val sim = if (yearKnown && itYear != year) 0.0 else diceSimilarity(it.title, n).toDouble()
                val cand = when {
                    eq -> 85.0
                    pfxOk -> Math.max(75.0, sim * 0.85)
                    else -> sim * 0.85
                }
                if (cand > score) score = cand
            }
            if (score == 0.0) continue
            if (yearKnown) score += if (itYear == year) 15 else 8
            if (wantType == "movie" && it.kind == "film") score += 5
            if (wantType == "tv" && it.kind == "series") score += 5
            if (score > bestScore) {
                bestScore = score
                best = it
            }
        }
        return if (bestScore >= 60) best else null
    }

    override suspend fun resolveSiteUrl(meta: MediaMeta): String? {
        val names = listOfNotNull(meta.title, meta.originalTitle).filter { it.isNotBlank() }.distinct()
        if (names.isEmpty()) return null
        val wantType = if (meta.kind == "movie") "movie" else "tv"
        var sitemapItems: List<SiteItem>? = null
        for (q in names) {
            val items = searchSite(q)
            val match = pickBestItem(items, names, meta.year, wantType)
            if (match != null) return match.url
            val sItems = sitemapItems ?: searchSitemap(names, wantType).also { sitemapItems = it }
            val sMatch = pickBestItem(sItems, names, meta.year, wantType)
            if (sMatch != null) return sMatch.url
        }
        val direct = probeDirectNames(names, wantType)
        return direct?.url
    }

    // ------------------------------------------------------------------ RSC flight

    private fun extractFlight(html: String): String {
        val out = StringBuilder()
        val needle = "self.__next_f.push("
        var i = 0
        while (true) {
            i = html.indexOf(needle, i)
            if (i == -1) break
            var j = i + needle.length
            while (j < html.length && html[j].isWhitespace()) j++
            if (j >= html.length || html[j] != '[') { i = j; continue }
            j++
            while (j < html.length && html[j].isWhitespace()) j++
            while (j < html.length && html[j] in '0'..'9') j++
            while (j < html.length && html[j].isWhitespace()) j++
            if (j >= html.length || html[j] != ',') { i = j; continue }
            j++
            while (j < html.length && html[j].isWhitespace()) j++
            if (j >= html.length || html[j] != '"') { i = j; continue }
            val startQuote = j
            var k = j + 1
            while (k < html.length) {
                val c = html[k]
                if (c == '\\') { k += 2; continue }
                if (c == '"') break
                k++
            }
            val raw = html.substring(startQuote, Math.min(k + 1, html.length))
            val str = try {
                mapper.readTree(raw).asText()
            } catch (_: Exception) {
                html.substring(startQuote + 1, Math.min(k, html.length))
            }
            out.append(str)
            i = k
        }
        return out.toString()
    }

    private fun flightValue(buf: String, key: String): JsonNode? {
        val m = Regex("\"" + Regex.escape(key) + "\"\\s*:").find(buf) ?: return null
        var i = m.range.last + 1
        while (i < buf.length && buf[i].isWhitespace()) i++
        if (i >= buf.length) return null
        val open = buf[i]
        if (open != '{' && open != '[') {
            var j = i
            while (j < buf.length && ",}]".indexOf(buf[j]) == -1) j++
            return null
        }
        val close = if (open == '{') '}' else ']'
        val end = matchBracket(buf, i, open, close)
        if (end == -1) return null
        return jsonLooseParse(buf.substring(i, end + 1))
    }

    private fun extractEmbedSources(html: String): List<EmbedSource> {
        val out = ArrayList<EmbedSource>()
        val flight = extractFlight(html)
        val raw = flightValue(flight, "sources")
        if (raw != null && raw.isArray) {
            for (s in raw) {
                val url = s.str("url") ?: continue
                out.add(EmbedSource(s.str("key"), s.str("title"), url))
            }
        }
        if (out.isEmpty()) {
            val seen = HashSet<String>()
            for (m in Regex("https?://pl[.]vixolity[.]com/([A-Za-z0-9+/=_-]+)", RegexOption.IGNORE_CASE).findAll(html)) {
                val url = "https://pl.vixolity.com/" + m.groupValues[1]
                if (seen.add(url)) out.add(EmbedSource(null, null, url))
            }
        }
        return out
    }

    override suspend fun getEpisodes(seriesUrl: String): List<SiteEpisode> {
        val html = getPage(seriesUrl) ?: return emptyList()
        val out = ArrayList<SiteEpisode>()
        val raw = flightValue(extractFlight(html), "sezonlar")
        if (raw != null && raw.isArray && raw.size() > 0) {
            for (s in raw) {
                val sn = s.intVal("sezonNo") ?: continue
                val bolumler = s.get("bolumler")
                if (bolumler != null && bolumler.isArray) {
                    for (b in bolumler) {
                        val en = b.intVal("bolumNo") ?: continue
                        out.add(SiteEpisode(sn, en, "$seriesUrl/sezon-$sn/bolum-$en", b.str("ad")))
                    }
                }
            }
        }
        if (out.isEmpty()) {
            val seen = HashSet<String>()
            for (m in Regex("/sezon-([0-9]+)/bolum-([0-9]+)").findAll(html)) {
                val sn = m.groupValues[1].toIntOrNull() ?: continue
                val en = m.groupValues[2].toIntOrNull() ?: continue
                if (seen.add("$sn:$en")) out.add(SiteEpisode(sn, en, "$seriesUrl/sezon-$sn/bolum-$en"))
            }
        }
        out.sortWith(compareBy({ it.season }, { it.episode }))
        return out
    }

    // ------------------------------------------------------------------ Vixolity cozumleme

    private fun decodeEmbedToken(token: String): String? {
        var s = token.trim()
        for (i in 0 until 3) {
            s = String(b64Decode(s), Charsets.ISO_8859_1)
        }
        s = s.trim()
        return if (Regex("^tt[0-9]+(/s[0-9]+/e[0-9]+)?$").matches(s)) s else null
    }

    /** Embed sayfasindaki obfuscate payload'dan AYAR (kaynak, videoId) cikarir. */
    private fun decodeVixolityPayload(html: String): JsonNode? {
        val re = Regex("""[}][)][(]\s*'([0-9a-fA-F]+)'(?:,\s*'?([0-9]+)'?)?""")
        val m = re.find(html) ?: return null
        val offset = m.groupValues[2].toIntOrNull() ?: 0
        val bytes = hexToBytes(m.groupValues[1]).reversedArray()
        val reversed = String(bytes, Charsets.ISO_8859_1)
        val stage1 = b64Decode(reversed)
        val stage2 = String(stage1, Charsets.ISO_8859_1)
        val sb = StringBuilder()
        for (c in stage2) {
            sb.append((((c.code - offset) % 256 + 256) % 256).toChar())
        }
        val source = try {
            String(b64Decode(sb.toString()), Charsets.UTF_8)
        } catch (_: Exception) {
            return null
        }
        val am = Regex("""var\s+AYAR\s*=\s*\{""").find(source) ?: return null
        val braceStart = am.range.last
        val braceEnd = matchBracket(source, braceStart, '{', '}')
        if (braceEnd < 0) return null
        return jsonLooseParse(source.substring(braceStart, braceEnd + 1))
    }

    private suspend fun resolveEmbed(embedUrl: String, label: String?): StreamResult? {
        val html = getPage(embedUrl) ?: return null
        var manifest: String? = null
        val ayar = decodeVixolityPayload(html)
        if (ayar != null) {
            manifest = ayar.str("kaynak")?.takeIf { it.isNotBlank() }
        }
        if (manifest == null) {
            val tm = Regex("vixolity[.]com/([A-Za-z0-9+/=_-]+)", RegexOption.IGNORE_CASE).find(embedUrl)
            val vid = tm?.let { decodeEmbedToken(it.groupValues[1]) }
            if (vid != null) manifest = "https://ha.vixolity.com/vs/$vid"
        }
        if (manifest == null) {
            manifest = Regex("https?://[a-z0-9.-]*vixolity[.]com/vs/[a-z0-9/_-]+", RegexOption.IGNORE_CASE)
                .find(html)?.value
        }
        val man = manifest ?: return null
        try {
            val r = app.get(
                man,
                headers = headers(embedUrl, "application/vnd.apple.mpegurl,application/x-mpegURL,*/*"),
                referer = embedUrl
            )
            if (r.code != 200) return null
            val pl = parseMasterPlaylist(man, r.text)
            val quality = topQualityLabel(pl, if (pl.isMaster) "auto" else "HLS")
            val subs = pl.subtitles.map { SubInfo(it.url, it.label, it.lang) }
            return StreamResult(
                provider = label ?: "Vixolity",
                url = man,
                quality = quality,
                referer = embedUrl,
                headers = mapOf("User-Agent" to DEFAULT_UA),
                subtitles = subs,
                isM3u8 = true
            )
        } catch (_: Exception) {
            return null
        }
    }

    override suspend fun getStreams(pageUrl: String): List<StreamResult> {
        val html = getPage(pageUrl) ?: return emptyList()
        val sources = extractEmbedSources(html)
        if (sources.isEmpty()) return emptyList()
        val out = ArrayList<StreamResult>()
        for (src in sources) {
            val res = resolveEmbed(src.url, src.title) ?: continue
            if (out.none { it.url == res.url }) out.add(res)
        }
        return out
    }
}
