package com.alvaro.musicly.ui.common

import androidx.annotation.StringRes
import androidx.annotation.StyleRes
import com.alvaro.musicly.R

/**
 * Acentos de color del tema. Las variantes de color viven en `colors.xml`
 * (claro y oscuro) y en los estilos `Theme.Musicly.Accent.*`.
 */
enum class ThemeAccent(
    val key: String,
    @param:StyleRes val styleRes: Int,
    @param:StringRes val labelRes: Int,
) {
    VIOLET("violet", R.style.Theme_Musicly_Accent_Violet, R.string.accent_violet),
    BLUE("blue", R.style.Theme_Musicly_Accent_Blue, R.string.accent_blue),
    GREEN("green", R.style.Theme_Musicly_Accent_Green, R.string.accent_green),
    AMBER("amber", R.style.Theme_Musicly_Accent_Amber, R.string.accent_amber),
    PINK("pink", R.style.Theme_Musicly_Accent_Pink, R.string.accent_pink),
    TEAL("teal", R.style.Theme_Musicly_Accent_Teal, R.string.accent_teal);

    companion object {
        fun from(key: String?): ThemeAccent =
            entries.firstOrNull { it.key == key } ?: VIOLET
    }
}
