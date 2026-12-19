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
// ==========================================================================================

const val TMDB_API_KEY = "439c478a771f35c05022f9feabcca01c"
const val TMDB_BASE = "https://api.themoviedb.org/3"
const val TMDB_IMG = "https://image.tmdb.org/t/p/"
const val DEFAULT_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

// ==========================================================================================
// METIN / KODLAMA YARDIMCILARI
// ==========================================================================================

fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

fun pad2(n: Int): String = if (n < 10) "0$n" else "$n"

fun decodeEntities(s: String?): String {
    var out = s ?: ""
    val pairs = listOf(
        "&nbsp;" to " ", "&amp;" to "&", "&lt;" to "<", "&gt;" to ">",
        "&quot;" to "\"", "&#39;" to "'", "&#039;" to "'", "&apos;" to "'",
        "&rsquo;" to "\u2019", "&lsquo;" to "\u2018", "&ldquo;" to "\u201C", "&rdquo;" to "\u201D",
        "&hellip;" to "\u2026", "&mdash;" to "\u2014", "&ndash;" to "\u2013",
        "&uuml;" to "u", "&ouml;" to "o", "&ccedil;" to "c"
    )
    for ((a, b) in pairs) out = out.replace(a, b)
    out = Regex("&#([0-9]+);").replace(out) { m ->
        m.groupValues[1].toIntOrNull()?.let { it.toChar().toString() } ?: m.value
    }
    out = Regex("&#x([0-9A-Fa-f]+);").replace(out) { m ->
        m.groupValues[1].toIntOrNull(16)?.let { it.toChar().toString() } ?: m.value
    }
    return out
}

fun stripTags(html: String?): String {
    var t = html ?: ""
    t = Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE).replace(t, " ")
    t = Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE).replace(t, " ")
    t = Regex("<br[^>]*>", RegexOption.IGNORE_CASE).replace(t, " ")
    t = Regex("</(p|div|li|h[1-6]|tr|span)>", RegexOption.IGNORE_CASE).replace(t, " ")
    t = Regex("<[^>]+>").replace(t, " ")
    return decodeEntities(t).replace(Regex("\\s+"), " ").trim()
}

private val TR_MAP = mapOf(
    '\u0131' to "i", '\u0130' to "i", '\u015f' to "s", '\u015e' to "s", '\u011f' to "g", '\u011e' to "g",
    '\u00fc' to "u", '\u00dc' to "u", '\u00f6' to "o", '\u00d6' to "o", '\u00e7' to "c", '\u00c7' to "c",
    '\u00e2' to "a", '\u00ee' to "i", '\u00fb' to "u", '\u00ea' to "e", '\u00e9' to "e"
)

/** Turkce karakterleri sadelestirir ve kucuk harfe cevirir. */
fun normalizeTitle(s: String?): String {
    val str = StringBuffer()
    for (c in (s ?: "")) str.append(TR_MAP[c] ?: c.toString())
    return str.toString().lowercase()
}

fun normalizeForCompare(s: String?): String = normalizeTitle(s).replace(Regex("[^a-z0-9]+"), "")

fun slugifyName(s: String?): String =
    normalizeTitle(s).replace(Regex("[^a-z0-9]+"), "-").trim('-')

fun asciiFold(s: String?): String =
    normalizeTitle(s).replace(Regex("[^a-z0-9]+"), " ").trim()

fun yearOf(date: String?): Int? {
    if (date.isNullOrBlank()) return null
    return Regex("([0-9]{4})").find(date)?.groupValues?.get(1)?.toIntOrNull()
}

/** Buyuk harf/rakam karsilastirmasi icin bigram benzerligi (0-100). */
fun diceSimilarity(a: String?, b: String?): Int {
    val s1 = normalizeTitle(a)
    val s2 = normalizeTitle(b)
    if (s1 == s2) return 100
    if (s1.length < 2 || s2.length < 2) return 0
    val bigrams = HashMap<String, Int>()
    var count1 = 0
    for (i in 0 until s1.length - 1) {
        val g = s1.substring(i, i + 2)
        bigrams[g] = (bigrams[g] ?: 0) + 1
        count1++
    }
    var count2 = 0
    var hits = 0
    for (j in 0 until s2.length - 1) {
        val g2 = s2.substring(j, j + 2)
        count2++
        val c = bigrams[g2] ?: 0
        if (c > 0) {
            hits++
            bigrams[g2] = c - 1
        }
    }
    if (count1 + count2 == 0) return 0
    return Math.round((2.0 * hits / (count1 + count2)) * 100).toInt()
}

