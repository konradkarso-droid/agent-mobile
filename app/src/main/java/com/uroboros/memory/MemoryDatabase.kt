package com.uroboros.memory

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.uroboros.memory.dream.AgentRecallDao
import com.uroboros.memory.dream.ConclusionDao
import com.uroboros.memory.dream.ConclusionRow
import com.uroboros.memory.dream.DreamDao
import com.uroboros.memory.dream.DreamNightRow
import com.uroboros.memory.dream.DreamRow
import com.uroboros.memory.dream.DreamServedDao
import com.uroboros.memory.dream.FactMarkDao
import com.uroboros.memory.dream.FactMarkRow
import com.uroboros.memory.dream.FactPairDao
import com.uroboros.memory.dream.FactPairRow
import com.uroboros.memory.dream.MirrorDao
import com.uroboros.memory.dream.MirrorVariantRow
import com.uroboros.memory.judge.JudgeSieveDao
import com.uroboros.memory.judge.JudgeSieveRow
import com.uroboros.memory.judge.JudgeTimeout
import com.uroboros.memory.judge.JudgeTimeoutDao
import com.uroboros.memory.judge.JudgeVerdict
import com.uroboros.memory.judge.JudgeVerdictDao
import com.uroboros.util.TextFold

@Database(
    entities = [
        Sticker::class, ActionEvidence::class, LastStableSnapshot::class, JudgeVerdict::class,
        DreamRow::class, DreamNightRow::class, MirrorVariantRow::class, ConclusionRow::class, JudgeSieveRow::class,
        FactMarkRow::class, FactPairRow::class, JudgeTimeout::class,
    ],
