package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProjectEntity::class,
        VersionEntity::class,
        DocumentPageEntity::class,
        InstalledModelEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun modelDao(): ModelDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `document_pages` (
                        `projectId` TEXT NOT NULL,
                        `pageIndex` INTEGER NOT NULL,
                        `pageJson` TEXT NOT NULL,
                        PRIMARY KEY(`projectId`, `pageIndex`)
                    )
                    """.trimIndent()
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_document_pages_projectId` " +
                        "ON `document_pages` (`projectId`)"
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `installed_models` (
                        `modelId` TEXT NOT NULL,
                        `version` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `installState` TEXT NOT NULL,
                        `localPath` TEXT NOT NULL,
                        `fileSizeBytes` INTEGER NOT NULL,
                        `expectedBytes` INTEGER NOT NULL,
                        `downloadedBytes` INTEGER NOT NULL,
                        `sha256` TEXT,
                        `runtimeVersion` TEXT NOT NULL,
                        `verifiedAt` INTEGER NOT NULL,
                        `errorMessage` TEXT,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`modelId`)
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "waraq_studio.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
