/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("BlockingMethodInNonBlockingContext")

package io.github.rwpp.net

import com.eclipsesource.json.Json
import com.eclipsesource.json.JsonArray
import com.eclipsesource.json.JsonObject
import com.eclipsesource.json.JsonValue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class RcnMapItem(
    val id: Int,
    val sha512: String,
    val name: String,
    val thumbnailUrl: String = "",
    val imageUrl: String = "",
    val directDownloadUrl: String = "",
    val author: String = "",
    val tags: List<String> = emptyList(),
    val meta: String = "",
    val downloadCount: Int? = null,
    val canDownload: Boolean = false,
) {
    val stableKey: String
        get() = when {
            id > 0 -> "id:$id"
            sha512.isNotEmpty() -> "sha:$sha512"
            else -> "name:$name"
        }
}

data class RcnMapPage(
    val items: List<RcnMapItem> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
    val hasMore: Boolean = false,
    val guardToken: String = "",
    val error: String = "",
)

/**
 * Client for the RCN Map library (`https://maps.rw.nebulapause.com/`).
 * Follows the JSON-first (`api/mapLists.php`) with HTML fallback (`index.php`)
 * and guarded download-link (`api/map-download-link-api.php`) flow.
 */
object RcnMapClient {
    const val BASE_URL = "https://maps.rw.nebulapause.com"
    const val LIST_API_URL = "$BASE_URL/api/mapLists.php"
    const val INDEX_URL = "$BASE_URL/index.php"
    const val DOWNLOAD_LINK_API_URL = "$BASE_URL/api/map-download-link-api.php"
    const val PAGE_SIZE = 12
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    const val ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9"

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val DIGITS_REGEX = Regex("""\d+""")

    private val sessionCookieJar = InMemoryCookieJar()
    private val preferIpv4Dns = Dns { hostname ->
        preferIpv4Addresses(Dns.SYSTEM.lookup(hostname))
    }

    @Volatile
    private var lastGuardToken: String = ""

    /**
     * `maps.rw.nebulapause.com` binds download tokens to client IP. On dual-stack hosts where
     * `maps.*` and `downloads.*` pick different address families or IPv6 exits, `download.php`
     * rejects the token with HTTP 403. Preferring IPv4 keeps both hosts on the same egress IP.
     */
    fun preferIpv4Addresses(addresses: List<InetAddress>): List<InetAddress> {
        val ipv4 = addresses.filterIsInstance<Inet4Address>()
        return ipv4.ifEmpty { addresses }
    }

    fun configuredClient(baseClient: OkHttpClient): OkHttpClient =
        baseClient.newBuilder()
            .dns(preferIpv4Dns)
            .cookieJar(sessionCookieJar)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()

    fun buildQueryUrl(
        baseUrl: String,
        page: Int,
        nameKey: String = "",
        mapType: String = "",
        playerCount: String = "",
    ): String {
        val sb = StringBuilder()
        sb.append(baseUrl)
        sb.append("?page=").append(page.coerceAtLeast(1))
        sb.append("&pageSize=").append(PAGE_SIZE)
        val trimmedKey = nameKey.trim()
        if (trimmedKey.isNotEmpty()) {
            sb.append("&nameKey=").append(encodeQuery(trimmedKey))
        }
        val trimmedType = mapType.trim()
        if (trimmedType.isNotEmpty()) {
            sb.append("&mapType=").append(encodeQuery(trimmedType))
        }
        val trimmedPlayers = playerCount.trim()
        if (trimmedPlayers.isNotEmpty()) {
            if (trimmedPlayers == "other") {
                sb.append("&playerGroup=other")
            } else {
                sb.append("&playerCount=").append(encodeQuery(trimmedPlayers))
            }
        }
        return sb.toString()
    }

