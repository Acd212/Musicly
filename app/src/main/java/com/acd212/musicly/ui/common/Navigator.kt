package com.acd212.musicly.ui.common

import android.content.Context
import android.content.Intent
import com.acd212.musicly.MainActivity
import com.acd212.musicly.NowPlayingActivity
import com.acd212.musicly.QueueActivity
import com.acd212.musicly.YouTubeActivity

/**
 * Navegación entre pantallas reutilizando las instancias ya presentes en la
 * pila, para evitar duplicadas (Biblioteca → Cola → Reproductor → Cola…).
 */
object Navigator {

    fun openPlayer(context: Context) {
        context.startActivity(
            Intent(context, NowPlayingActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                ),
        )
    }

    fun openQueue(context: Context) {
        context.startActivity(
            Intent(context, QueueActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                ),
        )
    }

    fun openLibrary(context: Context) {
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
        )
    }

    /**
     * Abre la biblioteca y le pide que muestre un grupo.
     *
     * @param extra clave del extra, normalmente [MainActivity.EXTRA_OPEN_ARTIST]
     * o [MainActivity.EXTRA_OPEN_ALBUM].
     */
    fun openLibraryGroup(context: Context, extra: String, value: String) {
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
                .putExtra(extra, value),
        )
    }

    /** Intent para el reproductor, reutilizable en el PendingIntent de la notificación. */
    fun playerIntent(context: Context): Intent =
        Intent(context, NowPlayingActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

    fun openYouTube(context: Context) {
        context.startActivity(
            Intent(context, YouTubeActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                ),
        )
    }
}
