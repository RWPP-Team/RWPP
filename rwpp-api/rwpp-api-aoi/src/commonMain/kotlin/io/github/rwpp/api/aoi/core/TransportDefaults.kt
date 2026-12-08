/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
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
