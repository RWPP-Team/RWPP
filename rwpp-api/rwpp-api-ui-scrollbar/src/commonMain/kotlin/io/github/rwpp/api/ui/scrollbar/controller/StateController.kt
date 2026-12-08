/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.ui.scrollbar.controller

import androidx.compose.runtime.Stable
import androidx.compose.runtime.State

@Stable
interface StateController<IndicatorValue> {
    val thumbSizeNormalized: State<Float>
    val thumbOffsetNormalized: State<Float>
    val thumbIsInAction: State<Boolean>
    val isSelected: State<Boolean>

    fun indicatorValue(): IndicatorValue
    fun onDraggableState(deltaPixels: Float, maxLengthPixels: Float)
    fun onDragStarted(offsetPixels: Float, maxLengthPixels: Float)
    fun onDragStopped()
}