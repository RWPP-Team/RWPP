/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.aoi.core

/**
 * KCP 的会话标号。
 *
 * 数据报在分配传输会话之前就按这个值校验，因此服务端与客户端必须一致。它属于 AOI 自己的线协议，
 * 由这里给出，不由传输层决定。
 */
const val AOI_CONV = 0x5645494c
