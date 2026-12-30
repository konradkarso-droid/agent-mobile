package com.uroboros.will.tasks

import com.dark.gguf_lib.models.GenerationEvent
import com.uroboros.llm.GenerationEnd
import com.uroboros.llm.ModelReply
import com.uroboros.llm.collectModelReply
import com.uroboros.safety.HomeEvents.Work
import com.uroboros.memory.ConfidenceLevel
import com.uroboros.memory.SourceKind
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.safety.SafetyZone
import com.uroboros.util.ErrorSignature
import com.uroboros.util.PromptBudget
import com.uroboros.util.StructuralBoundary
import com.uroboros.will.BudgetVerdict
import com.uroboros.will.BytecodeShrinkEscalator
import com.uroboros.will.CompileResult
import com.uroboros.will.PendingQuerySource
import com.uroboros.will.PromptBudgetGate
import com.uroboros.will.QueryDecision
import com.uroboros.will.QueryHandler
import com.uroboros.will.StepOperate
import com.uroboros.will.StepOutcome
import com.uroboros.will.StepTest
import com.uroboros.will.ToteEngine
import com.uroboros.will.ToteResult
import com.uroboros.will.FragmentCompiler
import com.uroboros.will.StepUnavailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach

/**
 * Кодинг-инстанциация общего TOTE-цикла (item 7a) — первая конкретная реализация
 * StepTest/StepOperate поверх EnergyBudget+ToteEngine+TermuxKotlinCompiler+LlmEngine.
 *
 * Фаза 6 (2026-08-18): подключён снимок последнего стабильного состояния (item 6b/8,
 * `LastStableSnapshot` через `TrustedMediator`). Два решения, принятых явно, не по
 * умолчанию: (1) снимок сохраняется ТОЛЬКО когда usefulProgress=true на ветке Success
 * (не при SUSPICIOUS/NEEDS_CONFIRMATION) — снимок должен быть надёжной точкой, а не
 * "успешным, но подозрительным" кодом; (2) при эвакуации снимок только читается и
 * попадает в вакцина-строку для видимости — автоматического отката/продолжения с
 * сохранённого места пока нет (это уже про item 9, не спроектирован).
 *
 * Структурная проверка (stage C→B) по-прежнему вызывается ТОЛЬКО на ветке
 * CompileResult.Success (фаза 4, 2026-08-17) — на CompileFailure success уже false
 * и так блокирует ложный успех, а сломанный промежуточный код чаще всего не
 * распознаётся структурным парсером вообще.
 *
 * Item 9, второй проход (2026-08-21): pendingQuerySource + queryHandler теперь
 * доведены до реального ответа пользователю, не только до классификации.
 * queryHandler генерирует ответ через тот же одиночный запрос и отдаёт его
 * наружу через опциональный onAnswer — UI-слой (MainActivity) сам решает, куда его
 * показать. ВАЖНО: пауза/приоритет доставки по-прежнему не реализованы (решение
 * 2026-08-20 из backlog: HeavyUrgent/HeavyDeferred не останавливают operate() —
 * цикл продолжает идти в любом случае), поэтому ответ генерируется и доставляется
 * одинаково для всех трёх решений классификатора — разница видна только в тексте
 * label перед ответом. Реальный побочный эффект, который стоит иметь в виду:
 * каждый заданный вопрос добавляет ещё один вызов LLM внутри текущей итерации,
 * ДО operate() — на слабом устройстве это заметная лишняя нагрузка за итерацию.
 *
 * Item 5b(c) (2026-08-21): promptBudgetGate проверяет размер state.code ДО
 * вызова operate() — fail-closed (Evacuated), НЕ тихая обрезка через
 * StructuralBoundary. Решение осознанное: если модель не видит весь код
 * целиком, попытка правки вслепую опаснее отказа (hard-fail-is-signal-not-noise) —
 * тот же класс риска, что уже ловили на getContext()-баге (модель отвечает
 * не по тому, что реально в системе). Лимит из PromptBudget — плейсхолдер,
 * не откалиброван.
 *
 * Первый живой прогон на Mi 10T (2026-08-23) вскрыл два независимых бага, оба
 * исправлены здесь:
 *
 * (1) maxTokens=100 в operate() обрывал генерацию посреди слова — модель физически
 *     не успевала дописать функцию, и цикл чинил уже не исходную опечатку, а
 *     собственный обрубок. Поднято до 512 (дефолт LlmEngine, который прежний
 *     явный аргумент перекрывал). Значение НЕ откалибровано: это заведомо
 *     достаточный потолок для тестовой функции, а не измеренная величина.
 *
 * (2) signature = сырой stderr никогда не совпадала сама с собой, потому что
 *     kotlinc печатает в ней путь к временному файлу с новым UUID на каждый вызов.
 *     RepeatDetector из-за этого не срабатывал ни разу: 19 одинаковых по смыслу
 *     итераций прошли мимо stuckThreshold=5 до жёсткого потолка. Теперь подпись
 *     считается через ErrorSignature.of() — см. тот файл, там же объяснено,
 *     почему эта нормализация НЕ переиспользуется для текста, который видит
 *     модель. Важно: detail остаётся сырым, модели по-прежнему уходит полный
 *     вывод компилятора с позицией ошибки — меняется только то, по чему
 *     сравниваются шаги.
 *
 * "Мост памяти" (item 7a продолжение): результат цикла сохраняется в Sticker-память
 * через TrustedMediator — "вакцина-строка". Важность записи (обратная эмерджентность
 * от числа итераций) пока НЕ реализована — используется дефолтная важность, это
 * отдельный следующий шаг.
 */

