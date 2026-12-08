/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.net.transport

import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 每个来源地址的连接配额。
 *
 * KCP 只有在读到第一段报文时才知道对端存在，而段报文可以是伪造的。这里在分配会话之前计数，使同一来源无法用
 * 随机端口堆满服务端的会话表；合法连接的断开由调用方归还。
 */
class AdmissionLimit(private val maximumPeers: Int) {

    private val perAddress = ConcurrentHashMap<InetSocketAddress, AtomicInteger>()
    private val total = AtomicInteger()

    /** 登记一个新来源地址；超过配额时返回 false。 */
    fun tryAcquire(address: InetSocketAddress): Boolean {
        if (total.incrementAndGet() > maximumPeers) {
            total.decrementAndGet()
            return false
        }
        perAddress.computeIfAbsent(address) { AtomicInteger() }.incrementAndGet()
        return true
    }

    /** 归还一个来源地址。 */
    fun release(address: InetSocketAddress) {
        val counter = perAddress[address] ?: return
        if (counter.decrementAndGet() <= 0) {
            perAddress.remove(address, counter)
        }
        total.decrementAndGet()
    }

    /** 当前占用数量。 */
    val size: Int get() = total.get()
}
