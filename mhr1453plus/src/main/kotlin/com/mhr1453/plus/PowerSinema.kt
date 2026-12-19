package com.mhr1453.plus

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse

/**
 * PowerSinema: hazir M3U listesindeki IMDb kimlikleri ile Vixolity manifestlerini eslestirir.
 * Manifest adresi: https://ha.vixolity.com/vs/<imdbId>[/s<sezon>/e<bolum>]
 */
class PowerSinemaProvider : MhrBaseProvider() {
    override var name = "PowerSinema"
    override var mainUrl = MANIFEST_HOST

    companion object {
        private const val M3U_URL =
            "https://raw.githubusercontent.com/GitLatte/patr0n/refs/heads/site/lists/power-sinema.m3u"
        private const val MANIFEST_HOST = "https://ha.vixolity.com"
        private const val PLAY_REFERER = "https://pl.vixolity.com/"
        private const val LIST_TTL_MS = 30 * 60 * 1000L

        @Volatile
        private var listCache: Map<String, String>? = null

        @Volatile
        private var listCacheAt: Long = 0L
    }

    override suspend fun resolveSiteUrl(meta: MediaMeta): String? = meta.imdbId

    override suspend fun buildLoad(meta: MediaMeta, tmdbUrl: String): LoadResponse {
        val imdb = meta.imdbId?.takeIf { Regex("^tt[0-9]+$").matches(it) }
            ?: throw ErrorLoadingException("PowerSinema: IMDb kimliği bulunamadı")

        if (meta.kind == "tv") {
            val episodes = ArrayList<Episode>()
            for ((sn, count) in meta.seasons) {
                for (ep in 1..count) {
                    episodes.add(newEpisode("ps|tv|$imdb|$sn|$ep", {
                        this.season = sn
                        this.episode = ep
                        this.name = "S${sn} B${pad2(ep)}"
                    }, fix = false))
                }
            }
            if (episodes.isEmpty()) throw ErrorLoadingException("PowerSinema: bölüm bilgisi bulunamadı")
            return newTvSeriesLoadResponse(meta.title, tmdbUrl, TvType.TvSeries, episodes) {
                applyMeta(meta)
            }
        }
        return newMovieLoadResponse(meta.title, tmdbUrl, TvType.Movie, "ps|movie|$imdb") {
            applyMeta(meta)
        }
    }

    override suspend fun getStreams(pageUrl: String): List<StreamResult> {
        val p = pageUrl.split("|")
        if (p.size < 3) return emptyList()
        val kind = p[1]
        val imdb = p[2]
        val tv = kind == "tv"
        val s = p.getOrNull(3)?.toIntOrNull() ?: 1
        val e = p.getOrNull(4)?.toIntOrNull() ?: 1

        val map = loadList()
        val entryUrl = map[imdb]

        val candidates = ArrayList<String>()
        fun add(u: String?) {
            val n = normalizeManifestUrl(u)
            if (n.isNotEmpty() && !candidates.contains(n)) candidates.add(n)
        }

        if (!tv) {
            add(entryUrl)
            add("$MANIFEST_HOST/vs/$imdb")
        } else {
            add("$MANIFEST_HOST/vs/$imdb/s$s/e${pad2(e)}")
            add("$MANIFEST_HOST/vs/$imdb/s$s/e$e")
            add("$MANIFEST_HOST/vs/$imdb")
        }

        val headers = mapOf(
            "User-Agent" to DEFAULT_UA,
            "Accept" to "application/vnd.apple.mpegurl,application/x-mpegURL,*/*",
            "Referer" to PLAY_REFERER
        )
        for (cand in candidates) {
            try {
                val res = app.get(cand, headers = headers, referer = PLAY_REFERER)
                if (res.code != 200) continue
                val pl = parseMasterPlaylist(cand, res.text)
                if (!pl.isMaster && !pl.isMedia) continue
                val quality = topQualityLabel(pl, if (pl.isMaster) "auto" else "HLS")
                val subs = pl.subtitles.map { SubInfo(it.url, it.label, it.lang) }
                return listOf(
                    StreamResult(
                        provider = "Vixolity",
                        url = cand,
                        quality = quality,
                        referer = PLAY_REFERER,
                        headers = headers - "Referer",
                        subtitles = subs,
                        isM3u8 = true
                    )
                )
            } catch (_: Exception) {
                // sonraki aday
            }
        }
        return emptyList()
    }

    private fun normalizeManifestUrl(url: String?): String {
        var u = (url ?: "").trim()
        if (u.isEmpty()) return ""
        u = u.replace("//", "//").replace(Regex("([^:])/{2,}"), "$1/")
        u = Regex("vixolity[.]com/mm/", RegexOption.IGNORE_CASE).replace(u, "vixolity.com/vs/")
        u = u.trimEnd('/')
        return u
    }

    private fun extractImdbFromUrl(url: String): String? {
        return Regex("vixolity[.]com/(?:vs|mm)/+(tt[0-9]+)", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.get(1)
    }

    /** M3U listesini indirir ve IMDb -> manifest adresi haritasina cevirir (30 dk onbellek). */
    private suspend fun loadList(): Map<String, String> {
        val now = System.currentTimeMillis()
        val cached = listCache
        if (cached != null && now - listCacheAt < LIST_TTL_MS) return cached
        try {
            val res = app.get(
                M3U_URL,
                headers = mapOf(
                    "User-Agent" to "Nuvio/1.0",
                    "Accept" to "*/*",
                    "Referer" to PLAY_REFERER
                )
            )
            val body = res.text
            if (res.code == 200 && body.contains("#EXTM3U")) {
                val map = HashMap<String, String>()
                var pending = false
                for (rawLine in body.replace("\r", "\n").split("\n")) {
                    val line = rawLine.trim()
                    if (line.isEmpty()) continue
                    if (line.startsWith("#EXTINF")) { pending = true; continue }
                    if (line.startsWith("#")) continue
                    if (pending) {
                        pending = false
                        val imdb = extractImdbFromUrl(line) ?: continue
                        if (!map.containsKey(imdb)) map[imdb] = normalizeManifestUrl(line)
                    }
                }
                if (map.isNotEmpty()) {
                    listCache = map
                    listCacheAt = now
                    return map
                }
            }
        } catch (_: Exception) {
        }
        return cached ?: emptyMap()
    }
}
