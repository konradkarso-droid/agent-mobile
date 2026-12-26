package com.uroboros.memory.judge

import com.uroboros.memory.nav.AddressSorter
import com.uroboros.memory.nav.Coordinates
import com.uroboros.memory.nav.OwnCorrection
import com.uroboros.memory.nav.PersonKey
import com.uroboros.llm.GenerationEnd
import com.uroboros.memory.HOT_LAYERS
import com.uroboros.memory.HourglassMemory
import com.uroboros.memory.RiskTrigger
import com.uroboros.memory.Sticker
import com.uroboros.memory.StickerDao
import kotlinx.coroutines.CancellationException

/** Чем кончился прогон. Четыре разных ответа, которые нельзя сводить к одному. */
enum class RunOutcome {
    /** Прогон не запускали. Начальное состояние прибора, не результат. */
    NOT_STARTED,

    /**
     * Запускали, но в автоматической очереди не осталось пар.
     *
     * Отдельно от [COMPLETED] намеренно. «Разобрал и ничего не нашёл» и «делать
     * было нечего» выглядят на экране одинаково — пусто, — а означают разное, и
     * без этого различия молчащий механизм не отличить от отработавшего.
     */
    NOTHING_TO_JUDGE,

    /** Оборван: кончилось время, вмешался часовой или сломался движок. См. [JudgeRunReport.interruptedBy]. */
    INTERRUPTED,

    /** Дошёл до конца очереди. */
    COMPLETED,
}

/**
 * Что прогон сделал. Всё, что показывается человеку, берётся отсюда.
 *
 * [remaining] считается по хранилищу, а не вычитанием сделанного из
 * задуманного: пары могли появиться прямо во время прогона, и разность
 * показывала бы вчерашнюю картину.
 */
data class JudgeRunReport(
    val outcome: RunOutcome,
    val judged: Int,
    val disputes: Int,
    val unreadable: Int,
    val remaining: Int,
    val spentMs: Long,
    val interruptedBy: String? = null,
    /**
     * Номера записей, которые в этот раз не судились вовсе: слишком длинные,
     * см. [JudgeRun.MAX_RECORD_CHARS]. Пустой список — таких нет.
     *
     * Номера, а не одно число: человеку нужно найти, какая именно запись
     * выпала, иначе число нечем проверить.
     */
    val tooLong: List<Long> = emptyList(),
    /**
     * Номера записей из одних вопросов — тоже не судились вовсе; почему — в
     * шапке [JudgeRun]. Пустой список — таких нет.
     */
    val onlyQuestions: List<Long> = emptyList(),
    /**
     * Номера записей из одних просьб — не судились вовсе по той же причине,
     * что вопросы; считаются отдельно от них (RiskTrigger.isOnlyRequests).
     */
    val onlyRequests: List<Long> = emptyList(),
    /**
     * Номера записей из одного обычая («Доброй тебе ночи.») — не судились по
     * той же причине; считаются отдельно (RiskTrigger.isOnlySocial).
     */
    val onlySocial: List<Long> = emptyList(),
    /**
     * Сколько пар пула не судится, потому что у записей нет ни одного общего
     * значимого слова (см. [JudgeSieve]). Число, а не номера: таких пар
     * большинство, и список из них никто не прочтёт.
     */
    val outsideSieve: Int = 0,
    /**
     * Сколько пар в этот раз отброшено прямым судьёй ([DirectJudge]) — они
     * печатному судье не шли и в [judged] не входят.
     */
    val droppedByDirect: Int = 0,
    /** Что сделал прямой судья, словами ([PairSieve.report]); null — его нет. */
    val direct: String? = null,
    /** Пары, отложенные до следующего прогона после потолка одного обращения. */
    val deferredByTimeout: List<Pair<Long, Long>> = emptyList(),
    val sentToManual: Int = 0,
    /** Без новой отсечки в хранилище. Отдельно от [deferredByTimeout]. */
    val deferredByCpu: List<JudgeCpuPause> = emptyList(),
)

