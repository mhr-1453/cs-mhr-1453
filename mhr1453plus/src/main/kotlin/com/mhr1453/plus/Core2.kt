package com.mhr1453.plus

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mapper
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.getQualityFromName
import com.lagradost.cloudstream3.utils.loadExtractor
import java.net.URLEncoder

// ==========================================================================================
// SABITLER
// ===========================================================================================

data class SubInfo(val url: String, val label: String, val lang: String = "tr")

data class StreamResult(
    val provider: String,
    val url: String,
    val quality: String? = null,
    val referer: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<SubInfo> = emptyList(),
    val isEmbed: Boolean = false,
    val isM3u8: Boolean = true
)

data class SiteEpisode(val season: Int, val episode: Int, val url: String, val title: String? = null)

fun TmdbListCard.toSearch(api: MainAPI): SearchResponse {
    val poster = posterUrl(posterPath)
    val url = tmdbUrl(kind, id)
    return if (kind == "tv") {
        api.newTvSeriesSearchResponse(title, url, TvType.TvSeries, fix = false) {
            this.posterUrl = poster
            this.year = this@toSearch.year
            this.score = rating?.takeIf { it > 0 }?.let { Score.from10(it) }
        }
    } else {
        api.newMovieSearchResponse(title, url, TvType.Movie, fix = false) {
            this.posterUrl = poster
            this.year = this@toSearch.year
            this.score = rating?.takeIf { it > 0 }?.let { Score.from10(it) }
        }
    }
}

abstract class MhrBaseProvider : MainAPI() {
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val mainPage = mainPageOf(
        "trending_movie" to "Popüler Filmler",
        "trending_tv" to "Popüler Diziler",
        "top_movie" to "En İyi Filmler",
        "top_tv" to "En İyi Diziler"
    )

    /** true ise dizi sayfalari acilmaz (sadece film sitesi). */
    protected open val movieOnly: Boolean = false

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val list = Tmdb.homeList(request.data, page).map { it.toSearch(this) }
        return newHomePageResponse(request, list, hasNext = list.isNotEmpty() && page < 500)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return Tmdb.search(query).Map { it.toSearch(this) }
    }

    override suspend fun load(url: String): LoadResponse? {
        val parsed = parseTmdbUrl(url) ?: return null
        val meta = Tmdb.details(parsed.first, parsed.second)
            ?: throw ErrorLoadingException("TMDb kaydı alınamadı")
        return buildLoad(meta, url)
    }

    protected open suspend fun buildLoad(meta: MediaMeta, tmdbUrl: String): LoadResponse {
        if (meta.kind == "tv") {
            if (movieOnly) throw ErrorLoadingException("$name yalnızca film içerir")
            val siteUrl = resolveSiteUrl(meta)
                ?: throw ErrorLoadingException("$name üzerinde dizi bulunamadı")
            val eps = getEpisodes(siteUrl)
            if (eps.isEmpty()) throw ErrorLoadingException("$name üzerinde bölüm bulunamadı")
            return newTvSeriesLoadResponse(meta.title, tmdbUrl, TvType.TvSeries, eps.map { ep ->
                newEpisode(ep.url, {
                    this.season = ep.season
                    this.episode = ep.episode
                    this.name = ep.title?.takeIf { it.isNotBlank() } ?: "S${ep.season} B${pad2(ep.episode)}"
                }, fix = false)
            }) {
                applyMeta(meta)
            }
        } else {
            val siteUrl = resolveSiteUrl(meta)
                ?: throw ErrorLoadingException("$name üzerinde film bulunamadı")
            return newMovieLoadResponse(meta.title, tmdbUrl, TvType.Movie, siteUrl) {
                applyMeta(meta)
            }
        }
    }

    /** TMDb bilgilerini LoadResponse'a yazar: logo, aciklama, oyuncular, kategoriler, puan. */
    protected fun LoadResponse.applyMeta(meta: MediaMeta) {
        this.name = meta.title
        this.posterUrl = meta.poster
        this.year = meta.year
        this.plot = meta.plot
        this.tags = meta.genres
        this.actors = meta.actors.map { ActorData(it) }
        this.score = meta.rating?.takeIf { it > 0 }?.let { Score.from10(it) }
        this.backgroundPosterUrl = meta.backdrop
        this.logoUrl = meta.logo
        this.duration = meta.runtime
    }

    /** TMDb kaydini site sayfasina eslestirir (film sayfasi ya da dizi sayfasi URL'i). */
    protected abstract suspend fun resolveSiteUrl(meta: MediaMeta): String?

    /** Dizi sayfasindaki bolumleri dondurur (varsayilan: yok). */
    protected open suspend fun getEpisodes(seriesUrl: String): List<SiteEpisode> = emptyList()

    /** Bir sayfadan (film ya da bolum) akislari cozer. */
    protected open suspend fun getStreams(pageUrl: String): List<StreamResult> = emptyList()

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val streams = try {
            getStreams(data)
        } catch (_: Exception) {
            emptyList()
        }
        var found = false
        for (s in streams) {
            if (s.url.isBlank()) continue
            if (s.isEmbed && !isStreamUrl(s)) {
                try {
                    if (loadExtractor(s.url, s.referer, subtitleCallback, callback)) found = true
                } catch (_: Exception) {
                }
                continue
            }
            val type = when {
                s.url.contains(".mpd", true) -> ExtractorLinkType.DASH
                s.url.contains(".m3u8", true) || s.isM3u8 -> ExtractorLinkType.M3U8
                else -> ExtractorLinkType.VIDEO
            }
            @Suppress("DEPRECATION")
            val link = ExtractorLink(
                source = this.name,
                name = "${this.name} | ${s.provider} | ${s.quality ?: "auto"}",
                url = s.url,
                referer = s.referer ?: "",
                quality = getQualityFromName(s.quality),
                headers = s.headers,
                type = type
            )
            callback(link)
            found = true
            for (sub in s.subtitles) {
                try {
                    subtitleCallback(newSubtitleFile(sub.lang.ifBlank { "tr" }, sub.url) {
                        this.headers = s.headers
                    })
                } catch (_: Exception) {
                }
            }
        }
        return found
    }

    private fun isStreamUrl(s: StreamResult): Boolean =
        s.url.contains(".m3u8", true) || s.url.contains(".mpd", true) || s.url.contains(".mp4", true)
}

