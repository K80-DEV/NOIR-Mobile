package com.newoether.agora.data.local.migration

import android.app.Application
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.ChatKind
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class Migration60To61Test {
    @Test fun existingChatsStayOrdinary() = runBlocking {
        var root = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (!File(root, "app/schemas").isDirectory) root = requireNotNull(root.parentFile)
        val schema = Json.parseToJsonElement(File(root,
            "app/schemas/com.newoether.agora.data.local.ChatDatabase/60.json").readText())
            .jsonObject.getValue("database").jsonObject
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.deleteDatabase(ChatDatabase.DB_NAME)
        val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(ChatDatabase.DB_NAME).callback(object : SupportSQLiteOpenHelper.Callback(60) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    schema.getValue("entities").jsonArray.forEach { entry ->
                        val table = entry.jsonObject
                        val name = table.getValue("tableName").jsonPrimitive.content
                        db.execSQL(table.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name))
                        table["indices"]?.jsonArray?.forEach {
                            db.execSQL(it.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name))
                        }
                    }
                    db.execSQL("""INSERT INTO conversations (id,title,lastUpdated,dataChangedAt,origin,graduated,draftText,hasUnreadGeneration)
                        VALUES ('c','Keep',5,5,'user',0,'',0)""")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build())
        try {
            helper.use { it.writableDatabase }
            val database = ChatDatabase.build(context)
            try {
                val kinds = database.chatKindDao()
                assertEquals("Keep", database.chatDao().getConversation("c")!!.title)
                assertFalse(kinds.isAssistant("c"))
                kinds.put(listOf(ChatKind("c", assistant = true, changedAt = 7)))
                assertTrue(kinds.hasAssistant())
            } finally { database.close() }
        } finally { context.deleteDatabase(ChatDatabase.DB_NAME) }
    }
}
