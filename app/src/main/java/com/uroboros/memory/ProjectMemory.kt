package com.uroboros.memory

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/** Снимок хранит только хэши файлов. Восстановимый индекс кодовых связей —
 * ресурс APK, эти таблицы — невоспроизводимые ставки и факты. Общая выдача
 * Sticker их не видит. Снимок разделяется ставками одной редакции. */
@Entity(tableName = "project_snapshots", primaryKeys = ["project", "revision"])
data class SourceSnapshot(val project: String, val revision: String, val hashes: String)

@Entity(tableName = "project_forecasts", primaryKeys = ["project", "revision", "symbol"])
data class ProjectForecast(val project: String, val revision: String, val symbol: String,
    val path: String, val digest: String, val expected: String, val limited: Boolean)

@Entity(tableName = "project_checks", primaryKeys = ["project", "revision", "symbol"])
data class ProjectCheck(val project: String, val revision: String, val symbol: String,
    val observed: String, val hit: String, val unchanged: String, val outside: String)

/** Один законченный цикл исправления, без исходников и stderr. Нет результата
 * сборки — нет образца. Поведенческие тесты пока не приходят с этого шва. */
@Entity(tableName = "code_repairs")
data class CodeRepair(@PrimaryKey val runId: String, val context: String,
    val beforeShape: String, val afterShape: String, val compiled: Boolean,
    val behavior: Boolean? = null)

@Dao
interface ProjectMemory {
    @Query("""SELECT p.* FROM project_forecasts p LEFT JOIN project_checks c
        ON p.project=c.project AND p.revision=c.revision AND p.symbol=c.symbol
        WHERE p.project=:project AND p.symbol=:symbol AND c.observed IS NULL""")
    suspend fun pending(project: String, symbol: String): List<ProjectForecast>

    @Query("SELECT hashes FROM project_snapshots WHERE project=:project AND revision=:revision")
    suspend fun hashes(project: String, revision: String): String?

    @Query("SELECT hit FROM project_checks WHERE project=:project AND symbol=:symbol ORDER BY rowid DESC LIMIT 32")
    suspend fun recent(project: String, symbol: String): List<String>

    @Insert suspend fun snapshot(row: SourceSnapshot)
    @Insert suspend fun forecast(row: ProjectForecast)
    @Insert suspend fun verify(row: ProjectCheck)
    @Insert suspend fun repair(row: CodeRepair)

    @Query("SELECT * FROM code_repairs WHERE context=:key ORDER BY rowid DESC LIMIT 32")
    suspend fun repairs(key: String): List<CodeRepair>

    // INSERT с ABORT, без REPLACE: гонка не должна переписать первую ставку.
    @Transaction
    suspend fun record(check: ProjectCheck?, plan: ProjectForecast?, source: SourceSnapshot?) {
        if (check != null) verify(check)
        if (plan != null) {
            require(source != null && source.project == plan.project && source.revision == plan.revision)
            val known = hashes(plan.project, plan.revision)
            if (known == null) snapshot(source) else require(known == source.hashes)
            check(pending(plan.project, plan.symbol).isEmpty()) { "Уже есть открытый прогноз" }
            forecast(plan)
        }
    }
}
