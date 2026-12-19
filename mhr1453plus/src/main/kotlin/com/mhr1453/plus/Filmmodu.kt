package com.mhr1453.plus

/**
 * Filmmodu (https://filmmodu.cafe)
 * Arama: /ara?q= (yedek /ara/oneri JSON) | Film: /film/<slug>/izle | Bolum: /dizi|anime/<slug>/sezon-N/bolum-M
 * Oynatici: data-pv -> <provider>/assets/js/s.php?s=<slug> -> window.__PLAYER__ -> HLS master
 */
class FilmmoduProvider : MhrBaseProvider() {
    override var name = "Filmmodu"
    override var mainUrl = "https://filmmodu.cafe"

    private val movieProvider = "https://play2.pilavyerplay.top"
    private val seriesProvider = "https://pilavyerplay.top"

    private fun cards(html: String): List<SiteCard> {
        val out = ArrayList<SiteCard>()
        val seen = HashSet<String>()
        val re = Regex("<a[^>]+href=[\"'](https?://[^\"']+/(?:film|dizi|anime)/[a-z0-9-]+)[\"'][^>]*>([\\s\\S]*?)</a>", RegexOption.IGNORE_CASE)
        for (m in re.findAll(html)) {
            val url = m.groupValues[1]
            if (!seen.add(url)) continue
            val inner = m.groupValues[2]
            if (!inner.contains("<img") && !inner.contains("<h3")) continue
            val type = when {
                url.contains("/film/") -> "movie"
                else -> "tv"
            }
            val title = Regex("<h3[^>]*>([\\s\\S]*?)</h3>", RegexOption.IGNORE_CASE)
                .find(inner)?.groupValues?.get(1)?.let { stripTags(it) }
                ?: Regex("<img[^>]*alt=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                    .find(inner)?.groupValues?.get(1)?.let { decodeEntities(it) }
                ?: continue
            val yearBlock = Regex("<p[^>]*text-content-muted[^>]*>([\\s\\S]*?)</p>", RegexOption.IGNORE_CASE)
                .find(inner)?.groupValues?.get(1)
            out.add(SiteCard(title, url, type, yearOf(yearBlock?.let { stripTags(it) })))
        }
        return out
    }

    private fun suggestionCards(json: String): List<SiteCard> {
        val out = ArrayList<SiteCard>()
        val root = jsonLooseParse(json) ?: return out
        for (key in listOf("movies", "series")) {
            root.get(key)?.forEach { it ->
                val url = it.str("url") ?: return@forEach
                val title = it.str("title")?.let { stripTags(it) } ?: return@forEach
                if (url.contains("/izle")) return@forEach
                out.add(SiteCard(title, url, if (url.contains("/film/")) "movie" else "tv", yearOf(it.str("meta"))))
            }
        }
        return out
    }

    private suspend fun searchSite(query: String): List<SiteCard> {
        val html = httpGet("$mainUrl/ara?q=${enc(query)}", referer = "$mainUrl/")
        if (html != null) {
            val found = cards(html)
            if (found.isNotEmpty()) return found
        }
        val json = httpGet(
            "$mainUrl/ara/oneri?q=${enc(query)}",
            mapOf("User-Agent" to DEFAULT_UA, "Accept" to "application/json", "Referer" to "$mainUrl/")
        )
        return if (json.isNullOrBlank()) emptyList() else suggestionCards(json)
    }

    override suspend fun resolveSiteUrl(meta: MediaMeta): String? {
        val names = searchNames(meta)
        val wantType = if (meta.kind == "tv") "tv" else "movie"
        for (n in names) {
            val found = searchSite(n)
            if (found.isEmpty()) continue
            pickBestSiteCard(found, names, meta.year, wantType)?.let { return it.url }
        }
        return null
    }

    override suspend fun getEpisodes(seriesUrl: String): List<SiteEpisode> {
        val html = httpGet(seriesUrl, referer = "$mainUrl/") ?: return emptyList()
        val out = ArrayList<SiteEpisode>()
        val seen = HashSet<String>()
        val re = Regex("href=[\"'](https?://[^\"']+/(?:dizi|anime)/[a-z0-9-]+/sezon-([0-9]+)/bolum-([0-9]+))[\"']", RegexOption.IGNORE_CASE)
        for (m in re.findAll(html)) {
            val url = m.groupValues[1]
            if (!seen.add(url)) continue
            val s = m.groupValues[2].toIntOrNull() ?: continue
            val e = m.groupValues[3].toIntOrNull() ?: continue
            out.add(SiteEpisode(s, e, url))
        }
        out.sortWith(compareBy({ it.season }, { it.episode }))
        return out
    }

    override suspend fun getStreams(pageUrl: String): List<StreamResult> {
        var html = httpGet(pageUrl, referer = "$mainUrl/") ?: return emptyList()
        if (parsePlayerShell(html).slug == null && !pageUrl.endsWith("/izle")) {
            val alt = pageUrl.trimEnd('/') + "/izle"
            val html2 = httpGet(alt, referer = "$mainUrl/")
            if (html2 != null && parsePlayerShell(html2).slug != null) html = html2
        }
        val shell = parsePlayerShell(html)
        val slug = shell.slug ?: return emptyList()
        val referer = "$mainUrl/"
        val hosts = listOfNotNull(shell.provider, movieProvider, seriesProvider)
        val res = resolvePilavyer(slug, hosts, referer) ?: return emptyList()
        return pilavyerResults(res, referer)
    }
}
