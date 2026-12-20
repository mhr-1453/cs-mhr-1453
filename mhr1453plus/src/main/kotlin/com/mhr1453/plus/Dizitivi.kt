package com.mhr1453.plus

import com.lagradost.cloudstream3.mapper

/**
 * Dizitivi (https://dizitivi.org)
 * WordPress dizi sitesi. Her bolum ayri post: /<slug>-<sezon>-sezon-<bolum>-bolum/ veya /<slug>-<bolum>-bolum/
 * Arama: /?s=q (yalnızca seri sayfasını döner). Tum bolumler sitemap'ten slug ile filtrelenerek bulunur.
 * Oynatici: iframe videoseyred.in/embed/<id> -> /playlist/<id>.json -> m3u8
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
            // son bolum url'sini al
            val m = Regex("href=[\"'](https?://dizitivi\\.org/[a-z0-9-]+-(?:\\d+-sezon-)?\\d+-bolum[^\"']*/?)[\"']", RegexOption.IGNORE_CASE).find(html)
            val url = m?.groupValues?.get(1)
            if (!url.isNullOrBlank()) return resolveUrl(mainUrl, url)
        }
        return null
    }

    // ------------------------------------------------------------------ slug / bolum enum
    private fun seriesSlug(url: String): String? {
        val path = url.substringAfter("dizitivi.org/").trimEnd('/').substringBefore('?')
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
        val embedId = Regex("videoseyred\\.in/embed/(\\d+)").find(html)?.groupValues?.get(1)
        if (embedId.isNullOrBlank()) return emptyList()
        val embedUrl = "https://videoseyred.in/embed/$embedId"
        val embedHtml = httpGet(embedUrl, referer = pageUrl) ?: return emptyList()
        // playlist url
        val plUrl = Regex("playlistUrl\\s*=\\s*['\"](/playlist/\\d+\\.json)['\"]").find(embedHtml)?.groupValues?.get(1)
            ?: "/playlist/$embedId.json"
        val playlistFull = resolveUrl("https://videoseyred.in", plUrl)
        val plText = httpGet(playlistFull, referer = embedUrl) ?: return emptyList()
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
