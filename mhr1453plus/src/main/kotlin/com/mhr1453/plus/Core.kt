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
