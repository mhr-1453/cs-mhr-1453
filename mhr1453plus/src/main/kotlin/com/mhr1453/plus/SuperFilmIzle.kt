package com.mhr1453.plus

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.app

/**
 * SuperFilmIzle (https://superfilmizle2.icu)
 * Arama: /ara?q=  |  Oynatici: data-pv -> <provider>/assets/js/s.php?s=<slug> -> window.__PLAYER__
 */
class SuperFilmIzleProvider : MhrBaseProvider() {
    override var name = "SuperFilmIzle"
    override var mainUrl = "https://superfilmizle2.icu"

    private data class Card(val title: String, val url: String, val year: Int?)
    private data class Candidate(val kind: String, val host: String, val pageUrl: String)
    private data class Resolved(
        val stream: String,
        val subs: List<SubInfo>,
        val title: String,
        val kind: String
    )

    private fun headers(referer: String? = null): Map<String, String> {
        val h = LinkedHashMap<String, String>()
        h["User-Agent"] = DEFAULT_UA
        h["Accept"] = "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8"
        h["Accept-Language"] = "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7"
        if (referer != null) {
            h["Referer"] = referer
            h["Origin"] = originOf(referer)
        }
        return h
    }

    private suspend fun siteGet(url: String, referer: String? = null): String? {
        return try {
            app.get(url, headers = headers(referer)).text
        } catch (_: Exception) {
            null
        }
    }

    // ------------------------------------------------------------------ arama

    private fun parseCards(html: String): List<Card> {
        val out = ArrayList<Card>()
        val seen = HashSet<String>()
        val cardRe = Regex("""<a href="(https?://[^"]+)" class="group block">([\s\S]*?)</a>""")
        for (m in cardRe.findAll(html)) {
            val url = m.groupValues[1]
            if (!url.startsWith(mainUrl)) continue
            if (!seen.add(url)) continue
            val block = m.groupValues[2]
            val title = Regex("<h3[^>]*>([^<]+)</h3>").find(block)?.groupValues?.get(1)?.trim() ?: continue
            val yearStr = Regex("""text-xs text-content-muted">([^<]+)<""").find(block)?.groupValues?.get(1)?.trim()
            out.add(Card(decodeEntities(title), url, yearOf(yearStr)))
        }
        return out
    }

    private suspend fun searchSite(query: String): List<Card> {
        val queries = LinkedHashSet<String>()
        queries.add(query)
        val folded = asciiFold(query)
        if (folded.isNotEmpty()) {
            queries.add(folded)
            val slug = folded.replace(Regex("\\s+"), "-")
            if (slug.isNotEmpty()) queries.add(slug)
        }
        for (q in queries) {
            val html = siteGet("$mainUrl/ara?q=${enc(q)}") ?: continue
            val cards = parseCards(html)
            if (cards.isNotEmpty()) return cards
        }
        return emptyList()
    }

    private fun pickBestCard(cards: List<Card>, names: List<String>, year: Int?): Card? {
        var best: Card? = null
        var bestScore = -1
        for (card in cards) {
            val a = normalizeForCompare(card.title)
            if (a.isEmpty()) continue
            val cardYear = card.year
            val yearKnown = cardYear != null && year != null
            if (yearKnown && Math.abs(cardYear!! - year!!) > 1) continue
            var nameScore = 0
            for (n in names) {
                val b = normalizeForCompare(n)
                if (b.isEmpty()) continue
                if (a == b) { nameScore = Math.max(nameScore, 100); continue }
                if (commonPrefixLen(a, b) >= 10 && (!yearKnown || cardYear == year)) {
                    nameScore = Math.max(nameScore, 75); continue
                }
                if (yearKnown && cardYear != year) continue
                if (a.contains(b) || b.contains(a)) nameScore = Math.max(nameScore, 80)
                else if (diceSimilarity(a, b) >= 70) nameScore = Math.max(nameScore, 70)
            }
            if (nameScore == 0) continue
            var score = nameScore
            if (yearKnown) score += if (cardYear == year) 20 else 10
            if (score > bestScore) { bestScore = score; best = card }
        }
        return if (bestScore >= 70) best else null
    }

