package com.mhr1453.plus

/**
 * FilmIzyon (https://www.filmizyon.net)
 * Arama: WordPress ?s= kartlari | Film: /film/<slug>/ | Bolum: /dizi/<slug>/sezon-N/bolum-M/
 * Oynatici: vixolity embed (hex -> ters -> base64 -> latin1 -> offset -> base64) -> AYAR.kaynak -> HLS
 */
class FilmizyonProvider : MhrBaseProvider() {
    override var name = "FilmIzyon"
    override var mainUrl = "https://www.filmizyon.net"

    private fun cards(html: String): List<SiteCard> {
        val out = ArrayList<SiteCard>()
        val seen = HashSet<String>()
        val startRe = Regex("<article[^>]*class=[\"'][^\"']*fz-poster-card[^\"']*[\"'][^>]*>", RegexOption.IGNORE_CASE)
        for (m in startRe.findAll(html)) {
            val start = m.range.first
            val block = html.substring(start, Math.min(html.length, m.range.last + 4000))
            val href = Regex("fz-poster-card__link[\"'][^>]*href=[\"']([^\"']+)", RegexOption.IGNORE_CASE)
                .find(block)?.groupValues?.get(1) ?: continue
            val url = resolveUrl(mainUrl, decodeEntities(href))
            if (!seen.add(url)) continue
            val title = Regex("fz-poster-card__title[\"'][^>]*>([\\s\\S]*?)</(?:h3|span)>", RegexOption.IGNORE_CASE)
                .find(block)?.groupValues?.get(1)?.let { stripTags(it) } ?: continue
            val yearBlock = Regex("fz-poster-card__year[\"'][^>]*>([\\s\\S]*?)</(?:span|h3)>", RegexOption.IGNORE_CASE)
                .find(block)?.groupValues?.get(1)
            val articleClass = Regex("class=[\"']([^\"']*)[\"']").find(m.value)?.groupValues?.get(1) ?: ""
            out.add(
                SiteCard(
                    title,
                    url,
                    if (articleClass.contains("dizi")) "tv" else "movie",
                    yearOf(yearBlock?.let { stripTags(it) })
                )
            )
        }
        return out
    }

    private suspend fun searchSite(query: String): List<SiteCard> {
        val html = httpGet("$mainUrl/?s=${enc(query)}", referer = "$mainUrl/") ?: return emptyList()
        return cards(html)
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
        val re = Regex("href=[\"']([^\"']*/dizi/[^\"']*/sezon-([0-9]+)/bolum-([0-9]+)/?)[\"']", RegexOption.IGNORE_CASE)
        for (m in re.findAll(html)) {
            val url = resolveUrl(mainUrl, decodeEntities(m.groupValues[1]))
            if (!seen.add(url)) continue
            val s = m.groupValues[2].toIntOrNull() ?: continue
            val e = m.groupValues[3].toIntOrNull() ?: continue
            out.add(SiteEpisode(s, e, url))
        }
        out.sortWith(compareBy({ it.season }, { it.episode }))
        return out
    }

    /** Vixolity embed script cozucu: hex -> ters -> base64 -> latin1 -> offset -> base64 -> UTF-8. */
    private fun decodeVixolity(html: String): String? {
        val m = Regex("[}][)][(]\\s*['\"]([0-9a-fA-F]+)['\"](?:,\\s*['\"]?([0-9]+)['\"]?)?")
            .find(html) ?: return null
        val hex = m.groupValues[1]
        val offset = m.groupValues[2].toIntOrNull() ?: 0
        val bytes = hexToBytes(hex).reversedArray()
        val reversed = String(bytes, Charsets.ISO_8859_1)
        val stage2 = String(b64Decode(reversed), Charsets.ISO_8859_1)
        val sb = StringBuilder(stage2.length)
        for (c in stage2) sb.append(((c.code - offset + 256) % 256).toChar())
        val source = String(b64Decode(sb.toString()), Charsets.UTF_8)
        return source.ifBlank { null }
    }

    private fun streamFromEmbed(source: String): String? {
        val idx = Regex("var\\s+AYAR\\s*=\\s*\\{").find(source) ?: return null
        val brace = source.indexOf('{', idx.range.first)
        if (brace == -1) return null
        val end = matchBracket(source, brace, '{', '}')
        if (end == -1) return null
        val cfg = jsonLooseParse(source.substring(brace, end + 1)) ?: return null
        val kaynak = cfg.str("kaynak") ?: cfg.str("source") ?: return null
        return kaynak.takeIf { it.startsWith("http") }
    }

    override suspend fun getStreams(pageUrl: String): List<StreamResult> {
        val html = httpGet(pageUrl, referer = "$mainUrl/") ?: return emptyList()
        val embeds = ArrayList<String>()
        for (m in Regex("<iframe[^>]*>", RegexOption.IGNORE_CASE).findAll(html)) {
            val src = Regex("(?:data-src|src)=[\"']([^\"']+)[\"']").find(m.value)?.groupValues?.get(1) ?: continue
            if (src.contains("vixolity") || src.contains("/embed/")) embeds.add(resolveUrl(mainUrl, decodeEntities(src)))
        }
        val out = ArrayList<StreamResult>()
        val seen = HashSet<String>()
        for (embed in embeds) {
            val embedHtml = httpGet(embed, referer = pageUrl) ?: continue
            val source = decodeVixolity(embedHtml) ?: continue
            val stream = streamFromEmbed(source) ?: continue
            if (!seen.add(stream)) continue
            val master = httpGet(
                stream,
                htmlHeaders(embed, "application/vnd.apple.mpegurl,application/x-mpegURL,*/*"),
                embed
            )
            val pl = parseMasterPlaylist(stream, master)
            out.add(
                StreamResult(
                    provider = "vixolity",
                    url = stream,
                    quality = topQualityLabel(pl, "auto"),
                    referer = embed,
                    headers = mapOf("User-Agent" to DEFAULT_UA),
                    isM3u8 = true
                )
            )
        }
        return out
    }
}