fun commonPrefixLen(a: String, b: String): Int {
    val n = Math.min(a.length, b.length)
    var p = 0
    while (p < n && a[p] == b[p]) p++
    return p
}

fun isHttpUrl(s: String?): Boolean {
    val t = s ?: return false
    return t.startsWith("http://") || t.startsWith("https://")
}

fun originOf(url: String?): String {
    val u = url ?: return ""
    val idx = u.indexOf("://")
    if (idx == -1) return ""
    val rest = u.substring(idx + 3)
    var end = rest.length
    for (ch in listOf('/', '?', '#')) {
        val p = rest.indexOf(ch)
        if (p != -1 && p < end) end = p
    }
    return u.substring(0, idx + 3) + rest.substring(0, end)
}

/** Goreli adresi base URL'e gore mutlak hale getirir. */
fun resolveUrl(base: String, rel: String?): String {
    if (rel.isNullOrBlank()) return ""
    val r = decodeEntities(rel).replace("&amp;", "&")
    if (r.startsWith("http://") || r.startsWith("https://")) return r
    if (r.startsWith("//")) return "https:$r"
    if (r.startsWith("/")) return originOf(base) + r
    val cut = base.lastIndexOf('/')
    return if (cut == -1) r else base.substring(0, cut + 1) + r
}

fun endsWithAny(s: String?, list: List<String>): Boolean {
    val t = (s ?: "").split("?")[0].split("#")[0].lowercase()
    for (e in list) if (t.endsWith(e)) return true
    return false
}

/** Giris noktasindan eslesen kapanis karakterini bulur (string kacislarina duyarli). */
fun matchBracket(src: String, start: Int, open: Char, close: Char): Int {
    var depth = 0
    var quote: Char? = null
    var i = start
    while (i < src.length) {
        val ch = src[i]
        if (quote != null) {
            if (ch == '\\') { i += 2; continue }
            if (ch == quote) quote = null
            i++
            continue
        }
        if (ch == '"' || ch == '\'') { quote = ch; i++; continue }
        if (ch == open) depth++
        else if (ch == close) {
            depth--
            if (depth == 0) return i
        }
        i++
    }
    return -1
}

/** JSON benzeri metni (sonda virgul toleransli) parse eder. */
fun jsonLooseParse(raw: String?): JsonNode? {
    if (raw.isNullOrBlank()) return null
    try {
        return mapper.readTree(raw)
    } catch (_: Exception) {
        try {
            val fixed = Regex(",(\\s*[}\\]])").replace(raw, "$1")
            return mapper.readTree(fixed)
        } catch (_: Exception) {
            return null
        }
    }
}

fun JsonNode.str(name: String): String? {
    val n = this.get(name) ?: return null
    if (n.isNull) return null
    return n.asText(null)
}

fun JsonNode.intVal(name: String): Int? {
    val n = this.get(name) ?: return null
    if (n.isNull) return null
    return if (n.isNumber) n.asInt() else n.asText("").toIntOrNull()
}

fun JsonNode.dblVal(name: String): Double? {
    val n = this.get(name) ?: return null
    if (n.isNull) return null
    return if (n.isNumber) n.asDouble() else n.asText("").toDoubleOrNull()
}

fun JsonNode.boolVal(name: String): Boolean = this.get(name)?.asBoolean(false) ?: false

// --- Saf Base64 / Hex / ROT13 / string araclari (Buffer/atob yok, Android API 21 uyumlu) ----

private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
private val B64_LOOKUP: IntArray = IntArray(128) { -1 }.also { arr ->
    for (i in B64_ALPHABET.indices) arr[B64_ALPHABET[i].code] = i
}

fun b64Decode(str: String?): ByteArray {
    var s = (str ?: "").replace(Regex("\\s+"), "").replace('-', '+').replace('_', '/')
    val out = java.io.ByteArrayOutputStream()
    var bits = 0
    var acc = 0
    for (ch in s) {
        if (ch == '=') break
        val code = ch.code
        if (code >= 128) continue
        val v = B64_LOOKUP[code]
        if (v < 0) continue
        acc = (acc shl 6) or v
        bits += 6
        if (bits >= 8) {
            bits -= 8
            out.write((acc shr bits) and 0xFF)
        }
    }
    return out.toByteArray()
}

fun b64DecodeBytes(str: String?): ByteArray = b64Decode(str)

fun b64DecodeText(str: String?): String = String(b64Decode(str), Charsets.UTF_8)

