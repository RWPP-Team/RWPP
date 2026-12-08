/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("UNUSED_PARAMETER", "unused")

package io.github.rwpp.api.io

import java.io.File
import java.util.zip.ZipFile

fun File.unzipTo(targetFile: File, from: String = "") {
    val zipFile = ZipFile(this)
    for (entry in zipFile.entries()) {
        if (entry.name.startsWith(from)) {
            if (entry.isDirectory) {
                File(targetFile, entry.name).mkdirs()
            } else {
                val file = File(targetFile, entry.name)
                if (!file.exists()) {
                    if (!file.parentFile.exists()) file.parentFile.mkdirs()
                    file.createNewFile()
                }
                file.writeBytes(zipFile.getInputStream(entry).readBytes())
            }
        }
    }
}