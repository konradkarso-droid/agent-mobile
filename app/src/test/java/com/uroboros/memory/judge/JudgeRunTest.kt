package com.uroboros.memory.judge

import com.uroboros.memory.SourceKind
import com.uroboros.memory.Sticker
import com.uroboros.memory.StickerDao
import com.uroboros.memory.judge.lab.CourtComparison
import com.uroboros.memory.judge.lab.CourtStudy
import com.uroboros.memory.judge.lab.CourtTransfer
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.Meaning
import com.uroboros.memory.nav.SemanticFeatures
import com.uroboros.memory.nav.TestVerbs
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
            if (expected != null) assertEquals(pair, saved.single().let { it.forward + it.backward })
            assertEquals(pair, if (pair == "11") 1 else 0, report.disputes)
        }
    }

    /** Наибольшая очередь для десяти записей одной темы. Все старые
     * вердикты неопределённые. В ответ на новый факт модель получает
     * только новые двойки, контекст третьей записи в запрос не попадает. */
    @Test fun measureUnclearPairsWhenNewInformationArrives() = runBlocking {
        val history = records(List(12) { "tg:user:1" }).mapIndexed { i, row ->
            row.copy(content = when (i) {
                10 -> "Лимонад остыл."
                11 -> "Корабль стоит у второго причала."
                else -> "Корабль стоит у причала номер ${i + 1}."
            })
        }
        val calls = mutableListOf<String>()
        val llm = object : MemoryJudge.Llm {
            override suspend fun answer(system: String, request: String): String {
                calls += request
                if (history.last().content !in request) return "4"
                return if (history[0].content in request) "1" else "2"
            }
        }
        val rows = history.take(10).toMutableList()
        val run = judge(rows, { true }, llm)
        assertEquals(45, run.run("case", 60_000).judged)
        assertEquals(90, calls.size)
        val old = saved.toList()
        assertEquals(45, old.size)
        assertTrue(old.all { it.forward == "4" && it.backward == "4" && it.verdict == "NO_DISPUTE" })
        calls.clear()
        assertFalse(run.hasPending("case"))
        assertEquals(RunOutcome.NOTHING_TO_JUDGE, run.run("case", 60_000).outcome)
        rows += history[10]
        assertEquals(RunOutcome.NOTHING_TO_JUDGE, run.run("case", 60_000).outcome)
        assertTrue(calls.isEmpty())
        rows += history.last()
        val report = run.run("case", 60_000)
        assertEquals(10, report.judged)
        assertEquals(1, report.disputes)
        assertEquals(0, report.remaining)
        val expected = history.take(10).flatMap {
            listOf(MemoryJudge.request(it.content, history.last().content),
                MemoryJudge.request(history.last().content, it.content))
        }
        assertEquals(expected.sorted(), calls.sorted())
        assertEquals(old, saved.take(old.size))
        assertEquals(55, saved.size)
        assertEquals(RunOutcome.NOTHING_TO_JUDGE, run.run("case", 60_000).outcome)
        assertEquals(20, calls.size)
        println("M04 old=${old.size} new=${report.judged} calls=${calls.size} pending=${report.remaining}")
    }

    /** Реальная очередь по общему слову даёт шанс и уточнению, и соседней
     * теме. Четвёрку можно узнать по цифрам сохранённого решения. */
    @Test fun topicMatchDoesNotDetermineWhichInformationWasMissing() = runBlocking {
        for (next in listOf("С мая я работаю только по первой субботе месяца.", "По субботам я хожу в бассейн.")) {
            saved.clear()
            val old = records(List(2) { "tg:user:1" }).toMutableList()
            old[1] = old[1].copy(content = "Я не работаю по субботам.")
            var calls = 0
            val llm = object : MemoryJudge.Llm {
                override suspend fun answer(system: String, request: String): String {
                    calls++
                    return when (calls) {
                        1 -> "1"
                        2 -> "4"
                        else -> {
                            assertTrue(next in request)
                            "2"
                        }
                    }
                }
            }
            val run = judge(old, { true }, llm)
            assertEquals(1, run.run("case", 60_000).judged)
            val original = saved.single()
            assertEquals("14", original.forward + original.backward)
            assertEquals("NO_DISPUTE", original.verdict)
            old += old.first().copy(id = 3, createdAt = 300, content = next)
            assertEquals(next, 2, run.run("case", 60_000).judged)
            assertEquals(6, calls)
            assertEquals(original, saved.first())
            assertEquals(setOf(1L to 3L, 2L to 3L), saved.drop(1).map { it.firstId to it.secondId }.toSet())
        }
    }

    /** Совместимые свойства тоже могут быть разными. Даже узкое правило
     * предлагает кандидата, но не устанавливает противоречие. */
    @Test fun differentAdjectivesMayDescribeTheSameCat() {
        assertNull(JudgeSieve.ring("Кот белый.", "Кот пушистый."))
        assertTrue("twoWords" in alternatives("Кот белый.", "Кот пушистый."))
    }

    /** Прибавка к обычному отбору. Словарь и векторы загружаются в тесте,
     * на рабочее решение фильтра и на число запросов не влияют. */
    private val features by lazy { SemanticFeatures(TestVerbs.vectors, TestVerbs.lemmas) }
    private val tokens = Regex("""[\p{L}]+""")

    private fun nouns(text: String): List<SemanticFeatures.Word> {
        val forms = tokens.findAll(text.lowercase()).map { it.value }
            .filter { it.length >= 3 && it !in com.uroboros.memory.STOP_WORDS }
        return features.words(forms.asIterable()).filter { it.noun }
    }

    private fun adjectives(text: String) = tokens.findAll(text.lowercase())
        .flatMap { TestVerbs.lemmas.analyze(it.value).asSequence() }
        .filter { it.partOfSpeech in setOf("ADJF", "ADJS") && "Apro" !in it.tags }
        .map { it.lemma }.toSet()

    private fun alternatives(a: String, b: String): Set<String> {
        val left = nouns(a)
        val right = nouns(b)
        val adjectiveA = adjectives(a)
        val adjectiveB = adjectives(b)
        val shared = left.any { x -> right.any { y -> x.lemma == y.lemma } }
        return buildSet {
            if (left.any { x -> x.surface.length == 3 && right.any { it.surface == x.surface } }) add("shortNoun")
            if (shared) add("noun")
            if (shared && (adjectiveA - adjectiveB).isNotEmpty() && (adjectiveB - adjectiveA).isNotEmpty()) {
                add("attribute")
                if (tokens.findAll(a).count() == 2 && tokens.findAll(b).count() == 2) add("twoWords")
            }
            if (left.any { x -> right.any { y -> features.score(x, y) >= Meaning.NOUN_CLOSE } }) add("vector")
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
    @Test fun measureTrainingPairsBeforeModel() = withDictionaries {
        val folder = listOf("../docs/pryamoy_sud", "docs/pryamoy_sud").map { java.io.File(it) }
            .first { it.resolve("pary_sud.json").isFile }
        var total = 0
        var disputes = 0
        var missed = 0
        val selection = mutableMapOf<Boolean, MutableList<CourtSelection.Count>>()
        val addedDisputes = sortedMapOf<String, Int>()
        val addedOthers = sortedMapOf<String, Int>()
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
                val added = sortedMapOf<String, Int>()
                for (i in 0 until group.length()) {
                    saved.clear()
                    val pair = group.getJSONArray(i)
                    val rows = records(listOf(null, null)).mapIndexed { n, row ->
                        row.copy(content = pair.getString(n))
                    }
                    val shadow = CourtShadow()
                    val report = JudgeRun({ it() }, stickers(rows), verdicts, instant, MemoryTimeouts(),
                        shadow = shadow).run("case", 60_000)
                    val stats = shadow.selection.measure(features, 0, { true }, { 0 })
                    assertEquals(report.outsideSieve.toLong(), stats.total)
                    selection.getOrPut(key == "1" || key == "spor") { mutableListOf() }.add(stats)
                    assertEquals(if (report.judged == 0) RunOutcome.NOTHING_TO_JUDGE
                        else RunOutcome.COMPLETED, report.outcome)
                    assertTrue(report.tooLong.isEmpty())
                    val notStatement = if (report.onlyQuestions.isNotEmpty() ||
                        report.onlyRequests.isNotEmpty() || report.onlySocial.isNotEmpty()) 1 else 0
                    assertEquals("$file $key $i", 1, report.judged + report.outsideSieve + notStatement)
                    if (report.outsideSieve == 1) {
                        val shared = shortWords(rows[0].content).intersect(shortWords(rows[1].content))
                        if (shared.isNotEmpty()) extra++
                        for (name in alternatives(rows[0].content, rows[1].content)) {
                            added[name] = (added[name] ?: 0) + 1
                        }
                    }
                    lexical += report.outsideSieve
                    excluded += notStatement
                    assertEquals(report.judged, saved.size)
                    arrived += report.judged
                }
                total += group.length()
                val dispute = key == "1" || key == "spor"
                val sums = if (dispute) addedDisputes else addedOthers
                for ((name, count) in added) sums[name] = (sums[name] ?: 0) + count
                if (dispute) {
                    disputes += group.length()
                    missed += group.length() - arrived
                }
                println("M04 $file $key reached=$arrived lexical=$lexical excluded=$excluded extra=$extra added=$added total=${group.length()}")
            }
        }
        assertEquals(233, total)
        assertEquals(75, disputes)
        assertEquals(14, missed)
        assertEquals(mapOf("shortNoun" to 2, "noun" to 3, "attribute" to 2, "twoWords" to 2, "vector" to 6), addedDisputes)
        assertEquals(mapOf("shortNoun" to 2, "noun" to 5, "attribute" to 2, "vector" to 14), addedOthers)
        for ((conflict, counts) in selection) {
            val rejected = counts.sumOf { it.total }
            val checked = counts.sumOf { it.checked }
            val shared = counts.sumOf { it.shared }
            val personal = counts.sumOf { it.personal }
            val extra = counts.sumOf { it.other }
            assertEquals(rejected, checked.toLong())
            assertEquals(if (conflict) listOf(3, 2, 1) else listOf(5, 2, 7), listOf(shared, personal, extra))
            println("M04 shadow conflict=$conflict outside=$rejected checked=$checked shared=$shared personal=$personal other=$extra")
        }
        println("M04 disputes=$disputes missedBeforeModel=$missed")
    }

    @Test fun skippedTopicsDoNotChangeTheQueueOrCreateLessons() = runBlocking {
        val rows = listOf("Я пропустил беседу целиком.", "Я участвовал в разговоре с самого начала.",
            "Я не пропустил беседу целиком.").mapIndexed { i, text ->
                Sticker(id = i + 1L, content = text, createdAt = i + 1L)
            }
        val requests = mutableListOf<String>()
        val llm = object : MemoryJudge.Llm {
            override suspend fun answer(system: String, request: String): String {
                requests += request
                return "2"
            }
        }
        val baseline = judge(rows, { true }, llm).run("equal", 60_000)
        val before = requests.toList()
        val decisions = saved.map { Triple(it.firstId, it.secondId, it.verdict) }
        requests.clear()
        saved.clear()
        val shadow = CourtShadow()
        val active = JudgeRun({ it() }, stickers(rows), verdicts, llm, MemoryTimeouts(), shadow = shadow)
        assertTrue(active.hasPending("equal"))
        val actual = active.run("equal", 60_000)
        assertFalse(active.hasPending("equal"))
        val stats = shadow.selection.measure(features, 0, { true }, { 0 })
        assertEquals(2L, stats.total)
        assertEquals(2, stats.personal)
        assertEquals(0, stats.shared + stats.other)
        assertEquals(actual.outsideSieve.toLong(), stats.total)
        assertEquals(baseline.copy(spentMs = actual.spentMs), actual)
        assertEquals(before, requests)
        assertEquals(2, requests.size)
        assertEquals(decisions, saved.map { Triple(it.firstId, it.secondId, it.verdict) })
        assertTrue(shadow.observations.isEmpty())
    }

    @Test fun interruptedJudgeRetainsEarlySelectionWithoutCallingTheModelAgain() = runBlocking {
        val rows = listOf("Кот белый.", "Я сегодня читаю журнал.", "Я сегодня не читаю журнал.")
            .mapIndexed { i, text -> Sticker(id = i + 1L, content = text, createdAt = i + 1L) }
        val events = mutableListOf<String>()
        val observer = CourtShadow { sample ->
            events += "отбор"
            sample.measure(features, 0L, { true }, { 0L })
        }
        val runner = JudgeRun({ events += "суд"; it() }, stickers(rows), verdicts, instant,
            MemoryTimeouts(), shadow = observer)
        assertTrue(runner.hasPending("limited"))
        assertTrue(events.isEmpty())
        val result = runner.run("limited", 60_000)
        assertEquals(listOf("отбор", "суд"), events)
        assertEquals(result.outsideSieve.toLong(), observer.measured!!.total)
        assertEquals(2, observer.measured!!.checked)
        saved.clear()
        events.clear()
        val interrupted = CourtShadow { sample ->
            events += "отбор"
            sample.measure(features, 0L, { true }, { 0L })
        }
        val stopped = JudgeRun({ events += "остановка"; throw JudgeGenerationException(
            "остановка", com.uroboros.llm.GenerationEnd.WATCHDOG_CRITICAL) }, stickers(rows), verdicts,
            instant, MemoryTimeouts(), shadow = interrupted)
        assertEquals(RunOutcome.INTERRUPTED, stopped.run("limited", 60_000).outcome)
        assertEquals(listOf("отбор", "остановка"), events)
        assertEquals(2, interrupted.measured!!.checked)
        assertTrue(interrupted.observations.isEmpty())
        assertTrue(saved.isEmpty())
    }

    @Test fun earlyMeasurementSharesTimeAndPropagatesCancellation() {
        val a = Sticker(id = 1, content = "Кот белый.")
        val b = Sticker(id = 2, content = "Кот пушистый.")
        val observer = CourtShadow { it.measure(features, 0L, { true }, { 0L }) }
        observer.selection.outside(a, b)
        var tick = 0L
        observer.queueReady { tick++ * CourtShadow.BUDGET_NS }
        observer.saved(a, b, '1', '1', MemoryJudge.Verdict.DISPUTE.name)
        assertEquals(1, observer.measured!!.checked)
        assertEquals(0, observer.review(TestVerbs.lemmas, null, { true }, { 0L }).checked)
        val failed = CourtShadow { error("Нет словаря") }
        failed.queueReady()
        assertNull(failed.measured)
        try {
            CourtShadow { throw java.util.concurrent.CancellationException() }.queueReady()
            error("Отмена потеряна")
        } catch (_: java.util.concurrent.CancellationException) { }
    }

    @Test fun equalLimitsCountOverlapInSampleOrderWithoutSavingTexts() {
        val noun = "Кот белый." to "Кот пушистый."
        val wide = "Лекарство закончилось." to "Этого препарата осталось много."
        val none = "Мне сейчас удобно." to "Мне сейчас неудобно."
        fun compare(vararg rows: Pair<String, String>): CourtSelection.Count {
            val selection = CourtSelection()
            rows.forEachIndexed { i, (a, b) ->
                selection.outside(Sticker(id = i * 2L + 1, content = a), Sticker(id = i * 2L + 2, content = b))
            }
            return selection.measure(features, 25_000_000L, { true }, { 0 })
        }
        val mixed = compare(none, wide, noun, noun)
        assertEquals(125L, mixed.budgetMs)
        assertEquals(1, mixed.unscored)
        assertEquals(2, mixed.shared)
        assertEquals(1, mixed.other)
        assertEquals(1, mixed.common)
        assertTrue("с учётом «я» 2 · широкий 2 · общих пар 1" in mixed.summary())
        assertFalse(wide.first in mixed.summary())
        assertEquals(0, compare(wide, wide, noun, noun).common)
        assertEquals(2, compare(noun, noun, wide).common)
        assertEquals(0, compare(none).common)
    }

    @Test fun broadPairKeepsItsPlaceAndOnlyOwnerCanInspectAnExactRevision() = withDictionaries {
        val records = listOf(
            "Мне сейчас удобно.", "Мне сейчас неудобно.",
            "Я купил две пары перчаток.", "Я приобрёл всего три перчатки.",
            "Я не получил телеграмму.", "Я забрал это сообщение на почте.",
            "Лекарство закончилось.", "Этого препарата осталось много.",
        ).mapIndexed { i, text -> Sticker(id = 123456L + i, content = text) }
        val selection = CourtSelection { TestVerbs.lemmas }
        for ((a, b) in records.chunked(2)) {
            assertNull(JudgeSieve.ring(a.content, b.content))
            selection.outside(b, a)
        }
        val count = selection.measure(features, 0, { true }, { 0 })
        assertEquals(1, count.questions)
        assertEquals(0, count.filled)
        assertEquals(1, count.displaced)
        assertEquals(2, count.local)
        assertEquals(listOf(123458L, 123460L), selection.preview.map { it.first })
        val rows = records.associateBy { it.id }
        for (pair in selection.preview) {
            val a = rows.getValue(pair.first)
            val b = rows.getValue(pair.second)
            val text = checkNotNull(pair.check(rows, features, TestVerbs.lemmas, 10))
            assertTrue(a.content in text && b.content in text && '?' in text)
            assertFalse(a.content in count.summary() || a.id.toString() in count.summary())
            assertNull(pair.check(rows - b.id, features, TestVerbs.lemmas, 10))
            for (bad in listOf(b.copy(content = b.content + "!"), b.copy(reviewPending = true),
                    b.copy(createdAt = b.createdAt + 1), b.copy(rejectedAt = 1), b.copy(basedOnId = 777),
                    b.copy(source = SourceKind.AGENT_INFERRED.name), b.copy(expiryTime = 10L),
                    b.copy(layer = "BLUE"), b.copy(speaker = "другой"), b.copy(tag = "иной"))) {
                assertNull(pair.check(rows + (b.id to bad), features, TestVerbs.lemmas, 10))
            }
        }
        assertNotNull(selection.measure(features, 0, { false }, { 0 }).stop)
        assertTrue(selection.preview.isEmpty())
        assertTrue(saved.isEmpty())
    }

    @Test fun stateNeedsAFreeSeatAndAnOpenQuestionNotAnInventedVote() = withDictionaries {
        val a = Sticker(id = 1, content = "Мне сейчас удобно.")
        val b = Sticker(id = 2, content = "Мне сейчас неудобно.")
        val rows = listOf(a, b).associateBy { it.id }
        val sample = CourtSelection { TestVerbs.lemmas }.apply { outside(b, a) }
        val count = sample.measure(features, 0, { true }, { 0 })
        assertEquals(1, count.filled)
        assertEquals(0, count.displaced)
        assertEquals(0, count.shared + count.personal + count.other)
        val question = sample.preview.single().check(rows, features, TestVerbs.lemmas, 0)
        assertTrue("относятся к одному моменту?" in checkNotNull(question))
        val omitted = CourtSelection { null }.apply { outside(a, b) }
        assertEquals(0, omitted.measure(features, 0, { true }, { 0 }).questions)
        val external = listOf(a, b).map { it.copy(place = "DIRECT", chat = "один", speaker = "автор",
            addressRing = "TO_AGENT") }
        val other = CourtSelection { TestVerbs.lemmas }.apply { outside(external[0], external[1]) }
        assertEquals(1, other.measure(features, 0, { true }, { 0 }).questions)
        assertTrue(other.preview.isEmpty())
        val changed = CourtSelection { TestVerbs.lemmas }.apply { outside(a, b.copy(content = "Тебе неудобно.")) }
        assertEquals(0, changed.measure(features, 0, { true }, { 0 }).questions)
        assertTrue(saved.isEmpty())
    }

    @Test fun ownerCheckIsReadOnlyAndStopsBeforeOpeningAlreadyJudgedPairs() = withDictionaries {
        val a = Sticker(id = 1, content = "Мне сейчас удобно.")
        val b = Sticker(id = 2, content = "Мне сейчас неудобно.")
        val pair = checkNotNull(CourtPreview.capture(b, a))
        var previous = 1
        val calls = mutableListOf<String>()
        val dao = proxy(JudgeVerdictDao::class.java) { method, args ->
            calls += method.name
            when (method.name) {
                "shadowTexts" -> {
                    assertEquals(listOf(1L, 2L), args[0])
                    listOf(b, a)
                }
                "judged" -> {
                    assertEquals(listOf(1L, 2L, "current"), args.take(3))
                    previous
                }
                else -> error("Недопустимый вызов ${method.name}")
            }
        }
        suspend fun inspect(ready: () -> Boolean) = CourtPreview.inspect(listOf(pair), dao, "current",
            features, TestVerbs.lemmas, ready)
        assertNull(inspect { false })
        assertTrue(calls.isEmpty())
        assertTrue(inspect { true }!!.isEmpty())
        assertEquals(listOf("shadowTexts", "judged"), calls)
        previous = 0
        var checks = 0
        assertNull(inspect { ++checks < 4 })
        assertTrue("относятся к одному моменту?" in inspect { true }!!.single())
        try {
            inspect { throw java.util.concurrent.CancellationException() }
            error("Отмена потеряна")
        } catch (_: java.util.concurrent.CancellationException) { }
    }

    @Test fun noDisplacementOrDuplicateAtTwoSeatsInAnyOrder() {
        for (mask in 0 until 256) {
            val seats = CourtSeats()
            val wide = mutableListOf<Int>()
            val states = mutableListOf<Int>()
            repeat(4) { i ->
                if (mask and (1 shl (i * 2)) != 0) wide += i
                if (mask and (2 shl (i * 2)) != 0) states += i
                seats.offer(i, i in wide, i in states)
            }
            assertEquals((wide + states).distinct().take(2), seats.fill)
            assertEquals((states + wide).distinct().take(2), seats.first)
            assertEquals((wide.take(1) + states + wide).distinct().take(2), seats.reserve)
        }
    }

    @Test fun sampleCoversDifferentPartsOfTheQueueAndHonoursStops() {
        val sample = CourtSelection()
        val first = Sticker(id = 1, content = "Кот белый.")
        val last = Sticker(id = 2, content = "Кот пушистый.")
        assertNotNull(sample.measure(null, 0, { true }, { 0 }).stop)
        val limit = CourtShadow.SNAPSHOT_LIMIT
        repeat(4 * limit) { i -> sample.outside(first, last.copy(id = i + 2L)) }
        sample.outside(first, Sticker(id = 4L * limit + 2L, content = "Отчёт напечатан."))
        val done = sample.measure(features, 0, { true }, { 0 })
        assertEquals(4L * limit + 1, done.total)
        assertEquals(limit / 2 + 1, done.sampled)
        assertEquals(done.sampled, done.checked)
        assertEquals(done.checked - 1, done.shared)
        assertNull(done.stop)
        val missing = sample.measure(null, 0, { true }, { 0 })
        assertNotNull(missing.stop)
        assertEquals(0, missing.checked)
        val expired = sample.measure(features, CourtShadow.BUDGET_NS, { true }, { 0 })
        assertNotNull(expired.stop)
        assertEquals(0, expired.checked)
        assertEquals(0L, expired.budgetMs)
        assertTrue("Не разобрано · ${expired.sampled}" in expired.summary())
        assertFalse("общих пар" in expired.summary())
        var calls = 0
        val pause = sample.measure(features, 0, { ++calls == 1 }, { 0 })
        assertNotNull(pause.stop)
        assertEquals(1, pause.checked)
        try {
            sample.measure(features, 0, { throw java.util.concurrent.CancellationException() }, { 0 })
            error("Отмена потеряна")
        } catch (_: java.util.concurrent.CancellationException) { }
    }

    @Test fun selectionKeepsTheConversationBoundaryAndNoPrivateText() {
        val a = Sticker(id = 123456, content = "Кот белый.", place = "GROUP", chat = "tg:chat:4/8",
            speaker = "tg:user:7", addressRing = "TO_AGENT")
        val b = a.copy(id = 654321, content = "Кот пушистый.")
        val valid = CourtSelection().apply { outside(a, b) }.measure(features, 0, { true }, { 0 })
        assertEquals(1, valid.shared)
        for (text in listOf(a.chat!!, a.speaker!!, a.content, b.content, a.id.toString()))
            assertFalse(text in valid.summary())
        for (bad in listOf(b.copy(speaker = "tg:user:8"), b.copy(chat = "tg:chat:4/9"), b.copy(place = "DIRECT"),
            b.copy(speaker = null), b.copy(reviewPending = true), b.copy(rejectedAt = 1), b.copy(basedOnId = 1),
            b.copy(addressRing = "ABOUT_AGENT"), b.copy(source = SourceKind.AGENT_INFERRED.name),
            b.copy(content = "Пётр: Кот пушистый."), a)) {
            val probe = CourtSelection().apply { outside(a, bad) }.measure(features, 0, { true }, { 0 })
            assertEquals(1, probe.excluded)
            assertEquals(0, probe.checked)
        }
    }

    @Test fun shadowGetsOnlySavedPairsAndCannotTriggerAnotherJudgement() = runBlocking {
        for (votes in listOf("11", "14", "41", "22", "1?")) {
            saved.clear()
            val shadow = CourtShadow()
            var calls = 0
            val mock = object : MemoryJudge.Llm {
                override suspend fun answer(system: String, request: String) = votes[calls++].toString()
            }
            val run = JudgeRun({ it() }, stickers(records(listOf(null, null))),
                verdicts, mock, MemoryTimeouts(), selfWord = { true }, shadow = shadow)
            val report = run.run("observed", 60_000)
            val valid = '?' !in votes
            val snapshot = saved.toList()
            val inspection = shadow.review(TestVerbs.lemmas, null, { true }, { 0L })
            assertEquals(if (valid && votes != "22") 1 else 0, inspection.checked)
            assertEquals(0, inspection.excluded)
            val now = System.currentTimeMillis() + 1
            val experience = CourtLearning.observe("observed", emptyList(), snapshot, shadow.observations, now)
            assertEquals(if (votes == "11") 1 else 0, experience.forecasts.size)
            if (votes == "11") {
                val marked = snapshot.single().copy(humanVerdict = HumanVerdict.MISS.name, reviewedAt = now + 1)
                val result = CourtLearning.observe("observed", experience.forecasts, listOf(marked),
                    shadow.observations, now + 2)
                assertEquals(1, result.misses)
                assertEquals(0, result.gains)
            }
            assertEquals(!valid, run.hasPending("observed"))
            assertEquals(if (valid) 1 else 0, report.judged)
            if (valid) {
                assertEquals(votes, saved.single().let { it.forward + it.backward })
                assertEquals(RunOutcome.NOTHING_TO_JUDGE, run.run("observed", 60_000).outcome)
            }
            assertEquals(2, calls)
            assertEquals(snapshot, saved)
        }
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

    /** Отбор зависит от словарей даже до модели. Соседние тесты могут
     * оставить их загруженными или вернуть пустое состояние. */
    private fun withDictionaries(check: suspend () -> Unit) = runBlocking {
        val old = Triple(PersonForm.verbs, PersonForm.words, PersonForm.lemmas)
        try {
            TestVerbs.install()
            check()
        } finally {
            PersonForm.verbs = old.first
            PersonForm.words = old.second
            PersonForm.lemmas = old.third
        }
    }

    /** Без настоящего движка сравниваем попадание в реальную очередь и в её
     * стендовую оценку. Здесь один автор, обе записи свежие и уже приняты. */
    @Test fun transferUsesTheSameGateAsTheWorkingQueue() = withDictionaries {
        val lab = CourtComparison(TestVerbs.lemmas, TestVerbs.vectors, DirectJudgeDirections.Parsed.Bad("без сита"))
        for (row in CourtTransfer.book.values.flatten()) for (other in listOf(row.conflict, row.compatible))
            for ((a, b) in listOf(row.base to other, other to row.base)) {
                saved.clear()
                val pair = records(listOf(null, null)).mapIndexed { i, record ->
                    record.copy(content = if (i == 0) a else b)
                }
                val shadow = CourtShadow()
                val actual = JudgeRun({ it() }, stickers(pair), verdicts, instant, MemoryTimeouts(),
                    shadow = shadow).run("transfer", 60_000)
                val picked = lab.compare(a, b, CourtStudy.may, null, null).theme
                assertEquals(actual.judged == 1, CourtTransfer.Rule.CURRENT in CourtTransfer.rules(picked))
                assertEquals(1, actual.judged + actual.outsideSieve)
                val stats = shadow.selection.measure(features, 0, { true }, { 0 })
                assertEquals(actual.outsideSieve, stats.checked)
                val rules = CourtTransfer.rules(picked)
                assertEquals(CourtTransfer.Rule.LEMMA in rules, actual.judged + stats.shared == 1)
                assertEquals(CourtTransfer.Rule.PERSON in rules, actual.judged + stats.shared + stats.personal == 1)
                assertEquals(CourtTransfer.Rule.WIDE in rules, actual.judged + stats.shared + stats.personal + stats.other == 1)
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
