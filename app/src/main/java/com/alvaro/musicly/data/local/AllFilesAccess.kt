package com.alvaro.musicly.data.local

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings

/**
 * Permiso “Acceso a todos los archivos” (Android 11+). Es necesario para
 * editar etiquetas/carátulas por ruta directa en el almacenamiento interno;
 * en Android 7–10 basta con WRITE_EXTERNAL_STORAGE (y legacy en API 29).
 */
object AllFilesAccess {

    fun isRequired(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    fun isGranted(): Boolean = !isRequired() || Environment.isExternalStorageManager()

    /** True si la ruta es interna y en Android 11+ falta el permiso. */
    fun needsAccessForInternal(path: String?): Boolean =
        !path.isNullOrBlank() && !StorageAccess.isRemovablePath(path) && !isGranted()

    /** Abre los ajustes del permiso; devuelve false si no hay pantalla disponible. */
    fun openSettings(context: Context): Boolean {
        if (!isRequired()) return false
        val packageUri = Uri.parse("package:${context.packageName}")
        val attempts = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
        for (intent in attempts) {
            if (context !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        return false
    }
}
