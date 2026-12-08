/*
 * Copyright 2023-2026 RWPP contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.rwpp.api.event.events

import com.corrodinggames.rts.game.Projectile
import com.corrodinggames.rts.game.units.OrderableUnit
import com.corrodinggames.rts.game.units.Unit
import io.github.rwpp.api.event.AbstractEvent

/** Health and shield deltas observed after a native damage call. */
data class UnitDamage(
    val unit: Unit,
    val attacker: Unit?,
    val projectile: Projectile?,
    val requestedDamage: Float,
    val healthDamage: Float,
    val shieldDamage: Float,
    val remainingDamage: Float,
)

data class UnitSpawnedEvent(val unit: Unit) : AbstractEvent()
data class UnitCreatedEvent(val unit: Unit) : AbstractEvent()
data class UnitConstructionCompletedEvent(val unit: Unit) : AbstractEvent()
data class UnitDamagedEvent(val damage: UnitDamage) : AbstractEvent()
data class UnitTeamChangedEvent(val unit: Unit) : AbstractEvent()
data class UnitUpgradedEvent(val unit: OrderableUnit) : AbstractEvent()
data class UnitDiedEvent(val unit: Unit) : AbstractEvent()
data class UnitRemovedEvent(val unit: Unit) : AbstractEvent()
