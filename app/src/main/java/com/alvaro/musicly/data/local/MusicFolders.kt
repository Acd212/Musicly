package com.alvaro.musicly.data.local

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import com.alvaro.musicly.R
import java.io.File

/**
 * Traduce las carpetas elegidas con el selector SAF a rutas del almacenamiento
 * para filtrar el resultado de MediaStore al escanear. Solo se admiten carpetas
 * del proveedor de almacenamiento externo (interno o microSD).
 */
object MusicFolders {

    const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

    data class Folder(
        val uri: String,
        val path: String,
        val displayName: String,
    )

    fun parse(context: Context, uri: Uri): Folder? {
        if (uri.authority != EXTERNAL_STORAGE_AUTHORITY) return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            ?: return null
        val colon = docId.indexOf(':')
        if (colon <= 0) return null
        val volume = docId.substring(0, colon)
        val relative = docId.substring(colon + 1).trim('/')
        val isPrimary = volume == "primary"
        val base = if (isPrimary) {
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volume"
        }
        val path = normalize(if (relative.isEmpty()) base else "$base/$relative")
        val storageLabel = context.getString(
            if (isPrimary) R.string.storage_internal else R.string.storage_sdcard,
        )
        val displayName = if (relative.isEmpty()) storageLabel else "$storageLabel/$relative"
        return Folder(uri = uri.toString(), path = path, displayName = displayName)
    }

    fun folders(context: Context, uris: List<String>): List<Folder> =
        uris.mapNotNull { raw ->
            runCatching { parse(context, Uri.parse(raw)) }.getOrNull()
        }

    fun normalize(path: String): String =
        runCatching { File(path).canonicalPath }.getOrDefault(path).trimEnd('/')

    fun matches(path: String?, roots: List<String>): Boolean {
        if (roots.isEmpty()) return true
        val normalized = path?.let(::normalize) ?: return false
        return roots.any { root -> normalized == root || normalized.startsWith("$root/") }
    }
}
