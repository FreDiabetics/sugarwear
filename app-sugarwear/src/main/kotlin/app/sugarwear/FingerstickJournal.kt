package app.sugarwear

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction

internal data class FingerstickEntry(
    val id: String,
    val value: String,
    val unit: String,
    val measuredAt: Long,
)

internal class FingerstickJournal(
    context: Context,
) : SQLiteOpenHelper(context, "fingersticks.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE fingersticks(id TEXT PRIMARY KEY, value TEXT NOT NULL, unit TEXT NOT NULL, measured_at INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Unsupported fingerstick journal migration $oldVersion -> $newVersion")
    }

    fun record(id: String, value: String, unit: String, measuredAt: Long) {
        writableDatabase.transaction {
            val exists = rawQuery("SELECT 1 FROM fingersticks WHERE id = ?", arrayOf(id)).use { it.moveToFirst() }
            if (!exists) insertOrThrow("fingersticks", null, values(id, value, unit, measuredAt))
        }
    }

    fun entries(since: Long = Long.MIN_VALUE): List<FingerstickEntry> =
        readableDatabase
            .query(
                "fingersticks",
                arrayOf("id", "value", "unit", "measured_at"),
                "measured_at >= ?",
                arrayOf(since.toString()),
                null,
                null,
                "measured_at DESC, id",
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(FingerstickEntry(cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getLong(3)))
                    }
                }
            }

    fun update(id: String, value: String, unit: String, measuredAt: Long): Boolean =
        writableDatabase.update("fingersticks", values(id, value, unit, measuredAt), "id = ?", arrayOf(id)) == 1

    fun delete(id: String): Boolean =
        writableDatabase.delete("fingersticks", "id = ?", arrayOf(id)) == 1

    private fun values(id: String, value: String, unit: String, measuredAt: Long): ContentValues =
        ContentValues().apply {
            put("id", id)
            put("value", value)
            put("unit", unit)
            put("measured_at", measuredAt)
        }
}
