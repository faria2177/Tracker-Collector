package com.trackercollector.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Record(
    val id: Long = 0,
    val serial: String,
    val name: String,
    val designation: String,
    val mobile: String,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * Local storage. The mobile number is UNIQUE, so the same person is never saved twice,
 * even when the same sheet is scanned again.
 */
class RecordDb(context: Context) : SQLiteOpenHelper(context, "tracker.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        createTable(db)
    }

    /** Mobile may be empty; a non-empty mobile is unique (partial unique index). */
    private fun createTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE records(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                serial TEXT NOT NULL DEFAULT '',
                name TEXT NOT NULL DEFAULT '',
                designation TEXT NOT NULL DEFAULT '',
                mobile TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL)"""
        )
        db.execSQL("CREATE UNIQUE INDEX idx_records_mobile ON records(mobile) WHERE mobile <> ''")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // v1 had "mobile NOT NULL UNIQUE" – rebuild so rows without a mobile are allowed.
            db.beginTransaction()
            try {
                db.execSQL("ALTER TABLE records RENAME TO records_old")
                createTable(db)
                db.execSQL(
                    "INSERT INTO records(id, serial, name, designation, mobile, created_at) " +
                        "SELECT id, serial, name, designation, mobile, created_at FROM records_old"
                )
                db.execSQL("DROP TABLE records_old")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    fun all(): List<Record> = readableDatabase.rawQuery(
        "SELECT id, serial, name, designation, mobile, created_at FROM records ORDER BY id", null
    ).use { c ->
        val list = ArrayList<Record>(c.count)
        while (c.moveToNext()) list += Record(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getLong(5))
        list
    }

    fun mobileExists(mobile: String): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM records WHERE mobile = ? LIMIT 1", arrayOf(mobile)
    ).use { it.moveToFirst() }

    /** Entry without a mobile: same name + designation already saved? */
    fun nameExists(name: String, designation: String, exceptId: Long = -1): Boolean {
        val key = key(name, designation)
        if (key == "|") return false
        return readableDatabase.rawQuery("SELECT id, name, designation FROM records", null).use { c ->
            var found = false
            while (c.moveToNext()) if (c.getLong(0) != exceptId && key(c.getString(1), c.getString(2)) == key) { found = true; break }
            found
        }
    }

    /** Duplicate check for any entry: by mobile, or by name + designation when mobile is empty. */
    fun isDuplicate(r: Record): Boolean =
        if (r.mobile.isNotBlank()) mobileExistsExcept(r.mobile, r.id) else nameExists(r.name, r.designation, r.id)

    private fun mobileExistsExcept(mobile: String, exceptId: Long): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM records WHERE mobile = ? AND id <> ? LIMIT 1", arrayOf(mobile, exceptId.toString())
    ).use { it.moveToFirst() }

    /** Returns false when it is a duplicate. */
    fun insert(r: Record): Boolean {
        if (isDuplicate(r)) return false
        val id = writableDatabase.insertWithOnConflict("records", null, values(r), SQLiteDatabase.CONFLICT_IGNORE)
        return id != -1L
    }

    /** Returns false when the new mobile number belongs to another record. */
    fun update(r: Record): Boolean = if (isDuplicate(r)) false else try {
        writableDatabase.update("records", values(r), "id = ?", arrayOf(r.id.toString())) > 0
    } catch (e: android.database.sqlite.SQLiteConstraintException) {
        false
    }

    fun delete(id: Long) = writableDatabase.delete("records", "id = ?", arrayOf(id.toString()))

    fun clear() = writableDatabase.delete("records", null, null)

    private fun values(r: Record) = ContentValues().apply {
        put("serial", r.serial)
        put("name", r.name)
        put("designation", r.designation)
        put("mobile", r.mobile)
        put("created_at", r.createdAt)
    }

    companion object {
        private fun key(name: String, designation: String) =
            name.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "") + "|" +
                designation.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")

        /** Normalises any Bangladeshi number to 01XXXXXXXXX, or null if invalid. */
        fun normalizeMobile(raw: String): String? {
            val d = raw.filter { it.isDigit() }
            Regex("(?:88)?(01[3-9]\\d{8})$").find(d)?.let { return it.groupValues[1] }
            // Written without the leading 0 (e.g. 1686556444) → add it back.
            Regex("^(?:88)?(1[3-9]\\d{8})$").find(d)?.let { return "0" + it.groupValues[1] }
            return null
        }
    }
}
