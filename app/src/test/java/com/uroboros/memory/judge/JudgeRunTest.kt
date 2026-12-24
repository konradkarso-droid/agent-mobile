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

    /** Ни устройство, ни рабочие DAO здесь не открываются. Ограничение относится
     * к каждой отдельной записи, а ответ судьи проверяет оба порядка. */
    @Test fun lengthLimitIsPerMemoryRecord() = runBlocking {
        val rows = records(List(3) { "tg:user:1" }).mapIndexed { i, item ->
            item.copy(content = item.content.padEnd(1499 + i, 'а'))
        }
        val requests = mutableListOf<String>()
        val llm = object : MemoryJudge.Llm {
            override suspend fun answer(system: String, request: String): String {
                requests += request
                return "2"
            }
        }
        val report = judge(rows, { true }, llm).run("length", 60_000)
        assertEquals(listOf(3L), report.tooLong)
        assertEquals(1, report.judged)
        assertEquals(listOf(
            MemoryJudge.request(rows[0].content, rows[1].content),
            MemoryJudge.request(rows[1].content, rows[0].content),
        ), requests)
    }

    /** Фиксируем действующее правило повторного рассмотрения. Изменение его
     * требует отдельного решения, включая судьбу уже сохранённых вердиктов. */
    @Test fun voteAndPendingAreMeasuredSeparately() = runBlocking {
        for (pair in listOf("11", "14", "41", "44", "12", "21", "1?", "?1")) {
            saved.clear()
            var calls = 0
            val mock = object : MemoryJudge.Llm {
                override suspend fun answer(system: String, request: String) = pair[calls++].toString()
            }
            val run = judge(records(listOf("owner", "owner")), { true }, mock)
            val report = run.run("case", 60_000)
            val expected = when {
                '?' in pair -> null
                pair == "11" -> "DISPUTE"
                else -> "NO_DISPUTE"
            }
            assertEquals(pair, 2, calls)
            assertEquals(pair, expected == null, run.hasPending("case"))
            assertEquals(pair, if (expected == null) 0 else 1, saved.size)
            assertEquals(pair, expected, saved.singleOrNull()?.verdict)
            assertEquals(pair, if (pair == "11") 1 else 0, report.disputes)
        }
    }

    /** Только наблюдение над отвергнутыми парами, без второго вызова суда.
     * Ровно три буквы, без сокращения слов до основы. */
    private fun shortWords(text: String): Set<String> =
        text.lowercase().split(Regex("""[^\p{L}\p{N}]+"""))
            .filter { it.length == 3 && it.all(Char::isLetter) && it !in com.uroboros.memory.STOP_WORDS }
            .mapTo(mutableSetOf()) { com.uroboros.util.TextFold.fold(it) }

    /** Все учебные пары из репозитория проходят отдельно, с одним автором.
     * Печатный ответ фиксирован. Здесь измеряется только проход до судьи. */
    @Test fun measureTrainingPairsBeforeModel() = runBlocking {
        val folder = listOf("../docs/pryamoy_sud", "docs/pryamoy_sud").map { java.io.File(it) }
            .first { it.resolve("pary_sud.json").isFile }
        var total = 0
        var disputes = 0
        var missed = 0
        for ((file, groups) in listOf(
            "pary_sud.json" to listOf("1", "2", "3"),
            "pary_repliki.json" to listOf("spor", "razv", "sogl", "nesv"),
        )) {
            val data = org.json.JSONObject(folder.resolve(file).readText())
            for (key in groups) {
                val group = data.getJSONArray(key)
                var arrived = 0
                var lexical = 0
                var excluded = 0
                var extra = 0
                for (i in 0 until group.length()) {
                    saved.clear()
                    val pair = group.getJSONArray(i)
                    val rows = records(listOf("owner", "owner")).mapIndexed { n, row ->
                        row.copy(content = pair.getString(n))
                    }
                    val report = judge(rows, { true }).run("case", 60_000)
                    assertEquals(if (report.judged == 0) RunOutcome.NOTHING_TO_JUDGE
                        else RunOutcome.COMPLETED, report.outcome)
                    assertTrue(report.tooLong.isEmpty())
                    val notStatement = if (report.onlyQuestions.isNotEmpty() ||
                        report.onlyRequests.isNotEmpty() || report.onlySocial.isNotEmpty()) 1 else 0
                    assertEquals("$file $key $i", 1, report.judged + report.outsideSieve + notStatement)
                    if (report.outsideSieve == 1) {
                        val shared = shortWords(rows[0].content).intersect(shortWords(rows[1].content))
                        if (shared.isNotEmpty()) extra++
                    }
                    lexical += report.outsideSieve
                    excluded += notStatement
                    assertEquals(report.judged, saved.size)
                    arrived += report.judged
                }
                total += group.length()
                if (key == "1" || key == "spor") {
                    disputes += group.length()
                    missed += group.length() - arrived
                }
                println("M04 $file $key reached=$arrived lexical=$lexical excluded=$excluded extra=$extra total=${group.length()}")
            }
        }
        assertEquals(233, total)
        assertEquals(75, disputes)
        println("M04 disputes=$disputes missedBeforeModel=$missed")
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
