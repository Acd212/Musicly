package com.alvaro.musicly.data.local

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import java.io.File
import java.io.FileOutputStream

/**
 * Acceso de escritura/borrado a la microSD. En Android 7+ el almacenamiento
 * extraíble no es escribible directamente con File aunque se tenga
 * WRITE_EXTERNAL_STORAGE; se usa el proveedor de documentos del sistema (SAF)
 * con un permiso de árbol persistente concedido por el usuario una sola vez.
 */
class StorageAccess(context: Context) {

    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val settings = AppSettings(appContext)

    /** True si la ruta está en un volumen extraíble (no en el almacenamiento interno). */
    fun isRemovable(path: String?): Boolean = isRemovablePath(path)

    /** True si la ruta es de la microSD y todavía no hay permiso SAF que la cubra. */
    fun needsAccess(path: String?): Boolean =
        isRemovablePath(path) && documentUriFor(path) == null

    fun rememberTree(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { resolver.takePersistableUriPermission(uri, flags) }
        settings.sdTreeUri = uri.toString()
    }

    /** URI inicial para que el selector de carpetas abra la tarjeta extraíble. */
    fun initialTreeUri(path: String?): Uri? {
        val volumeId = path?.let(::volumeIdFor) ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        // En Android 11+ no se puede elegir la raíz del volumen: se abre en la
        // carpeta de la canción para que «Usar esta carpeta» esté disponible.
        val relativeDir = path.removePrefix("/storage/$volumeId/").substringBeforeLast('/', "")
        return runCatching {
            if (relativeDir.isEmpty()) {
                DocumentsContract.buildRootUri(EXTERNAL_STORAGE_AUTHORITY, volumeId)
            } else {
                DocumentsContract.buildDocumentUri(
                    EXTERNAL_STORAGE_AUTHORITY,
                    "$volumeId:$relativeDir",
                )
            }
        }.getOrNull()
    }

    fun documentUriFor(path: String?): Uri? {
        if (!isRemovablePath(path)) return null
        val filePath = path ?: return null
        val tree = settings.sdTreeUri?.let(Uri::parse) ?: return null
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
            ?: return null
        val treeVolume = treeDocId.substringBefore(':')
        val fileVolume = volumeIdFor(filePath) ?: return null
        if (treeVolume != fileVolume) return null
        val relative = filePath.removePrefix("/storage/$fileVolume/")
        val treePath = treeDocId.substringAfter(':', "")
        if (treePath.isNotEmpty() && relative != treePath && !relative.startsWith("$treePath/")) {
            return null
        }
        val docId = "$fileVolume:$relative"
        return runCatching { DocumentsContract.buildDocumentUriUsingTree(tree, docId) }.getOrNull()
    }

    fun copyToFile(uri: Uri, dest: File): Boolean = runCatching {
        resolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } != null
    }.getOrDefault(false)

    fun writeFromFile(uri: Uri, source: File): Result<Unit> = runCatching {
        var written = false
        runCatching {
            resolver.openOutputStream(uri, "wt")?.use { out ->
                source.inputStream().use { it.copyTo(out) }
                out.flush()
                written = true
            }
        }
        if (!written) {
            val pfd = resolver.openFileDescriptor(uri, "rw")
                ?: error("No se pudo abrir el archivo para escritura")
            pfd.use { descriptor ->
                FileOutputStream(descriptor.fileDescriptor).use { out ->
                    out.channel.truncate(0)
                    source.inputStream().use { it.copyTo(out) }
                    out.flush()
                    out.channel.force(false)
                }
            }
        }
    }

    fun deleteDocument(uri: Uri): Boolean = runCatching {
        DocumentsContract.deleteDocument(resolver, uri)
    }.getOrDefault(false)

    companion object {
        private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

        fun isRemovablePath(path: String?): Boolean {
            if (path.isNullOrBlank()) return false
            if (path.startsWith("/sdcard/") ||
                path.startsWith("/storage/emulated/") ||
                path.startsWith("/storage/self/")
            ) {
                return false
            }
            return volumeIdFor(path) != null
        }

        fun volumeIdFor(path: String): String? {
            if (!path.startsWith("/storage/")) return null
            val rest = path.removePrefix("/storage/")
            val volume = rest.substringBefore('/', "")
            if (volume.isEmpty() || volume == "emulated" || volume == "self") return null
            return volume
        }
    }
}
