package com.newoether.agora.data.local.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Existing tasks stay on this phone and use the backup models for all tasks. */
val MIGRATION_59_60 = object : Migration(59, 60) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE tasks ADD COLUMN backupModels TEXT")
        db.execSQL("ALTER TABLE tasks ADD COLUMN runsOn TEXT NOT NULL DEFAULT 'phone'")
        db.execSQL("ALTER TABLE tasks ADD COLUMN serverJson TEXT")
    }
}