    override suspend fun resolveSiteUrl(meta: MediaMeta): String? {
        val names = listOfNotNull(meta.title, meta.originalTitle).filter { it.isNotBlank() }.distinct()
        if (names.isEmpty()) return null
        for (n in names) {
            val cards = searchSite(n)
            if (cards.isEmpty()) continue
            val match = pickBestCard(cards, names, meta.year)
            if (match != null) return match.url
        }
        return null
    }

    // ------------------------------------------------------------------ bolumler

    private fun parseEpisodeUrl(url: String): Pair<Int, Int>? {
        Regex("/sezon-([0-9]+)/bolum-([0-9]+)").find(url)?.let {
            val s = it.groupValues[1].toIntOrNull()
            val e = it.groupValues[2].toIntOrNull()
            if (s != null && e != null) return Pair(s, e)
        }
        Regex("/bolum/[a-z0-9-]*?-([0-9]+)-sezon-([0-9]+)-bolum").find(url)?.let {
            val e = it.groupValues[1].toIntOrNull()
            val s = it.groupValues[2].toIntOrNull()
            if (s != null && e != null) return Pair(s, e)
        }
        return null
    }

    private fun collectEpisodes(html: String, blocks: MutableMap<String, String>) {
        val re = Regex("""<a href="(https?://[^"]*bolum[^"]*)"[^>]*>([\s\S]*?)</a>""")
        for (m in re.findAll(html)) {
            val url = m.groupValues[1]
            if (!url.startsWith(mainUrl)) continue
            if (parseEpisodeUrl(url) == null) continue
            val block = m.groupValues[2]
            val prev = blocks[url]
            if (prev == null || (!prev.contains("<img") && block.contains("<img"))) blocks[url] = block
        }
    }

