/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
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
