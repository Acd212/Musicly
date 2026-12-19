package com.alvaro.musicly.ui.common

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.alvaro.musicly.data.local.AppSettings

/**
 * Base de todas las pantallas: aplica el acento elegido antes de inflar el
 * contenido, para que `setContentView` use el tema correcto.
 */
abstract class BaseActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        val accent = ThemeAccent.from(AppSettings(this).accentColor)
        setTheme(accent.styleRes)
        super.onCreate(savedInstanceState)
    }
}
