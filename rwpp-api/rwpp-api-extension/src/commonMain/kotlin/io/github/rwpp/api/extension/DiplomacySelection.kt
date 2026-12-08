package io.github.rwpp.api.extension

import com.corrodinggames.rts.game.units.Unit

/** Local selection reporting for the optional diplomacy extension. */
object DiplomacySelection {
    @Volatile
    var report: ((Unit?) -> kotlin.Unit)? = null
}
