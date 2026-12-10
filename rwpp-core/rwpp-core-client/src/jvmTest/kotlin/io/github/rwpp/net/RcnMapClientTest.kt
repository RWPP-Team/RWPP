package io.github.rwpp.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RcnMapClientTest {
    private val sampleSha = "a".repeat(128)

    @Test
    fun buildsQueryUrlsWithFiltersAndPlayerGroup() {
        assertEquals(
            "https://maps.rw.nebulapause.com/index.php?page=2&pageSize=12&nameKey=%E6%B2%99%E6%BC%A0&mapType=pvp&playerCount=4",
            RcnMapClient.buildQueryUrl(
                baseUrl = RcnMapClient.INDEX_URL,
                page = 2,
                nameKey = " 沙漠 ",
                mapType = "pvp",
                playerCount = "4",
            ),
        )
        assertEquals(
            "https://maps.rw.nebulapause.com/api/mapLists.php?page=1&pageSize=12&playerGroup=other",
            RcnMapClient.buildQueryUrl(
                baseUrl = RcnMapClient.LIST_API_URL,
                page = 1,
                playerCount = "other",
            ),
        )
    }

    @Test
    fun parsesJsonListAndFallsBackOnNon200() {
        assertNull(RcnMapClient.parseJson("""{"code":401,"msg":"unauthorized"}"""))
        assertNull(RcnMapClient.parseJson("<html>not json</html>"))

        val page = assertNotNull(
            RcnMapClient.parseJson(
                """
                {
                  "code": 200,
                  "data": {
                    "total": 25,
                    "page": 1,
                    "records": [
                      {
                        "id": 101,
                        "sha512": "$sampleSha",
                        "filename": "Desert Clash.TMX",
                        "thumbnail_url": "https://images.nebulapause.com/thumb.png",
                        "author_username": "Commander",
                        "map_type": "pve",
                        "player_count": 4,
                        "download_count": 321
                      },
                      {
                        "map_id": 102,
                        "name": "Direct Map",
                        "download_url": "https://downloads.rw.nebulapause.com/direct.tmx",
                        "map_type": "pvp",
                        "has_download": false
                      }
                    ]
                  }
                }
                """.trimIndent(),
                requestedPage = 1,
            ),
        )

        assertEquals(25, page.total)
        assertEquals(1, page.page)
        assertTrue(page.hasMore)
        assertEquals(2, page.items.size)

        val first = page.items[0]
        assertEquals(101, first.id)
        assertEquals("Desert Clash", first.name)
        assertEquals("作者: Commander", first.author)
        assertEquals(listOf("生存", "4P"), first.tags)
        assertEquals(321, first.downloadCount)
        assertTrue(first.canDownload)

        val second = page.items[1]
        assertEquals(102, second.id)
        assertEquals("Direct Map", second.name)
        assertEquals("https://downloads.rw.nebulapause.com/direct.tmx", second.directDownloadUrl)
        assertTrue(second.canDownload)
    }

    @Test
    fun parsesHtmlCardsMetadataAndGuardToken() {
        val html = """
            <div data-request-guard="guard.token.123" data-total="30816" data-current="1" data-has-more="1">
              <article class="map-card"
                data-map-id="8251"
                data-map-sha512="$sampleSha"
                data-download-sha512="$sampleSha"
                data-image-url="https://images.nebulapause.com/full.png"
                data-thumbnail-url="https://images.nebulapause.com/thumb.png">
                <h3 class="map-name">A &amp; B 地图</h3>
                <p class="map-meta map-author">作者: 未知</p>
                <span class="map-download-count">总下载 565</span>
                <div class="map-tags">
                  <span class="map-tag map-tag--attribute">PVP</span>
                  <span class="map-tag map-tag--size">15000x40000</span>
                  <span class="map-tag map-tag--attribute">矿点 925</span>
                </div>
                <button class="download-button" type="button">下载地图</button>
              </article>
              <article class="map-card"
                data-map-id="8252"
                data-map-sha512="short"
                data-thumbnail-url="https://images.nebulapause.com/thumb2.png">
                <h3 class="map-name">No Download</h3>
              </article>
            </div>
        """.trimIndent()

        val page = RcnMapClient.parseHtml(html, requestedPage = 1)
        assertEquals("guard.token.123", page.guardToken)
        assertEquals(30816, page.total)
        assertEquals(1, page.page)
        assertTrue(page.hasMore)
        assertEquals("", page.error)
        assertEquals(2, page.items.size)

        val first = page.items[0]
        assertEquals(8251, first.id)
        assertEquals("A & B 地图", first.name)
        assertEquals("作者: 未知", first.author)
        assertEquals(565, first.downloadCount)
        assertEquals(listOf("PVP", "15000x40000", "矿点 925"), first.tags)
        assertEquals("https://images.nebulapause.com/thumb.png", first.thumbnailUrl)
        assertEquals("https://images.nebulapause.com/full.png", first.imageUrl)
        assertTrue(first.canDownload)

        val second = page.items[1]
        assertEquals(8252, second.id)
        assertFalse(second.canDownload)
    }

    @Test
    fun detectsTemporaryRateLimitWithoutGuard() {
        val limited = RcnMapClient.parseHtml("<html><body>访问暂时受限</body></html>")
        assertTrue(limited.error.isNotEmpty())
        assertTrue(limited.items.isEmpty())
    }

    @Test
    fun parsesDownloadLinkApiResponses() {
        val ok = RcnMapClient.parseDownloadLinkResponse(
            """{"code":200,"msg":"操作成功","data":{"download_url":"https://downloads.rw.nebulapause.com/download.php?token=abc"}}""",
        )
        assertEquals("https://downloads.rw.nebulapause.com/download.php?token=abc", ok.downloadUrl)
        assertFalse(ok.invalidGuard)

        val expired = RcnMapClient.parseDownloadLinkResponse(
            """{"code":403,"msg":"请求已失效：请刷新页面后重试。","data":{"reason":"invalid_page_guard"}}""",
        )
        assertNull(expired.downloadUrl)
        assertTrue(expired.invalidGuard)
        assertEquals("请求已失效：请刷新页面后重试。", expired.errorMessage)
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
