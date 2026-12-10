/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE-RWPP-SHIELD.md
 */

@file:Suppress("UNNECESSARY_SAFE_CALL", "UNUSED_PARAMETER", "unused")

package io.github.rwpp.net

import io.github.rwpp.api.net.Net
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import java.io.IOException

private val registeredProtocols = mutableListOf<BBSProtocol>()

/**
 * 已注册的论坛检索协议。
 */
val Net.bbsProtocols: MutableList<BBSProtocol>
    get() = registeredProtocols

/**
 * 按指定协议检索资源。
 */
fun Net.searchBBS(
    protocol: BBSProtocol,
    page: Int,
    keyword: String,
    type: ResourceType,
    callback: (Result<Array<NetResourceInfo>>) -> Unit,
): Call {
    val request = Request.Builder()
        .url(protocol.url)
        .post(protocol.requestBodyProvider(page, keyword, type))
        .build()

    val call = client.newCall(request)
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            callback(Result.failure(e))
        }

        override fun onResponse(call: Call, response: okhttp3.Response) {
            val result = runCatching {
                response.use {
                    if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                    protocol.resultParser(it) ?: throw IOException("Invalid resource response")
                }
            }
            callback(result)
        }
    })
    return call
}
