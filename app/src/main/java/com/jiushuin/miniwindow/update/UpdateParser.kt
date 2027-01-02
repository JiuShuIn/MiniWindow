package com.jiushuin.miniwindow.update

import java.net.URI

internal const val WEBSITE_URL = "https://miniwindow.jiushuin.com"
internal const val DOWNLOAD_PAGE_URL = "$WEBSITE_URL/download/"

internal data class AppVersion(
    val numbers: List<Int>,
    val preRelease: String? = null,
) : Comparable<AppVersion> {
    val normalized: String
        get() = buildString {
            append(numbers.joinToString("."))
            if (!preRelease.isNullOrEmpty()) {
                append('-')
                append(preRelease)
            }
        }

    val displayTag: String
        get() = "v$normalized"

    override fun compareTo(other: AppVersion): Int {
        val maxLen = maxOf(numbers.size, other.numbers.size)
        for (i in 0 until maxLen) {
            val a = numbers.getOrElse(i) { 0 }
            val b = other.numbers.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        val aPre = preRelease
        val bPre = other.preRelease
        if (aPre == null && bPre == null) return 0
        if (aPre == null) return 1
        if (bPre == null) return -1
        val aParts = aPre.split('.')
        val bParts = bPre.split('.')
        val preLen = minOf(aParts.size, bParts.size)
        for (i in 0 until preLen) {
            val pa = aParts[i]
            val pb = bParts[i]
            if (pa == pb) continue
            val na = pa.toIntOrNull()
            val nb = pb.toIntOrNull()
            return when {
                na != null && nb != null -> na.compareTo(nb)
                na != null -> -1
                nb != null -> 1
                else -> pa.compareTo(pb, ignoreCase = true)
            }
        }
        return aParts.size.compareTo(bParts.size)
    }

    companion object {
        fun parse(raw: String?): AppVersion? {
            if (raw.isNullOrBlank()) return null
            var cleaned = raw.trim()
            if (cleaned.startsWith('v', ignoreCase = true)) {
                cleaned = cleaned.substring(1)
            }
            val plusIdx = cleaned.indexOf('+')
            if (plusIdx >= 0) {
                cleaned = cleaned.substring(0, plusIdx)
            }
            if (cleaned.isEmpty()) return null
            val dashIdx = cleaned.indexOf('-')
            val core = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
            val pre = if (dashIdx >= 0) cleaned.substring(dashIdx + 1).ifBlank { null } else null
            if (dashIdx >= 0 && pre == null) return null
            if (core.isEmpty()) return null
            val rawParts = core.split('.')
            val parsedNums = ArrayList<Int>(rawParts.size)
            for (part in rawParts) {
                if (part.isEmpty() || !part.all { it in '0'..'9' }) return null
                val value = part.toIntOrNull() ?: return null
                parsedNums.add(value)
            }
            // The normalized version also participates in the local APK file name.
            if (pre != null && pre.split('.').any { part ->
                    part.isEmpty() || part.any { !it.isLetterOrDigit() && it != '-' && it != '_' }
                }
            ) return null
            return AppVersion(parsedNums, pre)
        }
    }
}

internal data class ReleaseInfo(
    val tag: String,
    val version: AppVersion,
    val apkUrl: String,
    val releaseUrl: String,
    val apkSizeBytes: Long = -1L,
    val versionCode: Long? = null,
) {
    val cacheKey get() = version.normalized + (versionCode?.let { "+$it" } ?: "")
    val displayTag get() = if (versionCode == null || '+' in tag || '(' in tag) tag else "$tag ($versionCode)"

    // A semantic tag alone cannot distinguish two builds with the same name.
    fun newerThan(installed: AppVersion, code: Long): Boolean =
        if (versionCode == null) version > installed else version >= installed && versionCode > code
}

internal data class DownloadPageSnapshot(
    val versionTag: String?,
    val apkUrl: String?,
    val releaseUrl: String?,
    val apiUrl: String?,
    val versionCode: Long? = null,
)

internal interface UpdateUrlPolicy {
    fun isAllowedPageUrl(url: String): Boolean
    fun isAllowedApiUrl(url: String): Boolean
    fun isAllowedApkUrl(url: String): Boolean
    fun isAllowedRedirectUrl(url: String): Boolean

    companion object {
        private const val WEBSITE_HOST = "miniwindow.jiushuin.com"
        private const val GITHUB_HOST = "github.com"
        private const val GITHUB_API_HOST = "api.github.com"
        private const val REPO_RELEASES_PREFIX = "/JiuShuIn/MiniWindow/releases/"
        private val CDN_HOSTS = setOf(
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
        )

        private fun parseHttpsUri(url: String): URI? {
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            if (uri.host.isNullOrBlank()) return null
            return uri
        }

        private fun isAllowedCdnHost(host: String): Boolean {
            val lower = host.lowercase()
            return lower in CDN_HOSTS || lower.endsWith(".githubusercontent.com")
        }

        val DEFAULT: UpdateUrlPolicy = object : UpdateUrlPolicy {
            override fun isAllowedPageUrl(url: String): Boolean {
                val uri = parseHttpsUri(url) ?: return false
                return uri.host.equals(WEBSITE_HOST, ignoreCase = true)
            }

            override fun isAllowedApiUrl(url: String): Boolean {
                val uri = parseHttpsUri(url) ?: return false
                val host = uri.host.lowercase()
                return host == WEBSITE_HOST || host == GITHUB_API_HOST
            }

            override fun isAllowedApkUrl(url: String): Boolean {
                val uri = parseHttpsUri(url) ?: return false
                val path = uri.rawPath.orEmpty()
                if (!path.lowercase().endsWith(".apk")) return false
                val host = uri.host.lowercase()
                return when {
                    host == GITHUB_HOST -> path.startsWith(REPO_RELEASES_PREFIX)
                    host == WEBSITE_HOST -> true
                    isAllowedCdnHost(host) -> true
                    else -> false
                }
            }

            override fun isAllowedRedirectUrl(url: String): Boolean {
                val uri = parseHttpsUri(url) ?: return false
                val host = uri.host.lowercase()
                return host == WEBSITE_HOST ||
                    host == GITHUB_HOST ||
                    host == GITHUB_API_HOST ||
                    isAllowedCdnHost(host)
            }
        }
    }
}

internal object UpdateParser {
    private val buildSuffix = Regex("""(?:\+(?:build\.)?(\d+)|\s*\((\d+)\))$""", RegexOption.IGNORE_CASE)

    fun versionFromTag(tag: String?): AppVersion? = AppVersion.parse(tag?.replace(buildSuffix, ""))

    fun buildFromTag(tag: String?): Long? {
        val match = tag?.let(buildSuffix::find) ?: return null
        return (match.groups[1] ?: match.groups[2])?.value?.toLongOrNull()?.takeIf { it > 0 }
    }

    private val attrRegex = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val tagRegex = Regex("""<([a-zA-Z][a-zA-Z0-9-]*)\b([^>]*)>""", RegexOption.IGNORE_CASE)
    private val versionElementRegex = Regex(
        """<([a-zA-Z][a-zA-Z0-9-]*)\b[^>]*\bdata-dl-version(?=[\s=>])[^>]*>(.*?)</\1>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val htmlTagStripRegex = Regex("""<[^>]+>""")
    private val downloadPageAttr = Regex("""(^|\s)data-download-page(\s|=|$)""", RegexOption.IGNORE_CASE)
    private val downloadApkAttr = Regex("""(^|\s)data-dl-apk(\s|=|$)""", RegexOption.IGNORE_CASE)
    private val releaseLinkAttr = Regex("""(^|\s)data-dl-release-url(\s|=|$)""", RegexOption.IGNORE_CASE)

    fun parseDownloadPage(html: String): DownloadPageSnapshot {
        var apiUrl: String? = null
        var apkUrl: String? = null
        var releaseUrl: String? = null
        var versionCode: Long? = null
        for (match in tagRegex.findAll(html)) {
            val tagName = match.groupValues[1].lowercase()
            val attrs = match.groupValues[2]
            if (versionCode == null && attrs.contains("data-dl-version-code", ignoreCase = true)) {
                versionCode = extractAttr(attrs, "data-dl-version-code")?.toLongOrNull()?.takeIf { it > 0 }
            }
            if (apiUrl == null && downloadPageAttr.containsMatchIn(attrs)) {
                apiUrl = extractAttr(attrs, "data-api")?.let(::unescapeHtml)?.takeIf { it.isNotBlank() }
            }
            if (tagName == "a") {
                if (apkUrl == null && downloadApkAttr.containsMatchIn(attrs)) {
                    apkUrl = extractAttr(attrs, "href")?.let(::unescapeHtml)?.takeIf { it.isNotBlank() }
                }
                if (releaseUrl == null && releaseLinkAttr.containsMatchIn(attrs)) {
                    releaseUrl = extractAttr(attrs, "href")?.let(::unescapeHtml)?.takeIf { it.isNotBlank() }
                }
            }
            if (apiUrl != null && apkUrl != null && releaseUrl != null) break
        }
        val versionTag = versionElementRegex.find(html)
            ?.groupValues?.get(2)
            ?.replace(htmlTagStripRegex, "")
            ?.let(::unescapeHtml)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        return DownloadPageSnapshot(
            versionTag = versionTag,
            apkUrl = apkUrl,
            releaseUrl = releaseUrl,
            apiUrl = apiUrl,
            versionCode = versionCode ?: buildFromTag(versionTag),
        )
    }

    fun parseGitHubReleaseJson(
        json: String,
        urlPolicy: UpdateUrlPolicy = UpdateUrlPolicy.DEFAULT,
    ): ReleaseInfo? {
        val root = runCatching { MiniJsonReader(json).parseValue() }.getOrNull() as? Map<*, *> ?: return null
        if (root["draft"] == true) return null
        val tag = (root["tag_name"] as? String)?.trim().takeUnless { it.isNullOrEmpty() }
            ?: (root["name"] as? String)?.trim().takeUnless { it.isNullOrEmpty() }
            ?: return null
        val version = versionFromTag(tag) ?: return null
        val code = (root["versionCode"] ?: root["version_code"])?.toString()?.toLongOrNull()?.takeIf { it > 0 }
            ?: buildFromTag(tag)
        val releaseUrl = (root["html_url"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: "https://github.com/JiuShuIn/MiniWindow/releases/tag/$tag"
        val assets = root["assets"] as? List<*> ?: emptyList<Any?>()
        var apkUrl = ""
        var apkSize = -1L
        for (rawAsset in assets) {
            val asset = rawAsset as? Map<*, *> ?: continue
            val name = (asset["name"] as? String)?.trim().orEmpty()
            val url = (asset["browser_download_url"] as? String)?.trim().orEmpty()
            if (name.lowercase().endsWith(".apk") && urlPolicy.isAllowedApkUrl(url)) {
                apkUrl = url
                apkSize = (asset["size"] as? Number)?.toLong()?.takeIf { it > 0L } ?: -1L
                break
            }
        }
        return ReleaseInfo(
            tag = tag,
            version = version,
            apkUrl = apkUrl,
            releaseUrl = releaseUrl,
            apkSizeBytes = apkSize,
            versionCode = code,
        )
    }

    private fun extractAttr(attrs: String, name: String): String? {
        for (match in attrRegex.findAll(attrs)) {
            if (match.groupValues[1].equals(name, ignoreCase = true)) {
                return match.groups[2]?.value ?: match.groups[3]?.value
            }
        }
        return null
    }

    private fun unescapeHtml(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
}

/** Minimal pure-Kotlin RFC-8259 JSON parser so JVM unit tests need no org.json dependency. */
internal class MiniJsonReader(private val text: String) {
    private var index = 0

    fun parseValue(): Any? {
        val value = readValue(0)
        skipWhitespace()
        require(index == text.length) { "Unexpected data after JSON" }
        return value
    }

    private fun readValue(depth: Int): Any? {
        require(depth <= 64) { "JSON is too deeply nested" }
        skipWhitespace()
        if (index >= text.length) error("Unexpected end of JSON")
        return when (text[index]) {
            '{' -> parseObject(depth)
            '[' -> parseArray(depth)
            '"' -> parseString()
            't' -> parseLiteral("true", true)
            'f' -> parseLiteral("false", false)
            'n' -> parseLiteral("null", null)
            else -> parseNumber()
        }
    }

    private fun parseObject(depth: Int): Map<String, Any?> {
        index++ // '{'
        val map = linkedMapOf<String, Any?>()
        skipWhitespace()
        if (index < text.length && text[index] == '}') {
            index++
            return map
        }
        while (true) {
            skipWhitespace()
            if (index >= text.length || text[index] != '"') error("Expected object key")
            val key = parseString()
            skipWhitespace()
            if (index >= text.length || text[index] != ':') error("Expected ':'")
            index++
            map[key] = readValue(depth + 1)
            skipWhitespace()
            if (index >= text.length) error("Unterminated object")
            when (text[index]) {
                ',' -> index++
                '}' -> {
                    index++
                    return map
                }
                else -> error("Expected ',' or '}'")
            }
        }
    }

    private fun parseArray(depth: Int): List<Any?> {
        index++ // '['
        val list = mutableListOf<Any?>()
        skipWhitespace()
        if (index < text.length && text[index] == ']') {
            index++
            return list
        }
        while (true) {
            list.add(readValue(depth + 1))
            skipWhitespace()
            if (index >= text.length) error("Unterminated array")
            when (text[index]) {
                ',' -> index++
                ']' -> {
                    index++
                    return list
                }
                else -> error("Expected ',' or ']'")
            }
        }
    }

    private fun parseString(): String {
        index++ // '"'
        val out = StringBuilder()
        while (index < text.length) {
            val ch = text[index++]
            if (ch == '"') return out.toString()
            if (ch == '\\') {
                if (index >= text.length) error("Unterminated escape")
                val esc = text[index++]
                when (esc) {
                    '"', '\\', '/' -> out.append(esc)
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000C')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    'u' -> {
                        if (index + 4 > text.length) error("Invalid unicode escape")
                        var code = 0
                        repeat(4) {
                            code = code * 16 + (text[index++].digitToIntOrNull(16) ?: error("Invalid unicode escape"))
                        }
                        out.append(code.toChar())
                    }
                    else -> error("Unknown escape: \\$esc")
                }
            } else {
                require(ch >= ' ') { "Unescaped control character" }
                out.append(ch)
            }
        }
        error("Unterminated string")
    }

    private fun parseLiteral(literal: String, value: Any?): Any? {
        if (!text.startsWith(literal, index)) error("Invalid literal")
        index += literal.length
        return value
    }

    private fun parseNumber(): Number {
        val start = index
        if (text[index] == '-') index++
        if (text.getOrNull(index) == '0') index++ else readDigits()
        var isFloat = false
        if (index < text.length && text[index] == '.') {
            isFloat = true
            index++
            readDigits()
        }
        if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
            isFloat = true
            index++
            if (index < text.length && (text[index] == '+' || text[index] == '-')) index++
            readDigits()
        }
        val token = text.substring(start, index)
        return if (isFloat) token.toDouble().also { require(it.isFinite()) } else token.toLong()
    }

    private fun readDigits() {
        val start = index
        while (index < text.length && text[index] in '0'..'9') index++
        require(index > start) { "Expected digits" }
    }

    private fun skipWhitespace() {
        while (index < text.length && (text[index] == ' ' || text[index] == '\n' || text[index] == '\r' || text[index] == '\t')) {
            index++
        }
    }
}
