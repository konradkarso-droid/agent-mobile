package com.uroboros.memory.judge

import com.uroboros.llm.GenerationEnd
import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.StickerDao
import com.uroboros.memory.nav.TestVerbs
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Очередь ночного суда не сводит слова разных людей о себе
 * ([JudgeRun] шапка, «Слова разных людей о себе тоже не судятся»): пара
 * «Пракс: Я не работаю по субботам» против «Я работаю по субботам» владельца
 * верна обеими сторонами, а промпт судьи не знает, кто сказал.
 *
 * Здесь проверяется ПРОВОДКА правила в очередь, а не само правило: правило
 * одно на проект и проверяется отдельно (RiskTriggerSpeakersTest). Форма
 * сборки — та же, что у JudgeRunTimeoutTest.
 */
class JudgeRunSpeakersTest {

    /** Таблица глаголов — как на телефоне (см. nav.TestVerbs): «о себе» считается по лицу глагола. */
    @Before
    fun verbs() = TestVerbs.install()

    private val owner = "tg:user:1"
    private val other = "tg:user:2"

    private val saved = mutableListOf<JudgeVerdict>()

    private fun records(speaker: String?) = listOf(
        Sticker(id = 1, content = "Я работаю по субботам.", createdAt = 100, source = SourceKind.USER_STATED.name),
        Sticker(id = 2, content = "Я не работаю по субботам.", createdAt = 200, source = SourceKind.USER_STATED.name, speaker = speaker),
    )

    private fun stickers(records: List<Sticker>) = proxy(StickerDao::class.java) { method, _ ->
        when (method.name) {
            "getExpired" -> emptyList<Sticker>()
            "getAll" -> records
            else -> error("Unexpected sticker call ${method.name}")
        }
    }

    private val verdicts = proxy(JudgeVerdictDao::class.java) { method, args ->
        when (method.name) {
            "forgetVerdictsOfDeletedStickers", "forgetOtherJudges" -> 0
            "judged" -> saved.count { it.firstId == args[0] && it.secondId == args[1] && it.loadFingerprint == args[2] }
            "put" -> { saved += args[0] as JudgeVerdict }
            else -> error("Unexpected verdict call ${method.name}")
        }
    }

    @Test
    fun `слова разных людей о себе в очередь не попадают`() = runBlocking {
        var calls = 0
        val report = judge(records(other), owner) { calls++; "2" }.run("test", 60_000)
        assertEquals(RunOutcome.NOTHING_TO_JUDGE, report.outcome)
        assertEquals(0, calls)
        assertEquals(0, report.judged)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `слова одного человека о себе судятся как прежде`() = runBlocking {
        var calls = 0
        val report = judge(records(null), owner) { calls++; "2" }.run("test", 60_000)
        assertEquals(RunOutcome.COMPLETED, report.outcome)
        // Пара судится дважды: А против Б и Б против А (MemoryJudge.judge).
        assertEquals(2, calls)
        assertEquals(1, report.judged)
        assertEquals(1, saved.size)
    }

    @Test
    fun `без ключа владельца его слова из канала — чужая персона, спор не судится`() = runBlocking {
        // Владелец не отмечен: обе записи по ключам — разные персоны, хотя
        // вторая и есть его собственная. Ошибка в безопасную сторону.
        var calls = 0
        val report = judge(records(owner), null) { calls++; "2" }.run("test", 60_000)
        assertEquals(RunOutcome.NOTHING_TO_JUDGE, report.outcome)
        assertEquals(0, calls)
        assertTrue(saved.isEmpty())
    }

    private fun judge(records: List<Sticker>, ownerKey: String?, answer: () -> String) = JudgeRun(
        { it() }, stickers(records), verdicts, object : MemoryJudge.Llm {
            override suspend fun answer(system: String, request: String) = answer()
        }, MemoryTimeouts(), null,
        ownerKey = { ownerKey },
    )

    private class MemoryTimeouts : JudgeTimeoutDao {
        private val rows = mutableMapOf<JudgePairIds, JudgeTimeout>()

        override suspend fun insertRow(row: JudgeTimeoutRow): Long {
            val timeout = JudgeTimeout(
                row.firstId, row.secondId, JudgeStage.valueOf(row.stage), row.lastAt, row.repeated, row.humanDispute,
            )
            return if (rows.putIfAbsent(JudgePairIds(row.firstId, row.secondId), timeout) == null) 1L else -1L
        }

        override suspend fun repeat(first: Long, second: Long, stage: JudgeStage, at: Long): Int {
            val key = JudgePairIds(first, second)
            val row = rows[key]?.takeUnless { it.repeated } ?: return 0
            rows[key] = row.copy(repeated = true, stage = stage, lastAt = at)
            return 1
        }

        override suspend fun all() = rows.values.toList()
        override suspend fun held() = rows.filterValues { it.repeated }.keys.toList()
        override suspend fun pendingReview() = rows.values.filter { it.repeated && it.humanDispute == null }
        override suspend fun forgetDeletedRecords() = Unit

        override suspend fun clearFirstTimeout(first: Long, second: Long) {
            val key = JudgePairIds(first, second)
            if (rows[key]?.repeated == false) rows.remove(key)
        }

        override suspend fun returnToQueue(first: Long, second: Long): Int {
            val key = JudgePairIds(first, second)
            val row = rows[key] ?: return 0
            if (!row.repeated || row.humanDispute != null) return 0
            rows.remove(key)
            return 1
        }

        override suspend fun review(first: Long, second: Long, dispute: Boolean): Int = error("Решение человека проверяет Room")
    }

    private fun <T : Any> proxy(type: Class<T>, call: (Method, Array<out Any?>) -> Any?): T =
        requireNotNull(type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            call(method, args ?: emptyArray())
        }))
}