    override suspend fun getEpisodes(seriesUrl: String): List<SiteEpisode> {
        val first = siteGet(seriesUrl) ?: return emptyList()
        val seasonNos = LinkedHashSet<Int>()
        Regex("[?&]sezon=([0-9]+)").findAll(first).forEach {
            it.groupValues[1].toIntOrNull()?.let { s -> seasonNos.add(s) }
        }
        if (seasonNos.isEmpty()) seasonNos.add(1)

        val blocks = LinkedHashMap<String, String>()
        collectEpisodes(first, blocks)
        val sep = if (seriesUrl.contains("?")) "&" else "?"
        for (sn in seasonNos) {
            if (sn == 1) continue
            val html = siteGet("$seriesUrl$sep" + "sezon=$sn") ?: continue
            collectEpisodes(html, blocks)
        }

        val eps = ArrayList<SiteEpisode>()
        for ((url, block) in blocks) {
            val se = parseEpisodeUrl(url) ?: continue
            val t = Regex("<h3[^>]*>([^<]+)</h3>").find(block)?.groupValues?.get(1)
                ?: Regex("""<p[^>]*class="[^"]*font-semibold[^"]*"[^>]*>([^<]+)</p>""").find(block)?.groupValues?.get(1)
                ?: Regex("""<img[^>]*alt="([^"]+)"""").find(block)?.groupValues?.get(1)
            eps.add(SiteEpisode(se.first, se.second, url, t?.let { decodeEntities(it.trim()) }))
        }
        eps.sortWith(compareBy({ it.season }, { it.episode }))
        return eps
    }

    // ------------------------------------------------------------------ oynatici

    private fun playerCandidates(html: String): List<Candidate> {
        val out = ArrayList<Candidate>()
        val seen = HashSet<String>()

        val coreHosts = Regex("""src="(https?://[^/?"]+)/(?:e/c|assets/js/core)[.]js""")
            .findAll(html).map { it.groupValues[1] }.toList()

        for (m in Regex("""data-pv="([^"]+)""").findAll(html)) {
            val slug = m.groupValues[1]
            for (h in coreHosts) {
                val u = "$h/assets/js/s.php?s=${enc(slug)}"
                if (seen.add(u)) out.add(Candidate("pilavyer", h, u))
            }
        }

        for (m in Regex("""<iframe[^>]*src="(https?://[^"]+/embed/[^"]+)""").findAll(html)) {
            val src = m.groupValues[1]
            val host = originOf(src)
            if (seen.add(src)) {
                out.add(Candidate(if (host.contains("lucifer")) "lucifer" else "embed", host, src))
            }
            val slug2 = src.substringAfterLast('/').substringBefore('?')
            val alt = "$host/assets/js/s.php?s=${enc(slug2)}"
            if (seen.add(alt)) out.add(Candidate("pilavyer", host, alt))
        }
        return out
    }

    private suspend fun fetchWatchPage(watchUrl: String): Pair<String, String> {
        val html = siteGet(watchUrl, "$mainUrl/") ?: ""
        if (playerCandidates(html).isNotEmpty()) return Pair(watchUrl, html)
        val alt = watchUrl.trimEnd('/') + "/izle/"
        if (alt != watchUrl) {
            val html2 = siteGet(alt, "$mainUrl/")
            if (html2 != null && playerCandidates(html2).isNotEmpty()) return Pair(alt, html2)
        }
        return Pair(watchUrl, html)
    }

    private fun extractPlayerJson(html: String): JsonNode? {
        val idx = html.indexOf("window.__PLAYER__")
        if (idx == -1) return null
        var i = html.indexOf('=', idx)
        if (i == -1) return null
        i++
        while (i < html.length && html[i].isWhitespace()) i++
        if (i >= html.length || html[i] != '{') return null
        val end = matchBracket(html, i, '{', '}')
        if (end == -1) return null
        return jsonLooseParse(html.substring(i, end + 1))
    }

    private suspend fun resolveCandidate(cand: Candidate): Resolved? {
        if (cand.kind == "youtube") return null
        val body = try {
            siteGet(cand.pageUrl, mainUrl)
        } catch (_: Exception) {
            null
        } ?: return null
        val json = extractPlayerJson(body)
        val stream = json?.str("stream")?.takeIf { it.isNotBlank() }
        if (stream != null) {
            val subs = ArrayList<SubInfo>()
            json.get("subs")?.forEach { s ->
                val src = s.str("src") ?: return@forEach
                subs.add(
                    SubInfo(
                        resolveUrl(stream, src),
                        s.str("label") ?: s.str("lang") ?: "Altyazı",
                        s.str("lang") ?: "tr"
                    )
                )
            }
            return Resolved(stream, subs, json.str("title") ?: "", cand.kind)
        }
        val direct = Regex("""(https?://[^"'\s]+?[.]m3u8[^"'\s]*)""").find(body)?.groupValues?.get(1)
        if (direct != null) return Resolved(direct, emptyList(), "", cand.kind)
        return null
    }

    private suspend fun masterQualityLabel(playlistUrl: String): String {
        val text = siteGet(playlistUrl, "$mainUrl/") ?: return "auto"
        var best = 0
        for (m in Regex("RESOLUTION=([0-9]+)x([0-9]+)").findAll(text)) {
            val h = m.groupValues[2].toIntOrNull() ?: continue
            if (h > best) best = h
        }
        return if (best > 0) "${best}p" else "auto"
    }

    private fun qualityRank(label: String?): Int {
        val m = Regex("([0-9]+)p").find(label ?: "") ?: return if (label == "auto") 100 else 0
        return m.groupValues[1].toIntOrNull() ?: 0
    }

    override suspend fun getStreams(pageUrl: String): List<StreamResult> {
        val (_, html) = fetchWatchPage(pageUrl)
        val cands = playerCandidates(html)
        if (cands.isEmpty()) return emptyList()

        val links = ArrayList<StreamResult>()
        for (cand in cands) {
            val res = try {
                resolveCandidate(cand)
            } catch (_: Exception) {
                null
            }
            if (res != null) {
                val q = masterQualityLabel(res.stream)
                links.add(
                    StreamResult(
                        provider = res.title.ifBlank { res.kind },
                        url = res.stream,
                        quality = q,
                        referer = "$mainUrl/",
                        headers = mapOf("User-Agent" to DEFAULT_UA),
                        subtitles = res.subs,
                        isM3u8 = true
                    )
                )
            } else if (cand.kind != "youtube") {
                links.add(
                    StreamResult(
                        provider = cand.kind,
                        url = cand.pageUrl,
                        quality = "embed",
                        referer = "$mainUrl/",
                        headers = mapOf("User-Agent" to DEFAULT_UA),
                        isEmbed = true
                    )
                )
            }
        }

        val seen = HashSet<String>()
        val unique = links.filter { it.url.isNotBlank() && seen.add(it.url) }.toMutableList()
        unique.sortByDescending { qualityRank(it.quality) }
        return unique
    }
}
