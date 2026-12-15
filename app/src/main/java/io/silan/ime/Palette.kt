package io.silan.ime

import android.content.Context
import android.content.res.Configuration

/** Colors from the approved reference board (prototype/web/index.html). */
data class Palette(
    val kb: Int,
    val key: Int,
    val fn: Int,
    val shadow: Int,
    val ink: Int,
    val ink2: Int,
    val btn: Int,
    val btnInk: Int,
    val accent: Int,
) {
    companion object {
        private val LIGHT = Palette(
            kb = 0xFFD5D7DC.toInt(), key = 0xFFFFFFFF.toInt(), fn = 0xFFADB1B9.toInt(),
            shadow = 0xFF8E9097.toInt(), ink = 0xFF18181B.toInt(), ink2 = 0xFF636369.toInt(),
            btn = 0xFF18181B.toInt(), btnInk = 0xFFFFFFFF.toInt(), accent = 0xFF2F5FA8.toInt(),
        )
        private val DARK = Palette(
            kb = 0xFF1E1E21.toInt(), key = 0xFF46464C.toInt(), fn = 0xFF2E2E33.toInt(),
            shadow = 0xFF0E0E10.toInt(), ink = 0xFFF2F2F4.toInt(), ink2 = 0xFF9C9CA4.toInt(),
            btn = 0xFFF4F4F5.toInt(), btnInk = 0xFF161618.toInt(), accent = 0xFF7AA7EB.toInt(),
        )

        fun of(context: Context): Palette {
            val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            return if (night == Configuration.UI_MODE_NIGHT_YES) DARK else LIGHT
        }
    }
}
