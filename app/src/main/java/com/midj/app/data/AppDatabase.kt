package com.midj.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TrackEntity::class,
        ArtistEntity::class,
        TrackArtistEntity::class,
        TrackClassificationEntity::class,
        ArtistClassificationEntity::class,
        MbTrackCacheEntity::class,
        ExternalTrackCacheEntity::class,
        TrackManualEntity::class,
        ArtistManualEntity::class,
        ExclusionEntity::class,
        SavedListEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun library(): LibraryDao
    abstract fun classification(): ClassificationDao
    abstract fun dj(): DjDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `track_classification` (
                        `trackId` INTEGER NOT NULL,
                        `genresJson` TEXT NOT NULL,
                        `subgenresJson` TEXT NOT NULL,
                        `language` TEXT,
                        `languageSource` TEXT,
                        `decade` INTEGER,
                        `decadeSource` TEXT,
                        `country` TEXT,
                        `countrySource` TEXT,
                        `reviewReasons` TEXT NOT NULL,
                        `needsReview` INTEGER NOT NULL,
                        `isDifficult` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`trackId`)
                    )"""
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_classification_needsReview` ON `track_classification` (`needsReview`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_track_classification_isDifficult` ON `track_classification` (`isDifficult`)")

                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `artist_classification` (
                        `artistId` INTEGER NOT NULL,
                        `mbid` TEXT,
                        `country` TEXT,
                        `countrySource` TEXT,
                        `mbGenres` TEXT NOT NULL,
                        `mbAmbiguous` INTEGER NOT NULL,
                        `mbQueriedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`artistId`)
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `mb_track_cache` (
                        `trackId` INTEGER NOT NULL,
                        `recordingGenres` TEXT NOT NULL,
                        `mainArtistMbid` TEXT,
                        `queriedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`trackId`)
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `track_manual` (
                        `trackId` INTEGER NOT NULL,
                        `genres` TEXT NOT NULL,
                        `subgenres` TEXT NOT NULL,
                        `language` TEXT,
                        `decade` INTEGER,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`trackId`)
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `artist_manual` (
                        `artistId` INTEGER NOT NULL,
                        `country` TEXT,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`artistId`)
                    )"""
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `track_classification` ADD COLUMN `analysisLog` TEXT")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `exclusion` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `type` TEXT NOT NULL,
                        `value` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `scope` TEXT NOT NULL,
                        `activeDate` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )"""
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_exclusion_type_value` ON `exclusion` (`type`, `value`)")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `saved_list` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `queryText` TEXT NOT NULL,
                        `filterJson` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )"""
                )
            }
        }

        /**
         * Migración 3 → 4 sin pérdida de datos: conserva canciones, carátulas, exclusiones, listas
         * y clasificaciones; añade caché de Wikidata en `artist_classification` y tabla `external_track_cache`
         * (Deezer + iTunes).
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `artist_classification` ADD COLUMN `wdCountry` TEXT")
                db.execSQL("ALTER TABLE `artist_classification` ADD COLUMN `wdGenres` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `artist_classification` ADD COLUMN `wdQueriedAt` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `artist_classification` ADD COLUMN `wdEntityId` TEXT")
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `external_track_cache` (
                        `trackId` INTEGER NOT NULL,
                        `deezerGenres` TEXT NOT NULL,
                        `deezerYear` INTEGER,
                        `deezerQueriedAt` INTEGER NOT NULL,
                        `itunesGenres` TEXT NOT NULL,
                        `itunesYear` INTEGER,
                        `itunesQueriedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`trackId`)
                    )"""
                )
            }
        }

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "midj.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}
