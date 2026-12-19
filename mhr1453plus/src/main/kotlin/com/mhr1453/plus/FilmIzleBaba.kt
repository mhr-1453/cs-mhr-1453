package com.mhr1453.plus

/**
 * FilmIzleBaba (https://filmizlebabam.click)
 * Arama: /ara?q= (yedek /ara/oneri JSON) | Film: /<slug>/izle | Bolum: /bolum/<slug>-S-sezon-E-bolum/
 * Oynatici: data-pv -> <provider>/assets/js/s.php?s=<slug> -> window.__PLAYER__ -> HLS master
 */
class FilmIzleBabaProvider : MhrBaseProvider() {
    override var name = "FilmIzleBaba"
    override var mainUrl = "https://filmizlebabam.click"

    private val movieProvider = "https://play2.pilavyerplay.top"
    private val seriesProvider = "https://pilavyerplay.top"

    private val reservedSlugs = setOf(
        "ara", "kesfet", "takvim", "canli-diziler", "imdb-top-250", "forum", "login",
        "register", "bize-yazin", "dmca-telif-hakki", "kurumsal", "iletisim", "gizlilik",
        "kvkk", "platform", "tur", "oyuncular", "locale", "film-izle", "yabanci-dizi-izle",
        "animes", "ekip", "kategoriler", "sss", "destek", "hizmetler", "canli", "rss.xml"
    )

    private fun cards(html: String): List<SiteCard> {
        val out = ArrayList<SiteCard>()
        val seen = HashSet<String>()
        val re = Regex(
            "<a[^>]+href=[\"'](https?://filmizlebabam[.]click/((?:dizi/)?[a-z0-9-]+)/)[\"'][^>]*>([\\s\\S]*?)</a>",
            RegexOption.IGNORE_CASE
        )
        for (m in re.findAll(html)) {
            val url = m.groupValues[1]
            if (!seen.add(url)) continue
            val path = m.groupValues[2]
            if (!m.groupValues[3].contains("<img")) continue
            val isDizi = path.startsWith("dizi/")
            val slug = if (isDizi) path.removePrefix("dizi/") else path
            if (reservedSlugs.contains(slug.lowercase())) continue
            val inner = m.groupValues[3]
            val title = Regex("<h3[^>]*>([\\s\\S]*?)</h3>", RegexOption.IGNORE_CASE)
                .find(inner)?.groupValues?.get(1)?.let { stripTags(it) }
                ?: Regex("<img[^>]*alt=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                    .find(inner)?.groupValues?.get(1)
                    ?.let { decodeEntities(it).replace(Regex("\\s*(?:Film|Dizi)\\s*izle\\s*$", RegexOption.IGNORE_CASE), "").trim() }
                ?: continue
            val yearBlock = Regex("<p[^>]*text-content-muted[^>]*>([\\s\\S]*?)</p>", RegexOption.IGNORE_CASE)
                .find(inner)?.groupValues?.get(1)
            out.add(SiteCard(title, url, if (isDizi) "tv" else "movie", yearOf(yearBlock?.let { stripTags(it) })))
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
                if (!url.contains("filmizlebabam.click") || url.contains("/izle")) return@forEach
                out.add(SiteCard(title, url, if (url.contains("/dizi/")) "tv" else "movie", yearOf(it.str("meta"))))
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
        val re = Regex(
            "href=[\"']([^\"']*filmizlebabam[.]click/bolum/([a-z0-9-]+)-([0-9]+)-sezon-([0-9]+)-bolum/?)[\"']",
            RegexOption.IGNORE_CASE
        )
        for (m in re.findAll(html)) {
            val url = m.groupValues[1]
            if (!seen.add(url)) continue
            val s = m.groupValues[3].toIntOrNull() ?: continue
            val e = m.groupValues[4].toIntOrNull() ?: continue
            out.add(SiteEpisode(s, e, url))
        }
        out.sortWith(compareBy({ it.season }, { it.episode }))
        return out
    }

    override suspend fun getStreams(pageUrl: String): List<StreamResult> {
        var html = httpGet(pageUrl, referer = "$mainUrl/") ?: return emptyList()
        if (parsePlayerShell(html).slug == null && !pageUrl.endsWith("/izle/") && !pageUrl.endsWith("/izle")) {
            val alt = pageUrl.trimEnd('/') + "/izle/"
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