/**
 * Ночной разбор памяти: кто с кем спорит.
 *
 * Как выбираются пары. Берутся записи, которые модель и вправду читает в
 * ответах: из горячих слоёв и не стоящие в очереди на проверку. Остывшая запись
 * в ответ не попадает, значит и ввести в заблуждение никого не может, а запись
 * из очереди скрыта до решения человека — судить её означало бы спорить о том,
 * чего агент всё равно не видит, да ещё и вторым путём после правила.
 *
 * Метка записи НЕ учитывается, в отличие от правила: метку сегодня никто не
 * проставляет, и фильтр по ней молча прятал бы споры между темами, когда её
 * начнут ставить.
 *
 * Отчёты агента о собственной работе (провенанс AGENT_INFERRED) судятся наравне
 * со всем остальным — кроме пар, где отчёты стоят с обеих сторон. Правило одно
 * на проект и живёт у RiskTrigger.bothAgentReports, там же и причина; здесь оно
 * только применяется.
 *
 * Слова разных людей о себе тоже не судятся (RiskTrigger.differentPeopleAboutSelf):
 * «Пракс: Я не работаю по субботам» против «Я работаю по субботам» владельца —
 * верны ОБЕ, а промпт судьи не знает, кто сказал, и назвал бы их спором.
 * Разводятся здесь, до модели, тем же правилом, что и проверка при сохранении.
 * Пары об одном внешнем факте судятся как раньше.
 *
 * Какие пары судятся — решает сито ([JudgeSieve]): пара без единого общего
 * значимого слова не судится вовсе. Без сита ночь упиралась в потолок уже при
 * четырёх десятках записей: пар растёт квадратом.
 *
 * Порядок — сначала внутреннее кольцо сита, потом внешнее; внутри кольца — от
 * новых записей к старым. Ни то ни другое не украшение. Прогон может оборваться
 * на середине, и обрываться он должен на наименее вероятном споре: внешнее
 * кольцо — пары со слабым пересечением слов, и потому оно последнее. А внутри
 * кольца — на самом старом, а не на самом свежем: свежая запись — та самая,
 * которая только что могла опровергнуть старую. Кольцо старше свежести:
 * пара внешнего кольца со свежей записью идёт после всех пар внутреннего.
 *
 * Записи из одних вопросов не судятся вовсе, ни в одной паре. Судья отвечает,
 * утверждают ли две записи несовместимое, а вопрос не утверждает ничего: пара с
 * ним может дать только ложную тревогу, и человеку придётся её разбирать. Это
 * наблюдалось живьём: автозапись кладёт в память каждую отправленную реплику,
 * вопросы тоже, и судья, идущий от новых записей, тратил почти всё время на
 * пары вопросов, а все найденные им «споры» были такими парами. Признак вопроса
 * — общий с правилом противоречия (RiskTrigger.isOnlyQuestions), и его
 * промахи те же: риторический вопрос со скрытым утверждением судье больше не
 * попадёт, вопрос без знака судится как раньше. Записи из одних просьб не
 * судятся по той же причине (RiskTrigger.isOnlyRequests), записи из одного обычая —
 * тоже (RiskTrigger.isOnlySocial). Запись при этом не меняется и
 * из памяти не уходит; её номер называется в отчёте каждого прогона.
 *
 * Слишком длинные записи исключает [MAX_RECORD_CHARS]. Если на допустимой
 * длине одно обращение достигло потолка, пара откладывается. Отсечки
 * с малым временем процессора ([JudgeCallMeter]) не засчитываются. После
 * двух засчитанных отсечек пара ждёт человека. Прогон проверяет остальные пары.
 *
 * Продолжение с места держится на хранилище вердиктов: разобранная пара — это
 * пара, у которой есть строка. Отдельного курсора нет намеренно, он был бы
 * вторым местом для той же мысли и разошёлся бы с хранилищем молча.
 *
 * Перед печатным судьёй стоит прямой судья ([direct], см. [DirectJudge]),
 * если он есть: пара, которую прямое чтение уверенно называет «не спорят»,
 * печатному судье не идёт и считается разобранной. Прямой судья выключился —
 * пары судятся как без него; в отчёте сказано почему.
 *
 * ЧЕГО ПРОГОН НЕ ДЕЛАЕТ. Он не меняет память: ни одной записи не правит, не
 * удаляет и не помечает. Его выход — вердикты, которые читает человек.
 */
