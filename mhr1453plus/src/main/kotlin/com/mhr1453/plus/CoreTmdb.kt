package com.mhr1453.plus

import com.fasterxml.jackson.databind.JsonNode
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mapper

// ==========================================================================================
// HTTP (NiceHttp) yardimcilari
// ==========================================================================================

fun htmlHeaders(referer: String? = null, accept: String? = null): Map<String, String> {
    val h = LinkedHashMap<String, String>()
    h["User-Agent"] = DEFAULT_UA
    h["Accept"] = accept ?: "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
    h["Accept-Language"] = "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7"
    if (referer != null) {
        h["Referer"] = referer
        h["Origin"] = originOf(referer)
    }
    return h
}

/** GET istegi; hata durumunda null doner. */
suspend fun httpGet(url: String, headers: Map<String, String> = emptyMap(), referer: String? = null): String? {
    return try {
        app.get(url, headers = if (headers.isEmpty()) htmlHeaders() else headers, referer = referer).text
    } catch (_: Exception) {
        null
    }
}

/** GET istegi; durum kodu + govde doner. */
suspend fun httpGetResp(
    url: String,
    headers: Map<String, String> = emptyMap(),
    referer: String? = null,
    accept: String? = null
): Pair<Int, String> {
    return try {
        val r = app.get(url, headers = if (headers.isEmpty()) htmlHeaders(referer, accept) else headers, referer = referer)
        Pair(r.code, r.text)
    } catch (_: Exception) {
        Pair(0, "")
    }
}

// ==========================================================================================
// HLS MASTER PLAYLIST
// ==========================================================================================

data class PlaylistVariant(val url: String, val height: Int?, val bandwidth: Int, val codecs: String)
data class PlaylistTrack(val url: String, val lang: String, val label: String)
data class MasterPlaylist(
    val isMaster: Boolean = false,
    val isMedia: Boolean = false,
    val variants: List<PlaylistVariant> = emptyList(),
    val subtitles: List<PlaylistTrack> = emptyList()
)

fun parseAttributeList(str: String): Map<String, String> {
    val out = HashMap<String, String>()
    val re = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")
    for (m in re.findAll(str)) {
        var v = m.groupValues[2]
        if (v.length >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length - 1)
        out[m.groupValues[1]] = v
    }
    return out
}

fun parseMasterPlaylist(url: String, text: String?): MasterPlaylist {
    if (text.isNullOrBlank()) return MasterPlaylist()
    val variants = ArrayList<PlaylistVariant>()
    val subtitles = ArrayList<PlaylistTrack>()
    var isMedia = false
    var pending: Map<String, String>? = null
    for (rawLine in text.replace("\r", "\n").split("\n")) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        if (line.startsWith("#EXT-X-STREAM-INF:")) {
            pending = parseAttributeList(line.substring(line.indexOf(':') + 1))
            continue
        }
        if (line.startsWith("#EXT-X-MEDIA:")) {
            val a = parseAttributeList(line.substring(line.indexOf(':') + 1))
            val type = a["TYPE"] ?: ""
            if (type == "SUBTITLES" || type == "CLOSED-CAPTIONS") {
                val uri = a["URI"]
                if (!uri.isNullOrBlank()) {
                    subtitles.add(
                        PlaylistTrack(
                            resolveUrl(url, uri),
                            a["LANGUAGE"] ?: "tr",
                            a["NAME"] ?: a["LANGUAGE"] ?: "Altyazı"
                        )
                    )
                }
            }
            continue
        }
        if (line.startsWith("#EXTINF")) { isMedia = true; continue }
        if (line.startsWith("#")) continue
        val p = pending
        if (p != null) {
            val res = p["RESOLUTION"]
            val height = res?.split("x")?.getOrNull(1)?.toIntOrNull()
            variants.add(
                PlaylistVariant(
                    resolveUrl(url, line),
                    height,
                    p["BANDWIDTH"]?.toIntOrNull() ?: 0,
                    p["CODECS"] ?: ""
                )
            )
            pending = null
        } else if (line.startsWith("http")) {
            isMedia = true
        }
    }
    variants.sortByDescending { it.height ?: 0 }
    return MasterPlaylist(variants.isNotEmpty(), isMedia, variants, subtitles)
}

fun topQualityLabel(pl: MasterPlaylist?, fallback: String = "auto"): String {
    val h = pl?.variants?.firstOrNull()?.height
    return if (h != null && h > 0) "${h}p" else fallback
}

// ==========================================================================================
// TMDb METADATA
// ==========================================================================================

data class TmdbListCard(
    val id: Int,
    val kind: String,
    val title: String,
    val originalTitle: String?,
    val year: Int?,
    val posterPath: String?,
    val rating: Double?
)

data class MediaMeta(
    val tmdbId: Int,
    val kind: String, // "movie" | "tv"
    val title: String,
    val originalTitle: String?,
    val year: Int?,
    val plot: String?,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    val rating: Double?,
    val genres: List<String>,
    val actors: List<Actor>,
    val runtime: Int?,
    val imdbId: String?,
    val seasons: List<Pair<Int, Int>> = emptyList()
)

fun tmdbUrl(kind: String, id: Int): String = "https://www.themoviedb.org/$kind/$id"

fun parseTmdbUrl(url: String): Pair<String, Int>? {
    val m = Regex("themoviedb\\.org/(movie|tv)/(\\d+)").find(url) ?: return null
    val id = m.groupValues[2].toIntOrNull() ?: return null
    return Pair(m.groupValues[1], id)
}

fun posterUrl(path: String?): String? = if (path.isNullOrBlank()) null else TMDB_IMG + "w500" + path
fun backdropUrl(path: String?): String? = if (path.isNullOrBlank()) null else TMDB_IMG + "original" + path
fun profileUrl(path: String?): String? = if (path.isNullOrBlank()) null else TMDB_IMG + "w300" + path