    suspend fun load(
        baseClient: OkHttpClient,
        page: Int,
        nameKey: String = "",
        mapType: String = "",
        playerCount: String = "",
    ): RcnMapPage = withContext(Dispatchers.IO) {
        val httpClient = configuredClient(baseClient)
        val apiBody = executeRequest(
            httpClient,
            buildRequest(
                url = buildQueryUrl(LIST_API_URL, page, nameKey, mapType, playerCount),
                accept = "application/json",
            ),
        )
        val fromJson = parseJson(apiBody, requestedPage = page)
        if (fromJson != null) {
            return@withContext fromJson.copy(page = if (fromJson.page > 0) fromJson.page else page)
        }

        val htmlBody = executeRequest(
            httpClient,
            buildRequest(
                url = buildQueryUrl(INDEX_URL, page, nameKey, mapType, playerCount),
                accept = "text/html",
            ),
        )
        val parsed = parseHtml(htmlBody, requestedPage = page)
        if (parsed.guardToken.isNotEmpty()) {
            lastGuardToken = parsed.guardToken
        }
        parsed.copy(page = if (parsed.page > 0) parsed.page else page)
    }

    suspend fun resolveDownloadUrl(
        baseClient: OkHttpClient,
        item: RcnMapItem,
        guardToken: String = "",
    ): String {
        if (item.directDownloadUrl.startsWith("http://", ignoreCase = true) ||
            item.directDownloadUrl.startsWith("https://", ignoreCase = true)
        ) {
            return item.directDownloadUrl
        }
        if (item.id <= 0 || item.sha512.length != 128) {
            throw IOException("Invalid map download metadata")
        }
        return withContext(Dispatchers.IO) {
            val httpClient = configuredClient(baseClient)
            var token = guardToken.ifBlank { lastGuardToken }
            if (token.isBlank()) {
                token = refreshGuardToken(httpClient)
            }
            val firstAttempt = requestDownloadLink(httpClient, token, item.id, item.sha512)
            if (firstAttempt.downloadUrl != null) {
                return@withContext firstAttempt.downloadUrl
            }
            if (firstAttempt.invalidGuard) {
                val refreshed = refreshGuardToken(httpClient)
                if (refreshed.isNotBlank() && refreshed != token) {
                    val retryAttempt = requestDownloadLink(httpClient, refreshed, item.id, item.sha512)
                    if (retryAttempt.downloadUrl != null) {
                        return@withContext retryAttempt.downloadUrl
                    }
                    throw IOException(retryAttempt.errorMessage.ifBlank { "下载失败" })
                }
            }
            throw IOException(firstAttempt.errorMessage.ifBlank { "下载失败" })
        }
    }

    private suspend fun refreshGuardToken(httpClient: OkHttpClient): String {
        val html = executeRequest(
            httpClient,
            buildRequest(
                url = "$INDEX_URL?page=1&pageSize=1",
                accept = "text/html",
            ),
        )
        val fresh = attr(html, "data-request-guard")
        if (fresh.isNotEmpty()) {
            lastGuardToken = fresh
        }
        return fresh
    }

    data class DownloadLinkResponse(
        val downloadUrl: String? = null,
        val errorMessage: String = "",
        val invalidGuard: Boolean = false,
    )

    private suspend fun requestDownloadLink(
        httpClient: OkHttpClient,
        guardToken: String,
        id: Int,
        sha512: String,
    ): DownloadLinkResponse {
        val payload = Json.`object`()
            .add("guardToken", guardToken)
            .add("id", id)
            .add("sha512", sha512)
            .toString()

        val request = buildRequest(
            url = DOWNLOAD_LINK_API_URL,
            accept = "application/json",
            postJsonBody = payload,
        )
        val responseBody = executeRequest(httpClient, request)
        return parseDownloadLinkResponse(responseBody)
    }

