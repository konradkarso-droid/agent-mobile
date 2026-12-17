package com.uroboros.memory.judge

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.StickerDao
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Прогон суда не держит поток вызова — пины задачи SUD_NE_MAIN. ANR был от
 * того, что прогон крутился на главном потоке службы, и очередь пар в нём
 * же разбирала словарь начальных форм на каждую пару заново (стек
 * LemmaDictionary.collect ← analyze ← JudgeRun.run).
 *
 * ДВА ПИНА.
 *  - Кэш «о себе»: разбор записи (OwnCorrection.aboutSelf — словарь по
 *    каждому слову) считается один раз на запись, а не по два раза на каждую
 *    пару разных говорящих. «О себе» подставной, вызовы считаются — словарь
 *    здесь не нужен, важен счёт. Тот же пин показывает границу кэша: он
 *    живёт на ПОСТРОЕНИЕ очереди, а не на процесс — hasPending строит свою
 *    очередь и разбирает записи заново, и счёт от того честный.
 *  - Приостановка: пока суд ждёт модель, поток вызова свободен. Сердце на
 *    ТОМ ЖЕ единственном потоке продолжает тикать — суд, крутившийся на
 *    потоке без приостановок, заставил бы сердце молчать, и тест бы это
 *    поймал.
 *
 * Форма сборки — та же, что у JudgeRunSpeakersTest (прокси DAO, память
 * таймаутов, мгновенный судья «2»). Правило «слова разных людей о себе»
 * здесь подменено ответом подставного «о себе» и проверяется своей
 * формой в RiskTriggerSpeakersTest и JudgeRunSpeakersTest.
 */
class JudgeRunTest {

    /** Одна запись «Я работаю по субботам.» от говорящего [speaker]. */
    private fun records(speakers: List<String?>): List<Sticker> = speakers.mapIndexed { i, speaker ->
        Sticker(id = i.toLong() + 1, content = "Я работаю по субботам.", createdAt = 100L + i, source = SourceKind.USER_STATED.name, speaker = speaker)
    }

    private val saved = mutableListOf<JudgeVerdict>()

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

    /** Мгновенный судья, как в JudgeRunSpeakersTest: ответ «2» читается вердиктом. */
    private val instant = object : MemoryJudge.Llm {
        override suspend fun answer(system: String, request: String) = "2"
    }

    private fun judge(records: List<Sticker>, selfWord: (Sticker) -> Boolean, llm: MemoryJudge.Llm = instant): JudgeRun =
        JudgeRun({ it() }, stickers(records), verdicts, llm, MemoryTimeouts(), null, selfWord)

    @Test
    fun `кэш о себе - разбор один раз на запись, не на пару`() = runBlocking {
        val calls = AtomicInteger(0)
        // 4 записи одного говорящего, 4 другого: пар разных говорящих 16 —
        // без кэша «о себе» считалось бы по два разбора на каждую, 32 раза.
        val pool = records(listOf<String?>("tg:user:1", "tg:user:1", "tg:user:1", "tg:user:1", "tg:user:2", "tg:user:2", "tg:user:2", "tg:user:2"))
        val run = judge(pool, selfWord = { calls.incrementAndGet(); true })

        val report = run.run("test", 60_000)
        assertEquals(8, calls.get())
        // Слова одного говорящего судятся как прежде — кэш ничего не убрал:
        // 6 пар внутри каждой четвёрки, 12 вердиктов.
        assertEquals(RunOutcome.COMPLETED, report.outcome)
        assertEquals(12, report.judged)

        // Кэш — на построение очереди, не на процесс: своя очередь считает
        // записи заново, ещё 8 раз — не 0 и не 32.
        run.hasPending("test")
        assertEquals(16, calls.get())
    }

    @Test
    fun `run не держит поток вызова - сердце на том же потоке дышит`() = runBlocking {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val ticks = AtomicInteger(0)
            // Сердце — на том же единственном потоке, где идёт суд: пока суд
            // приостанавливается на ответах модели, оно тикает; суд, занявший
            // поток без приостановок, оставил бы его молчать.
            val heart = scope.launch { repeat(12) { delay(25); ticks.incrementAndGet() } }
            val slow = object : MemoryJudge.Llm {
                override suspend fun answer(system: String, request: String): String {
                    delay(100)
                    return "2"
                }
            }
            val court = scope.launch { judge(records(listOf(null, null)), { true }, slow).run("test", 60_000) }
            court.join()
            val during = ticks.get()
            heart.join()
            assertTrue("пока шёл суд, сердце тикало $during раз из 12 — поток вызова был занят", during >= 4)
        } finally {
            scope.cancel()
            dispatcher.close()
            executor.shutdownNow()
        }
    }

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
