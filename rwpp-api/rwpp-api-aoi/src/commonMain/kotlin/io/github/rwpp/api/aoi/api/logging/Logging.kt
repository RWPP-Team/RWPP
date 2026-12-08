/*
 * Copyright 2023-2026 RWPP contributors
 * 此源代码的使用受 RWPP-Team Shield 许可证的约束, 可以在以下链接找到该许可证.
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.aoi.api.logging

import io.github.rwpp.api.aoi.api.i18n.AoiText
import li.songe.codeorigin.CallSite
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/** CodeOrigin supplies the caller's name at compile time, including top-level Kotlin files. */
fun logger(
    @CallSite("{package}") packageName: String = "",
    @CallSite("{type}") typeName: String = "",
    @CallSite("{file}") fileName: String = "",
): Logger {
    val owner = typeName.ifEmpty { fileName.removeSuffix(".kt") }
    require(owner.isNotEmpty()) { AoiText.text("veil.logging.ce8d551c") }

    return LoggerFactory.getLogger(listOf(packageName, owner).filter(String::isNotEmpty).joinToString("."))
}
