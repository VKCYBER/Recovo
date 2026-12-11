package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ScanSessionEntity::class,
        RecoveredFileEntity::class,
        MountedFolderEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class RecovoDatabase : RoomDatabase() {
    abstract fun recovoDao(): RecovoDao

    companion object {
        @Volatile
        private var INSTANCE: RecovoDatabase? = null

        fun getInstance(context: Context): RecovoDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    RecovoDatabase::class.java,
                    "recovo_offline_recovery.db"
                ).fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
