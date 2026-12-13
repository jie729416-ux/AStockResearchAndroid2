package com.astock.research

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Indexed local store for historical daily bars.
 * The original SharedPreferences JSON is imported once and then retired.
 * Each row keeps the original JSON payload so source/adjustment metadata survives migration.
 */
internal class HistoricalBarStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "historical_bars.db", null, 1) {

    companion object {
        private const val TABLE = "daily_bars"
        private const val MIGRATED_KEY = "historical_bars_sqlite_migrated"
        @Volatile private var instance: HistoricalBarStore? = null

        fun from(context: Context): HistoricalBarStore =
            instance ?: synchronized(this) {
                instance ?: HistoricalBarStore(context.applicationContext).also { instance = it }
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE $TABLE (" +
                "code TEXT NOT NULL, trade_date TEXT NOT NULL, payload TEXT NOT NULL, " +
                "PRIMARY KEY(code, trade_date))"
        )
        db.execSQL("CREATE INDEX idx_daily_bars_date ON $TABLE(trade_date)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Keep this table forward-compatible; future schema changes must use explicit migrations.
    }

    @Synchronized
    private fun migrateLegacyIfNeeded(prefs: SharedPreferences) {
        if (prefs.getBoolean(MIGRATED_KEY, false)) return
        val raw = prefs.getString("historical_bars", "[]") ?: "[]"
        val rows = JSONArray(raw)
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val code = row.optString("code")
                val date = row.optString("date")
                if (code.isBlank() || date.isBlank()) continue
                val values = ContentValues().apply {
                    put("code", code)
                    put("trade_date", date)
                    put("payload", row.toString())
                }
                db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        prefs.edit().putBoolean(MIGRATED_KEY, true).remove("historical_bars").commit()
    }

    @Synchronized
    fun readAllJson(prefs: SharedPreferences): String {
        migrateLegacyIfNeeded(prefs)
        val result = JSONArray()
        readableDatabase.rawQuery(
            "SELECT payload FROM $TABLE ORDER BY code, trade_date", null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.put(JSONObject(cursor.getString(0)))
            }
        }
        return result.toString()
    }

    /** Read one security's bars through the composite primary-key index. */
    @Synchronized
    fun readCodeJson(code: String, prefs: SharedPreferences): String {
        migrateLegacyIfNeeded(prefs)
        val result = JSONArray()
        readableDatabase.rawQuery(
            "SELECT payload FROM $TABLE WHERE code = ? ORDER BY trade_date",
            arrayOf(code.trim())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.put(JSONObject(cursor.getString(0)))
            }
        }
        return result.toString()
    }

    @Synchronized
    fun coverageSummary(prefs: SharedPreferences, expectedSecurities: Int = 0): String {
        migrateLegacyIfNeeded(prefs)
        var securities = 0
        var rows = 0
        var latest = ""
        readableDatabase.rawQuery(
            "SELECT COUNT(DISTINCT code), COUNT(*), MAX(trade_date) FROM $TABLE", null
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                securities = cursor.getInt(0)
                rows = cursor.getInt(1)
                latest = cursor.getString(2).orEmpty()
            }
        }
        val coverage = if (expectedSecurities > 0) " · 覆盖率 ${(securities * 100.0 / expectedSecurities).coerceAtMost(100.0).let { String.format(Locale.US, "%.1f", it) }}%（$securities/$expectedSecurities）" else ""
        return "$securities 只股票 · $rows 条日线 · 最新 $latest$coverage"
    }

    @Synchronized
    fun replaceAllJson(raw: String, prefs: SharedPreferences) {
        val rows = JSONArray(raw)
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE, null, null)
            insertRows(db, rows)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        prefs.edit().putBoolean(MIGRATED_KEY, true).remove("historical_bars").commit()
    }

    @Synchronized
    fun upsertJson(raw: String, prefs: SharedPreferences) {
        migrateLegacyIfNeeded(prefs)
        val rows = JSONArray(raw)
        val db = writableDatabase
        db.beginTransaction()
        try {
            insertRows(db, rows)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        prefs.edit().putBoolean(MIGRATED_KEY, true).remove("historical_bars").commit()
    }

    private fun insertRows(db: SQLiteDatabase, rows: JSONArray) {
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val code = row.optString("code")
            val date = row.optString("date")
            if (code.isBlank() || date.isBlank()) continue
            val values = ContentValues().apply {
                put("code", code)
                put("trade_date", date)
                put("payload", row.toString())
            }
            db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }
}
