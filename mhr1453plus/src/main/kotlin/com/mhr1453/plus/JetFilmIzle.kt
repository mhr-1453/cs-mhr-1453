package com.mhr1453.plus

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app

/**
 * JetFilmIzle (jetfilmizle2.biz ve aliaslari)
 * Arama: /ara?q=  |  Oynatici: data-pv -> <provider>/assets/js/s.php?s=<slug> -> window.__PLAYER__ -> HLS master
 */
class JetFilmIzleProvider : MhrBaseProvider() {
    override var name = "JetFilmIzle"
    override var mainUrl = "https://jetfilmizle2.biz"

    companion object {
        private val HOSTS = listOf(
            "https://jetfilmizle2.biz",
            "https://jetfilmizle.sbs",
            "https://jetfilmizle.eu",
            "https://jetfilmizle.app",
            "https://jetfilmizle.nl"
        )
        private const val DEFAULT_PROVIDER = "https://play2.pilavyerplay.top"

        @Volatile
        private var activeHost: String? = null
    }

    private data class Item(
        val type: String,
        val slug: String,
        val url: String,
        val title: String,
        val year: Int?,
        val poster: String?
    )

    private data class Shell(val slug: String?, val provider: String)
    private data class ResolvedPlayer(
        val provider: String,
        val title: String?,
        val master: String,
        val variants: List<PlaylistVariant>,
        val subs: List<SubInfo>
    )

