/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.event.events

import com.corrodinggames.rts.gameFramework.trigger.MapTrigger
import io.github.rwpp.api.event.AbstractEvent

sealed class WorldEvent : AbstractEvent()

class TriggerActivateEvent(val id: String, val trigger: MapTrigger? = null) : WorldEvent()

class LocalPlayerUnitDamagedEvent : WorldEvent()

class LocalPlayerBaseDamagedEvent : WorldEvent()

class LocalPlayerUnitCreatedEvent : WorldEvent()

class LocalPlayerBuildingConstructedEvent : WorldEvent()

class LocalPlayerUpgradedCompletedEvent : WorldEvent()
