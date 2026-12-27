package com.acd212.musicly.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.acd212.musicly.util.MB
import com.acd212.musicly.util.copyLimited
import com.acd212.musicly.util.readLimited
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Copia de seguridad de la base de datos Room y los ajustes en un ZIP.
 * La restauración se valida antes de aceptarse y se aplica al arrancar,
 * antes de que Room abra la base de datos.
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
                zip.write(SUPPORTED_VERSION.toString().toByteArray())
                zip.closeEntry()
            }
        } ?: error("No se pudo abrir el archivo de destino")
        count
    }

    /** Datos de la copia validada, para mostrarlos antes de restaurar. */
    data class BackupInfo(
        val version: Int,
        val databaseVersion: Int,
        val sizeBytes: Long,
        val entries: Int,
        val timestamp: Long,
    )

    companion object {
        private const val DB_NAME = "musicly.db"
        private const val PREFS_NAME = "musicly_settings.xml"
        private const val VERSION_ENTRY = "VERSION"
        private const val RESTORE_FILE = "musicly-restore.zip"
        private const val STAGED_FILE = "musicly-restore-staged.zip"
        private const val RESTORE_PREFS = "musicly-restore-prefs.xml"
        private const val RESTORE_CHECK_DIR = "restore-check"
        private const val RESTORE_RESULT = "restore-result"

        private const val SUPPORTED_VERSION = 1
        private const val MIN_DB_VERSION = 3
        private const val MAX_DB_VERSION = 9
        private const val MAX_ZIP_BYTES = 256 * MB
        private const val MAX_ENTRY_BYTES = 512 * MB
        private const val MAX_PREFS_BYTES = 1 * MB
        private const val MAX_ENTRIES = 10

        private const val RESULT_OK = "ok"
        private const val RESULT_PENDING = "pending"

        private val ALLOWED_ENTRIES = setOf(DB_NAME, PREFS_NAME, VERSION_ENTRY)

        private val REQUIRED_TABLES = setOf(
            "songs", "favorites", "play_events", "queue_items", "queue_state",
            "playlists", "playlist_songs", "playlist_youtube", "downloads",
        )

        /** Tablas añadidas en la versión 8 (Nube de Google Drive). */
        private val CLOUD_TABLES = setOf("cloud_links", "cloud_folders")

        /** Tablas añadidas en la versión 9 (historial de YouTube). */
        private val YOUTUBE_TABLES = setOf("youtube_play_events")

        private enum class PrefType { BOOLEAN, INT, STRING }

        /** Claves restaurables. sd_tree_uri y song_folder_uris dependen del dispositivo. */
        private val ALLOWED_PREFS = mapOf(
            "auto_metadata_enabled" to PrefType.BOOLEAN,
            "min_duration_sec" to PrefType.INT,
            "min_size_kb" to PrefType.INT,
            "download_format" to PrefType.STRING,
            "download_bitrate" to PrefType.INT,
            "download_wifi_only" to PrefType.BOOLEAN,
            "download_to_sd" to PrefType.BOOLEAN,
            "theme_mode" to PrefType.STRING,
            "library_view_mode" to PrefType.STRING,
            "download_concurrency" to PrefType.INT,
            "now_playing_blur_background" to PrefType.BOOLEAN,
            "accent_color" to PrefType.STRING,
            "all_files_prompt_shown" to PrefType.BOOLEAN,
        )

        private fun prefsDir(context: Context) = File(context.applicationInfo.dataDir, "shared_prefs")

        /**
         * Valida la copia y la deja preparada para el próximo arranque.
         * No toca la base de datos actual: eso ocurre en [applyPendingImport].
         */
        fun stageImport(context: Context, uri: Uri): Result<BackupInfo> = runCatching {
            if (File(context.cacheDir, RESTORE_FILE).isFile) {
                error("Ya hay una restauración pendiente; reinicia la app")
            }
            val tmp = File(context.cacheDir, "restore-check.zip")
            val checkDir = File(context.cacheDir, RESTORE_CHECK_DIR)
            val stagedPrefs = File(context.cacheDir, RESTORE_PREFS)
            tmp.delete()
            checkDir.deleteRecursively()
            stagedPrefs.delete()
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().use { output -> input.copyLimited(output, MAX_ZIP_BYTES) }
                } ?: error("No se pudo leer la copia")

                val info = ZipFile(tmp).use { zip ->
                    val entries = zip.entries().asSequence().toList()
                    if (entries.size > MAX_ENTRIES) error("La copia tiene demasiados archivos")
                    entries.forEach { entry ->
                        val name = entry.name
                        if ("/" in name || "\\" in name || ".." in name) {
                            error("La copia contiene rutas no permitidas")
                        }
                        if (name !in ALLOWED_ENTRIES) error("Archivo no permitido en la copia: $name")
                        if (entry.size > MAX_ENTRY_BYTES) error("Archivo demasiado grande en la copia")
                    }

                    val versionEntry = zip.getEntry(VERSION_ENTRY)
                        ?: error("La copia no indica su versión")
                    val versionText = zip.getInputStream(versionEntry).use { input ->
                        input.readLimited(64).toString(Charsets.UTF_8).trim()
                    }
                    val version = versionText.toIntOrNull()
                        ?: error("Versión de copia ilegible")
                    if (version != SUPPORTED_VERSION) error("Versión de copia no compatible")

                    val dbEntry = zip.getEntry(DB_NAME)
                        ?: error("La copia no contiene la base de datos")
                    checkDir.mkdirs()
                    val checkDb = File(checkDir, DB_NAME)
                    zip.getInputStream(dbEntry).use { input ->
                        checkDb.outputStream().use { output ->
                            input.copyLimited(output, MAX_ENTRY_BYTES)
                        }
                    }
                    val dbVersion = validateDatabase(checkDb)

                    val prefsEntry = zip.getEntry(PREFS_NAME)
                    if (prefsEntry != null) {
                        val xml = zip.getInputStream(prefsEntry).use { input ->
                            input.readLimited(MAX_PREFS_BYTES)
                        }
                        writeSanitizedPrefs(stagedPrefs, xml)
                    }

                    BackupInfo(
                        version = version,
                        databaseVersion = dbVersion,
                        sizeBytes = tmp.length(),
                        entries = entries.size,
                        timestamp = dbEntry.time.takeIf { it > 0 } ?: tmp.lastModified(),
                    ).also { checkDb.delete() }
                }

                val target = File(context.cacheDir, STAGED_FILE)
                target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                }
                info
            } finally {
                tmp.delete()
                checkDir.deleteRecursively()
            }
        }

        /** Confirma la copia preparada: se aplicará en el próximo arranque. */
        fun commitStagedImport(context: Context) {
            val staged = File(context.cacheDir, STAGED_FILE)
            if (!staged.isFile) return
            val target = File(context.cacheDir, RESTORE_FILE)
            target.delete()
            if (!staged.renameTo(target)) {
                staged.copyTo(target, overwrite = true)
                staged.delete()
            }
        }

        /** Descarta una copia preparada si el usuario cancela. */
        fun discardPendingImport(context: Context) {
            File(context.cacheDir, STAGED_FILE).delete()
            File(context.cacheDir, RESTORE_PREFS).delete()
        }

        /**
         * Aplica la copia pendiente. Debe llamarse antes de abrir Room
         * (MusiclyApp.onCreate, con la base de datos aún sin inicializar).
         * Conserva una copia `.bak` hasta que [confirmPendingImport] confirme
         * que Room abrió bien, o [rollbackPendingImport] la restaure.
         * @return true si se aplicó algo y hay que confirmar o revertir.
         */
        fun applyPendingImport(context: Context): Boolean {
            val restore = File(context.cacheDir, RESTORE_FILE)
            val marker = File(context.cacheDir, RESTORE_RESULT)
            val dbFile = context.getDatabasePath(DB_NAME)
            if (!restore.isFile) {
                // Restauración anterior sin confirmar (app cerrada antes de abrir Room):
                // se revalida ahora abriendo la base.
                val pending = runCatching { marker.readText() }.getOrNull() == RESULT_PENDING
                return pending && File(dbFile.path + ".bak").isFile
            }
            dbFile.parentFile?.mkdirs()
            val dbBak = File(dbFile.path + ".bak")
            val prefsFile = File(prefsDir(context), PREFS_NAME)
            val prefsBak = File(prefsFile.path + ".bak")
            return try {
                if (dbFile.isFile) dbFile.copyTo(dbBak, overwrite = true) else dbBak.delete()
                if (prefsFile.isFile) prefsFile.copyTo(prefsBak, overwrite = true) else prefsBak.delete()

                ZipFile(restore).use { zip ->
                    val dbEntry = zip.getEntry(DB_NAME)
                        ?: error("La copia no contiene la base de datos")
                    zip.getInputStream(dbEntry).use { input ->
                        dbFile.outputStream().use { output ->
                            input.copyLimited(output, MAX_ENTRY_BYTES)
                        }
                    }
                }
                File(dbFile.path + "-wal").delete()
                File(dbFile.path + "-shm").delete()
                validateDatabase(dbFile)

                val stagedPrefs = File(context.cacheDir, RESTORE_PREFS)
                if (stagedPrefs.isFile) {
                    prefsFile.parentFile?.mkdirs()
                    stagedPrefs.copyTo(prefsFile, overwrite = true)
                }
                marker.writeText(RESULT_PENDING)
                true
            } catch (t: Throwable) {
                rollback(context, t)
                false
            } finally {
                restore.delete()
                File(context.cacheDir, RESTORE_PREFS).delete()
            }
        }

        /** Room abrió correctamente tras restaurar: se descartan los respaldos. */
        fun confirmPendingImport(context: Context) {
            val dbFile = context.getDatabasePath(DB_NAME)
            File(dbFile.path + ".bak").delete()
            File(prefsDir(context), "$PREFS_NAME.bak").delete()
            File(context.cacheDir, RESTORE_RESULT).writeText(RESULT_OK)
        }

        /** Room no pudo abrir la base restaurada: se recupera la anterior. */
        fun rollbackPendingImport(context: Context, error: Throwable) {
            rollback(context, error)
        }

        /** Devuelve el resultado de la última restauración (y lo borra), o null. */
        fun consumeRestoreResult(context: Context): String? {
            val marker = File(context.cacheDir, RESTORE_RESULT)
            if (!marker.isFile) return null
            val text = runCatching { marker.readText() }.getOrNull()
            marker.delete()
            return text
        }

        private fun rollback(context: Context, error: Throwable) {
            val dbFile = context.getDatabasePath(DB_NAME)
            val dbBak = File(dbFile.path + ".bak")
            val prefsFile = File(prefsDir(context), PREFS_NAME)
            val prefsBak = File(prefsFile.path + ".bak")
            runCatching {
                File(dbFile.path + "-wal").delete()
                File(dbFile.path + "-shm").delete()
                if (dbBak.isFile) {
                    dbBak.copyTo(dbFile, overwrite = true)
                } else {
                    dbFile.delete()
                }
                if (prefsBak.isFile) prefsBak.copyTo(prefsFile, overwrite = true)
            }
            dbBak.delete()
            prefsBak.delete()
            File(context.cacheDir, RESTORE_RESULT)
                .writeText("error: ${error.message.orEmpty()}")
        }

        /** Valida integridad, versión y tablas mínimas. Devuelve user_version. */
        private fun validateDatabase(file: File): Int {
            if (!file.isFile || file.length() == 0L) error("La base de datos de la copia está vacía")
            SQLiteDatabase.openDatabase(
                file.path,
                null,
                SQLiteDatabase.OPEN_READONLY,
            ).use { db ->
                db.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    if (!cursor.moveToFirst() || cursor.getString(0) != "ok") {
                        error("La base de datos de la copia está dañada")
                    }
                }
                val version = db.rawQuery("PRAGMA user_version", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getInt(0) else -1
                }
                if (version !in MIN_DB_VERSION..MAX_DB_VERSION) {
                    error("Versión de base de datos no compatible ($version)")
                }
                REQUIRED_TABLES.forEach { table ->
                    db.rawQuery(
                        "SELECT name FROM sqlite_master WHERE type='table' AND name=?",
                        arrayOf(table),
                    ).use { cursor ->
                        if (!cursor.moveToFirst()) error("Falta la tabla $table en la copia")
                    }
                }
                if (version >= 9) {
                    YOUTUBE_TABLES.forEach { table ->
                        db.rawQuery(
                            "SELECT name FROM sqlite_master WHERE type='table' AND name=?",
                            arrayOf(table),
                        ).use { cursor ->
                            if (!cursor.moveToFirst()) error("Falta la tabla $table en la copia")
                        }
                    }
                }
                if (version >= 8) {
                    CLOUD_TABLES.forEach { table ->
                        db.rawQuery(
                            "SELECT name FROM sqlite_master WHERE type='table' AND name=?",
                            arrayOf(table),
                        ).use { cursor ->
                            if (!cursor.moveToFirst()) error("Falta la tabla $table en la copia")
                        }
                    }
                }
                return version
            }
        }

        /**
         * Parsea el XML de preferencias y escribe solo claves conocidas y con
         * tipo/valor válidos. Ignora el resto sin tocar el XML actual.
         */
        private fun writeSanitizedPrefs(target: File, xml: ByteArray) {
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            parser.setInput(xml.inputStream(), null)
            val valid = LinkedHashMap<String, String>()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    val key = parser.getAttributeValue(null, "name")
                    val raw = parser.getAttributeValue(null, "value")
                    val type = key?.let(ALLOWED_PREFS::get)
                    if (key != null && raw != null && type != null) {
                        sanitizePref(key, type, raw)?.let { valid[key] = it }
                    }
                }
                event = parser.next()
            }

            val out = buildString {
                append("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n")
                valid.forEach { (key, value) ->
                    when (ALLOWED_PREFS[key]) {
                        PrefType.BOOLEAN ->
                            append("    <boolean name=\"").append(key)
                                .append("\" value=\"").append(value).append("\" />\n")
                        PrefType.INT ->
                            append("    <int name=\"").append(key)
                                .append("\" value=\"").append(value).append("\" />\n")
                        else ->
                            append("    <string name=\"").append(key)
                                .append("\">").append(value).append("</string>\n")
                    }
                }
                append("</map>\n")
            }
            target.writeText(out)
        }

        private fun sanitizePref(key: String, type: PrefType, raw: String): String? =
            when (type) {
                PrefType.BOOLEAN -> raw.takeIf { it == "true" || it == "false" }
                PrefType.INT -> {
                    val value = raw.toIntOrNull() ?: return null
                    when (key) {
                        "download_concurrency" -> value.coerceIn(1, 4).toString()
                        "download_bitrate" -> value.takeIf { it in 64..320 }?.toString()
                        else -> value.takeIf { it >= 0 }?.toString()
                    }
                }
                PrefType.STRING -> raw.takeIf { value ->
                    when (key) {
                        "download_format" -> value in setOf("MP3", "ORIGINAL")
                        "theme_mode" -> value in setOf("system", "light", "dark")
                        "library_view_mode" -> value in setOf("list", "cards")
                        "accent_color" -> value in setOf("violet", "blue", "green", "amber", "pink", "teal")
                        else -> false
                    }
                }
            }
    }
}