class JudgeRun internal constructor(
    /** Режим генерации без случайности. Приходит функцией: прогон не знает ни движка, ни телефона. */
    private val withDeterministicSampling: suspend (suspend () -> Unit) -> Unit,
    private val stickers: StickerDao,
    private val verdicts: JudgeVerdictDao,
    private val llm: MemoryJudge.Llm,
    private val timeouts: JudgeTimeoutDao,
    private val direct: PairSieve? = null,
    /**
     * «О себе» записи (OwnCorrection.aboutSelf) — тяжёлый разбор словарём на
     * каждое слово. Приходит функцией, как остальное: прогон не знает ни
     * словаря, ни телефона, очередь кэширует ответ на построение ([queue]),
     * а тест подменяет и считает вызовы (JudgeRunTest).
     */
    private val selfWord: (Sticker) -> Boolean = { OwnCorrection.aboutSelf(it.content) },
    private val shadow: CourtShadow? = null,
    private val meter: JudgeCallMeter? = null,
    /** Ключ владельца в канале — для разделения слов разных людей (см. шапку). */
    private val ownerKey: () -> String? = { null },
) {

    /**
     * Разобрать, сколько успеется за [budgetMs].
     *
     * [fingerprint] — чем судим: модель, её загрузка и текст промпта вместе.
     * Пары, разобранные другим судьёй, в счёт не идут и будут разобраны заново;
     * см. [JudgeVerdict].
     *
     * Бюджет проверяется между парами и перед переходом от отключившегося
     * сита к печатному судье. Оба порядка печатной пары проверяются вместе.
     * Значит прогон перебирает бюджет на время последней пары.
     *
     * [onProgress] зовётся после каждой пары, которую прогон довёл до конца
     * (с вердиктом или с нечитаемым ответом), и получает их число за этот
     * прогон. Нужен тому, кто показывает ход работы снаружи: по моменту
     * последнего вызова видно, идёт ли прогон или стоит. Пары, пропущенные
     * как уже разобранные, и пара, оборванная часовым, его не зовут. Зовётся
     * suspend: показывающий перекидывает ход в него на главный поток, и этот
     * перескок — часть прогона, а не отдельная гонка с ним.
     */
    suspend fun run(
        fingerprint: String,
        budgetMs: Long,
        onProgress: suspend (done: Int) -> Unit = {},
    ): JudgeRunReport {
        val startedAt = System.currentTimeMillis()
        verdicts.forgetVerdictsOfDeletedStickers()
        // Показания прежних судей сносятся здесь, а не при смене модели: момент
        // смены никому не виден, а начало прогона — единственное место, где
        // нынешний отпечаток точно известен. Заодно таблица всегда весит один
        // комплект, а не по комплекту на каждого судью, которого пробовали.
        verdicts.forgetOtherJudges(fingerprint)
        direct?.begin()
        timeouts.forgetDeletedRecords()
        val priorTimeouts = timeouts.all().associateBy { JudgePairIds(it.firstId, it.secondId) }

        // Как и почему собирается пул — у collectPool().
        val (pool, dropped) = collectPool()
        val (tooLong, onlyQuestions, onlyRequests, onlySocial) = dropped

        val queue = queue(pool, shadow?.selection)
        // Одна готовая выборка. hasPending не вызывает наблюдателя.
        if (System.currentTimeMillis() - startedAt < budgetMs) shadow?.queueReady()

        var judged = 0
        var disputes = 0
        var unreadable = 0
        var droppedByDirect = 0
        var interruptedBy: String? = null
        var sawWork = false
        val deferredByTimeout = mutableListOf<Pair<Long, Long>>()
        val deferredByCpu = mutableListOf<JudgeCpuPause>()
        var sentToManual = 0

        suspend fun noteTimeout(firstId: Long, secondId: Long, stage: JudgeStage) {
            meter?.takePause(stage)?.let {
                // Первую отсечку прошлого прогона, если она была, тоже не трогаем.
                deferredByCpu += it
                return
            }
            val timeout = JudgeTimeout(firstId, secondId, stage, System.currentTimeMillis())
            if (timeouts.record(timeout)) {
                sentToManual++
            } else {
                deferredByTimeout += firstId to secondId
            }
        }

        try {
            withDeterministicSampling {
                outer@ for ((first, second) in queue.pairs) {
                    val priorTimeout = priorTimeouts[JudgePairIds(first.id, second.id)]
                    if (priorTimeout?.repeated == true) continue
                    if (verdicts.judged(first.id, second.id, fingerprint) > 0 || direct?.dropped(first.id, second.id) == true) {
                        if (priorTimeout != null) timeouts.clearFirstTimeout(first.id, second.id)
                        continue
                    }
                    sawWork = true

                    if (System.currentTimeMillis() - startedAt >= budgetMs) {
                        interruptedBy = REASON_BUDGET
                        break@outer
                    }

                    when (val d = direct?.decide(first, second)) {
                        SieveDecision.Drop -> {
                            if (priorTimeout != null) timeouts.clearFirstTimeout(first.id, second.id)
                            droppedByDirect++
                            onProgress(judged + unreadable + droppedByDirect)
                            continue@outer
                        }
                        is SieveDecision.Stop -> {
                            if (d.end == GenerationEnd.WATCHDOG_TIMEOUT && !d.checkingEtalon) {
                                noteTimeout(first.id, second.id, JudgeStage.DIRECT)
                                continue@outer
                            }
                            interruptedBy = if (d.checkingEtalon) {
                                "проверка эталона прямого судьи остановлена — ${reasonOf(d.end)}"
                            } else reasonOf(d.end)
                            break@outer
                        }
                        // Выключенный прямой судья — не повод не судить: пара
                        // идёт печатному, причина — в отчёте прямого.
                        is SieveDecision.Off -> {
                            // Не начинаем запасной проход, если оставшееся
                            // время ушло на проверку эталона или чтение слоя.
                            if (System.currentTimeMillis() - startedAt >= budgetMs) {
                                interruptedBy = REASON_BUDGET
                                break@outer
                            }
                        }
                        SieveDecision.Keep, null -> Unit
                    }

                    val pairStartedAt = System.currentTimeMillis()
                    val judgement = try {
                        MemoryJudge.judge(llm, first.content, second.content)
                    } catch (broken: JudgeGenerationException) {
                        if (broken.end != GenerationEnd.WATCHDOG_TIMEOUT) throw broken
                        noteTimeout(first.id, second.id, JudgeStage.PRINTED)
                        continue@outer
                    }
                    val spent = System.currentTimeMillis() - pairStartedAt

                    if (judgement.verdict == MemoryJudge.Verdict.UNREADABLE) {
                        unreadable++
                        onProgress(judged + unreadable + droppedByDirect)
                        continue
                    }

                    verdicts.put(
                        JudgeVerdict(
                            firstId = first.id,
                            secondId = second.id,
                            loadFingerprint = fingerprint,
                            forward = judgement.forward.toString(),
                            backward = judgement.backward.toString(),
                            verdict = judgement.verdict.name,
                            judgedAt = System.currentTimeMillis(),
                            spentMs = spent,
                        )
                    )
                    if (priorTimeout != null) timeouts.clearFirstTimeout(first.id, second.id)
                    judged++
                    shadow?.saved(first, second, judgement.forward, judgement.backward, judgement.verdict.name)
                    if (judgement.verdict == MemoryJudge.Verdict.DISPUTE) disputes++
                    onProgress(judged + unreadable + droppedByDirect)
                }
            }
        } catch (cancelled: CancellationException) {
            // Отмена — не исход прогона, а конец всей работы: экран закрыли или
            // область отменили. Наверх она обязана уйти как есть, иначе вызывающий
            // решит, что прогон просто не дотянул, и запустит его снова.
            throw cancelled
        } catch (broken: JudgeGenerationException) {
            val watchdogStop = broken.end?.takeIf {
                it == GenerationEnd.WATCHDOG_CRITICAL || it == GenerationEnd.WATCHDOG_TIMEOUT
            }?.let(::reasonOf)
            interruptedBy = brokenReason(watchdogStop, broken.message)
        }

        val outcome = when {
            interruptedBy != null -> RunOutcome.INTERRUPTED
            !sawWork -> RunOutcome.NOTHING_TO_JUDGE
            else -> RunOutcome.COMPLETED
        }
        return JudgeRunReport(
            outcome = outcome,
            judged = judged,
            disputes = disputes,
            unreadable = unreadable,
            remaining = unjudgedPairs(queue.pairs, fingerprint),
            spentMs = System.currentTimeMillis() - startedAt,
            interruptedBy = interruptedBy,
            tooLong = tooLong.map { it.id },
            onlyQuestions = onlyQuestions.map { it.id },
            onlyRequests = onlyRequests.map { it.id },
            onlySocial = onlySocial.map { it.id },
            outsideSieve = queue.outsideSieve,
            droppedByDirect = droppedByDirect,
            direct = direct?.report(),
            deferredByTimeout = deferredByTimeout,
            sentToManual = sentToManual,
            deferredByCpu = deferredByCpu,
        )
    }

    /**
     * Есть ли у судьи с отпечатком [fingerprint] хоть одна неразобранная пара.
     * Тот же пул и та же очередь, что у [run], но без модели: по ответу тело
     * агента решает, стоит ли загружать модель ради суда. Останавливается на
     * первой неразобранной паре; полный перебор — только когда разобрано всё.
     */
    suspend fun hasPending(fingerprint: String): Boolean {
        val (pool, _) = collectPool()
        val held = timeouts.held().toHashSet()
        return queue(pool).pairs.any { (first, second) -> pending(first, second, fingerprint, held) }
    }

    /** Выпавшие из пула записи — длинные, одни вопросы, одни просьбы, один обычай. */
    private data class Dropped(
        val tooLong: List<Sticker>,
        val onlyQuestions: List<Sticker>,
        val onlyRequests: List<Sticker>,
        val onlySocial: List<Sticker>,
    )

    /**
     * Пул суда: горячие записи не на проверке, не длиннее [MAX_RECORD_CHARS],
     * что-то утверждающие. Одно место для [run] и [hasPending] — разойдись они,
     * тело агента грузило бы модель ради пар, которых прогон не возьмёт.
     *
     * Пары отбираются по слою, а слой без уборки отстаёт от часов: записи,
     * которые по времени уже остыли, судились бы как горячие, и прогон
     * тратил бы нагрев на то, чего модель в ответах уже не видит. Поэтому
     * уборка слоёв идёт первой. Пул снимается один раз, в начале; запись,
     * остывшая за время прогона, досуживается в нём — прогон от этого только
     * длиннее, не неверней.
     */
    private suspend fun collectPool(): Pair<List<Sticker>, Dropped> {
        HourglassMemory(stickers).migrateExpired()
        val candidates = stickers.getAll()
            .filter { it.layer in HOT_LAYERS }
            .filter { !it.reviewPending }
            // Из чата судится только обращённое к агенту (nav.AddressSorter):
            // «про агента» и «сомнительно» — не ему сказано.
            .filter { AddressSorter.judgedRecord(it.addressRing) }
            .sortedByDescending { it.createdAt }
        val (sized, tooLong) = candidates.partition { it.content.length <= MAX_RECORD_CHARS }
        val (asserting, onlyQuestions) = sized.partition { !RiskTrigger.isOnlyQuestions(it.content) }
        val (notRequests, onlyRequests) = asserting.partition { !RiskTrigger.isOnlyRequests(it.content) }
        val (pool, onlySocial) = notRequests.partition { !RiskTrigger.isOnlySocial(it.content) }
        return pool to Dropped(tooLong, onlyQuestions, onlyRequests, onlySocial)
    }

    /** Пары к суду в порядке суда и число пар, не прошедших сито. */
    private class Queue(val pairs: List<Pair<Sticker, Sticker>>, val outsideSieve: Int)

    /**
     * Очередь пар одним обходом пула: кто судится (сито и правила «отчёт
     * против отчёта» и «слова разных людей о себе») и в каком порядке (см.
     * шапку класса). Одна на прогон и на подсчёт остатка, чтобы остаток
     * считался по той же очереди, что и работа, а не по второй, своей.
     *
     * Основы слов, говорящий и «о себе» считаются один раз на запись: пар
     * квадрат, записей — нет. «О себе» — тяжёлое из трёх: разбор словарём
     * на каждое слово записи (LemmaDictionary.analyze внутри
     * OwnCorrection.aboutSelf → PersonForm.of), и без кэша он пересчитывался
     * бы заново на каждую пару с разными говорящими — на главном потоке
     * службы это и был стек ANR (LemmaDictionary.collect ← analyze ←
     * JudgeRun.run). Кэш — на ПОСТРОЕНИЕ очереди ([run] и [hasPending] строят
     * каждый свою), не на процесс: содержание записи меняется между
     * прогонами, и кэш на процесс носил бы «о себе» прежнего её текста.
     */
    private fun queue(pool: List<Sticker>, sample: CourtSelection? = null): Queue {
        val stems = pool.map { RiskTrigger.significantStems(it.content) }
        val key = ownerKey()
        val speakerOf = HashMap<Long, PersonKey?>(pool.size)
        fun speaker(record: Sticker): PersonKey? =
            speakerOf.getOrPut(record.id) { Coordinates.speakerOf(record, key) }
        val aboutSelf = HashMap<Long, Boolean>(pool.size)
        fun selfWords(record: Sticker): Boolean =
            aboutSelf.getOrPut(record.id) { selfWord(record) }
        val byRing = JudgeRing.entries.associateWith { mutableListOf<Pair<Sticker, Sticker>>() }
        var outside = 0
        for (i in pool.indices) {
            for (k in i + 1 until pool.size) {
                if (RiskTrigger.bothAgentReports(pool[i].source, pool[k].source)) continue
                if (speaker(pool[i]) != speaker(pool[k]) && RiskTrigger.differentPeopleAboutSelf(
                        speaker(pool[i]), selfWords(pool[i]), speaker(pool[k]), selfWords(pool[k]),
                    )
                ) continue
                val ring = JudgeSieve.ring(stems[i], stems[k])
                if (ring == null) {
                    outside++
                    sample?.outside(pool[i], pool[k])
                    continue
                }
                byRing.getValue(ring) += order(pool[i], pool[k])
            }
        }
        return Queue(JudgeRing.entries.flatMap { byRing.getValue(it) }, outside)
    }

    /** Отчёт агента против отчёта агента — единственная пара, которую не судят. */
    /** Пара неупорядочена: меньший номер первым — см. [JudgeVerdict]. */
    private fun order(one: Sticker, other: Sticker): Pair<Sticker, Sticker> =
        if (one.id <= other.id) one to other else other to one

    /** Причина остановки сторожем словами — одна на печатного судью и на сито. */
    private fun reasonOf(end: GenerationEnd): String = when (end) {
        GenerationEnd.WATCHDOG_CRITICAL -> REASON_HEAT
        GenerationEnd.WATCHDOG_TIMEOUT -> REASON_WORK_LIMIT
        else -> REASON_ENGINE
    }

    /**
     * Сколько пар очереди этот судья ещё не разбирал.
     *
     * Считается по самим парам, а не вычитанием числа вердиктов из числа пар:
     * вердикты остаются и у пар, выпавших из пула (запись остыла, ушла в
     * очередь или оказалась вопросом), и у пар, судившихся до сита, и
     * вычитание занижало бы остаток на их число, вплоть до нуля при живой
     * очереди. Очередь та же, что у основного цикла. Цена — по короткому
     * запросу на пару, один раз в конце прогона.
     */
    private suspend fun unjudgedPairs(pairs: List<Pair<Sticker, Sticker>>, fingerprint: String): Int {
        val held = timeouts.held().toHashSet()
        return pairs.count { (first, second) -> pending(first, second, fingerprint, held) }
    }

    /** Пара, которую ещё должен разобрать автоматический суд. */
    private suspend fun pending(first: Sticker, second: Sticker, fingerprint: String, held: Set<JudgePairIds>): Boolean =
        JudgePairIds(first.id, second.id) !in held && verdicts.judged(first.id, second.id, fingerprint) == 0 &&
            direct?.dropped(first.id, second.id) != true

    companion object {
        /**
         * Самая длинная запись, которую судья берёт в пару, в знаках.
         *
         * ОТКУДА ЧИСЛО. Оно выводится из потолка сторожа, а не подбирается:
         * одно обращение к модели не может длиться дольше пяти минут
         * (DeviceSafetyWatchdog.shouldForceCooldown), а в каждом обращении судьи
         * обе записи пары обсчитываются целиком. Обсчёт идёт порядка десяти
         * лексем в секунду (замер — в пояснении к BibleSoftWall, раздел ЦЕНА),
         * значит в потолок помещается около трёх тысяч лексем. Русский текст у
         * этой модели — около двух с половиной знаков на лексему. Две записи
         * по полторы тысячи знаков — это примерно тысяча двести лексем, вместе
         * с промптом судьи около полутора тысяч, то есть около двух минут на
         * обращение: меньше половины потолка. Запас двойной
         * намеренно: скорость обсчёта падает под нагревом и на длинном
         * запросе, а за пределом запаса пара может каждый раз откладываться
         * по потолку.
         *
         * ОБЛАСТЬ. Число верно для нынешней модели (3B) на этом телефоне. Другая
         * модель считает с другой скоростью и режет текст на лексемы
         * по-другому; тогда число выводится заново тем же путём. Перепроверяется
         * строкой «на пару … мс» в отчёте прогона: пара двух записей у самого
         * этого числа должна занимать около четырёх минут (два обращения по
         * две). Заметно больше — число пора выводить заново.
         *
         * ЧЕГО ЭТО НЕ УМЕЕТ. Запись длиннее этого числа не судится ни с кем, то есть
         * спор с ней не будет найден никогда. Она не прячется: номер её
         * называется в отчёте каждого прогона. Разбить её на части и судить по
         * частям можно, но это другой механизм, а не правка этого числа.
         */
        const val MAX_RECORD_CHARS = 1_500

        /**
         * Причина обрыва, когда движок вместо ответа прислал ошибку.
         * [watchdogStop] — причина сторожа словами, если оборвал он (null — не
         * он); [engineMessage] — текст ошибки движка.
         *
         * ПОЧЕМУ СТОРОЖ ПЕРВЫМ. Сторож обрывает модель и посреди обсчёта
         * запроса, и тогда движок отвечает своей ошибкой («Failed to evaluate
         * prompt»). По одному тексту ошибки обрыв сторожем не отличить от сбоя
         * движка, а лечатся они по-разному. Поэтому, если сторож оборвал,
         * называется его причина; текст движка — только когда сторож не
         * вмешивался.
         *
         * ЧЕГО НЕ УМЕЕТ: если сторож оборвал, а движок в тот же миг сломался
         * сам, будет названа причина сторожа — различить их нечем.
         */
        internal fun brokenReason(watchdogStop: String?, engineMessage: String?): String =
            watchdogStop ?: engineMessage ?: REASON_ENGINE

        private const val REASON_BUDGET = "кончилось отведённое время"
        private const val REASON_HEAT = "сторож сообщил об опасной зоне"
        private const val REASON_WORK_LIMIT = "исчерпан потолок непрерывной работы"
        private const val REASON_ENGINE = "сбой движка"
    }
}