object Tmdb {
    private val jsonHeaders = mapOf("Accept" to "application/json", "User-Agent" to DEFAULT_UA)

    suspend fun getJson(path: String, params: Map<String, String> = emptyMap()): JsonNode? {
        val qs = StringBuilder("api_key=").append(TMDB_API_KEY).append("&language=tr-TR")
        for ((k, v) in params) qs.append("&").append(k).append("=").append(enc(v))
        val url = "$TMDB_BASE$path?$qs"
        for (attempt in 0..1) {
            try {
                val r = app.get(url, headers = jsonHeaders)
                if (r.code == 200) return mapper.readTree(r.text)
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun parseCard(node: JsonNode, kindHint: String?): TmdbListCard? {
        val id = node.intVal("id") ?: return null
        var kind = kindHint ?: node.str("media_type") ?: return null
        if (kind != "movie" && kind != "tv") return null
        val title = (if (kind == "tv") node.str("name") else node.str("title"))
            ?: node.str("original_name") ?: node.str("original_title") ?: return null
        val original = if (kind == "tv") node.str("original_name") else node.str("original_title")
        val date = if (kind == "tv") node.str("first_air_date") else node.str("release_date")
        return TmdbListCard(
            id = id,
            kind = kind,
            title = title,
            originalTitle = original,
            year = yearOf(date),
            posterPath = node.str("poster_path"),
            rating = node.dblVal("vote_average")
        )
    }

    /** Ana sayfa listeleri: trending_movie, trending_tv, top_movie, top_tv */
    suspend fun homeList(data: String, page: Int): List<TmdbListCard> {
        val (path, hint) = when (data) {
            "trending_tv" -> Pair("/trending/tv/week", "tv")
            "top_movie" -> Pair("/movie/top_rated", "movie")
            "top_tv" -> Pair("/tv/top_rated", "tv")
            else -> Pair("/trending/movie/week", "movie")
        }
        val json = getJson(path, mapOf("page" to page.toString())) ?: return emptyList()
        val results = json.get("results") ?: return emptyList()
        val out = ArrayList<TmdbListCard>()
        for (n in results) parseCard(n, hint)?.let { out.add(it) }
        return out
    }

    /** Coklu arama (film + dizi). */
    suspend fun search(query: String): List<TmdbListCard> {
        if (query.isBlank()) return emptyList()
        val json = getJson("/search/multi", mapOf("query" to query, "page" to "1", "include_adult" to "false"))
            ?: return emptyList()
        val results = json.get("results") ?: return emptyList()
        val out = ArrayList<TmdbListCard>()
        for (n in results) parseCard(n, null)?.let { out.add(it) }
        return out
    }

    private fun bestLogo(images: JsonNode?): String? {
        val logos = images?.get("logos") ?: return null
        if (!logos.isArray || logos.size() == 0) return null
        var tr: String? = null
        var en: String? = null
        var neutral: String? = null
        for (l in logos) {
            val path = l.str("file_path") ?: continue
            when (l.str("iso_639_1")) {
                "tr" -> if (tr == null) tr = path
                "en" -> if (en == null) en = path
                null -> if (neutral == null) neutral = path
            }
        }
        val chosen = tr ?: en ?: neutral ?: logos[0].str("file_path")
        return if (chosen.isNullOrBlank()) null else TMDB_IMG + "original$chosen"
    }

    /** Film/dizi detayi: ozet, oyuncular, kategoriler, puan, logo, afis, arka plan. */
    suspend fun details(kind: String, id: Int): MediaMeta? {
        val json = getJson(
            "/$kind/$id",
            mapOf(
                "append_to_response" to "credits,images,external_ids",
                "include_image_language" to "tr,en,null"
            )
        ) ?: return null
        val isTv = kind == "tv"
        val title = (if (isTv) json.str("name") else json.str("title"))
            ?: json.str("original_name") ?: json.str("original_title") ?: return null
        val original = if (isTv) json.str("original_name") else json.str("original_title")
        val date = if (isTv) json.str("first_air_date") else json.str("release_date")

        val genres = ArrayList<String>()
        json.get("genres")?.forEach { g -> g.str("name")?.let { genres.add(it) } }

        val actors = ArrayList<Actor>()
        json.get("credits")?.get("cast")?.forEach { c ->
            val actorName = c.str("name") ?: return@forEach
            if (actors.size < 25) actors.add(Actor(actorName, profileUrl(c.str("profile_path"))))
        }

        val runtime = json.intVal("runtime") ?: json.get("episode_run_time")?.firstOrNull()?.asInt()

        val seasons = ArrayList<Pair<Int, Int>>()
        if (isTv) {
            json.get("seasons")?.forEach { s ->
                val sn = s.intVal("season_number") ?: return@forEach
                val count = s.intVal("episode_count") ?: 0
                if (sn >= 0 && count > 0) seasons.add(Pair(sn, count))
            }
            seasons.sortBy { it.first }
        }

        val images = json.get("images")
        val ext = json.get("external_ids")

        return MediaMeta(
            tmdbId = id,
            kind = kind,
            title = title,
            originalTitle = original,
            year = yearOf(date),
            plot = json.str("overview")?.takeIf { it.isNotBlank() },
            poster = posterUrl(json.str("poster_path")),
            backdrop = backdropUrl(json.str("backdrop_path")),
            logo = bestLogo(images),
            rating = json.dblVal("vote_average"),
            genres = genres,
            actors = actors,
            runtime = runtime,
            imdbId = json.str("imdb_id") ?: ext?.str("imdb_id"),
            seasons = seasons
        )
    }
}
