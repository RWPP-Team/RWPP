/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.mapeditor.ui

import io.github.rwpp.api.i18n.readI18n
import io.github.rwpp.mapeditor.game.ValidationIssue

/** High-level commands shared by the toolbar, shortcuts and canvas. */
interface EditorActions {
    fun newMap()
    fun open()
    fun openGameMap()
    fun save()
    fun saveAs()
    fun exportPreview()
    fun openSettings()
    fun openValidation()
    fun toggleSurvival()
    fun openSandboxData()
    fun openSpecialTools()
    fun openMacroEditor()
    fun launchPlaytest(sandbox: Boolean)
    fun importTileset()
    fun attachTilesetImage(tilesetIndex: Int)
    fun exportTilesetTsx(tilesetIndex: Int) {}
    fun exportTilesetPng(tilesetIndex: Int) {}
    fun attachImageLayerImage(layerIndex: Int) {}
    fun requestClose()
}

/** Formats a [ValidationIssue] using i18n, including nested wave parse errors. */
internal fun formatIssueMessage(issue: ValidationIssue): String {
    if (issue.key == "mapeditor.issue.waveError" && issue.args.size >= 3) {
        val line = issue.args[0]
        val detailKey = issue.args[1].toString()
        val detailArg = issue.args[2]?.toString().orEmpty()
        val detail = readI18n(detailKey, detailArg)
        return readI18n(issue.key, line, detail)
    }
    return readI18n(issue.key, *issue.args.toTypedArray())
}

/** Formats a status message, resolving nested history label keys for undo/redo. */
internal fun formatStatusText(key: String, args: List<Any?>): String {
    if ((key == "mapeditor.status.undo" || key == "mapeditor.status.redo") && args.size == 1) {
        val label = readI18n(args[0].toString())
        return readI18n(key, label)
    }
    return readI18n(key, *args.toTypedArray())
}
