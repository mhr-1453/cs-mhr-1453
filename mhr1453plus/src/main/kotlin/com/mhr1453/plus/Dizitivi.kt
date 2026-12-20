package com.mhr1453.plus

import com.lagradost.cloudstream3.mapper

/**
 * Dizitivi (https://dizitivi.org)
 * WordPress dizi sitesi. Her bolum ayri post: /<slug>-<sezon>-sezon-<bolum>-bolum/ veya /<slug>-<bolum>-bolum/
 * Arama: /?s=q (bolum baglantilari doner). Tum bolumler sitemap'ten slug ile filtrelenerek bulunur.
 *
 * Oynatıcı kaynakları (sayfa icindeki iframe/video etiketleri):
 *   - erbvr.com / ercdn.net: imzali .m3u8 (.smil/hlssubplaylist-...) veya .mp4
 *   - vod*.dmcdn.net: sec2(...)/manifest.m3u8
 *   - geo.dailymotion.com/player.html?video=<id> (metadata API'sinden coklu kalite)
 *   - vmcdn.ciner.com.tr dogrudan .mp4
 *   - youtube / videoseyred (eski yazilar)
 *   - taninmayan iframe'ler: embed olarak CloudStream cikaricilarina verilir
 * Sayfada oynatici yoksa WP REST API (/wp-json/wp/v2/posts?slug=) icerigi denenir.
 */
class DizitiviProvider : MhrBaseProvider() {
    override var name = "Dizitivi"
    override var mainUrl = "https://dizitivi.org"

    // ------------------------------------------------------------------ arama
    override suspend fun resolveSiteUrl(meta: MediaMeta): String? {
        if (meta.kind != "tv") return null
        val names = searchNames(meta)
        // 1) Sitemap sluglarindan eslestir (site aramasi noktalama/aksan sorunlari yasar).
        val slug = bestSlug(names)
        if (slug != null) {
            episodesForSlug(slug).lastOrNull()?.let { return it.url }
        }
        // 2) Site aramasi: temizlenmis sorgu varyantlari.
        for (q in searchQueries(names)) {
            if (q.length < 2) continue
            val html = httpGet("$mainUrl/?s=${enc(q)}", referer = "$mainUrl/") ?: continue
            val url = pickEpisode(html, q)
            if (!url.isNullOrBlank()) return resolveUrl(mainUrl, url)
        }
        return null
    }

    /**
     * Arama sorgusu varyantlari. Site aramasi "Kuruluş: Orhan" gibi iki nokta iceren
     * sorguda sonuc vermiyor; "Kızılcık Şerbeti" ise aksansiz yazilinca sonuc vermiyor.
     * Bu yuzden once noktalamasiz/aksanli, sonra aksansiz varyant denenir.
     */
    private fun searchQueries(names: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (n in names) {
            val noPunct = normalizeTitle(n).replace(Regex("[^a-z0-9]+"), " ").trim()
            if (noPunct.length >= 2) out.add(noPunct)
            val head = n.substringBefore(':').trim()
            if (head.length >= 2 && head != n) out.add(head)
            val folded = asciiFold(n)
            if (folded.length >= 2) out.add(folded)
        }
        return out.toList()
    }

    // ------------------------------------------------------------------ sitemap
    private var sitemapCache: List<String>? = null
    private var sitemapCacheAt = 0L

    private suspend fun allSitemapUrls(): List<String> {
        val now = System.currentTimeMillis()
        sitemapCache?.let { if (now - sitemapCacheAt < 10 * 60 * 1000L) return it }
        val out = ArrayList<String>()
        var misses = 0
        for (i in 1..8) {
            val xml = httpGet("$mainUrl/post-sitemap$i.xml")
            if (xml == null) {
                misses++
                if (misses >= 2) break
                continue
            }
            misses = 0
            for (m in Regex("<loc>([^<]+)</loc>").findAll(xml)) out.add(m.groupValues[1].trim())
        }
        if (out.isNotEmpty()) {
            sitemapCache = out
            sitemapCacheAt = now
        }
        return out
    }