    fun parseDownloadLinkResponse(body: String): DownloadLinkResponse {
        val root = runCatching { Json.parse(body) }.getOrNull()?.takeIf(JsonValue::isObject)?.asObject()
            ?: return DownloadLinkResponse(errorMessage = "接口响应无效")
        val code = root.optInt("code", 0)
        val data = root.optObject("data")
        if (code != 200) {
            val reason = data?.pick("reason").orEmpty()
            val message = root.pick("message").ifEmpty { root.pick("msg") }.ifEmpty { "下载失败" }
            val invalidGuard = reason == "invalid_page_guard" || code == 403
            return DownloadLinkResponse(errorMessage = message, invalidGuard = invalidGuard)
        }
        val downloadUrl = data?.pick("download_url").orEmpty()
        if (downloadUrl.isEmpty()) {
            return DownloadLinkResponse(errorMessage = "接口未返回下载链接")
        }
        return DownloadLinkResponse(downloadUrl = downloadUrl)
    }

    fun parseJson(body: String?, requestedPage: Int = 1): RcnMapPage? {
        if (body == null) return null
        val trimmed = body.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching {
            val root = Json.parse(trimmed).asObject()
            if (root.get("code") != null && root.optInt("code", 0) != 200) {
                return null
            }
            val data = root.optObject("data") ?: root
            val array = arrayOf(data) ?: return null
            val items = buildList {
                for (entry in array) {
                    if (entry.isObject) {
                        add(fromJsonItem(entry.asObject()))
                    }
                }
            }
            val total = data.optInt("total", items.size)
            val parsedPage = data.optInt("page", data.optInt("current", requestedPage))
            val effectivePage = if (parsedPage > 0) parsedPage else requestedPage
            val hasMore = when {
                data.get("has_more") != null -> data.optBoolean("has_more")
                data.get("hasMore") != null -> data.optBoolean("hasMore")
                total > 0 -> effectivePage * PAGE_SIZE < total && items.isNotEmpty()
                else -> items.size >= PAGE_SIZE
            }
            RcnMapPage(
                items = items,
                total = total,
                page = effectivePage,
                hasMore = hasMore,
            )
        }.getOrNull()
    }

    fun parseHtml(html: String?, requestedPage: Int = 1): RcnMapPage {
        if (html == null) {
            return RcnMapPage(page = requestedPage, error = "读取失败")
        }
        val guard = attr(html, "data-request-guard")
        val total = parseInt(attr(html, "data-total"))
        val parsedPage = parseInt(attr(html, "data-current"))
        val effectivePage = if (parsedPage > 0) parsedPage else requestedPage
        val hasMore = attr(html, "data-has-more") == "1"
        if (html.contains("访问暂时受限") && guard.isEmpty()) {
            return RcnMapPage(
                total = total,
                page = effectivePage,
                hasMore = false,
                guardToken = guard,
                error = "地图库暂时拒绝访问，请稍后再试",
            )
        }
        val items = mutableListOf<RcnMapItem>()
        val marker = "data-map-id=\""
        var cursor = 0
        while (true) {
            val start = html.indexOf(marker, cursor)
            if (start < 0) break
            val end = html.indexOf("</article>", start)
            if (end < 0) break
            items.add(parseHtmlCard(html.substring(start, end)))
            cursor = end + "</article>".length
        }
        return RcnMapPage(
            items = items,
            total = total,
            page = effectivePage,
            hasMore = hasMore && items.isNotEmpty(),
            guardToken = guard,
        )
    }

