package com.mhr1453.plus

import com.fasterxml.jackson.databind.JsonNode

/**
 * Yeni sitelerin (Filmmodu, FilmIzleBaba, Dizi89, FilmIzyon) ortak yardimcilari:
 * arama karti eslestirme + pilavyer oynatici zinciri.
 */

data class SiteCard(val title: String, val url: String, val type: String = "movie", val year: Int? = null)

fun searchNames(meta: MediaMeta): List<String> =
    listOfNotNull(meta.title, meta.originalTitle)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

/** Arama kartlari icinden en iyi eslesmeyi secer (yil kapisi + ad benzerligi + tip uyumu). */
fun pickBestSiteCard(cards: List<SiteCard>, names: List<String>, year: Int?, wantType: String): SiteCard? {
    var best: SiteCard? = null
    var bestScore = 0
    val folded = names.map { normalizeForCompare(it) }.filter { it.isNotEmpty() }
    if (folded.isEmpty()) return null
    for (card in cards) {
        val t = normalizeForCompare(card.title)
        if (t.isEmpty()) continue
        val cardYear = card.year
        val yearKnown = cardYear != null && year != null
        if (yearKnown && Math.abs(cardYear - year) > 1) continue
        var nameScore = 0
        for (n in folded) {
            var cand = 0
            if (t == n) cand = 85
            else if (commonPrefixLen(t, n) >= 10 && (!yearKnown || cardYear == year)) {
                cand = maxOf(75, diceSimilarity(card.title, n) * 85 / 100)
            } else if (n.length >= 6 && t.contains(n)) cand = 75
            else if (!yearKnown || cardYear == year) cand = diceSimilarity(card.title, n) * 85 / 100
            if (cand > nameScore) nameScore = cand
        }
        if (nameScore == 0) continue
        var score = nameScore
        if (yearKnown) score += if (cardYear == year) 15 else 8
        if (card.type == wantType) score += 5
        if (score > bestScore) {
            bestScore = score
            best = card
        }
    }
    return if (bestScore >= 60) best else null
}

// ------------------------------------------------------------------ pilavyer oynatici

data class PlayerShell(val slug: String?, val provider: String?)

fun parsePlayerShell(html: String): PlayerShell {
    val slug = Regex("data-pv=[\"']([^\"']+)[\"']").find(html)?.groupValues?.get(1)
    var provider: String? = null
    for (m in Regex("<script[^>]*src=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).findAll(html)) {
        val src = m.groupValues[1]
        if (src.contains("/assets/js/core.js") || src.contains("/e/c.js")) {
            provider = originOf(src)
            break
        }
    }
    return PlayerShell(slug, provider)
}

fun extractPlayerJson(html: String): JsonNode? {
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

data class PilavyerResolved(
    val master: String,
    val title: String,
    val quality: String,
    val subs: List<SubInfo>,
    val variants: List<PlaylistVariant>
)

/**
 * data-pv slug -> <provider>/assets/js/s.php?s=slug -> window.__PLAYER__ -> HLS master.
 * Provider origin kilidi nedeniyle Referer her zaman izleme sayfasinin origin'i olmali.
 */
suspend fun resolvePilavyer(slug: String, providers: List<String>, referer: String): PilavyerResolved? {
    for (host in providers.filter { it.isNotBlank() }.distinct()) {
        val sUrl = "$host/assets/js/s.php?s=${enc(slug)}"
        val body = httpGet(sUrl, htmlHeaders(referer, "text/html,application/xhtml+xml,*/*"), referer) ?: continue
        val cfg = extractPlayerJson(body) ?: continue
        val rawStream = cfg.str("stream")?.takeIf { it.isNotBlank() } ?: continue
        val stream = resolveUrl(sUrl, rawStream)
        val subs = ArrayList<SubInfo>()
        cfg.get("subs")?.forEach { s ->
            val src = s.str("src") ?: s.str("url") ?: return@forEach
            subs.add(
                SubInfo(
                    resolveUrl("$host/", src),
                    s.str("label") ?: s.str("lang") ?: "Altyazı",
                    s.str("lang") ?: "tr"
                )
            )
        }
        val master = httpGet(
            stream,
            htmlHeaders(referer, "application/vnd.apple.mpegurl,application/x-mpegURL,*/*"),
            referer
        )
        if (master.isNullOrBlank() || !master.trimStart().startsWith("#EXTM3U")) continue
        val pl = parseMasterPlaylist(stream, master)
        for (t in pl.subtitles) subs.add(SubInfo(t.url, t.label, t.lang))
        val seen = HashSet<String>()
        val uniqSubs = subs.filter { it.url.isNotBlank() && seen.add(it.url) }
        val quality = topQualityLabel(pl, "auto")
        return PilavyerResolved(stream, cfg.str("title") ?: "", quality, uniqSubs, pl.variants)
    }
    return null
}

/** Pilavyer sonucunu akis girdilerine cevirir (master + en iyi 3 varyant). */
fun pilavyerResults(res: PilavyerResolved, referer: String): List<StreamResult> {
    val out = ArrayList<StreamResult>()
    out.add(
        StreamResult(
            provider = "HLS",
            url = res.master,
            quality = res.quality,
            referer = referer,
            headers = mapOf("User-Agent" to DEFAULT_UA),
            subtitles = res.subs,
            isM3u8 = true
        )
    )
    for (v in res.variants.take(3)) {
        if (v.url.isBlank() || v.url == res.master) continue
        out.add(
            StreamResult(
                provider = "HLS (varyant)",
                url = v.url,
                quality = v.height?.let { "${it}p" } ?: "auto",
                referer = referer,
                headers = mapOf("User-Agent" to DEFAULT_UA),
                subtitles = res.subs,
                isM3u8 = true
            )
        )
    }
    return out
}