    /** Bolum adresinden seri slugunu cikarir (kurulus-orhan-1-sezon-25-bolum -> kurulus-orhan). */
    private fun seriesSlug(url: String): String? {
        val path = url.substringAfter("dizitivi.org/", "").trimEnd('/').substringBefore('?')
        if (path.isEmpty()) return null
        if (!path.contains("-bolum")) return null
        val m = Regex("^(.+?)-\\d").find(path) ?: return null
        return m.groupValues[1]
    }

    /** Sitemap sluglari arasindan dizi adina en yakin olani secer. */
    private suspend fun bestSlug(names: List<String>): String? {
        val urls = allSitemapUrls()
        if (urls.isEmpty()) return null
        val slugs = LinkedHashSet<String>()
        for (u in urls) seriesSlug(u)?.let { slugs.add(it) }
        if (slugs.isEmpty()) return null
        val targets = names.map { normalizeForCompare(it) }.filter { it.length >= 3 }
        if (targets.isEmpty()) return null
        for (t in targets) for (s in slugs) if (normalizeForCompare(s) == t) return s
        var best: String? = null
        var bestScore = 0
        for (t in targets) for (s in slugs) {
            val n = normalizeForCompare(s)
            if (n.isEmpty()) continue
            val score = if (Math.min(t.length, n.length) >= 6 && (n.startsWith(t) || t.startsWith(n))) {
                80
            } else {
                diceSimilarity(t, n)
            }
            if (score > bestScore) {
                bestScore = score
                best = s
            }
        }
        return if (bestScore >= 85) best else null
    }

    /** Bir sluga ait tum bolumleri sitemap'ten uretir. */
    private suspend fun episodesForSlug(slug: String): List<SiteEpisode> {
        val out = ArrayList<SiteEpisode>()
        val seenSE = HashSet<String>()
        for (u in allSitemapUrls()) {
            if (seriesSlug(u) != slug) continue
            val se = parseSeasonEpisode(slug, u) ?: continue
            if (!seenSE.add("${se.first}-${se.second}")) continue
            out.add(SiteEpisode(se.first, se.second, u, null))
        }
        out.sortWith(compareBy({ it.season }, { it.episode }))
        return out
    }

    /** Arama sayfasindaki bolum linklerinden sorguya en yakin seriyi secer. */
    private fun pickEpisode(html: String, query: String): String? {
        val target = normalizeForCompare(query)
        if (target.isEmpty()) return null
        var bestUrl: String? = null
        var bestScore = 0
        val re = Regex("""href=["'](https?://dizitivi\.org/[^"']*-bolum[^"']*/?)["']""", RegexOption.IGNORE_CASE)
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

    // ------------------------------------------------------------------ bolum enum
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
        return episodesForSlug(slug)
    }

