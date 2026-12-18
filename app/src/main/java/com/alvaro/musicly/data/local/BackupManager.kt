package com.alvaro.musicly.data.local

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Copia de seguridad de la base de datos Room y los ajustes en un ZIP.
 * La restauración se aplica al arrancar, antes de que Room abra la base de datos.
 */
class BackupManager(
    private val context: Context,
    private val database: MusiclyDatabase,
) {

    fun export(uri: Uri): Result<Int> = runCatching {
        // Vacía el WAL para que el archivo .db copiado esté completo.
        database.openHelper.writableDatabase
            .query("PRAGMA wal_checkpoint(FULL)")
            .use { it.moveToFirst() }

        val dbFile = context.getDatabasePath(DB_NAME)
        if (!dbFile.isFile) error("No se encontró la base de datos")
        val prefsFile = File(prefsDir(context), PREFS_NAME)

        var count = 0
        context.contentResolver.openOutputStream(uri)?.use { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry(DB_NAME))
                dbFile.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                count++
                if (prefsFile.isFile) {
                    zip.putNextEntry(ZipEntry(PREFS_NAME))
                    prefsFile.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    count++
                }
                zip.putNextEntry(ZipEntry(VERSION_ENTRY))
                zip.write("1".toByteArray())
                zip.closeEntry()
            }
        } ?: error("No se pudo abrir el archivo de destino")
        count
    }

    companion object {
        private const val DB_NAME = "musicly.db"
        private const val PREFS_NAME = "musicly_settings.xml"
        private const val VERSION_ENTRY = "VERSION"
        private const val RESTORE_FILE = "musicly-restore.zip"

        private fun prefsDir(context: Context) = File(context.applicationInfo.dataDir, "shared_prefs")

        /** Valida la copia y la deja preparada para el próximo arranque. */
        fun stageImport(context: Context, uri: Uri): Result<Unit> = runCatching {
            val tmp = File(context.cacheDir, "restore-check.zip")
            context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            } ?: error("No se pudo leer la copia")

            ZipFile(tmp).use { zip ->
                val dbEntry = zip.getEntry(DB_NAME) ?: error("La copia no contiene la base de datos")
                val header = ByteArray(16)
                zip.getInputStream(dbEntry).use { stream ->
                    var read = 0
                    while (read < header.size) {
                        val n = stream.read(header, read, header.size - read)
                        if (n <= 0) break
                        read += n
                    }
                }
                if (String(header) != "SQLite format 3\u0000") error("La base de datos de la copia no es válida")
            }
            val target = File(context.cacheDir, RESTORE_FILE)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }

        /**
         * Aplica la copia pendiente. Debe llamarse antes de abrir Room
         * (MusiclyApp.onCreate, con la base de datos aún sin inicializar).
         */
        fun applyPendingImport(context: Context) {
            val restore = File(context.cacheDir, RESTORE_FILE)
            if (!restore.isFile) return
            runCatching {
                ZipFile(restore).use { zip ->
                    val dbFile = context.getDatabasePath(DB_NAME)
                    dbFile.parentFile?.mkdirs()
                    val dbEntry = zip.getEntry(DB_NAME) ?: return@use
                    zip.getInputStream(dbEntry).use { input ->
                        dbFile.outputStream().use { input.copyTo(it) }
                    }
                    File(dbFile.path + "-wal").delete()
                    File(dbFile.path + "-shm").delete()

                    val prefsEntry = zip.getEntry(PREFS_NAME)
                    if (prefsEntry != null) {
                        val prefsFile = File(prefsDir(context), PREFS_NAME)
                        prefsFile.parentFile?.mkdirs()
                        zip.getInputStream(prefsEntry).use { input ->
                            prefsFile.outputStream().use { input.copyTo(it) }
                        }
                    }
                }
            }
            restore.delete()
        }
    }
}
