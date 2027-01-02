package io.github.rwpp.net

import java.io.IOException
import java.net.InetSocketAddress
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RcnMapClientTest {
    private val sampleSha = "a".repeat(128)
    private val signedUrl = "https://downloads.rw.nebulapause.com/download.php?token=fresh"

    @Test
    fun buildsDocumentedSearchAndGetUrls() {
        assertEquals(
            "https://maps.rw.nebulapause.com/api/mapLists.php?type=search&page=2&pageSize=12&nameKey=%E6%B2%99%E6%BC%A0&mapType=pvp&playerCount=4",
            RcnMapClient.buildQueryUrl(page = 2, nameKey = " 沙漠 ", mapType = "pvp", playerCount = "4"),
        )
        assertEquals(
            "https://maps.rw.nebulapause.com/api/mapLists.php?type=search&page=1&pageSize=12&playerGroup=other",
            RcnMapClient.buildQueryUrl(page = 0, playerCount = "other"),
        )
        assertEquals("${RcnMapClient.LIST_API_URL}?type=get&id=123", RcnMapClient.buildGetUrl(123))
        assertFailsWith<IllegalArgumentException> { RcnMapClient.buildGetUrl(0) }
    }

    @Test
    fun parsesPublicApiPaginationAndDownloadAvailability() {
        val page = RcnMapClient.parseJson(
            """{"code":200,"data":{"current":2,"size":12,"count":2,"total":99,"visible_total":26,"has_more":false,"records":[
                {"id":101,"sha512":"$sampleSha","map_metadata":{"filename":"加载速度慢5.TMX"},"author_username":"Commander","map_type":"pve","player_count":4,"download_count":321,"has_download":true},
                {"id":102,"filename":"Blocked","has_download":false,"download_url":"$signedUrl","infringement_redirect_url":"https://example.com/report"}
            ]}}""",
        )
        assertEquals(26, page.total)
        assertEquals(2, page.page)
        assertFalse(page.hasMore)
        assertEquals(2, page.items.size)
        assertEquals("加载速度慢5", page.items[0].name)
        assertEquals("Blocked", page.items[1].name)
        assertEquals("作者: Commander", page.items[0].author)
        assertEquals(listOf("生存", "4P"), page.items[0].tags)
        assertEquals(321, page.items[0].downloadCount)
        assertTrue(page.items[0].canDownload)
        assertFalse(page.items[1].canDownload)
    }

    @Test
    fun respectsVisibleCountAndBusinessNoContent() {
        val page = RcnMapClient.parseJson("""{"code":200,"data":{"current":1,"size":1,"count":1,"total":99,"visible_total":1,"records":[{"id":1,"filename":"Only map"}]}}""")
        assertFalse(page.hasMore)
        assertEquals(1, page.total)
        assertTrue(RcnMapClient.parseJson("""{"code":204,"msg":"No results"}""").items.isEmpty())
    }

    @Test
    fun reportsAnonymousAccessFailuresInsteadOfParsingWebPages() {
        val failure = assertFailsWith<RcnMapApiException> {
            RcnMapClient.parseJson("""{"code":401,"message":"认证失败","message_api":"缺少认证令牌"}""")
        }
        assertEquals(401, failure.statusCode)
        assertTrue(failure.message.orEmpty().contains("缺少认证令牌"))
        assertFailsWith<IOException> { RcnMapClient.parseJson("<html>not JSON</html>") }
        assertFailsWith<RcnMapApiException> { RcnMapClient.parseJson("""{"code":429,"msg":"Limited"}""") }
    }

    @Test
    fun validatesSignedDownloadResponseAndRespectsBlockedRecords() {
        assertEquals(signedUrl, RcnMapClient.parseDownloadUrl("""{"code":200,"data":{"has_download":true,"download_url":"$signedUrl"}}"""))
        assertFailsWith<RcnMapApiException> { RcnMapClient.parseDownloadUrl("""{"code":404,"msg":"Not found"}""") }
        assertFailsWith<RcnMapApiException> { RcnMapClient.parseDownloadUrl("""{"code":200,"data":{"has_download":false,"download_url":"$signedUrl"}}""") }
        assertFailsWith<IOException> { RcnMapClient.parseDownloadUrl("""{"code":200,"data":{"has_download":true,"download_url":"http://example.com/map.tmx"}}""") }
    }

    @Test
    fun obtainsFreshDownloadSignatureForEveryClick() = runBlocking {
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.query.orEmpty()
            assertEquals(null, request.header("Authorization"))
            assertEquals(RcnMapClient.USER_AGENT, request.header("User-Agent"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"code":200,"data":{"has_download":true,"download_url":"$signedUrl"}}""".toResponseBody()).build()
        }.build()
        val item = RcnMapItem(123, sampleSha, "Map", directDownloadUrl = "https://example.com/expired")
        repeat(2) { assertEquals(signedUrl, RcnMapClient.resolveDownloadUrl(client, item)) }
        assertEquals(listOf("type=get&id=123", "type=get&id=123"), requests)
    }

    @Test
    fun omitsAuthorizationOnTheWireAndPreservesRateLimitDiagnostics() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var authorization: String? = "not checked"
        var userAgent: String? = null
        server.createContext("/") { exchange ->
            authorization = exchange.requestHeaders.getFirst("Authorization")
            userAgent = exchange.requestHeaders.getFirst("User-Agent")
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.start()
        try {
            val client = RcnMapClient.configuredClient(OkHttpClient())
            assertFalse(client.retryOnConnectionFailure)
            client.newCall(Request.Builder().url("http://127.0.0.1:${server.address.port}/")
                .header("Authorization", "Bearer sample").build()).execute().use { assertEquals(204, it.code) }
            assertEquals(null, authorization)
            assertEquals(RcnMapClient.USER_AGENT, userAgent)
        } finally { server.stop(0) }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(429).message("Limited")
                .header("Retry-After", "120").body("""{"code":429,"msg":"Daily quota reached"}""".toResponseBody()).build()
        }.build()
        val failure = assertFailsWith<RcnMapApiException> { RcnMapClient.load(client, 1) }
        assertEquals(429, failure.statusCode)
        assertEquals(120L, failure.retryAfterSeconds)
    }

    @Test
    fun prefersIpv4AddressesAndFallsBackToIpv6Only() {
        val ipv6 = java.net.InetAddress.getByName("2606:4700:3030::6815:1001")
        val ipv4 = java.net.InetAddress.getByName("104.21.16.1")
        assertEquals(listOf(ipv4), RcnMapClient.preferIpv4Addresses(listOf(ipv6, ipv4)))
        assertEquals(listOf(ipv6), RcnMapClient.preferIpv4Addresses(listOf(ipv6)))
    }

    @Test
    fun sanitizesMapFileNamesAndContentDisposition() {
        assertEquals("地图 1.tmx", bbsResourceFileName("地图 1.TMX", "unused", "tmx"))
        assertEquals("_out_safe.tmx", bbsResourceFileName("download.php", "../out/safe.tmx", "tmx"))
        assertEquals("resource.tmx", bbsResourceFileName("download.php", " ... ", "tmx"))
        assertEquals(
            "测试地图.tmx",
            parseContentDispositionFilename("attachment; filename=\"fallback.tmx\"; filename*=UTF-8''%E6%B5%8B%E8%AF%95%E5%9C%B0%E5%9B%BE.tmx"),
        )
        assertEquals(
            "desert.tmx",
            parseContentDispositionFilename("attachment; filename=\"desert.tmx\""),
        )
    }
}
