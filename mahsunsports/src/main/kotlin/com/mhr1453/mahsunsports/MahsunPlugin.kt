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
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities

@CloudstreamPlugin
class MahsunPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MahsunSportsProvider())
    }
}

/**
 * MahsunSports: https://mahsunsports66.xyz/ sitesindeki canli maclar ve TV kanallari.
 * Listeler sayfanin veri script'inden (script4.js) okunur. Her mac/kanal icin
 * event.html?id=... kimligi <base>/checklist/<id>.m3u8 HLS yayinina cevrilir.
 */
class MahsunSportsProvider : MainAPI() {
    override var mainUrl = MAHSUN_SITE
    override var name = "MahsunSports"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Live)

    override val mainPage = mainPageOf(
        "all" to "Tüm Maçlar",
        "futbol" to "Futbol",
        "basketbol" to "Basketbol",
        "voleybol" to "Voleybol",
        "tenis" to "Tenis",
        "tv" to "TV Kanalları"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val all = MahsunScraper.events()
        val list = MahsunScraper.eventsFor(request.data, all).map { it.toSearch() }
        return newHomePageResponse(request, list, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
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
        return newLiveSearchResponse(display, toUrl(), TvType.Live, fix = false) {
            this.lang = "tr"
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val ev = parseEventUrl(url) ?: return null
        return newLiveStreamLoadResponse(ev.title, url, url) {
            plot = if (ev.isChannel) {
                "7/24 canlı yayın."
            } else {
                listOfNotNull(
                    ev.league.takeIf { it.isNotBlank() }?.let { "Lig: $it" },
                    ev.time.takeIf { it.isNotBlank() }?.let { "Saat: $it" },
                    ev.date.takeIf { it.isNotBlank() }?.let { "Tarih: $it" },
                    "Durum: " + (if (ev.live) "Canlı" else "Yaklaşan")
                ).joinToString("\n")
            }
            tags = listOfNotNull(
                ev.league.takeIf { it.isNotBlank() },
                if (ev.live) "Canlı" else "Yaklaşan",
                MahsunScraper.categoryLabel(ev.category)
            ).distinct()
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val ev = parseEventUrl(data) ?: return false
        val urls = try {
            MahsunStreams.resolve(ev.id)
        } catch (_: Exception) {
            emptyList()
        }
        if (urls.isEmpty()) return false
        var index = 0
        for (u in urls) {
            index++
            @Suppress("DEPRECATION")
            val link = ExtractorLink(
                source = name,
                name = if (index == 1) "$name | HLS" else "$name | HLS (Yedek $index)",
                url = u,
                referer = MAHSUN_SITE,
                quality = Qualities.Unknown.value,
                headers = mapOf("User-Agent" to MAHSUN_UA, "Referer" to MAHSUN_SITE),
                type = ExtractorLinkType.M3U8
            )
            callback(link)
        }
        return true
    }
}
