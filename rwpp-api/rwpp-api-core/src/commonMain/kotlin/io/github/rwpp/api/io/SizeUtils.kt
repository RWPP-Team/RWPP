/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.io

object SizeUtils {
    fun byteToKB(b: Long) = b / 1024
    fun byteToMB(b: Long) = b / (1024 * 1024)
    fun kBToByte(kb: Long) = kb * 1024
    fun kBToMB(kb: Long) = kb / 1024
    fun mBToByte(mb: Long) = mb * 1024 * 1024
    fun mBToKB(mb: Long) = mb * 1024
}