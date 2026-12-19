package com.mhr1453.mahsunsports

import android.content.Context
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newLiveSearchResponse
import com.lagradost.cloudstream3.newLiveStreamLoadResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities

const val MAHSUN_ICON = "https://www.google.com/s2/favicons?domain=mahsunsports66.xyz&sz=256"

@CloudstreamPlugin
class MahsunPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MahsunSportsProvider())
    }
}

/**
 * MahsunSports: https://mahsunsports66.xyz/ sitesindeki canli maclar ve TV kanallari.
 * Listeler sayfanin veri script'inden okunur. Her mac/kanal icin event.html?id=... kimligi
 * <base>/checklist/<id>.m3u8 HLS yayinina cevrilir.
 */
class MahsunSportsProvider : MainAPI() {
    override var mainUrl = MAHSUN_SITE
    override var name = "MahsunSports"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Live, TvType.Video)

    override val mainPage = mainPageOf(
        "hepsi" to "Tüm Maçlar",
        "futbol" to "Futbol",
        "basketbol" to "Basketbol",
        "voleybol" to "Voleybol",
        "tenis" to "Tenis",
        "tv" to "TV Kanalları"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
        val all = MahsunScraper.events()
        val list = MahsunScraper.eventsFor(request.data, all).map { it.toSearch() }
        return newHomePageResponse(request, list, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val all = MahsunScraper.events()
        return MahsunScraper.search(query, all).map { it.toSearch() }
    }

    private fun MahsunEvent.toSearch(): SearchResponse {
        val display = when {
            isChannel -> title
            time.isNotBlank() && live -> "$title ($time) • CANLI"
            time.isNotBlank() -> "$title ($time)"
            else -> title
        }
        val poster = MahsunScraper.posterUrl(title, category, time, league)
        return if (live) {
            newLiveSearchResponse(display, toUrl(), TvType.Live, fix = false) {
                this.lang = "tr"
                this.posterUrl = poster
            }
        } else {
            newMovieSearchResponse(display, toUrl(), TvType.Video, fix = false) {
                this.posterUrl = poster
            }
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val baslik = urlParam(url, "title")?.let { java.net.URLDecoder.decode(it, "UTF-8") }
            ?.takeIf { it.isNotBlank() } ?: "Canlı Yayın"
        val id = urlParam(url, "id")
        val live = urlParam(url, "live")?.equals("true", ignoreCase = true)
            ?: MahsunScraper.events().firstOrNull { it.id == id }?.live
            ?: false
        val poster = MahsunScraper.posterForLoad(baslik)
        return if (live) {
            newLiveStreamLoadResponse(baslik, url, url) {
                posterUrl = poster
                plot = "Canlı yayın"
            }
        } else {
            newMovieLoadResponse(baslik, url, TvType.Video, url) {
                posterUrl = poster
                plot = "Yayın"
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val id = urlParam(data, "id") ?: return false
        val streams = try {
            MahsunStreams.resolve(id, data)
        } catch (_: Exception) {
            emptyList()
        }
        if (streams.isEmpty()) return false
        var index = 0
        for (s in streams) {
            index++
            @Suppress("DEPRECATION")
            val link = ExtractorLink(
                source = name,
                name = if (index == 1) "$name | HLS" else "$name | HLS (Yedek $index)",
                url = s.url,
                referer = s.referer,
                quality = Qualities.Unknown.value,
                headers = mapOf("User-Agent" to MAHSUN_UA, "Referer" to s.referer),
                type = ExtractorLinkType.M3U8
            )
            callback(link)
        }
        return true
    }
}