    private fun attr(tag: String, name: String): String? {
        val m = Regex("""(?:^|\s)$name[=]["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(tag) ?: return null
        return decodeEntities(m.groupValues[1])
    }

    private fun headers(referer: String? = null): Map<String, String> {
        val h = LinkedHashMap(htmlHeaders(referer))
        h["Referer"] = referer ?: (activeHost ?: mainUrl) + "/"
        return h
    }

    private suspend fun resolveHost(): String {
        activeHost?.let { return it }
        for (h in HOSTS) {
            try {
                val r = app.get("$h/", headers = headers("$h/"))
                if (r.code == 200) {
                    activeHost = h
                    return h
                }
            } catch (_: Exception) {
            }
        }
        throw IllegalStateException("JetFilmIzle: hiçbir host erişilebilir değil")
    }

    private suspend fun getPage(url: String, referer: String? = null): String? {
        val host = activeHost ?: runCatching { resolveHost() }.getOrNull() ?: mainUrl
        return try {
            app.get(url, headers = headers(referer ?: "$host/")).text
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ arama

    private fun parseCards(html: String): List<Item> {
        val out = ArrayList<Item>()
        val seen = HashSet<String>()
        val re = Regex("""<a[ ]+href[=]["'](https?://[^"']+/(?:film|dizi|anime)/[a-z0-9-]+)["'][^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        for (m in re.findAll(html)) {
            val url = m.groupValues[1]
            if (!seen.add(url)) continue
            val inner = m.groupValues[2]
            if (!inner.contains("<img") && !inner.contains("<h3")) continue
            val type = when {
                url.contains("/film/") -> "movie"
                url.contains("/dizi/") -> "tv"
                else -> "anime"
            }
            val slug = url.substringAfterLast('/')
            val imgTag = Regex("<img[^>]*>", RegexOption.IGNORE_CASE).find(inner)?.value
            val h3 = Regex("<h3[^>]*>([\\s\\S]*?)</h3>", RegexOption.IGNORE_CASE).find(inner)?.groupValues?.get(1)
            val yearStr = Regex("""<p[^>]*text-content-muted[^>]*>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
                .find(inner)?.groupValues?.get(1)?.let { stripTags(it) }
            val title = if (h3 != null) stripTags(h3) else (imgTag?.let { attr(it, "alt") } ?: "")
            val poster = imgTag?.let { resolveUrl(url, attr(it, "src") ?: attr(it, "data-src")) }
            out.add(
                Item(
                    type = type,
                    slug = slug,
                    url = url,
                    title = title,
                    year = yearStr?.takeIf { Regex("^\\d{4}$").matches(it) }?.toIntOrNull(),
                    poster = poster
                )
            )
        }
        return out
    }

    private suspend fun siteSearch(query: String): List<Item> {
        val host = resolveHost()
        return try {
            val html = app.get("$host/ara?q=${enc(query.trim())}", headers = headers("$host/")).text
            parseCards(html)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun pickBestMatch(items: List<Item>, names: List<String>, year: Int?, wantType: String): Item? {
        var best: Item? = null
        var bestScore = 0.0
        for (it in items) {
            if (it.title.isBlank() || it.url.isBlank()) continue
            val itYear = it.year
            val yearKnown = year != null && itYear != null
            if (yearKnown && Math.abs(itYear!! - year!!) > 1) continue

            var nameScore = 0.0
            val itNorm = normalizeForCompare(it.title)
            for (n in names) {
                if (n.isBlank()) continue
                val nb = normalizeForCompare(n)
                val eq = itNorm == nb
                val pfxOk = commonPrefixLen(itNorm, nb) >= 10 && (!yearKnown || itYear == year)
                val sim = if (yearKnown && itYear != year) 0.0 else diceSimilarity(it.title, n).toDouble()
                val cand = when {
                    eq -> 85.0
                    pfxOk -> Math.max(75.0, sim * 0.85)
                    nb.length >= 6 && itNorm.contains(nb) -> 75.0
                    else -> sim * 0.85
                }
                if (cand > nameScore) nameScore = cand
            }
            var score = nameScore
            if (yearKnown) score += if (itYear == year) 15 else 8
            if (wantType == "movie" && it.type == "movie") score += 5
            if (wantType != "movie" && it.type != "movie") score += 5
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
        for (n in names) {
            val items = siteSearch(n)
            val match = pickBestMatch(items, names, meta.year, wantType)
            if (match != null) return match.url
        }
        return null
    }

    // ------------------------------------------------------------------ bolumler

    private fun parseEpisodeLinks(html: String): List<SiteEpisode> {
        val out = ArrayList<SiteEpisode>()
        val seen = HashSet<String>()
        val re = Regex("""href[=]["'](https?://[^"']+/(?:dizi|anime)/[a-z0-9-]+/sezon-([0-9]+)/bolum-([0-9]+))["']""", RegexOption.IGNORE_CASE)
        for (m in re.findAll(html)) {
            val url = m.groupValues[1]
            if (!seen.add(url)) continue
            val s = m.groupValues[2].toIntOrNull() ?: continue
            val e = m.groupValues[3].toIntOrNull() ?: continue
            out.add(SiteEpisode(s, e, url))
        }
        return out
    }

    override suspend fun getEpisodes(seriesUrl: String): List<SiteEpisode> {
        val host = resolveHost()
        val base = seriesUrl.trimEnd('/')
        val first = getPage("$base?sezon=1", "$host/") ?: getPage(base, "$host/") ?: return emptyList()
        val seasonNos = LinkedHashSet<Int>()
        Regex("[?&]sezon=([0-9]+)").findAll(first).forEach { it.groupValues[1].toIntOrNull()?.let { s -> seasonNos.add(s) } }
        Regex("/sezon-([0-9]+)").findAll(first).forEach { it.groupValues[1].toIntOrNull()?.let { s -> seasonNos.add(s) } }
        if (seasonNos.isEmpty()) seasonNos.add(1)

        val map = LinkedHashMap<String, SiteEpisode>()
        for (ep in parseEpisodeLinks(first)) map.putIfAbsent(ep.url, ep)
        for (sn in seasonNos) {
            if (sn == 1) continue
            val html = getPage("$base?sezon=$sn", "$host/") ?: continue
            for (ep in parseEpisodeLinks(html)) map.putIfAbsent(ep.url, ep)
        }
        return map.values.sortedWith(compareBy({ it.season }, { it.episode }))
    }

    // ------------------------------------------------------------------ oynatici

    private fun parsePlayerShell(html: String): Shell {
        val pv = Regex("""data-pv[=]["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
        var provider: String? = null
        val scriptRe = Regex("""<script[^>]*src[=]["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        for (m in scriptRe.findAll(html)) {
            val src = m.groupValues[1]
            if (src.contains("/assets/js/core.js") || src.contains("/e/c.js")) {
                provider = originOf(src)
                break
            }
        }
        return Shell(pv, provider?.takeIf { it.isNotBlank() } ?: DEFAULT_PROVIDER)
    }

    private fun extractPlayerConfig(text: String): JsonNode? {
        val idx = text.indexOf("window.__PLAYER__")
        if (idx == -1) return null
        val start = text.indexOf('{', idx)
        if (start == -1) return null
        val end = matchBracket(text, start, '{', '}')
        if (end == -1) return null
        return jsonLooseParse(text.substring(start, end + 1))
    }

    private suspend fun resolvePlayer(slug: String, provider: String, referer: String): ResolvedPlayer? {
        val sUrl = "$provider/assets/js/s.php?s=${enc(slug)}"
        val body = try {
            app.get(sUrl, headers = headers(referer), referer = referer).text
        } catch (_: Exception) {
            null
        } ?: return null
        val cfg = extractPlayerConfig(body)
        if (cfg == null) {
            // Muhtemelen origin kilidi ya da player JSON yok
            return null
        }
        val streamRaw = cfg.str("stream")?.takeIf { it.isNotBlank() } ?: return null
        val streamUrl = resolveUrl(sUrl, streamRaw)

        val subs = ArrayList<SubInfo>()
        val seenSubs = HashSet<String>()
        cfg.get("subs")?.forEach { s ->
            val src = s.str("src") ?: return@forEach
            val u = resolveUrl("$provider/", src)
            if (seenSubs.add(u)) {
                subs.add(SubInfo(u, s.str("label") ?: s.str("lang") ?: "Altyazı", s.str("lang") ?: "tr"))
            }
        }

        var variants: List<PlaylistVariant> = emptyList()
        try {
            val r = app.get(streamUrl, headers = headers(referer).toMutableMap().also { it["Accept"] = "application/vnd.apple.mpegurl,application/x-mpegURL,*/*" }, referer = referer)
            if (r.code == 200 && r.text.trimStart().startsWith("#EXTM3U")) {
                val pl = parseMasterPlaylist(streamUrl, r.text)
                variants = pl.variants
                for (t in pl.subtitles) {
                    if (seenSubs.add(t.url)) subs.add(SubInfo(t.url, t.label, t.lang))
                }
            }
        } catch (_: Exception) {
        }

        return ResolvedPlayer(provider, cfg.str("title"), streamUrl, variants, subs)
    }

    override suspend fun getStreams(pageUrl: String): List<StreamResult> {
        var url = pageUrl
        var html = getPage(url) ?: return emptyList()
        var shell = parsePlayerShell(html)

        // Film sayfasi ise /izle denemesi
        if (shell.slug == null && url.contains("/film/") && !url.endsWith("/izle")) {
            val alt = url.trimEnd('/') + "/izle"
            val altHtml = getPage(alt)
            if (altHtml != null) {
                val altShell = parsePlayerShell(altHtml)
                if (altShell.slug != null) {
                    url = alt
                    html = altHtml
                    shell = altShell
                }
            }
        }

        // Bolum URL'si dogrudan player icermiyorsa dizi sayfasindaki bolum linkini dene
        if (shell.slug == null) {
            val m = Regex("/sezon-([0-9]+)/bolum-([0-9]+)").find(url)
            if (m != null) {
                val s = m.groupValues[1].toIntOrNull() ?: 1
                val e = m.groupValues[2].toIntOrNull() ?: 1
                val base = url.substring(0, m.range.first)
                val host = resolveHost()
                val seriesHtml = getPage("$base?sezon=$s", "$host/") ?: return emptyList()
                val target = parseEpisodeLinks(seriesHtml).firstOrNull { it.season == s && it.episode == e } ?: return emptyList()
                url = target.url
                html = getPage(url) ?: return emptyList()
                shell = parsePlayerShell(html)
            }
        }

        val slug = shell.slug ?: return emptyList()
        val referer = originOf(url).ifBlank { resolveHost() }
        val res = resolvePlayer(slug, shell.provider, referer) ?: return emptyList()

        val out = ArrayList<StreamResult>()
        val top = res.variants.firstOrNull()
        val quality = if (top?.height != null && top.height > 0) "${top.height}p" else "auto"
        val headers = mapOf("User-Agent" to DEFAULT_UA)
        out.add(StreamResult("HLS", res.master, quality, referer, headers, res.subs, isM3u8 = true))
        for (v in res.variants.take(3)) {
            if (v.url == res.master) continue
            val q = if (v.height != null && v.height > 0) "${v.height}p" else "auto"
            out.add(StreamResult("HLS varyant", v.url, q, referer, headers, res.subs, isM3u8 = true))
        }
        return out
    }
}
