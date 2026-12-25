package com.eyadmkv.watch6r

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate
import java.time.ZoneId

/** Local-only history. Nothing here is ever uploaded; only the live heart rate and steps are published. */
class HistoryDb(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "history.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        for (sql in TABLES) db.execSQL(sql)
    }

    /** Version 2 adds the two step-7 tables; every table before them is unchanged. */
    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {
        if (o < 2) for (sql in TABLES.drop(5)) db.execSQL(sql)
    }

    data class HrPoint(val ts: Long, val bpm: Int)
    data class Day(val day: LocalDate, val steps: Int, val distanceM: Int, val calories: Int)

    fun addHeartRate(ts: Long, bpm: Int) {
        writableDatabase.insertWithOnConflict("hr", null, ContentValues().apply { put("ts", ts); put("bpm", bpm) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Keep a sample at most every [minGapS] seconds so a 1 Hz stream does not grow the file forever. */
    fun addHeartRateThrottled(ts: Long, bpm: Int, minGapS: Long = 10) {
        val last = readableDatabase.rawQuery("SELECT MAX(ts) FROM hr", null).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L }
        if (ts - last >= minGapS) addHeartRate(ts, bpm)
    }

    fun heartRateSince(sinceTs: Long): List<HrPoint> =
        readableDatabase.rawQuery("SELECT ts,bpm FROM hr WHERE ts>=? ORDER BY ts", arrayOf(sinceTs.toString())).use {
            buildList { while (it.moveToNext()) add(HrPoint(it.getLong(0), it.getInt(1))) }
        }

    fun putDay(day: LocalDate, steps: Int, distanceM: Int, calories: Int, now: Long) {
        writableDatabase.insertWithOnConflict("daily", null, ContentValues().apply {
            put("day", day.toString()); put("steps", steps); put("distance_m", distanceM); put("calories", calories); put("updated", now)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun days(count: Int): List<Day> =
        readableDatabase.rawQuery("SELECT day,steps,distance_m,calories FROM daily ORDER BY day DESC LIMIT ?", arrayOf(count.toString())).use {
            buildList { while (it.moveToNext()) add(Day(LocalDate.parse(it.getString(0)), it.getInt(1), it.getInt(2), it.getInt(3))) }
        }.reversed()

    fun addBattery(ts: Long, pct: Int) {
        writableDatabase.insertWithOnConflict("battery", null, ContentValues().apply { put("ts", ts); put("pct", pct) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun batterySince(sinceTs: Long): List<HrPoint> =
        readableDatabase.rawQuery("SELECT ts,pct FROM battery WHERE ts>=? ORDER BY ts", arrayOf(sinceTs.toString())).use {
            buildList { while (it.moveToNext()) add(HrPoint(it.getLong(0), it.getInt(1))) }
        }

    fun putSleep(day: LocalDate, stages: List<SleepStage>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("sleep", "day=?", arrayOf(day.toString()))
            stages.forEachIndexed { i, s ->
                db.insert("sleep", null, ContentValues().apply {
                    put("day", day.toString()); put("seq", i); put("code", s.code); put("hour", s.hour); put("minute", s.minute)
                })
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun sleep(day: LocalDate): List<SleepStage> =
        readableDatabase.rawQuery("SELECT code,hour,minute FROM sleep WHERE day=? ORDER BY seq", arrayOf(day.toString())).use {
            buildList { while (it.moveToNext()) add(SleepStage(it.getInt(0), Decoders.sleepName(it.getInt(0)), it.getInt(1), it.getInt(2))) }
        }

    fun putWorkouts(list: List<Workout>) {
        val db = writableDatabase
        for (w in list) db.insertWithOnConflict("workouts", null, ContentValues().apply {
            put("start", w.startEpoch); put("end_ts", w.endEpoch); put("type", w.name); put("steps", w.steps); put("distance_m", w.distanceM); put("calories", w.calories)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun workouts(limit: Int = 20): List<Workout> =
        readableDatabase.rawQuery("SELECT start,end_ts,type,steps,distance_m,calories FROM workouts ORDER BY start DESC LIMIT ?", arrayOf(limit.toString())).use {
            buildList { while (it.moveToNext()) add(Workout(it.getLong(0), it.getLong(1), 0, 0, 0, it.getString(2), it.getLong(3), it.getLong(4), it.getInt(5))) }
        }

    // -- step 7: blood oxygen and stress ---------------------------------------------------------

    /** Readings the band stored, keyed on the moment they were taken; a repeat replaces the old row. */
    fun putSpo2(readings: List<Spo2Reading>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (r in readings) db.insertWithOnConflict("spo2", null, ContentValues().apply {
                put("ts", r.atMs / 1000); put("pct", r.percent)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun spo2Since(sinceMs: Long): List<Spo2Reading> =
        readableDatabase.rawQuery("SELECT pct,ts FROM spo2 WHERE ts>=? ORDER BY ts", arrayOf((sinceMs / 1000).toString())).use {
            buildList { while (it.moveToNext()) add(Spo2Reading(it.getInt(0), it.getLong(1) * 1000)) }
        }

    fun putStress(readings: List<StressReading>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (r in readings) db.insertWithOnConflict("stress", null, ContentValues().apply {
                put("ts", r.atMs / 1000); put("score", r.score)
            }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** A scheduled day series: one value per 30 minutes from midnight. A 0 slot is no reading and is skipped. */
    fun putStressDay(day: LocalDate, values: List<Int>, zone: ZoneId = ZoneId.systemDefault()) {
        val base = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val db = writableDatabase
        db.beginTransaction()
        try {
            values.forEachIndexed { i, v ->
                if (v in 1..100) db.insertWithOnConflict("stress", null, ContentValues().apply {
                    put("ts", (base + i * 1_800_000L) / 1000); put("score", v)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun stressSince(sinceMs: Long): List<StressReading> =
        readableDatabase.rawQuery("SELECT score,ts FROM stress WHERE ts>=? ORDER BY ts", arrayOf((sinceMs / 1000).toString())).use {
            buildList { while (it.moveToNext()) add(StressReading(it.getInt(0), it.getLong(1) * 1000)) }
        }

    fun prune(keepDays: Int = 90, now: Long) {
        val cutoff = now - keepDays * 86_400L
        for (t in listOf("hr", "battery", "spo2", "stress")) writableDatabase.delete(t, "ts<?", arrayOf(cutoff.toString()))
    }

    fun clearAll() {
        val db = writableDatabase
        for (t in listOf("hr", "daily", "battery", "sleep", "workouts", "spo2", "stress")) db.delete(t, null, null)
    }

    companion object {
        /** Schema in creation order: onUpgrade adds everything after the first five. */
        private val TABLES = listOf(
            "CREATE TABLE hr (ts INTEGER PRIMARY KEY, bpm INTEGER NOT NULL)",
            "CREATE TABLE daily (day TEXT PRIMARY KEY, steps INTEGER, distance_m INTEGER, calories INTEGER, updated INTEGER)",
            "CREATE TABLE battery (ts INTEGER PRIMARY KEY, pct INTEGER NOT NULL)",
            "CREATE TABLE sleep (day TEXT, seq INTEGER, code INTEGER, hour INTEGER, minute INTEGER, PRIMARY KEY(day, seq))",
            "CREATE TABLE workouts (start INTEGER PRIMARY KEY, end_ts INTEGER, type TEXT, steps INTEGER, distance_m INTEGER, calories INTEGER)",
            "CREATE TABLE spo2 (ts INTEGER PRIMARY KEY, pct INTEGER NOT NULL)",
            "CREATE TABLE stress (ts INTEGER PRIMARY KEY, score INTEGER NOT NULL)",
        )

        fun today(zone: ZoneId = ZoneId.systemDefault()): LocalDate = LocalDate.now(zone)
    }
}
