package com.mhr1453.plus

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Dizi89 (https://dizi89.life)
 * Arama: /ara?q= | Dizi: /dizi/<slug> | Bolum: /dizi/<slug>/sezon/S/bolum/E | Film: /film/<slug>
 * Oynatici: iframe /player/<id> -> ters base64 + AES-256-CBC (OpenSSL Salted__) -> file: master.m3u8
 */
class Dizi89Provider : MhrBaseProvider() {
    override var name = "Dizi89"
    override var mainUrl = "https://dizi89.life"

    private val fallbackCdn = "https://one.makesomthingup.click"

    // ------------------------------------------------------------------ sayfa cozumleme

    private fun cards(html: String, base: String): List<SiteCard> {
        val out = ArrayList<SiteCard>()
        val seen = HashSet<String>()
        val re = Regex("<a\\s+href=[\"']((?:https?://[^\"']*)?/(?:dizi|film)/[^\"']+)[\"'][^>]*>([\\s\\S]{0,5000}?)</a>", RegexOption.IGNORE_CASE)
        for (m in re.findAll(html)) {
            val url = resolveUrl(base, decodeEntities(m.groupValues[1]))
            if (Regex("/sezon/\\d+/bolum/\\d+").containsMatchIn(url)) continue
            if (!seen.add(url)) continue
            val block = m.groupValues[2]
            var title: String? = null
            Regex("<img[^>]*alt=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(block)?.groupValues?.get(1)
                ?.let { title = it.trim().replace(Regex("\\s*posteri\\s*$", RegexOption.IGNORE_CASE), "").trim() }
            Regex("font-display[^>]*>\\s*([^<]*)<", RegexOption.IGNORE_CASE).find(block)?.groupValues?.get(1)
                ?.let { if (it.replace(Regex("\\s+"), "").isNotEmpty()) title = stripTags(it) }
            val yearBlock = Regex("<span>\\s*(1[89][0-9][0-9]|20[0-9][0-9])\\s*</span>").find(block)?.groupValues?.get(1)
            val t = title ?: continue
            out.add(SiteCard(t, url, if (url.contains("/dizi/")) "tv" else "movie", yearBlock?.toIntOrNull()))
        }
        return out
    }

    override suspend fun resolveSiteUrl(meta: MediaMeta): String? {
        val names = searchNames(meta)
        val wantType = if (meta.kind == "tv") "tv" else "movie"
        for (n in names) {
            if (n.length < 2) continue
            val html = httpGet("$mainUrl/ara?q=${enc(n)}", referer = "$mainUrl/") ?: continue
            val found = cards(html, mainUrl)
            if (found.isEmpty()) continue
            pickBestSiteCard(found, names, meta.year, wantType)?.let { return it.url }
        }
        return null
    }

    override suspend fun getEpisodes(seriesUrl: String): List<SiteEpisode> {
        val html = httpGet(seriesUrl, referer = "$mainUrl/") ?: return emptyList()
        val out = ArrayList<SiteEpisode>()
        val seen = HashSet<String>()
        val epRe = Regex("href=[\"']([^\"']*/dizi/[^\"']*/sezon/([0-9]+)/bolum/([0-9]+))[\"'][^>]*>([\\s\\S]{0,4000}?)</a>", RegexOption.IGNORE_CASE)
        for (m in epRe.findAll(html)) {
            val url = resolveUrl(mainUrl, decodeEntities(m.groupValues[1]))
            if (!seen.add(url)) continue
            val s = m.groupValues[2].toIntOrNull() ?: continue
            val e = m.groupValues[3].toIntOrNull() ?: continue
            val title = Regex("<img[^>]*alt=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(m.groupValues[4])?.groupValues?.get(1)?.let { decodeEntities(it) }
            out.add(SiteEpisode(s, e, url, title))
        }
        out.sortWith(compareBy({ it.season }, { it.episode }))
        return out
    }

    // ------------------------------------------------------------------ embed cozucu (AES)

    private fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)

    private fun evpBytesToKey(pass: ByteArray, salt: ByteArray, keyLen: Int, ivLen: Int): Pair<ByteArray, ByteArray> {
        var d = ByteArray(0)
        var prev = ByteArray(0)
        while (d.size < keyLen + ivLen) {
            val md = MessageDigest.getInstance("MD5")
            md.update(prev)
            md.update(pass)
            md.update(salt)
            prev = md.digest()
            d += prev
        }
        return Pair(d.copyOfRange(0, keyLen), d.copyOfRange(keyLen, keyLen + ivLen))
    }

    /** OpenSSL "Salted__" bicimli AES-256-CBC sifre cozumu. */
    private fun opensslDecrypt(data: ByteArray, pass: ByteArray): ByteArray? {
        if (data.size < 32) return null
        val magic = byteArrayOf(0x53, 0x61, 0x6c, 0x74, 0x65, 0x64, 0x5f, 0x5f)
        for (i in magic.indices) if (data[i] != magic[i]) return null
        val salt = data.copyOfRange(8, 16)
        val ct = data.copyOfRange(16, data.size)
        if (ct.isEmpty() || ct.size % 16 != 0) return null
        val (key, iv) = evpBytesToKey(pass, salt, 32, 16)
        return try {
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            val out = cipher.doFinal(ct)
            var n = out.size
            val pad = if (n > 0) (out[n - 1].toInt() and 0xFF) else 0
            if (pad in 1..16) n -= pad
            out.copyOfRange(0, Math.max(0, n))
        } catch (_: Exception) {
            null
        }
    }

    /** Embed sayfasindaki ters base64 + AES payload'unu cozer. */
    private fun decodeEmbed(script: String): String? {
        val payloads = ArrayList<Pair<String, ByteArray>>() // text1, bytes
        for (m in Regex("[\"']([A-Za-z0-9+/=_\\-]{12,})[\"']").findAll(script)) {
            val lit = m.groupValues[1]
            if (lit.all { it.isDigit() }) continue
            val b1 = b64Decode(lit.reversed())
            val text1 = String(b1, Charsets.UTF_8)
            var bytes = b1
            if (b1.size > 16 && Regex("^[A-Za-z0-9+/=\\r\\n]+$").matches(text1) && text1.length >= 24) {
                val b2 = b64Decode(text1)
                if (b2.size > 16) bytes = b2
            }
            payloads.add(Pair(text1, bytes))
        }
        if (payloads.isEmpty()) return null
        val payload = payloads.firstOrNull {
            it.second.size > 16 && it.second[0] == 0x53.toByte() && it.second[1] == 0x61.toByte() &&
                it.second[2] == 0x6c.toByte() && it.second[3] == 0x74.toByte()
        } ?: return null
        val pass = payloads.filter { it !== payload }.maxByOrNull { it.first.length }?.first ?: ""
        val plain = opensslDecrypt(payload.second, pass.toByteArray(Charsets.UTF_8)) ?: return null
        var html = String(plain, Charsets.UTF_8)
        // ["a","b"].join('') kalibi URL'lerdeki junk ekin parcasi
        Regex("\\[\\s*\"([^\"]{1,12})\"\\s*(?:,\\s*\"([^\"]{1,12})\"\\s*){1,6}]\\s*\\.\\s*join\\s*\\(\\s*['\"]['\"]\\s*\\)")
            .find(script)?.value?.let { jm ->
                val junk = Regex("\"([^\"]{1,12})\"").findAll(jm).joinToString("") { it.groupValues[1] }
                if (junk.isNotEmpty()) html = html.replace(junk, "")
            }
        return html
    }

    override suspend fun getStreams(pageUrl: String): List<StreamResult> {
        val html = httpGet(pageUrl, referer = "$mainUrl/") ?: return emptyList()
        val embed = Regex("<iframe[^>]*src=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .findAll(html).map { resolveUrl(mainUrl, it.groupValues[1]) }
            .firstOrNull { it.contains("/player/") }
        val stream = if (embed != null) {
            val embedHtml = httpGet(embed, referer = pageUrl)
            val decoded = embedHtml?.let { decodeEmbed(it) }
            val file = decoded?.let { Regex("file\\s*:\\s*[\"']([^\"']+)[\"']").find(it)?.groupValues?.get(1) }
            file?.let { resolveUrl(embed, it).substringBefore('?').ifBlank { null } }
        } else {
            // yedek: embed id sayfadan alinir, CDN uzerinde denenir
            val id = Regex("/player/([A-Za-z0-9_-]+)").find(html)?.groupValues?.get(1)
            if (id != null) "$fallbackCdn/$id/master.m3u8" else null
        } ?: return emptyList()

        val master = httpGet(stream, htmlHeaders(pageUrl, "application/vnd.apple.mpegurl,application/x-mpegURL,*/*"), pageUrl)
        val pl = parseMasterPlaylist(stream, master)
        return listOf(
            StreamResult(
                provider = "UxPlayer",
                url = stream,
                quality = topQualityLabel(pl, "auto"),
                referer = pageUrl,
                headers = mapOf("User-Agent" to DEFAULT_UA),
                isM3u8 = true
            )
        )
    }
}
