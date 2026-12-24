package com.alvaro.musicly.ui.common

import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.alvaro.musicly.R
import com.alvaro.musicly.data.local.AppSettings

/**
 * Base de todas las pantallas: aplica el acento elegido antes de inflar el
 * contenido, para que `setContentView` use el tema correcto.
 *
 * En Android 15+ (API 35) el sistema fuerza edge-to-edge. Solo en esas
 * versiones activamos `enableEdgeToEdge()` y añadimos insets a la vista raíz;
 * en Android 14 y anteriores no se toca nada para conservar el aspecto actual.
 */
abstract class BaseActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        val accent = ThemeAccent.from(AppSettings(this).accentColor)
        setTheme(accent.styleRes)
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            enableEdgeToEdge()
            applyEdgeToEdgeWindow()
        }
    }

    /**
     * En API 35+ las barras son transparentes: pintamos debajo de la ventana
     * con el fondo del tema para que la zona de status/navigation bar no
     * muestre un hueco negro y los iconos contrasten, igual que en Android 14.
     */
    private fun applyEdgeToEdgeWindow() {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        window.setBackgroundDrawable(
            ColorDrawable(ContextCompat.getColor(this, R.color.color_background))
        )
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !night
        controller.isAppearanceLightNavigationBars = !night
    }

    /**
     * Intercepta `setContentView` para aplicar los insets de barras y teclado
     * a la vista raíz de todas las pantallas sin tocar cada activity.
     * En API <35 no hace nada.
     */
    override fun setContentView(view: View?) {
        super.setContentView(view)
        if (view != null) applySystemBarInsets(view)
    }

    override fun setContentView(layoutResID: Int) {
        super.setContentView(layoutResID)
        val content = findViewById<ViewGroup>(android.R.id.content) ?: return
        val root = content.getChildAt(0) ?: return
        applySystemBarInsets(root)
    }

    override fun setContentView(view: View?, params: ViewGroup.LayoutParams?) {
        super.setContentView(view, params)
        if (view != null) applySystemBarInsets(view)
    }

    /**
     * Añade a la vista raíz el espacio de status bar, navigation bar, display
     * cutout y teclado. Debe llamarse una sola vez por vista raíz; guarda el
     * padding original para no perder el definido en XML y evita doble padding
     * si se invoca de nuevo.
     */
    protected fun applySystemBarInsets(root: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        if (root.getTag(InsetsAppliedTagKey) != null) return
        root.setTag(InsetsAppliedTagKey, true)

        val initialLeft = root.paddingLeft
        val initialTop = root.paddingTop
        val initialRight = root.paddingRight
        val initialBottom = root.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val padding = InsetsPadding.from(
                barsLeft = bars.left,
                barsTop = bars.top,
                barsRight = bars.right,
                barsBottom = bars.bottom,
                imeBottom = ime.bottom,
            ).applyTo(
                initialLeft = initialLeft,
                initialTop = initialTop,
                initialRight = initialRight,
                initialBottom = initialBottom,
            )
            v.setPadding(padding.left, padding.top, padding.right, padding.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private companion object {
        // Clave de tag numérica (id propio) para evitar registrar el listener
        // dos veces sobre la misma raíz; View.getTag(int) exige un Int.
        const val InsetsAppliedTagKey = 0x4D534C31 // "MSL1"
    }
}
