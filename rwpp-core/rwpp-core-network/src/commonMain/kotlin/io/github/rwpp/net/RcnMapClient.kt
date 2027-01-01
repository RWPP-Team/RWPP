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
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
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
)

/** A server error, including anonymous-access restrictions and query/download quotas. */
class RcnMapApiException(
    val statusCode: Int,
    message: String,
    val retryAfterSeconds: Long? = null,
) : IOException(message)

/** Public mapLists.php API. Anonymous access deliberately omits Authorization and cookies. */
object RcnMapClient {
    const val BASE_URL = "https://maps.rw.nebulapause.com"
    const val LIST_API_URL = "$BASE_URL/api/mapLists.php"
    const val PAGE_SIZE = 12
    const val USER_AGENT = "RWPP-MapBrowser/1.0"

    private val preferIpv4Dns = Dns { hostname -> preferIpv4Addresses(Dns.SYSTEM.lookup(hostname)) }

    // Query and download signatures must use the same address family and User-Agent.
    fun preferIpv4Addresses(addresses: List<InetAddress>): List<InetAddress> =
        addresses.filterIsInstance<Inet4Address>().ifEmpty { addresses }

    fun configuredClient(baseClient: OkHttpClient): OkHttpClient =
        baseClient.newBuilder()
            .dns(preferIpv4Dns)
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .addNetworkInterceptor { chain ->
                chain.proceed(chain.request().newBuilder()
                    .removeHeader("Authorization")
                    .header("User-Agent", USER_AGENT)
                    .build())
            }
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            // A successful GET consumes a signed download URL; do not replay it automatically.
            .retryOnConnectionFailure(false)
            .build()

    fun buildQueryUrl(
        baseUrl: String = LIST_API_URL,
        page: Int,
        nameKey: String = "",
        mapType: String = "",
        playerCount: String = "",
    ): String = buildString {
        append(baseUrl).append("?type=search&page=").append(page.coerceIn(1, 100000))
        append("&pageSize=").append(PAGE_SIZE)
        nameKey.trim().take(80).takeIf(String::isNotEmpty)?.let { append("&nameKey=").append(encodeQuery(it)) }
        mapType.trim().take(64).takeIf(String::isNotEmpty)?.let { append("&mapType=").append(encodeQuery(it)) }
        playerCount.trim().takeIf(String::isNotEmpty)?.let {
            if (it == "other") append("&playerGroup=other") else append("&playerCount=").append(encodeQuery(it))
        }
    }

    fun buildGetUrl(id: Int): String {
        require(id > 0) { "Invalid map ID" }
        return "$LIST_API_URL?type=get&id=$id"
    }

    suspend fun load(
        baseClient: OkHttpClient,
        page: Int,
        nameKey: String = "",
        mapType: String = "",
        playerCount: String = "",
    ): RcnMapPage = withContext(Dispatchers.IO) {
        val body = executeRequest(configuredClient(baseClient), buildQueryUrl(LIST_API_URL, page, nameKey, mapType, playerCount))
        parsePage(body, page)
    }

    /** List URLs expire after 120 seconds and are single-use. Always obtain a fresh URL on click. */
    suspend fun resolveDownloadUrl(baseClient: OkHttpClient, item: RcnMapItem): String = withContext(Dispatchers.IO) {
        val body = executeRequest(configuredClient(baseClient), buildGetUrl(item.id))
        downloadUrl(body)
    }

    fun parseJson(body: String, requestedPage: Int = 1): RcnMapPage = parsePage(parseResponse(body), requestedPage)

    fun parseDownloadUrl(body: String): String = downloadUrl(parseResponse(body))

    private fun downloadUrl(root: JsonObject): String {
        val data = root.optObject("data") ?: throw IOException("Map API returned no map record")
        if (!data.optBoolean("has_download") || data.pick("infringement_redirect_url").isNotEmpty()) {
            throw RcnMapApiException(404, "Map download is unavailable")
        }
        val url = data.pick("download_url").toHttpUrlOrNull()
        if (url == null || !url.isHttps || url.host != "downloads.rw.nebulapause.com" ||
            url.encodedPath != "/download.php" || url.queryParameter("token").isNullOrBlank()) {
            throw IOException("Map API returned an invalid download URL")
        }
        return url.toString()
    }

    private fun parsePage(root: JsonObject, requestedPage: Int): RcnMapPage {
        if (root.optInt("code", 200) == 204) return RcnMapPage(page = requestedPage)
        val data = root.optObject("data") ?: throw IOException("Map API returned no page data")
        val records = arrayOf(data) ?: throw IOException("Map API returned no map records")
        val items = records.filter(JsonValue::isObject).map { fromJsonItem(it.asObject()) }
        val total = data.optInt("visible_total", data.optInt("total", items.size))
        val page = data.optInt("current", data.optInt("page", requestedPage)).coerceAtLeast(1)
        val size = data.optInt("size", PAGE_SIZE).coerceAtLeast(1)
        val hasMore = when {
            data.get("has_more") != null -> data.optBoolean("has_more")
            data.get("hasMore") != null -> data.optBoolean("hasMore")
            else -> (page - 1L) * size + data.optInt("count", items.size) < total
        }
        return RcnMapPage(items, total, page, hasMore && items.isNotEmpty())
    }

    private fun parseResponse(body: String, httpStatus: Int = 200, retryAfter: Long? = null): JsonObject {
        val root = runCatching { Json.parse(body).asObject() }.getOrNull()
        val code = root?.optInt("code", httpStatus) ?: httpStatus
        if (httpStatus !in 200..299 || code !in listOf(200, 204)) {
            val message = listOfNotNull(root?.pick("message"), root?.pick("msg"), root?.pick("message_api"))
                .filter(String::isNotBlank).distinct().joinToString(": ").ifBlank { "HTTP $httpStatus" }
            throw RcnMapApiException(if (httpStatus !in 200..299) httpStatus else code, message, retryAfter)
        }
        return root ?: throw IOException("Map API returned invalid JSON")
    }

    private suspend fun executeRequest(client: OkHttpClient, url: String): JsonObject {
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .header("User-Agent", USER_AGENT).get().build()
        val call = client.newCall(request)
        return coroutineScope {
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { response ->
                    parseResponse(response.body.string(), response.code, response.header("Retry-After")?.toLongOrNull())
                }
            } catch (failure: IOException) {
                ensureActive()
                throw failure
            } finally {
                cancellation.cancel()
            }
        }
    }

    private fun fromJsonItem(obj: JsonObject): RcnMapItem {
        val id = obj.optInt("id", 0).let { if (it == 0) obj.optInt("map_id", 0) else it }
        val sha = obj.pick("sha512")
            .ifEmpty { obj.pick("sha") }
            .ifEmpty { obj.pick("download_sha512") }
        val rawName = obj.pick("filename")
            .ifEmpty { obj.pick("name") }
            .ifEmpty { obj.pick("map_name") }
            .ifEmpty { obj.optObject("map_metadata")?.pick("filename").orEmpty() }
            .ifEmpty { obj.pick("version_group_title") }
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
        val canDownload = id > 0 && obj.pick("infringement_redirect_url").isEmpty() &&
            if (obj.get("has_download") != null) obj.optBoolean("has_download") else direct.isNotEmpty()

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

    private fun encodeQuery(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun appendGap(sb: StringBuilder) { if (sb.isNotEmpty()) sb.append("  ") }
}