fun b64DecodeLatin1(str: String?): String {
    val bytes = b64Decode(str)
    val sb = StringBuilder(bytes.size)
    for (b in bytes) sb.append((b.toInt() and 0xFF).toChar())
    return sb.toString()
}

fun b64Encode(input: ByteArray): String {
    val sb = StringBuilder()
    var i = 0
    while (i + 2 < input.size) {
        val n = ((input[i].toInt() and 0xFF) shl 16) or ((input[i + 1].toInt() and 0xFF) shl 8) or (input[i + 2].toInt() and 0xFF)
        sb.append(B64_ALPHABET[(n shr 18) and 63]).append(B64_ALPHABET[(n shr 12) and 63])
            .append(B64_ALPHABET[(n shr 6) and 63]).append(B64_ALPHABET[n and 63])
        i += 3
    }
    val rem = input.size - i
    if (rem == 1) {
        val n = (input[i].toInt() and 0xFF) shl 16
        sb.append(B64_ALPHABET[(n shr 18) and 63]).append(B64_ALPHABET[(n shr 12) and 63]).append("==")
    } else if (rem == 2) {
        val n = ((input[i].toInt() and 0xFF) shl 16) or ((input[i + 1].toInt() and 0xFF) shl 8)
        sb.append(B64_ALPHABET[(n shr 18) and 63]).append(B64_ALPHABET[(n shr 12) and 63])
            .append(B64_ALPHABET[(n shr 6) and 63]).append('=')
    }
    return sb.toString()
}

fun b64EncodeText(s: String): String = b64Encode(s.toByteArray(Charsets.UTF_8))

fun hexToBytes(hex: String?): ByteArray {
    val s = hex ?: ""
    val out = java.io.ByteArrayOutputStream()
    var i = 0
    while (i + 1 < s.length) {
        val v = s.substring(i, i + 2).toIntOrNull(16)
        if (v != null) out.write(v)
        i += 2
    }
    return out.toByteArray()
}

fun reverseString(s: String?): String = (s ?: "").reversed()

fun rot13(s: String?): String {
    val sb = StringBuilder()
    for (c in (s ?: "")) {
        if (c in 'a'..'z') sb.append(((c.code - 'a'.code + 13) % 26 + 'a'.code).toChar())
        else if (c in 'A'..'Z') sb.append(((c.code - 'A'.code + 13) % 26 + 'A'.code).toChar())
        else sb.append(c)
    }
    return sb.toString()
}

/** Kelime siniri denetimli token -> kelime degisimi (packed unpacker icin). */
fun replaceWord(s: String, token: String, word: String): String {
    if (token.isEmpty()) return s
    val out = StringBuilder()
    var i = 0
    val isWord = { c: Char -> c.isLetterOrDigit() || c == '_' || c == '$' }
    while (i < s.length) {
        val idx = s.indexOf(token, i)
        if (idx == -1) { out.append(s.substring(i)); break }
        val before = if (idx > 0) s[idx - 1] else ' '
        val afterIdx = idx + token.length
        val after = if (afterIdx < s.length) s[afterIdx] else ' '
        if (!isWord(before) && !isWord(after)) {
            out.append(s, i, idx).append(word)
        } else {
            out.append(s, i, afterIdx)
        }
        i = afterIdx
    }
    return out.toString()
}

private fun baseN(c: Int, a: Int): String {
    if (a <= 1) return c.toString()
    var n = c
    var out = ""
    do {
        val d = n % a
        out = (if (d > 35) (d + 29).toChar() else d.toString(36)[0]) + out
        n /= a
    } while (n > 0)
    return out
}

