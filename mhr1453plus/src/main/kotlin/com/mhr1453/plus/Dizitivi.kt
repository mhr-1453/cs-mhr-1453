package com.mhr1453.plus

import com.lagradost.cloudstream3.mapper

/**
 * Dizitivi (https://dizitivi.org)
 * WordPress dizi sitesi. Her bolum ayri post: /<slug>-<sezon>-sezon-<bolum>-bolum/ veya /<slug>-<bolum>-bolum/
 * Arama: /?s=q (bolum baglantilari doner). Tum bolumler sitemap'ten slug ile filtrelenerek bulunur.
 * Oynatici: sayfa icindeki iframe. turler:
 *   - data-src / src dogrudan .mp4, .m3u8, .mpd (or. vmcdn.ciner.com.tr)
 *   - geo.dailymotion.com/player.html?video=<id>  (CloudStream Dailymotion cikaricisi cozer)
 *   - eski yazilar: videoseyred.in/embed/<id> -> /playlist/<id>.json
 */
class DizitiviProvider : MhrBaseProvider() {
    override var name = "Dizitivi"
    override var mainUrl = "https://dizitivi.org"

    // ------------------------------------------------------------------ arama
    private fun cards(html: String): List<SiteCard> {
        val out = ArrayList<SiteCard>()
        val seen = HashSet<String>()
        // seri sayfasına giden linkler (son bolum url'si) veya dizi listesi
        val re = Regex("href=[\"']([^\"']*?/[a-z0-9-]+-(?:\\d+-sezon-)?\\d+-bolum(?:-[^\"']*)?/?)\"[^\"]*\"?", RegexOption.IGNORE_CASE)
        for (m in re.findAll(html)) {
            val url = resolveUrl(mainUrl, decodeEntities(m.groupValues[1]))
            if (!seen.add(url)) continue
            out.add(SiteCard(url.substringAfterLast('/').trimEnd('/'), url, "tv", null))
        }
        return out
    }

    override suspend fun resolveSiteUrl(meta: MediaMeta): String? {
        if (meta.kind != "tv") return null
        for (n in searchNames(meta)) {
            if (n.length < 2) continue
            val html = httpGet("$mainUrl/?s=${enc(n)}", referer = "$mainUrl/") ?: continue
            val url = pickEpisode(html, n)
            if (!url.isNullOrBlank()) return resolveUrl(mainUrl, url)
        }
        return null
    }

    /** Arama sayfasindaki bolum linklerinden sorguya en yakin seriyi secer. */
    private fun pickEpisode(html: String, query: String): String? {
        val target = normalizeForCompare(query)
        if (target.isEmpty()) return null
        var bestUrl: String? = null
        var bestScore = 0
        val re = Regex("href=[\"'](https?://dizitivi\\.org/[^\"']*-bolum[^\"']*/?)[\"']", RegexOption.IGNORE_CASE)
        for (m in re.findAll(html)) {
            val url = decodeEntities(m.groupValues[1])
            val slug = seriesSlug(url) ?: continue
            val s = normalizeForCompare(slug.replace('-', ' '))
            if (s.isEmpty()) continue
            val score = when {
                s == target -> 100
                s.startsWith(target) || target.startsWith(s) -> 80
                s.contains(target) -> 60
                else -> diceSimilarity(target, s)
            }
            if (score > bestScore) {
                bestScore = score
                bestUrl = url
            }
        }
        return if (bestScore >= 50) bestUrl else null
    }

    // ------------------------------------------------------------------ slug / bolum enum
    private fun seriesSlug(url: String): String? {
        val path = url.substringAfter("dizitivi.org/").trimEnd('/').substringBefore('?')
        if (path.isEmpty()) return null
        val m = Regex("^(.+?)-\\d").find(path) ?: return null
        return m.groupValues[1]
    }

    private suspend fun allSitemapUrls(): List<String> {
        val out = ArrayList<String>()
        for (i in 1..5) {
            val xml = httpGet("$mainUrl/post-sitemap$i.xml") ?: continue
            for (m in Regex("<loc>([^<]+)</loc>").findAll(xml)) out.add(m.groupValues[1])
        }
        return out
    }

    private fun parseSeasonEpisode(slug: String, url: String): Pair<Int, Int>? {
        val path = url.substringAfter("dizitivi.org/").trimEnd('/').substringBefore('?')
        // slug-X-sezon-Y-bolum
        val m1 = Regex(Regex.escape(slug) + "-(\\d+)-sezon-(\\d+)-bolum").find(path)
        if (m1 != null) return Pair(m1.groupValues[1].toIntOrNull() ?: 1, m1.groupValues[2].toIntOrNull() ?: 1)
        // slug-N-bolum
        val m2 = Regex(Regex.escape(slug) + "-(\\d+)-bolum").find(path)
        if (m2 != null) return Pair(1, m2.groupValues[1].toIntOrNull() ?: 1)
        return null
    }

