/*
 * Copyright 2023-2026 RWPP contributors
 * 姝ゆ簮浠ｇ爜鐨勪娇鐢ㄥ彈 RWPP-Team Shield 璁稿彲璇佺殑绾︽潫, 鍙互鍦ㄤ互涓嬮摼鎺ユ壘鍒拌璁稿彲璇?
 * Use of this source code is governed by the RWPP-Team Shield license that can be found through the following link.
 * https://github.com/RWPP-Team/RWPP/blob/main/LICENSE.md
 */

package io.github.rwpp.api.ui.hud

/** Native drawing owns HUD cadence; display callbacks only cover a stopped/absent game surface. */
class NativeHudFrameSchedule {
    @Volatile
    private var lastNativeFrame: Long? = null

    fun onNativeFrame(now: Long) {
        lastNativeFrame = now
    }

    fun needsDisplayFallback(now: Long): Boolean {
        val previous = lastNativeFrame ?: return true
        return now - previous >= 100_000_000L
    }
}
