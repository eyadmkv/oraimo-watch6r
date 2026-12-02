package com.eyadmkv.watch6r

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate
import java.time.ZoneId

/** Local-only history. Nothing here is ever uploaded; only the live heart rate and steps are published. */
class HistoryDb(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "history.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE hr (ts INTEGER PRIMARY KEY, bpm INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE daily (day TEXT PRIMARY KEY, steps INTEGER, distance_m INTEGER, calories INTEGER, updated INTEGER)")
        db.execSQL("CREATE TABLE battery (ts INTEGER PRIMARY KEY, pct INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE sleep (day TEXT, seq INTEGER, code INTEGER, hour INTEGER, minute INTEGER, PRIMARY KEY(day, seq))")
        db.execSQL("CREATE TABLE workouts (start INTEGER PRIMARY KEY, end_ts INTEGER, type TEXT, steps INTEGER, distance_m INTEGER, calories INTEGER)")
    }

    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {}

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

    fun prune(keepDays: Int = 90, now: Long) {
        val cutoff = now - keepDays * 86_400L
        writableDatabase.delete("hr", "ts<?", arrayOf(cutoff.toString()))
        writableDatabase.delete("battery", "ts<?", arrayOf(cutoff.toString()))
    }

    fun clearAll() {
        val db = writableDatabase
        for (t in listOf("hr", "daily", "battery", "sleep", "workouts")) db.delete(t, null, null)
    }

    companion object {
        fun today(zone: ZoneId = ZoneId.systemDefault()): LocalDate = LocalDate.now(zone)
    }
}