    private fun fromJsonItem(obj: JsonObject): RcnMapItem {
        val id = obj.optInt("id", 0).let { if (it == 0) obj.optInt("map_id", 0) else it }
        val sha = obj.pick("sha512")
            .ifEmpty { obj.pick("sha") }
            .ifEmpty { obj.pick("download_sha512") }
        val rawName = obj.pick("filename")
            .ifEmpty { obj.pick("name") }
            .ifEmpty { obj.pick("map_name") }
        val name = when {
            rawName.isEmpty() -> "未命名地图"
            rawName.endsWith(".tmx", ignoreCase = true) -> rawName.dropLast(4)
            else -> rawName
        }
        val thumb = obj.pick("thumbnail_url")
            .ifEmpty { obj.pick("thumbnail") }
            .ifEmpty { obj.pick("image_url") }
        val image = obj.pick("image_url").ifEmpty { thumb }
        val direct = obj.pick("download_url").ifEmpty { obj.pick("tmx_url") }
        val authorRaw = obj.pick("author_username").ifEmpty { obj.pick("author") }
        val author = if (authorRaw.isNotEmpty()) "作者: $authorRaw" else ""

        val mapTypeRaw = obj.pick("map_type")
        val mapTypeLabel = when (mapTypeRaw.lowercase()) {
            "pve" -> "生存"
            "pvp" -> "PVP"
            else -> mapTypeRaw
        }
        val playerCount = obj.optInt("player_count", 0)
        val downloadCount = obj.optInt("download_count", 0).takeIf { it > 0 }

        val tags = buildList {
            if (mapTypeLabel.isNotEmpty()) add(mapTypeLabel)
            if (playerCount > 0) add("${playerCount}P")
        }
        val meta = buildString {
            if (author.isNotEmpty()) append(author)
            for (tag in tags) {
                appendGap(this)
                append(tag)
            }
            if (downloadCount != null) {
                appendGap(this)
                append("下载 ")
                append(downloadCount)
            }
        }
        val canDownloadByField = if (obj.get("has_download") != null) {
            obj.optBoolean("has_download")
        } else {
            sha.length == 128
        }
        val canDownload = canDownloadByField ||
            direct.startsWith("http://", ignoreCase = true) ||
            direct.startsWith("https://", ignoreCase = true)

        return RcnMapItem(
            id = id,
            sha512 = sha,
            name = name,
            thumbnailUrl = thumb,
            imageUrl = image,
            directDownloadUrl = direct,
            author = author,
            tags = tags,
            meta = meta,
            downloadCount = downloadCount,
            canDownload = canDownload,
        )
    }

    private fun parseHtmlCard(card: String): RcnMapItem {
        val id = parseInt(attr(card, "data-map-id")).let {
            if (it > 0) it else parseInt(attr(card, "data-download-map-id"))
        }
        val sha = attr(card, "data-download-sha512").ifEmpty { attr(card, "data-map-sha512") }
        val thumb = attr(card, "data-thumbnail-url").ifEmpty { attr(card, "data-image-url") }
        val image = attr(card, "data-image-url").ifEmpty { thumb }
        val name = between(card, "map-name\">", "</h3>").ifEmpty { "未命名地图" }
        val author = between(card, "map-author\">", "</p>")
        val downloadText = between(card, "map-download-count\">", "</span>")
        val downloadCount = DIGITS_REGEX.find(downloadText)?.value?.toIntOrNull()
        val tags = parseHtmlTags(card)
        val meta = buildString {
            if (author.isNotEmpty()) append(author)
            for (tag in tags) {
                appendGap(this)
                append(tag)
            }
        }
        val canDownload = card.contains("download-button") && id > 0 && sha.length == 128
        return RcnMapItem(
            id = id,
            sha512 = sha,
            name = name,
            thumbnailUrl = thumb,
            imageUrl = image,
            author = author,
            tags = tags,
            meta = meta,
            downloadCount = downloadCount,
            canDownload = canDownload,
        )
    }

    private fun parseHtmlTags(card: String): List<String> {
        val result = mutableListOf<String>()
        var cursor = 0
        while (true) {
            val tagIndex = card.indexOf("map-tag", cursor)
            if (tagIndex < 0) break
            // Skip container element `<div class="map-tags">`
            val afterMarker = tagIndex + "map-tag".length
            if (afterMarker < card.length && card[afterMarker] == 's') {
                cursor = afterMarker
                continue
            }
            val openEnd = card.indexOf('>', tagIndex)
            if (openEnd < 0) break
            val closeStart = card.indexOf('<', openEnd + 1)
            if (closeStart < 0) break
            val text = unescapeHtml(card.substring(openEnd + 1, closeStart)).trim()
            if (text.isNotEmpty()) {
                result.add(text)
            }
            cursor = closeStart + 1
        }
        return result
    }