/** eval(function(p,a,c,k,e,d){...}(...)) bicimindeki packed JS kodunu eval'siz acar. */
fun unpackPacked(code: String?): String? {
    try {
        val src = code ?: return null
        var fi = src.indexOf("function(")
        if (fi == -1) fi = src.indexOf("function (")
        if (fi == -1) return null
        val pOpen = src.indexOf('(', fi)
        if (pOpen == -1) return null
        val pClose = matchBracket(src, pOpen, '(', ')')
        if (pClose == -1) return null
        val params = src.substring(pOpen + 1, pClose).split(",")
        if (params.size < 6) return null
        if (params[0].trim() != "p") return null
        val brace = src.indexOf('{', pClose)
        if (brace == -1 || brace > pClose + 60) return null
        val braceEnd = matchBracket(src, brace, '{', '}')
        if (braceEnd == -1) return null
        var i = braceEnd + 1
        while (i < src.length && src[i].isWhitespace()) i++
        if (i >= src.length || src[i] != '(') return null
        val callEnd = matchBracket(src, i, '(', ')')
        if (callEnd == -1) return null
        val args = splitTopLevel(src.substring(i + 1, callEnd))
        if (args.size < 4) return null
        var payload = unquoteJsString(args[0])
        val a = args[1].trim().toIntOrNull() ?: return null
        val cCount = args[2].trim().toIntOrNull() ?: return null
        var kRaw: String? = extractFirstStringLiteral(args[3])
        if (kRaw == null) {
            val arrSrc = args[3].trim()
            if (arrSrc.startsWith("[")) {
                try {
                    val node = mapper.readTree(arrSrc.replace('\'', '"'))
                    if (node.isArray) kRaw = node.joinToString("|") { it.asText("") }
                } catch (_: Exception) { kRaw = null }
            }
        }
        if (kRaw == null) return null
        val k = kRaw.split("|")
        val flat36 = src.contains("c.toString(36)")
        for (c in cCount - 1 downTo 0) {
            val word = k.getOrNull(c)
            if (!word.isNullOrEmpty()) {
                payload = replaceWord(payload, if (flat36) c.toString(36) else baseN(c, a), word)
            }
        }
        return payload
    } catch (_: Exception) {
        return null
    }
}

/** Metni string-duyarlı olarak en ust derinlikteki virgullerden boler. */
fun splitTopLevel(src: String): List<String> {
    val out = ArrayList<String>()
    var depth = 0
    var quote: Char? = null
    val cur = StringBuilder()
    var i = 0
    while (i < src.length) {
        val ch = src[i]
        if (quote != null) {
            cur.append(ch)
            if (ch == '\\') { cur.append(src.getOrNull(i + 1) ?: ' '); i += 2; continue }
            if (ch == quote) quote = null
            i++
            continue
        }
        if (ch == '"' || ch == '\'') { quote = ch; cur.append(ch); i++; continue }
        if (ch == '(' || ch == '[' || ch == '{') { depth++; cur.append(ch); i++; continue }
        if (ch == ')' || ch == ']' || ch == '}') { depth--; cur.append(ch); i++; continue }
        if (ch == ',' && depth == 0) { out.add(cur.toString()); cur.setLength(0); i++; continue }
        cur.append(ch)
        i++
    }
    if (cur.toString().trim().isNotEmpty()) out.add(cur.toString())
    return out
}

fun unquoteJsString(s: String?): String {
    var t = (s ?: "").trim()
    if (t.length >= 2 && ((t[0] == '"' && t.endsWith("\"")) || (t[0] == '\'' && t.endsWith("'")))) {
        t = t.substring(1, t.length - 1)
    }
    val out = StringBuilder()
    var i = 0
    while (i < t.length) {
        val c = t[i]
        if (c != '\\') { out.append(c); i++; continue }
        val n = t.getOrNull(i + 1) ?: break
        i += 2
        when (n) {
            'n' -> out.append('\n')
            't' -> out.append('\t')
            'r' -> out.append('\r')
            'x', 'u' -> {
                val len = if (n == 'x') 2 else 4
                val code = t.substring(i, Math.min(t.length, i + len)).toIntOrNull(16)
                if (code != null) { out.append(code.toChar()); i += len } else out.append(n)
            }
            else -> out.append(n)
        }
    }
    return out.toString()
}

fun extractFirstStringLiteral(s: String?): String? {
    val t = s ?: return null
    var i = 0
    while (i < t.length && t[i] != '"' && t[i] != '\'') i++
    if (i >= t.length) return null
    val quote = t[i]
    var j = i + 1
    while (j < t.length) {
        if (t[j] == '\\') { j += 2; continue }
        if (t[j] == quote) return t.substring(i + 1, j)
        j++
    }
    return null
}

/** "= '...'" biciminde tirnakli deger okur. */
fun extractQuotedAfter(seg: String, marker: String): String? {
    val i = seg.indexOf(marker)
    if (i == -1) return null
    var j = i + marker.length
    while (j < seg.length && seg[j].isWhitespace()) j++
    if (j >= seg.length) return null
    val c = seg[j]
    if (c != '"' && c != '\'') return null
    val k = seg.indexOf(c, j + 1)
    if (k == -1) return null
    return seg.substring(j + 1, k)
}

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

// ==========================================================================================
// ORTAK VERI SINIFLARI + TEMEL SAGLAYICI
// ==========================================================================================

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
        return Tmdb.search(query).map { it.toSearch(this) }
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

// ==========================================================================================
// TORRENTIO (Türkçe dublaj + altyazi, başka dil yok)
// ==========================================================================================