    // ------------------------------------------------------------------ stream
    private val attrRe = Regex(
        """(?:data-src|data-video|data-url|data-player|data-iframe|data-lazy-src|data-original|src|content|href)\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val httpUrlRe = Regex("""https?://[^\s"'<>\\]+""")
    private val brokenUrlRe = Regex("""ttps?://[^\s"'<>\\]+""")
    private val iframeRe = Regex("<iframe\\b[^>]*>", RegexOption.IGNORE_CASE)

    override suspend fun getStreams(pageUrl: String): List<StreamResult> {
        val html = httpGet(pageUrl, referer = "$mainUrl/") ?: return emptyList()
        val out = ArrayList<StreamResult>()
        val seen = HashSet<String>()
        val iframes = ArrayList<String>()

        collect(html, pageUrl, out, seen, iframes)

        // Tema oynaticiyi basmadiysa post icerigini REST API'den al (or. teskilat bolumleri).
        if (out.isEmpty()) {
            restContent(pageUrl)?.let { collect(it, pageUrl, out, seen, iframes) }
        }

        // Cozemedigimiz iframe'leri embed olarak ver: CloudStream kendi cikaricilariyla dener.
        for (u in iframes) {
            if (!seen.add(u)) continue
            out.add(
                StreamResult(
                    provider = hostOf(u),
                    url = u,
                    referer = pageUrl,
                    isEmbed = true,
                    isM3u8 = false
                )
            )
        }
        return out
    }

    /** Sayfadaki ve JS icindeki tum aday adresleri toplar. */
    private suspend fun collect(
        html: String,
        pageUrl: String,
        out: MutableList<StreamResult>,
        seen: MutableSet<String>,
        iframes: MutableList<String>
    ) {
        val candidates = LinkedHashSet<String>()
        // JS/JSON icindeki kacisli adresler (https:\/\/...) icin duz kopya da taranir.
        val plain = html.replace("\\/", "/")
        for (src in listOf(html, plain)) {
            for (m in attrRe.findAll(src)) cleanUrl(m.groupValues[1])?.let { candidates.add(it) }
            for (m in httpUrlRe.findAll(src)) cleanUrl(m.value)?.let { candidates.add(it) }
            for (m in brokenUrlRe.findAll(src)) cleanUrl(m.value)?.let { candidates.add(it) }
        }

        for (u in candidates) {
            addStream(u, pageUrl, out, seen, iframes)
        }

        // Sayfadaki iframe'ler: taninan kaynak yoksa embed olarak saklanir.
        for (tag in iframeRe.findAll(html)) {
            for (m in attrRe.findAll(tag.value)) {
                val u = cleanUrl(m.groupValues[1]) ?: continue
                if (u.contains("about:blank")) continue
                addStream(u, pageUrl, out, seen, iframes)
            }
        }
    }

    /** Bozuk/kaçışlı adresleri düzeltir: ttps://, başta //, &amp;, &#038;, tırnaklar. */
    private fun cleanUrl(raw: String?): String? {
        var u = decodeEntities(raw).trim()
        u = u.trim('"', '\'', ' ', '\t', '\n', '\r')
        u = u.replace("&amp;", "&").replace("\\/", "/")
        if (u.startsWith("ttps://")) u = "h$u"
        if (u.startsWith("ttp://")) u = "h$u"
        if (u.startsWith("//")) u = "https:$u"
        if (!u.startsWith("http://") && !u.startsWith("https://")) return null
        return u
    }

    private suspend fun addStream(
        url: String,
        pageUrl: String,
        out: MutableList<StreamResult>,
        seen: MutableSet<String>,
        iframes: MutableList<String>
    ) {
        val low = url.lowercase()
        val kind = when {
            low.contains(".m3u8") || low.contains("/manifest.m3u8") || low.contains(".smil/") -> "hls"
            low.contains(".mp4") || low.contains(".m4v") -> "mp4"
            low.contains(".mpd") -> "dash"
            low.contains("dmcdn.net") -> "hls"
            low.contains("dailymotion.com") || low.contains("dai.ly") -> "dailymotion"
            low.contains("youtube.com") || low.contains("youtu.be") -> "embed"
            low.contains("videoseyred") -> "videoseyred"
            low.contains("vimeo.com") || low.contains("ok.ru") || low.contains("mail.ru") ||
                low.contains("sibnet") || low.contains("vidmoly") || low.contains("streamtape") ||
                low.contains("dood.") || low.contains("dzen.ru") -> "embed"
            else -> null
        }

        if (kind == null) {
            // Oynatıcı olabilecek iframe'leri sakla (embed denemesi icin).
            if (low.contains("/embed") || low.contains("player") || low.contains("iframe")) {
                if (seen.add(url)) iframes.add(url)
            }
            return
        }

        if (!seen.add(url)) return

        when (kind) {
            "hls" -> out.addAll(hlsStreams(url, pageUrl))

            "mp4" -> out.add(
                StreamResult(
                    provider = hostOf(url),
                    url = url,
                    referer = pageUrl,
                    headers = videoHeaders(pageUrl),
                    isM3u8 = false
                )
            )

            "dash" -> out.add(
                StreamResult(
                    provider = hostOf(url),
                    url = url,
                    referer = pageUrl,
                    headers = videoHeaders(pageUrl),
                    isM3u8 = false
                )
            )

            "dailymotion" -> out.addAll(dailymotionStreams(url, pageUrl))

            "embed" -> out.add(
                StreamResult(provider = hostOf(url), url = url, referer = pageUrl, isEmbed = true, isM3u8 = false)
            )

            "videoseyred" -> out.addAll(videoseyredStreams(url, pageUrl))
        }
    }

    /**
     * HLS adresini cozer: master listeyi indirir, kalite varyantlarini ve altyazilari ekler.
     * Liste alinamazsa ham adres yine verilir (bazi CDN'ler sunucuya 403 doner, cihazda acilabilir).
     */
    private suspend fun hlsStreams(url: String, pageUrl: String, providerHint: String? = null): List<StreamResult> {
        val out = ArrayList<StreamResult>()
        val headers = videoHeaders(pageUrl)
        val label = providerHint ?: hostOf(url)
        val master = httpGet(
            url,
            htmlHeaders(pageUrl, "application/vnd.apple.mpegurl,application/x-mpegURL,*/*"),
            pageUrl
        )
        val pl = if (!master.isNullOrBlank() && master.trimStart().startsWith("#EXTM3U")) {
            parseMasterPlaylist(url, master)
        } else {
            MasterPlaylist()
        }
        val subs = pl.subtitles.map { SubInfo(it.url, it.label, it.lang) }
        out.add(
            StreamResult(
                provider = label,
                url = url,
                quality = topQualityLabel(pl, "auto"),
                referer = pageUrl,
                headers = headers,
                subtitles = subs,
                isM3u8 = true
            )
        )
        for (v in pl.variants.take(3)) {
            if (v.url.isBlank() || v.url == url) continue
            out.add(
                StreamResult(
                    provider = "$label (varyant)",
                    url = v.url,
                    quality = v.height?.takeIf { it > 0 }?.let { "${it}p" },
                    referer = pageUrl,
                    headers = headers,
                    subtitles = subs,
                    isM3u8 = true
                )
            )
        }
        return out
    }

    private fun videoHeaders(pageUrl: String): Map<String, String> = mapOf(
        "User-Agent" to DEFAULT_UA,
        "Referer" to pageUrl,
        "Origin" to mainUrl
    )

    private fun hostOf(url: String): String =
        url.substringAfter("://").substringBefore('/').removePrefix("www.")

    /** WP REST API: /wp-json/wp/v2/posts?slug=<slug> -> content.rendered */
    private suspend fun restContent(pageUrl: String): String? {
        val slug = pageUrl.trimEnd('/').substringAfterLast('/').substringBefore('?')
        if (slug.isBlank()) return null
        val text = httpGet("$mainUrl/wp-json/wp/v2/posts?slug=${enc(slug)}", referer = pageUrl) ?: return null
        val node = jsonLooseParse(text) ?: return null
        if (!node.isArray || node.size() == 0) return null
        val content = node.get(0)?.get("content")?.str("rendered") ?: return null
        return if (content.isBlank()) null else content
    }

    /** Dailymotion: metadata API'sinden kaliteler, sonunda embed yedegi. */
    private suspend fun dailymotionStreams(url: String, pageUrl: String): List<StreamResult> {
        val out = ArrayList<StreamResult>()
        val id = Regex("(?:video=|/video/|/embed/video/|dai\\.ly/)([A-Za-z0-9]+)").find(url)?.groupValues?.get(1)
        // Kimliksiz oynatici adresi (or. https://geo.dailymotion.com/player.html) ise yapacak bir sey yok.
        if (id.isNullOrBlank() && !url.contains("video=")) return emptyList()
        val embedUrl = if (id.isNullOrBlank()) url else "https://www.dailymotion.com/embed/video/$id"

        if (!id.isNullOrBlank()) {
            var meta = httpGet(
                "https://www.dailymotion.com/player/metadata/video/$id?embedder=https%3A%2F%2Fgeo.dailymotion.com",
                headers = htmlHeaders("https://geo.dailymotion.com/"),
                referer = "https://geo.dailymotion.com/"
            )
            // Ilk istek bos donerse kimlik dogrulamali ikinci adres denenir.
            if (jsonLooseParse(meta)?.get("qualities") == null) {
                meta = httpGet(
                    "https://www.dailymotion.com/player/metadata/video/$id",
                    headers = htmlHeaders("https://www.dailymotion.com/"),
                    referer = "https://www.dailymotion.com/"
                )
            }
            val root = jsonLooseParse(meta)
            val qualities = root?.get("qualities")
            if (qualities != null && qualities.isObject) {
                val names = qualities.fieldNames().asSequence().toList()
                // once auto, sonra yuksek kaliteler
                val ordered = names.sortedByDescending { n ->
                    if (n == "auto") 9999 else n.filter { it.isDigit() }.toIntOrNull() ?: 0
                }
                for (n in ordered) {
                    val list = qualities.get(n) ?: continue
                    for (item in list) {
                        val file = item.str("url") ?: continue
                        if (file.isBlank()) continue
                        out.add(
                            StreamResult(
                                provider = if (n == "auto") "Dailymotion" else "Dailymotion $n",
                                url = file,
                                quality = if (n == "auto") null else n,
                                referer = "https://www.dailymotion.com/",
                                headers = mapOf(
                                    "User-Agent" to DEFAULT_UA,
                                    "Referer" to "https://www.dailymotion.com/",
                                    "Origin" to "https://www.dailymotion.com"
                                ),
                                isM3u8 = file.contains(".m3u8", true)
                            )
                        )
                        break
                    }
                }
            }
        }

        // Her durumda embed yedegi (CloudStream Dailymotion cikaricisi dener).
        out.add(
            StreamResult(
                provider = "Dailymotion (embed)",
                url = embedUrl,
                referer = pageUrl,
                isEmbed = true,
                isM3u8 = false
            )
        )
        return out
    }

    /** videoseyred.in/embed/<id> -> /playlist/<id>.json icindeki kaynaklar (eski yazilar). */
    private suspend fun videoseyredStreams(embedUrl: String, pageUrl: String): List<StreamResult> {
        val embedId = embedUrl.substringAfterLast('/').substringBefore('?')
        if (embedId.isBlank()) return emptyList()
        val embedHtml = httpGet(embedUrl, referer = pageUrl) ?: return emptyList()
        val plUrl = Regex("""playlistUrl\s*=\s*['"](/playlist/\d+\.json)['"]""").find(embedHtml)?.groupValues?.get(1)
            ?: "/playlist/$embedId.json"
        val plText = httpGet(resolveUrl("https://videoseyred.in", plUrl), referer = embedUrl) ?: return emptyList()
        val json = jsonLooseParse(plText) ?: return emptyList()
        val out = ArrayList<StreamResult>()
        val items = if (json.isArray) json else mapper.createArrayNode().add(json)
        for (item in items) {
            val subs = ArrayList<SubInfo>()
            val tracks = item.get("tracks")
            if (tracks != null && tracks.isArray) {
                for (t in tracks) {
                    val file = t.str("file") ?: continue
                    val kind = t.str("kind") ?: ""
                    if (!kind.contains("caption", true) && !kind.contains("subtitle", true)) continue
                    subs.add(SubInfo(file, t.str("label") ?: "Altyazı", t.str("srclang") ?: "tr"))
                }
            }
            val sources = item.get("sources") ?: continue
            for (s in sources) {
                val file = s.str("file")?.takeIf { it.isNotBlank() } ?: continue
                val quality = s.str("label")?.takeIf { it.isNotBlank() }
                if (file.contains(".m3u8", true)) {
                    out.addAll(hlsStreams(file, pageUrl, "Videoseyredin"))
                } else {
                    out.add(
                        StreamResult(
                            provider = "Videoseyredin",
                            url = file,
                            quality = quality,
                            referer = pageUrl,
                            headers = videoHeaders(pageUrl),
                            subtitles = subs,
                            isM3u8 = false
                        )
                    )
                }
            }
        }
        // Oynatici listesi bos ise iframe'i embed olarak ver.
        if (out.isEmpty()) {
            out.add(
                StreamResult(
                    provider = "Videoseyredin (embed)",
                    url = embedUrl,
                    referer = pageUrl,
                    isEmbed = true,
                    isM3u8 = false
                )
            )
        }
        return out
    }
}
