package com.mhr1453.plus

import android.content.Context
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.getQualityFromName

data class EpisodeMeta(val name: String?, val overview: String?, val still: String?)

/** Bir sezonun bolum bilgileri: ad, ozet ve bolum fotografi (TMDb). */
private suspend fun fetchSeasonEpisodes(tvId: Int, season: Int): Map<Int, EpisodeMeta> {
    val json = Tmdb.getJson("/tv/$tvId/season/$season") ?: return emptyMap()
    val out = HashMap<Int, EpisodeMeta>()
    json.get("episodes")?.forEach { e ->
        val num = e.intVal("episode_number") ?: return@forEach
        val still = e.str("still_path")
        out[num] = EpisodeMeta(
            name = e.str("name")?.takeIf { it.isNotBlank() },
            overview = e.str("overview")?.takeIf { it.isNotBlank() },
            still = if (still.isNullOrBlank()) null else TMDB_IMG + "w300" + still
        )
    }
    return out
}

@CloudstreamPlugin
class MhrPlugin : Plugin() {
    override fun load(context: Context) {
        MhrSettings.init(context)
        openSettings = { ctx -> MhrSettings.showDialog(ctx) }
        registerMainAPI(MhrPlusProvider())
    }
}

/**
 * mhr1453+: tek saglayici. Ana sayfa ve arama TMDb'den gelir.
 * Film/dizi acilinca kaynaklar PowerSinema, SuperFilmIzle, JetFilmIzle,
 * HDFilmDelisi, FullHDFilmizlesene, Filmmodu, FilmIzleBaba, Dizi89 ve
 * FilmIzyon uzerinde sirayla aranir. Sira ve acik/kapali durum ayar
 * ekranindan degistirilir (MhrSettings).
 */
class MhrPlusProvider : MhrBaseProvider() {
    override var name = "mhr1453+"
    override var mainUrl = "https://www.themoviedb.org"

    private fun sites(): List<MainAPI> = MhrSettings.providers()

    override suspend fun resolveSiteUrl(meta: MediaMeta): String? = null

    override suspend fun buildLoad(meta: MediaMeta, tmdbUrl: String): LoadResponse {
        if (meta.kind == "tv") {
            val details = HashMap<Int, Map<Int, EpisodeMeta>>()
            for ((sn, _) in meta.seasons) {
                details[sn] = try {
                    fetchSeasonEpisodes(meta.tmdbId, sn)
                } catch (_: Exception) {
                    emptyMap()
                }
            }
            val episodes = ArrayList<Episode>()
            for ((sn, count) in meta.seasons) {
                val byNumber = details[sn].orEmpty()
                for (ep in 1..count) {
                    val info = byNumber[ep]
                    val desc = ArrayList<String>()
                    info?.name?.let { desc.add(it) }
                    info?.overview?.let { desc.add(it) }
                    episodes.add(newEpisode("$tmdbUrl|$sn|$ep", {
                        this.season = sn
                        this.episode = ep
                        this.name = "$sn. Sezon $ep. Bölüm"
                        this.posterUrl = info?.still ?: meta.backdrop ?: meta.poster
                        this.description = desc.joinToString("\n\n").takeIf { it.isNotBlank() }
                    }, fix = false))
                }
            }
            if (episodes.isEmpty()) throw ErrorLoadingException("mhr1453+: bölüm bilgisi bulunamadı")
            return newTvSeriesLoadResponse(meta.title, tmdbUrl, TvType.TvSeries, episodes) {
                applyMeta(meta)
            }
        }
        return newMovieLoadResponse(meta.title, tmdbUrl, TvType.Movie, tmdbUrl) {
            applyMeta(meta)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val parts = data.split("|")
        val tmdbUrl = parts[0]
        val season = parts.getOrNull(1)?.toIntOrNull()
        val episode = parts.getOrNull(2)?.toIntOrNull()

        var found = false
        for (site in sites()) {
            val siteFound = try {
                emitFromSite(site, tmdbUrl, season, episode, subtitleCallback, callback)
            } catch (_: Exception) {
                false
            }
            if (siteFound) found = true
        }

        // Torrentio: yalnızca Türkçe dublaj/altyazı, başka dil yok (magnet)
        if (MhrSettings.isOpen("torrentio")) {
            try {
            val parsed = parseTmdbUrl(tmdbUrl)
            if (parsed != null) {
                val meta = Tmdb.details(parsed.first, parsed.second)
                val imdbId = meta?.imdbId
                if (!imdbId.isNullOrBlank()) {
                    val isTv = parsed.first == "tv"
                    val tStreams = fetchTorrentioStreams(imdbId, isTv, season, episode)
                    for (s in tStreams) {
                        val link = ExtractorLink(
                            source = this.name,
                            name = "${this.name} | Torrentio | ${s.quality ?: "auto"}",
                            url = s.url,
                            referer = "",
                            quality = getQualityFromName(s.quality),
                            headers = s.headers,
                            type = ExtractorLinkType.MAGNET
                        )
                        callback(link)
                        found = true
                    }
                }
            }
        } catch (_: Exception) {
        }
        }
        return found
    }

    /** Bir sitenin sayfasini bulur ve oynatma baglantilarini disariya verir. */
    private suspend fun emitFromSite(
        site: MainAPI,
        tmdbUrl: String,
        season: Int?,
        episode: Int?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val loaded = try {
            site.load(tmdbUrl)
        } catch (_: Exception) {
            null
        } ?: return false

        if (loaded is TvSeriesLoadResponse) {
            val s = season ?: 1
            val e = episode ?: 1
            var target = loaded.episodes.filter { it.season == s && it.episode == e }
            if (target.isEmpty()) target = loaded.episodes.filter { it.episode == e }
            var found = false
            for (ep in target) {
                val ok = try {
                    site.loadLinks(ep.data, false, subtitleCallback, callback)
                } catch (_: Exception) {
                    false
                }
                if (ok) found = true
            }
            return found
        }

        val movie = loaded as? MovieLoadResponse ?: return false
        return try {
            site.loadLinks(movie.dataUrl, false, subtitleCallback, callback)
        } catch (_: Exception) {
            false
        }
    }
}
