package com.newoether.agora.data.local.migration

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Every chat from before stays an ordinary one. */
val MIGRATION_60_61 = object : Migration(60, 61) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS chat_kinds (conversationId TEXT NOT NULL, assistant INTEGER NOT NULL,
            changedAt INTEGER NOT NULL, unsent INTEGER NOT NULL, PRIMARY KEY(conversationId))""")
    }
}
