package com.acd212.musicly.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.acd212.musicly.data.download.DownloadDao
import com.acd212.musicly.data.download.DownloadItem

@Database(
    entities = [
        Song::class,
        Favorite::class,
        PlayEvent::class,
        QueueItem::class,
        QueueState::class,
        Playlist::class,
        PlaylistSong::class,
        PlaylistYouTubeItem::class,
        DownloadItem::class,
        CloudLink::class,
        CloudFolder::class,
        YouTubePlayEvent::class,
    ],
    version = 9,
    exportSchema = true,
)
abstract class MusiclyDatabase : RoomDatabase() {

    abstract fun songDao(): SongDao
    abstract fun favoriteDao(): FavoriteDao
    abstract fun historyDao(): HistoryDao
    abstract fun queueDao(): QueueDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun downloadDao(): DownloadDao
    abstract fun cloudDao(): CloudDao
    abstract fun youTubeHistoryDao(): YouTubeHistoryDao

    companion object {

        /** v3 → v4: tabla de descargas (F4). El resto de la biblioteca se conserva. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `downloads` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `videoId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `uploader` TEXT NOT NULL,
                        `thumbnailUrl` TEXT,
                        `durationSeconds` INTEGER NOT NULL,
                        `format` TEXT NOT NULL,
                        `bitrateKbps` INTEGER NOT NULL,
                        `status` TEXT NOT NULL,
                        `progress` INTEGER NOT NULL,
                        `downloadedBytes` INTEGER NOT NULL,
                        `totalBytes` INTEGER NOT NULL,
                        `error` TEXT,
                        `savedPath` TEXT,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        /** v4 → v5: columna de género en las canciones (pestaña Géneros). */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `genre` TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_songs_genre` ON `songs` (`genre`)")
            }
        }

        /** v5 → v6: elementos de YouTube dentro de las listas (sin descargar). */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `playlist_youtube` (
                        `playlistId` INTEGER NOT NULL,
                        `videoId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `uploader` TEXT NOT NULL,
                        `thumbnailUrl` TEXT,
                        `durationSeconds` INTEGER NOT NULL,
                        `position` INTEGER NOT NULL,
                        PRIMARY KEY(`playlistId`, `videoId`),
                        FOREIGN KEY(`playlistId`) REFERENCES `playlists`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_playlist_youtube_playlistId_position` " +
                        "ON `playlist_youtube` (`playlistId`, `position`)",
                )
            }
        }

        /** v6 → v7: marca de canciones añadidas a mano a la cola. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `queue_items` ADD COLUMN `manual` INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        /** v7 → v8: nube de Google Drive (campos en canciones, enlaces y árbol de carpetas). */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `source` TEXT NOT NULL DEFAULT 'local'")
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `remoteId` TEXT")
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `cloudLinkId` TEXT")
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `cloudFolderId` TEXT")
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `remotePath` TEXT")
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `mimeType` TEXT")
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `sizeBytes` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `etag` TEXT")
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `modifiedTime` TEXT")
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `thumbnailUrl` TEXT")
                db.execSQL("ALTER TABLE `songs` ADD COLUMN `cloudAvailable` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_songs_remoteId` ON `songs` (`remoteId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_songs_cloudLinkId` ON `songs` (`cloudLinkId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_songs_cloudFolderId` ON `songs` (`cloudFolderId`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cloud_links` (
                        `linkId` TEXT NOT NULL,
                        `url` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `addedAt` INTEGER NOT NULL,
                        `lastSyncAt` INTEGER NOT NULL,
                        `lastError` TEXT,
                        PRIMARY KEY(`linkId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cloud_folders` (
                        `linkId` TEXT NOT NULL,
                        `folderId` TEXT NOT NULL,
                        `parentId` TEXT,
                        `name` TEXT NOT NULL,
                        `relativePath` TEXT NOT NULL,
                        PRIMARY KEY(`linkId`, `folderId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_cloud_folders_linkId_parentId` " +
                        "ON `cloud_folders` (`linkId`, `parentId`)",
                )
            }
        }

        /** v8 → v9: historial de reproducciones de YouTube, separado del offline. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `youtube_play_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `videoId` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `artist` TEXT NOT NULL,
                        `thumbnailUrl` TEXT,
                        `durationMs` INTEGER NOT NULL,
                        `playedAt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_youtube_play_events_videoId` " +
                        "ON `youtube_play_events` (`videoId`)",
                )
            }
        }

        @Volatile
        private var instance: MusiclyDatabase? = null

        fun getInstance(context: Context): MusiclyDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    MusiclyDatabase::class.java,
                    "musicly.db",
                )
                    .addMigrations(
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8,
                        MIGRATION_8_9,
                    )
                    // La restauración de backups valida user_version 3..9 antes de
                    // aplicarse, así que este fallback no puede destruir datos con
                    // una copia de versión futura. Se mantiene para actualizaciones
                    // de la app que aún no tengan migración explícita.
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
    }
}