    private fun buildRequest(
        url: String,
        accept: String,
        postJsonBody: String? = null,
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", accept)
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .header("Referer", INDEX_URL)
        if (postJsonBody != null) {
            builder
                .header("X-Requested-With", "XMLHttpRequest")
                .post(postJsonBody.toRequestBody(JSON_MEDIA_TYPE))
        } else {
            builder.get()
        }
        return builder.build()
    }

    private suspend fun executeRequest(httpClient: OkHttpClient, request: Request): String {
        val call = httpClient.newCall(request)
        return coroutineScope {
            val cancelCall = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                call.execute().use { response ->
                    response.body.string()
                }
            } catch (failure: IOException) {
                ensureActive()
                throw failure
            } finally {
                cancelCall.cancel()
            }
        }
    }

    private fun arrayOf(obj: JsonObject): JsonArray? =
        sequenceOf("records", "maps", "list", "items")
            .mapNotNull { key -> obj.get(key)?.takeIf(JsonValue::isArray)?.asArray() }
            .firstOrNull()

    private fun JsonObject.optObject(key: String): JsonObject? =
        get(key)?.takeIf(JsonValue::isObject)?.asObject()

    private fun JsonObject.optInt(key: String, default: Int): Int {
        val value = get(key) ?: return default
        return when {
            value.isNumber -> runCatching { value.asInt() }.getOrDefault(default)
            value.isString -> value.asString().trim().toIntOrNull() ?: default
            else -> default
        }
    }

    private fun JsonObject.optBoolean(key: String): Boolean {
        val value = get(key) ?: return false
        return when {
            value.isBoolean -> value.asBoolean()
            value.isNumber -> runCatching { value.asInt() != 0 }.getOrDefault(false)
            value.isString -> {
                val text = value.asString().trim()
                text.equals("true", ignoreCase = true) || text == "1"
            }
            else -> false
        }
    }

    private fun JsonObject.pick(key: String): String {
        val value = get(key) ?: return ""
        if (value.isNull) return ""
        val text = if (value.isString) value.asString() else value.toString()
        val trimmed = text.trim()
        return if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) "" else trimmed
    }

    internal fun attr(source: String, name: String): String {
        val prefix = "$name=\""
        val start = source.indexOf(prefix)
        if (start < 0) return ""
        val valueStart = start + prefix.length
        val end = source.indexOf('"', valueStart)
        if (end < 0) return ""
        return unescapeHtml(source.substring(valueStart, end))
    }

    internal fun between(source: String, prefix: String, suffix: String): String {
        val start = source.indexOf(prefix)
        if (start < 0) return ""
        val contentStart = start + prefix.length
        val end = source.indexOf(suffix, contentStart)
        if (end < 0) return ""
        return unescapeHtml(source.substring(contentStart, end)).trim()
    }

    internal fun unescapeHtml(value: String): String =
        value
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")

    private fun parseInt(value: String): Int = value.trim().toIntOrNull() ?: 0

    private fun encodeQuery(value: String): String =
        runCatching { URLEncoder.encode(value, "UTF-8") }.getOrDefault(value)

    private fun appendGap(sb: StringBuilder) {
        if (sb.isNotEmpty()) sb.append("  ")
    }

    private class InMemoryCookieJar : CookieJar {
        private val cookies = LinkedHashMap<String, Cookie>()

        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val now = System.currentTimeMillis()
            for (cookie in cookies) {
                val key = "${cookie.domain}|${cookie.path}|${cookie.name}"
                if (cookie.expiresAt < now) {
                    this.cookies.remove(key)
                } else {
                    this.cookies[key] = cookie
                }
            }
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            val iterator = cookies.entries.iterator()
            val valid = mutableListOf<Cookie>()
            while (iterator.hasNext()) {
                val cookie = iterator.next().value
                if (cookie.expiresAt < now) {
                    iterator.remove()
                } else if (cookie.matches(url)) {
                    valid.add(cookie)
                }
            }
            return valid
        }
    }
}