data class KotlinCodeState(
    val code: String,
    val lastError: String? = null,
    // Код ДО последней правки operate() — нужен для структурного сравнения в test().
    // null на самом первом шаге: сравнивать не с чем, и это не подозрительно по дизайну.
    val previousCode: String? = null
)

/** Явный исход структурной проверки — чтобы отличать "не сработала" от "сработала и чисто". */
private sealed class StructuralCheckOutcome {
    object NoPreviousCode : StructuralCheckOutcome()
    object FunctionsNotParsed : StructuralCheckOutcome()
    object NoSignificantChange : StructuralCheckOutcome()
    data class Flagged(val result: StructuralBoundary.ShrinkResult) : StructuralCheckOutcome()
}

class KotlinCodingTask(
    private val compiler: FragmentCompiler,
    private val model: Model,
    private val memory: Memory,
    private val watchdog: SafetyZoneSource,
    private val bytecodeEscalator: BytecodeShrinkEscalator = BytecodeShrinkEscalator(compiler),
    private val pendingQuerySource: PendingQuerySource? = null,
    // Item 9 (2026-08-21): вызывается с готовым текстом ответа после того, как
    // queryHandler сгенерировал его через LLM. null по умолчанию — тот же паттерн,
    // что pendingQuerySource: канал наружу опционален, класс не обязан знать про UI.
    private val onAnswer: (suspend (String) -> Unit)? = null
) {

    /** Одиночный запрос с приборами. Телефон сохраняет прежний путь генерации и защиту. */
    class Model(
        val generate: (String, Int, Work) -> Flow<GenerationEvent>,
        val end: () -> GenerationEnd,
        val report: () -> String,
        val barrier: () -> String,
    )

    /** Содержимое предыдущего снимка циклу не требуется. Запись на телефоне идёт через посредника. */
    class Memory(
        val saveStableSnapshot: suspend (String) -> Unit,
        val hasStableSnapshot: suspend () -> Boolean,
        val saveEvent: suspend (String, SourceKind, ConfidenceLevel) -> Unit,
    )

    private val debugLog = mutableListOf<String>()

    // Номер итерации TOTE-цикла для журнала. Считается здесь, а не берётся из
    // размера debugLog: в тот же журнал пишет queryHandler (две записи на каждый
    // заданный вопрос), и номер, выведенный из числа записей, после первого же
    // вопроса шёл бы с опережением до конца прогона.
    //
    // Чего этот счётчик НЕ умеет: он считает вызовы test, а не итерации цикла.
    // Совпадают они потому, что ToteEngine зовёт test ровно один раз за круг —
    // это его нынешнее устройство, а не обещание. Если проверок за круг станет
    // две, здешние номера разойдутся с iterations в ToteResult, и разойдутся
    // молча. Держать их одним числом можно только передачей номера из движка
    // в StepTest.
    private var iterationCounter = 0

    // Вмешательства за прогон целиком. Копятся здесь, потому что приборы движка
    // живут ОДНУ генерацию: и причина завершения, и все счётчики барьера
    // обнуляются в начале следующей. Прочитанные в конце прогона, они описали бы
    // последнюю итерацию, а читались бы как итог всего прогона.
    //
    // Число генераций считается рядом с остальными ради того, чтобы их ноль
    // что-то значил: ноль обрывов при нуле генераций и ноль обрывов при десяти —
    // разные сообщения, а без этого числа выглядят одинаково.
    private var generationsInRun = 0
    private var ceilingHitsInRun = 0
    private var barrierStopsInRun = 0

    // Сколько вопросов человека цикл обработал за прогон.
    //
    // "Обработал", а не "ответил": считается и та обработка, что кончилась
    // ошибкой генерации, — человек в этом случае получает на экран сообщение об
    // ошибке, то есть вопрос не потерян, а отвечен плохо. Разница между хорошим
    // и плохим ответом видна в самом ответе, и второго числа для неё не нужно.
    //
    // ЧЕГО ЭТОТ НОЛЬ НЕ РАЗЛИЧАЕТ: "никто не спрашивал" и "спросили, а цикл в
    // это время шёл в опасной зоне и вопрос не забирал". Заводить третье число
    // ради второго случая не стали: он различается на экране и без него — рядом
    // стоит худшая зона за прогон, а сам вопрос остаётся необработанным в
    // канале, и следующая попытка спросить получит отказ. Если окажется, что
    // этих двух признаков не хватает, число завести.
    private var queriesHandledInRun = 0

    // Сбой ответа не отменяет уже подтверждённый результат теста. Если ещё
    // требуется правка, повторно звать тот же остановленный движок нельзя.
    private var questionInterrupted = false

    // Худшая зона, которую устройство прошло за прогон.
    //
    // Мгновенная зона в конце соврала бы: прогон идёт минутами, устройство
    // успевает нагреться на середине и остыть к концу. Начальное значение —
    // нынешняя зона, а не самая спокойная: назначать спокойную значило бы
    // утверждать, что прогон начался в покое, не спросив.
    private var worstZoneInRun: SafetyZone = watchdog.zone.value

    /**
     * Отметить нынешнюю зону. Зовётся НА КАЖДОМ событии потока, а не раз за
     * генерацию: между событиями проходят секунды, и зона, поднявшаяся и
     * опавшая внутри этого промежутка, иначе не была бы замечена вовсе.
     */
    private fun noteZone() {
        val now = watchdog.zone.value
        if (now.ordinal > worstZoneInRun.ordinal) worstZoneInRun = now
    }

    // Захардкоженное описание подзадачи для тестового сценария (см. run()) —
    // когда цикл будет получать реальные задачи, это должно приходить извне,
    // а не быть константой класса.
    private val taskDescription =
        "Исправить функцию sumPositive: она должна суммировать положительные числа списка."

    /** Детальный лог по каждой итерации TOTE-цикла — компиляция + вердикты C/B. */
    fun getDebugLog(): String =
        if (debugLog.isEmpty()) "Лог пуст (цикл ещё не запускался)" else debugLog.joinToString("\n\n---\n\n")

    /**
     * Item 9, второй проход: раньше только логировал решение классификатора.
     * Теперь реально отвечает — генерирует текст через llmEngine и передаёт его в
     * onAnswer, если он задан. label оставлен как есть, для наблюдаемости в логе.
     */
    private val queryHandler = QueryHandler<KotlinCodeState> { query, decision, _, _ ->
        val label = when (decision) {
            QueryDecision.Light -> "LIGHT (не связан с задачей)"
            QueryDecision.HeavyUrgent -> "HEAVY_URGENT (связан с задачей, короткий)"
            QueryDecision.HeavyDeferred -> "HEAVY_DEFERRED (связан с задачей, развёрнутый)"
        }
        debugLog.add("[item9] Запрос: \"$query\" -> $label")

        val finalAnswer = when (val reply = generate("ответ на вопрос", query, QUERY_TOKEN_LIMIT)) {
            is ModelReply.Completed -> reply.text
            is ModelReply.Interrupted -> {
                questionInterrupted = true
                "[Ошибка генерации: ${reply.reason}]"
            }
        }
        debugLog.add("[item9] Ответ ($label): $finalAnswer")
        // Считается ЗДЕСЬ, а не при получении вопроса: до этой точки вопрос
        // мог не дойти вовсе (оборванная генерация улетает исключением мимо).
        // Число означает "обработано до конца", и только его стоит показывать.
        queriesHandledInRun++
        onAnswer?.invoke("[$label]\n$finalAnswer")
    }

    /**
     * Item 5b(c): единственная проверка — влезает ли state.code в бюджет промпта.
     * Намеренно НЕ проверяет outcome.detail здесь — это отдельная забота
     * (stderr уже капается в TermuxKotlinCompiler через DataSieve, MAX_OUTPUT_BYTES=8000),
     * смешивать два независимых бюджета в одну проверку — то же нарушение
     * separated-continuity, которого проект избегает везде.
     */
    private val promptBudgetGate = PromptBudgetGate<KotlinCodeState> { state, _ ->
        if (PromptBudget.fits(state.code)) {
            BudgetVerdict.Allow
        } else {
            BudgetVerdict.Reject(
                "код (${PromptBudget.sizeBytes(state.code)} байт) не помещается в бюджет " +
                    "промпта (${PromptBudget.DEFAULT_MAX_COMPONENT_BYTES} байт) — правка вслепую " +
                    "невозможна, отказ вместо тихой обрезки"
            )
        }
    }

    private val test = StepTest<KotlinCodeState> { state ->
        val iterationNum = ++iterationCounter
        when (val result = compiler.compile(state.code)) {
            is CompileResult.Success -> {
                val outcome = resolveStructuralVerdict(state)
                val structural = (outcome as? StructuralCheckOutcome.Flagged)?.result
                logIteration(iterationNum, "компиляция: УСПЕХ", outcome)
                when (structural?.verdict) {
                    StructuralBoundary.ShrinkVerdict.SUSPICIOUS -> StepOutcome(
                        success = true,
                        usefulProgress = false,
                        signature = "OK",
                        detail = "${result.stdout}\n[структурная проверка: подозрительное " +
                            "сокращение функции '${structural.functionName}' " +
                            "(${(structural.shrinkRatio * 100).toInt()}%) — компиляция прошла, " +
                            "но прогресс НЕ засчитан из-за риска потери логики]"
                    )
                    StructuralBoundary.ShrinkVerdict.NEEDS_CONFIRMATION -> StepOutcome(
                        success = true,
                        // Это состояние означает, что даже после эскалации в stage B
                        // (BytecodeShrinkEscalator) вердикт остался неопределённым —
                        // либо одна из двух компиляций байткода не удалась, либо
                        // Termux/ActionGate отказали. Fail-closed: не блокируем, но
                        // явно помечаем как требующее подтверждения.
                        usefulProgress = true,
                        signature = "OK",
                        detail = "${result.stdout}\n[структурная проверка: серая зона для " +
                            "'${structural.functionName}' (${(structural.shrinkRatio * 100).toInt()}%) " +
                            "не разрешена даже после байткод-эскалации]"
                    )
                    else -> {
                        // Чистый, надёжный успех — единственный случай, когда снимок
                        // последнего стабильного состояния имеет смысл перезаписывать
                        // (item 6b/8, решение 2026-08-18: не при SUSPICIOUS/NEEDS_CONFIRMATION).
                        memory.saveStableSnapshot(state.code)
                        StepOutcome(
                            success = true,
                            usefulProgress = true,
                            signature = "OK",
                            detail = result.stdout
                        )
                    }
                }
            }
            is CompileResult.CompileFailure -> {
                // Структурная проверка сюда намеренно НЕ вызывается (см. комментарий
                // класса, фаза 4) — на сломанном промежуточном коде она не может дать
                // содержательный результат, а success уже false и так блокирует
                // ложный успех.
                debugLog.add("Итерация $iterationNum:\nкомпиляция: ОШИБКА (${result.stderr.take(150)})\nструктурная проверка: пропущена (CompileFailure)")
                StepOutcome(
                    success = false,
                    usefulProgress = true,
                    // Правка 2026-08-23: подпись нормализуется, detail остаётся сырым.
                    // Сырой stderr содержит путь к временному файлу с новым UUID на
                    // каждый вызов kotlinc, поэтому как подпись он бесполезен —
                    // RepeatDetector не мог узнать повтор ни разу.
                    signature = ErrorSignature.of(result.stderr.ifBlank { result.stdout }),
                    detail = result.stderr
                )
            }
            is CompileResult.Unavailable -> {
                debugLog.add("Итерация $iterationNum:\nкомпиляция: НЕДОСТУПНА (${result.reason})\nструктурная проверка: пропущена")
                throw StepUnavailable("компилятор недоступен")
            }
            is CompileResult.Denied -> {
                debugLog.add("Итерация $iterationNum:\nкомпиляция: ОТКЛОНЕНА (${result.reason})\nструктурная проверка: пропущена")
                throw StepUnavailable("нет разрешения на компиляцию")
            }
        }
    }

    private fun logIteration(iterationNum: Int, compileSummary: String, outcome: StructuralCheckOutcome) {
        val structuralSummary = when (outcome) {
            is StructuralCheckOutcome.NoPreviousCode ->
                "структурная проверка: нет предыдущей версии кода (первый шаг)"
            is StructuralCheckOutcome.FunctionsNotParsed ->
                "структурная проверка: функции не распознаны парсером (возможно, был сломанный синтаксис на предыдущем шаге)"
            is StructuralCheckOutcome.NoSignificantChange ->
                "структурная проверка: выполнена, значимых изменений не найдено (CLEAN)"
            is StructuralCheckOutcome.Flagged -> {
                val r = outcome.result
                "структурная проверка: функция '${r.functionName}', " +
                    "сокращение ${(r.shrinkRatio * 100).toInt()}%, вердикт ${r.verdict}"
            }
        }
        debugLog.add("Итерация $iterationNum:\n$compileSummary\n$structuralSummary")
    }

    /**
     * Stage C → (если нужно) Stage B. Вызывается ТОЛЬКО из ветки CompileResult.Success.
     * Возвращает явный StructuralCheckOutcome, различающий "нечего сравнивать",
     * "не удалось распарсить функции" и "сравнение прошло, но чисто" — раньше все три
     * случая тонули в одном и том же "null", что маскировало реальную работу проверки.
     */
    private suspend fun resolveStructuralVerdict(state: KotlinCodeState): StructuralCheckOutcome {
        val previous = state.previousCode ?: return StructuralCheckOutcome.NoPreviousCode
        val results = StructuralBoundary.evaluateShrink(previous, state.code)
        if (results.isEmpty()) return StructuralCheckOutcome.FunctionsNotParsed

        val worst = results
            .filter { it.verdict != StructuralBoundary.ShrinkVerdict.CLEAN }
            .maxByOrNull { it.shrinkRatio }
            ?: return StructuralCheckOutcome.NoSignificantChange

        val resolved = if (worst.verdict == StructuralBoundary.ShrinkVerdict.NEEDS_CONFIRMATION) {
            bytecodeEscalator.refine(worst)
        } else {
            worst
        }
        return StructuralCheckOutcome.Flagged(resolved)
    }

    /** Оборванная выдача не становится следующей редакцией или ответом собеседнику. */
    private suspend fun generate(label: String, prompt: String, limit: Int): ModelReply {
        var tokens = 0
        try {
            val reply = model.generate(prompt, limit, Work.CODE).onEach { event ->
                noteZone()
                if (event is GenerationEvent.Metrics) tokens = event.metrics.tokensPredicted
            }.collectModelReply(model.end, model.report)
            if (reply is ModelReply.Interrupted &&
                (reply.end == GenerationEnd.CANCELLED || reply.end == GenerationEnd.STOPPED_BY_CALLER)
            ) throw CancellationException("Генерация остановлена")
            return reply
        } finally {
            recordGeneration(label, tokens, limit)
        }
    }

    private val operate = StepOperate<KotlinCodeState> { state, outcome ->
        if (questionInterrupted) throw StepUnavailable("ответ прерван, правка не запускалась")
        if (outcome.loopPeriod > 0) {
            debugLog.add("Повторился цикл из ${outcome.loopPeriod} шагов. Ищу общую причину ошибок.")
        }
        val reply = generate("правка кода", buildPrompt(state, outcome), OPERATE_TOKEN_LIMIT)
        val cleanCode = when (reply) {
            is ModelReply.Completed -> extractKotlinCode(reply.text)
            is ModelReply.Interrupted -> {
                // Текст ошибки движка может включать ввод. В память идёт только вид остановки.
                val cause = when (reply.end) {
                    GenerationEnd.WATCHDOG_CRITICAL -> "опасная зона"
                    GenerationEnd.WATCHDOG_TIMEOUT -> "предел времени"
                    GenerationEnd.ENGINE_ERROR -> "ошибка движка"
                    else -> "нет подтверждения завершения"
                }
                throw StepUnavailable("правка прервана: $cause")
            }
        }
        if (cleanCode.isBlank()) throw StepUnavailable("модель не вернула код")
        state.copy(code = cleanCode, lastError = outcome.detail, previousCode = state.code)
    }

    private fun buildPrompt(state: KotlinCodeState, outcome: StepOutcome): String {
        return buildString {
            append("Есть сломанный фрагмент Kotlin-кода:\n\n")
            append(state.code)
            append("\n\nОшибка компиляции:\n")
            append(outcome.detail)
            if (outcome.loopPeriod > 0) {
                append("\n\nОдинаковые версии кода и ошибки ходят по кругу. " +
                    "Проверь вместе объявление и места использования. Сохрани задачу и сигнатуру функции.")
            }
            append(
                "\n\nНапиши ИСПРАВЛЕННЫЙ, полностью рабочий Kotlin-фрагмент. " +
                    "Выведи ТОЛЬКО код, без пояснений и без markdown-разметки."
            )
        }
    }

    /** Убирает markdown-обёртку (```kotlin ... ```), если модель её всё же добавила. */
    private fun extractKotlinCode(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val withoutFirstFence = trimmed.substringAfter("\n", trimmed)
        return withoutFirstFence.substringBeforeLast("```").trim()
    }

    /**
     * Запись о том, чем кончилась одна генерация.
     *
     * ЗОВЁТСЯ СРАЗУ ПОСЛЕ collect, и это не стилистика: оба отчёта движка
     * относятся к одной генерации и обнуляются в начале следующей.
     *
     * Слово "Ответ" в строке причины приходит из движка и означает здесь
     * сгенерированный код. Переписывать текст под цикл нельзя: два места,
     * называющие одно и то же своими словами, со временем расходятся, и по
     * экрану не понять, какое врёт (см. LlmEngine.getGenerationEndReport).
     *
     * ЧЕГО НЕ УМЕЕТ. Видно только то, что называет движок: отказ Termux или
     * гейта сюда не попадает. И числа выданных токенов нет вовсе, когда
     * генерацию оборвал барьер, — оборвав, он молчит в поток целиком, включая
     * событие с метриками. Поэтому отсутствие числа названо словами, а не
     * напечатано нулём: ноль читался бы как "ничего не выдано", хотя означает
     * "не сообщили". Который из двух случаев на самом деле — говорит причина
     * завершения, стоящая строкой выше.
     *
     * Поэтому обрывов считается ДВА РАЗНЫХ ВИДА, и сливать их нельзя. Наш
     * потолок токенов виден по метрикам и означает, что модели не хватило
     * длины. Обрыв барьером виден только по причине и означает, что не дало
     * устройство. Одно лечится числом, другое — остыванием.
     */
    private fun recordGeneration(label: String, tokensPredicted: Int, tokenLimit: Int) {
        generationsInRun++
        val end = model.end()
        if (end == GenerationEnd.WATCHDOG_CRITICAL || end == GenerationEnd.WATCHDOG_TIMEOUT) {
            barrierStopsInRun++
        }
        val lines = mutableListOf("$label: ${model.report()}")
        // Число печатается ВСЕГДА, а не только при обрезке. Иначе несработавший
        // потолок и неприехавшие метрики выглядят в журнале одинаково — в обоих
        // случаях про токены не сказано ничего, — и прибор молчит ровно там, где
        // его показания и нужны.
        lines += if (tokensPredicted > 0) {
            "Токенов выдано: $tokensPredicted из $tokenLimit."
        } else {
            "Движок числа выданных токенов не прислал."
        }
        lines += model.barrier()
        // Сравнение только на равенство и больше: перебрать потолок движок не
        // может, а меньшее значение означает, что модель закончила сама.
        if (tokenLimit > 0 && tokensPredicted >= tokenLimit) {
            ceilingHitsInRun++
            lines += "ВНИМАНИЕ: генерация обрезана на потолке $tokenLimit токенов — " +
                "модели не хватило длины, это наш предел, а не конец её мысли."
        }
        debugLog.add(lines.joinToString("\n"))
    }

    /**
     * Итог по вмешательствам за прогон. Числа — из полей выше, см. их объяснение.
     *
     * Зона стоит рядом с числом обрывов не для полноты: без неё ноль обрывов не
     * читается. Барьер молчал потому, что было прохладно, или потому, что
     * сломан, — на экране это выглядело бы одинаково.
     *
     * Названы только две зоны из четырёх, и это сознательно: остальные здесь
     * значат одно — "выше рабочей не поднималась". Разбирать их порознь значило
     * бы завести второе место, где зонам даются имена.
     */
    fun getInterferenceSummary(): String {
        val zone = when (worstZoneInRun) {
            SafetyZone.CRITICAL -> "Худшая зона за прогон: ОПАСНАЯ."
            SafetyZone.FATIGUE -> "Худшая зона за прогон: утомление."
            else -> "Худшая зона за прогон: выше рабочей не поднималась."
        }
        // Вопросы стоят в этой же строке, а не в отдельной: они тоже стоят
        // генераций и времени прогона, и читать их полагается вместе с числом
        // генераций. Отдельная строка позволила бы смотреть на одно, не видя
        // другого.
        val queries = if (queriesHandledInRun == 0) {
            "Вопросов во время прогона не обработано."
        } else {
            "Вопросов во время прогона обработано: $queriesHandledInRun."
        }
        return "Генераций за прогон: $generationsInRun. " +
            "Обрезано потолком токенов: $ceilingHitsInRun. " +
            "Оборвано барьером: $barrierStopsInRun. " + zone + " " + queries
    }

    /**
     * "Вакцина-строка" — запись о прогоне в Sticker-память.
     *
     * Переписана 29.08.2026. Что было и почему поменяли.
     *
     * Прежняя версия клала в память АРТЕФАКТ: при успехе — полный итоговый код,
     * при эвакуации и жёстком стопе — сырой stderr компилятора (до 8000 байт,
     * потолок DataSieve), а при эвакуации ещё и текст снимка стабильного
     * состояния. Записи выходили по 400-800 знаков.
     *
     * Измерено на живой базе 29.08.2026: из 13 записей памяти 7 были такими
     * логами. Счётчик обращений у них — 140-157 против 6-9 у фраз пользователя.
     * Причина в размере: чем крупнее запись, тем больше у неё поверхность для
     * случайного совпадения по слову, и тем чаще она выигрывает отбор. Подробный
     * разбор — в HourglassMemory.searchByWords.
     *
     * Но дело не только в размере. Итоговый код УЖЕ сохраняется отдельно и
     * раньше — memory.saveStableSnapshot() в test(), на ветке чистого успеха.
     * Вакцина-строка клала его в общую память вторым экземпляром, а на ветке
     * эвакуации сама же читала снимок и вклеивала третьим. Текст ошибки
     * компилятора долгим фактом не является вовсе: внутри цикла он уже отработал
     * (detail уходит в промпт, ErrorSignature — в сравнение шагов), а в памяти
     * остаётся мусором с UUID временного файла внутри.
     *
     * Теперь пишется ФАКТ вместо артефакта: какая задача, чем кончилась, за
     * сколько итераций. 125-165 знаков вместо 400-800.
     *
     * Ничто не пропало, всё лежит по своим местам (разделённая непрерывность):
     * код — в снимке, полный лог по итерациям с текстом ошибок — в debugLog,
     * доступном через getDebugLog(). Строка про снимок при эвакуации переехала
     * туда же, чтобы не исчезнуть молча.
     *
     * Чего здесь НЕТ сознательно: обрезки по длине. Запись коротка потому, что в
     * неё кладётся только факт, а не потому, что длинную подрезали — обрезанный
     * лог был бы бесполезен и вдобавок неотличим на вид от целого.
     *
     * Описание задачи оставлено целиком: без него запись не отвечает на вопрос
     * "какой это был прогон". Побочный эффект принят осознанно — словами задачи
     * запись может законно всплыть в отборе на близкий по смыслу вопрос.
     *
     * === Строка о вмешательствах ===
     *
     * Приписывается к неудачным исходам, и только когда вмешательства были.
     *
     * ЗАЧЕМ. Барьер обрывает генерацию молча: код приходит обрезанным, компилятор
     * ругается, цикл тратит попытку. Без этой приписки в памяти навсегда остаётся
     * "не решена за N итераций" — то есть отказ устройства записан как
     * неспособность агента. Прогон повторим, а запись нет: она осядет и будет
     * читаться как факт о том, на что агент способен.
     *
     * ПОЧЕМУ НЕ НА УСПЕХЕ. Промах, ради которого это пишется, — приписанная вина,
     * а вина приписывается только там, где записана неудача. Успех остаётся
     * успехом, сколько бы раз барьер ни вмешался по дороге.
     *
     * ПОЧЕМУ НЕ ВСЕГДА. Запись, дописываемая к каждому прогону, отменила бы то,
     * ради чего эта функция переписана: чем крупнее запись, тем больше у неё
     * поверхность для случайного совпадения по слову, и тем чаще она выигрывает
     * отбор у фраз пользователя. Молчание здесь означает "вмешательств не было",
     * и различить его от "не считали" можно по журналу прогона, где числа стоят
     * при любом исходе.
     */
    private fun interferenceClause(): String {
        if (barrierStopsInRun == 0 && ceilingHitsInRun == 0) return ""
        return " Вмешательства: обрывов барьером $barrierStopsInRun, " +
            "обрезок потолком $ceilingHitsInRun."
    }

    private suspend fun saveVaccineLine(result: ToteResult<KotlinCodeState>) {
        val text = when (result) {
            is ToteResult.Success ->
                "[TOTE] Задача «$taskDescription» решена за ${result.iterations} итераций."
            is ToteResult.Evacuated -> {
                // Снимок больше не попадает в память (он был там третьим экземпляром
                // того же кода), но факт его наличия остаётся видимым в логе прогона:
                // при эвакуации это единственное, что говорит, есть ли куда вернуться.
                val hasSnapshot = memory.hasStableSnapshot()
                debugLog.add(
                    if (hasSnapshot) {
                        "Эвакуация: снимок стабильного состояния есть, автоматически НЕ восстановлен"
                    } else {
                        "Эвакуация: снимка стабильного состояния ещё не было"
                    }
                )
                "[TOTE] Задача «$taskDescription» не решена: эвакуация после " +
                    "${result.iterations} итераций (${result.reason})." +
                    interferenceClause()
            }
            is ToteResult.HardStopped ->
                "[TOTE] Задача «$taskDescription» не решена: остановка на пределе " +
                    "в ${result.iterations} итераций." + interferenceClause()
        }
        // Дыра №4 (аудит 2026-08-21): вакцина-строка — вывод самого агента о
        // собственной работе, а не факт, сообщённый пользователем. До этой правки
        // она писалась как USER_STATED/OBSERVED, потому что saveEvent() не принимал
        // провенанс вообще. Теперь помечена честно: AGENT_INFERRED/INFERRED.
        // Tag намеренно оставлен "general" по умолчанию — смена тега изменила бы
        // группировку hotPool в RiskTrigger, это отдельное решение, не побочный
        // эффект правки провенанса.
        memory.saveEvent(text, SourceKind.AGENT_INFERRED, ConfidenceLevel.INFERRED)
    }

    suspend fun run(): ToteResult<KotlinCodeState> {
        debugLog.clear()
        iterationCounter = 0
        generationsInRun = 0
        ceilingHitsInRun = 0
        barrierStopsInRun = 0
        queriesHandledInRun = 0
        questionInterrupted = false
        worstZoneInRun = watchdog.zone.value
        // Отметка о начале — ради того, чтобы пустой журнал что-то значил.
        // Первая содержательная запись появляется только после компиляции, то
        // есть спустя десятки секунд; всё это время журнал был пуст, и пустота
        // читалась как "цикл не запускался". Прерванный на первой компиляции
        // прогон выглядел из-за этого как несостоявшийся запуск.
        debugLog.add("Прогон начат.")
        // Захардкоженная задача для теста цикла с реальной структурной проверкой
        // (не реальный ввод пользователя) — функция с полноценным телом и логической
        // опечаткой (tota вместо total), чтобы компиляция упала, но было что сравнивать
        // структурно уже со второго шага.
        val initialState = KotlinCodeState(
            code = """
                fun sumPositive(numbers: List<Int>): Int {
                    var total = 0
                    for (n in numbers) {
                        if (n > 0) {
                            total += n
                        }
                    }
                    return tota
                }
            """.trimIndent(),
            lastError = null
        )
        val engine = ToteEngine(
            test = test,
            operate = operate,
            watchdog = watchdog,
            pendingQuerySource = pendingQuerySource,
            queryHandler = queryHandler,
            promptBudgetGate = promptBudgetGate,
            // Компилятор не измеряет полезность незавершённой правки.
            // Проверяем возврат к тому же коду с той же ошибкой.
            workKey = { it.code },
        )
        // Итог пишется в finally: отмена уходит исключением мимо обычного
        // возврата, а прерванный прогон — как раз тот, о котором важнее всего
        // знать, сколько он успел сделать и в какой зоне шёл.
        val result = try {
            engine.run(initialState, taskDescription)
        } finally {
            debugLog.add(getInterferenceSummary())
        }
        // Вакцина-строка сюда НЕ переносится сознательно. Прерванный человеком
        // прогон — не неудача агента, и запись "не решена" была бы той же
        // приписанной виной, ради которой заведена строка о вмешательствах.
        saveVaccineLine(result)
        return result
    }

    private companion object {
        /**
         * Потолок длины на правку кода. Заведомо достаточная величина для
         * тестовой функции, НЕ измеренная: раньше здесь стояло 100, и генерация
         * обрывалась посреди слова ("return tota"), отчего следующая итерация
         * чинила собственный обрубок вместо исходной ошибки.
         *
         * Названо константой потому, что число нужно в двух местах — в вызове и
         * в сравнении, которое отличает обрезку от законченной мысли. Два
         * литерала разошлись бы молча, и сравнение стало бы врать.
         */
        const val OPERATE_TOKEN_LIMIT = 512

        /**
         * Потолок длины на ответ пользователю во время прогона. Той же природы —
         * назначен, не измерен, и заметно меньше: ответ на реплику идёт лишним
         * вызовом модели внутри итерации, то есть прямо в счёт времени задачи.
         */
        const val QUERY_TOKEN_LIMIT = 150
    }
}
