package com.alvaro.musicly.data.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.alvaro.musicly.data.local.AppSettings
import com.alvaro.musicly.data.local.StorageAccess
import java.io.File
import java.io.IOException

/**
 * Guarda el audio final en la carpeta de música elegida (almacenamiento interno
 * o microSD vía SAF) y lo registra en MediaStore.
 */
class MediaSaver(
    private val context: Context,
    private val settings: AppSettings,
    private val storageAccess: StorageAccess,
) {

    private val resolver get() = context.contentResolver
    private val relativeFolder = "Musicly"

    fun usesSdCard(): Boolean = settings.downloadToSd && settings.sdTreeUri != null

    fun musicDir(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
        relativeFolder,
    )

    private fun sdTreeUri(): Uri? = settings.sdTreeUri?.let(Uri::parse)

    /** Carpeta `Musicly` dentro del árbol SAF concedido (se crea si falta). */
    private fun sdMusicDirUri(): Uri? {
        val tree = sdTreeUri() ?: return null
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
            ?: return null
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeDocId)
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == relativeFolder &&
                    cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                ) {
                    return DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
                }
            }
        }
        val parentDocUri = runCatching {
            DocumentsContract.buildDocumentUriUsingTree(tree, treeDocId)
        }.getOrNull() ?: return null
        return runCatching {
            DocumentsContract.createDocument(
                resolver,
                parentDocUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                relativeFolder,
            )
        }.onFailure {
            android.util.Log.w("MusiclyDownload", "No se pudo crear Musicly en la microSD: $it")
        }.getOrNull()
    }

    private fun sdChildNames(): Set<String> {
        val tree = sdTreeUri() ?: return emptySet()
        val dirUri = sdMusicDirUri() ?: return emptySet()
        val dirDocId = runCatching { DocumentsContract.getDocumentId(dirUri) }.getOrNull()
            ?: return emptySet()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirDocId)
        val names = mutableSetOf<String>()
        resolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) cursor.getString(0)?.let(names::add)
        }
        return names
    }

    /** Nombre único en la carpeta destino (sufijo (1), (2)… si ya existe). */
    fun uniqueName(base: String, extension: String): String {
        val safeBase = base.trim().ifBlank { "Audio" }.take(120)
        val existing: Set<String> = when {
            usesSdCard() -> sdChildNames()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> emptySet()
            else -> musicDir().list()?.toSet() ?: emptySet()
        }
        var candidate = "$safeBase.$extension"
        var counter = 1
        while (candidate in existing) {
            candidate = "$safeBase ($counter).$extension"
            counter++
        }
        return candidate
    }

    /** Copia [source] a la carpeta de música y devuelve una ruta descriptiva. */
    fun save(source: File, displayName: String, mimeType: String): String {
        if (usesSdCard()) return saveToSdCard(source, displayName, mimeType)

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            val dir = musicDir()
            if (!dir.exists() && !dir.mkdirs()) throw IOException("No se pudo crear $dir")
            val target = File(dir, displayName)
            source.copyTo(target, overwrite = false)
            MediaScannerConnection.scanFile(
                context,
                arrayOf(target.absolutePath),
                arrayOf(mimeType),
                null,
            )
            return target.absolutePath
        }

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(
                MediaStore.Audio.Media.RELATIVE_PATH,
                Environment.DIRECTORY_MUSIC + "/" + relativeFolder,
            )
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("No se pudo crear el archivo en MediaStore")
        try {
            resolver.openOutputStream(uri)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("No se pudo abrir el archivo destino")
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        return uri.toString()
    }

    private fun saveToSdCard(source: File, displayName: String, mimeType: String): String {
        val dirUri = sdMusicDirUri() ?: throw IOException("Sin acceso a la tarjeta microSD")
        val fileUri = runCatching {
            DocumentsContract.createDocument(resolver, dirUri, mimeType, displayName)
        }.getOrNull() ?: throw IOException("No se pudo crear el archivo en la microSD")
        try {
            resolver.openOutputStream(fileUri)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("No se pudo escribir en la microSD")
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, fileUri) }
            throw t
        }
        val path = sdPathFor(displayName)
        if (path != null) {
            MediaScannerConnection.scanFile(context, arrayOf(path), arrayOf(mimeType), null)
            return path
        }
        return fileUri.toString()
    }

    private fun sdPathFor(displayName: String): String? {
        val tree = sdTreeUri() ?: return null
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()
            ?: return null
        val volume = treeDocId.substringBefore(':')
        val treePath = treeDocId.substringAfter(':', "").trim('/')
        val base = if (volume == "primary") {
            Environment.getExternalStorageDirectory().absolutePath
        } else {
            "/storage/$volume"
        }
        val dir = listOf(base, treePath, relativeFolder)
            .filter { it.isNotBlank() }
            .joinToString("/")
        return "$dir/$displayName"
    }

    /** Espacio libre (bytes) donde se guardará la música. */
    fun freeBytes(): Long {
        val path = if (usesSdCard()) {
            sdPathFor("").orEmpty().trimEnd('/')
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            musicDir().also { if (!it.exists()) it.mkdirs() }.path
        } else {
            Environment.getExternalStorageDirectory().path
        }
        if (path.isBlank()) return Long.MAX_VALUE
        return runCatching { StatFs(path).availableBytes }.getOrDefault(Long.MAX_VALUE)
    }
}