/** Title'da Türkçe işaret var mi ve başka dil işaret yok mu? */
fun isTurkishOnly(title: String): Boolean {
    val t = title.lowercase()
    val hasTr = t.contains("🇹🇷") || t.contains("turkish") || t.contains("türkçe") || t.contains("turkce") ||
        t.contains("turk") || t.contains("trke") || t.contains("dublaj") || t.contains("altyazı") || t.contains("altyazi") ||
        Regex("\\btr\\b").containsMatchIn(t) || Regex("\\btur\\b").containsMatchIn(t)
    if (!hasTr) return false
    val foreign = listOf(
        "🇬🇧","🇷🇺","🇮🇹","🇪🇸","🇵🇹","🇫🇷","🇩🇪","🇯🇵","🇰🇷","🇨🇳","🇳🇱","🇵🇱","🇨🇿","🇭🇺","🇧🇬","🇺🇦",
        "🇩🇰","🇸🇪","🇳🇴","🇸🇦","🇮🇩","🇷🇸","🇭🇷","🇸🇮","🇸🇰","🇷🇴","🇬🇷","🇹🇭","🇻🇳","🇮🇳","🇵🇰","🇧🇩",
        "🇱🇰","🇳🇵","🇲🇲","🇰🇭","🇱🇦","🇲🇳","🇰🇿","🇺🇿","🇹🇯","🇰🇬","🇹🇲","🇦🇿","🇬🇪","🇦🇲","🇦🇱","🇲🇰",
        "🇧🇦","🇲🇪","🇱🇹","🇱🇻","🇪🇪","🇮🇸","🇫🇴","🇬🇱","🇸🇲","🇲🇨","🇱🇺","🇧🇪","🇨🇭","🇦🇹","multi","dual",
        "eng","rus","ita","spa","por","fre","ger","jpn","kor","chi","dut","pol","cze","hun","bul","ukr",
        "dan","swe","nor","gre","tha","vie","ind","hin","ara","per","urd","tam","tel","mar","guj","pun",
        "ben","mal","kan","odi","asm","nep","sin","bur","khm","lao","mon","kaz","uzb","taj","kir","tuk",
        "aze","geo","arm","alb","mkd","bos","srp","hrv","slv","slk","lit","lav","est","isl"
    )
    for (f in foreign) {
        // Emoji bayraklari dogrudan alt string olarak aranir; harf kodlari
        // (eng, rus, ...) kelime siniri ile aranir, boylece "sinifi", "sinema"
        // gibi Turkce kelimelerde yanlis pozitif olusmaz.
        val first = f.firstOrNull()
        if (first != null && first.isLetter()) {
            if (Regex("\\b" + Regex.escape(f) + "\\b").containsMatchIn(t)) return false
        } else {
            if (t.contains(f)) return false
        }
    }
    return true
}

fun buildMagnet(infoHash: String, title: String, sources: JsonNode?): String {
    val sb = StringBuilder("magnet:?xt=urn:btih:").append(infoHash)
    sb.append("&dn=").append(enc(title))
    val trackers = LinkedHashSet<String>()
    sources?.forEach { n -> n.asText(null)?.let { trackers.add(it) } }
    trackers.add("udp://tracker.openbittorrent.com:80/announce")
    trackers.add("udp://tracker.opentrackr.org:1337/announce")
    for (tr in trackers) sb.append("&tr=").append(enc(tr))
    return sb.toString()
}

/** Torrentio'dan Türkçe-only magnet linkler döner. */
suspend fun fetchTorrentioStreams(imdbId: String, isTv: Boolean, season: Int?, episode: Int?): List<StreamResult> {
    val type = if (isTv) "series" else "movie"
    val id = if (isTv && season != null && episode != null) "$imdbId:$season:$episode" else imdbId
    val url = "https://torrentio.strem.fun/stream/$type/$id.json"
    val (code, body) = httpGetResp(url)
    if (code != 200 || body.isBlank()) return emptyList()
    val json = jsonLooseParse(body) ?: return emptyList()
    val streams = json.get("streams") ?: return emptyList()
    val out = ArrayList<StreamResult>()
    for (n in streams) {
        val title = n.str("title") ?: continue
        val infoHash = n.str("infoHash") ?: continue
        if (!isTurkishOnly(title)) continue
        val magnet = buildMagnet(infoHash, title, n.get("sources"))
        out.add(StreamResult(provider = "Torrentio", url = magnet, quality = null, isM3u8 = false))
    }
    return out
}