    override suspend fun getEpisodes(seriesUrl: String): List<SiteEpisode> {
        val slug = seriesSlug(seriesUrl) ?: return emptyList()
        val urls = allSitemapUrls()
        val out = ArrayList<SiteEpisode>()
        val seenUrls = HashSet<String>()
        val seenSE = HashSet<String>()
        for (u in urls) {
            val path = u.substringAfter("dizitivi.org/").trimEnd('/')
            val sSlug = Regex("^(.+?)-\\d").find(path)?.groupValues?.get(1) ?: continue
            if (sSlug != slug) continue
            if (!path.contains("-bolum")) continue
            val se = parseSeasonEpisode(slug, u) ?: continue
            if (!seenUrls.add(u)) continue
            val key = "${se.first}-${se.second}"
            if (!seenSE.add(key)) continue
            out.add(SiteEpisode(se.first, se.second, u, null))
        }
        out.sortWith(compareBy({ it.season }, { it.episode }))
        return out
    }

    // ------------------------------------------------------------------ stream
    override suspend fun getStreams(pageUrl: String): List<StreamResult> {
        val html = httpGet(pageUrl, referer = "$mainUrl/") ?: return emptyList()
        val out = ArrayList<StreamResult>()
        val seen = HashSet<String>()

        // Sayfadaki oynatici etiketleri: iframe / video / source. Tembel yukleme icin data-src de okunur.
        val tagRe = Regex("<(iframe|video|source)\\b[^>]*>", RegexOption.IGNORE_CASE)
        val attrRe = Regex("(?:data-src|data-video|src)\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
        for (tag in tagRe.findAll(html)) {
            for (a in attrRe.findAll(tag.value)) {
                addStream(decodeEntities(a.groupValues[1]).trim(), pageUrl, out, seen)
            }
        }

        // Eski yazilar: videoseyred.in embed -> playlist json
        if (out.isEmpty()) {
            out.addAll(videoseyredStreams(html, pageUrl))
        }
        return out
    }

    private suspend fun addStream(rawUrl: String, pageUrl: String, out: MutableList<StreamResult>, seen: MutableSet<String>) {
        if (rawUrl.isBlank()) return
        val url = if (rawUrl.startsWith("//")) "https:$rawUrl" else rawUrl
        if (!url.startsWith("http")) return
        val low = url.lowercase()
        if (!seen.add(url)) return

        when {
            low.contains(".mp4") || low.contains(".m4v") ->
                out.add(StreamResult(provider = hostOf(url), url = url, referer = pageUrl, isM3u8 = false))

            low.contains(".m3u8") ->
                out.add(StreamResult(provider = hostOf(url), url = url, referer = pageUrl, isM3u8 = true))

            low.contains(".mpd") ->
                out.add(StreamResult(provider = hostOf(url), url = url, referer = pageUrl, isM3u8 = false))

            low.contains("dailymotion") -> {
                val id = Regex("(?:video=|/video/|/embed/video/)([A-Za-z0-9]+)").find(url)?.groupValues?.get(1)
                if (!id.isNullOrBlank()) {
                    // Dailymotion CDN'i dogrudan istegi engeller; embed linki cikariciya verilir.
                    out.add(
                        StreamResult(
                            provider = "Dailymotion",
                            url = "https://www.dailymotion.com/embed/video/$id",
                            referer = pageUrl,
                            isEmbed = true,
                            isM3u8 = false
                        )
                    )
                }
            }

            low.contains("youtube.com") || low.contains("youtu.be") ->
                out.add(StreamResult(provider = "YouTube", url = url, referer = pageUrl, isEmbed = true, isM3u8 = false))

            low.contains("videoseyred") -> {
                out.addAll(videoseyredStreams("", pageUrl, url))
            }
        }
    }

    private fun hostOf(url: String): String =
        url.substringAfter("://").substringBefore('/').removePrefix("www.")

    /** videoseyred.in/embed/<id> -> /playlist/<id>.json icindeki kaynaklar. */
    private suspend fun videoseyredStreams(html: String, pageUrl: String, knownUrl: String? = null): List<StreamResult> {
        val embedUrl = knownUrl
            ?: Regex("https?://videoseyred\\.in/embed/[A-Za-z0-9]+").find(html)?.value
            ?: return emptyList()
        val embedId = embedUrl.substringAfterLast('/')
        if (embedId.isBlank()) return emptyList()
        val embedHtml = httpGet(embedUrl, referer = pageUrl) ?: return emptyList()
        val plUrl = Regex("playlistUrl\\s*=\\s*['\"](/playlist/\\d+\\.json)['\"]").find(embedHtml)?.groupValues?.get(1)
            ?: "/playlist/$embedId.json"
        val plText = httpGet(resolveUrl("https://videoseyred.in", plUrl), referer = embedUrl) ?: return emptyList()
        val json = jsonLooseParse(plText) ?: return emptyList()
        val out = ArrayList<StreamResult>()
        val items = if (json.isArray) json else mapper.createArrayNode().add(json)
        for (item in items) {
            val sources = item.get("sources") ?: continue
            for (s in sources) {
                val file = s.str("file") ?: continue
                out.add(StreamResult(provider = "Videoseyredin", url = file, quality = null, referer = pageUrl, isM3u8 = true))
            }
        }
        return out
    }
}
