package com.uroboros.memory.judge.lab

import com.uroboros.llm.LayerRead
import com.uroboros.llm.WordDamage
import com.uroboros.memory.judge.DirectJudge
import com.uroboros.memory.judge.DirectJudgeDirections
import com.uroboros.memory.judge.MemoryJudge
import com.uroboros.memory.nav.MeaningVectors
import com.uroboros.memory.nav.LemmaDictionary
import com.uroboros.memory.nav.PersonForm
import com.uroboros.memory.nav.Razvilka
import com.uroboros.memory.nav.RazvilkaDirection
import com.uroboros.memory.nav.RetellTable
import java.awt.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.YearMonth
import javax.swing.*
import javax.swing.border.EmptyBorder

private const val OPEN = "Я не работал 2026-05-02.\nЯ работал 2026-06-06."
private const val CONTROL = "Я работал 2026-06-20."
private fun asset(name: String) = checkNotNull(CourtStudy::class.java.classLoader.getResourceAsStream(name))

private class Stand(private val court: ShadowCourt, private val comparison: CourtComparison) {
    private var snapshot: SessionResult? = null
    private var votes = "44"
    private val example by lazy {
        CourtStudy.exampleLayer(asset(DirectJudge.ASSET).bufferedReader().use { it.readText() })
    }

    private fun simulation(a: String, b: String, month: YearMonth): CourtComparison.Result {
        var index = 0
        val collision = votes == "miss"
        val digits = if (collision) "11" else votes
        val llm = object : MemoryJudge.Llm {
            override suspend fun answer(system: String, request: String) = digits[index++].toString()
        }
        if (!collision) return immediate { comparison.compare(a, b, month, null, if (votes == "—") null else llm) }
        var n = 0
        return immediate {
            comparison.compare(a, b, month, ForkMeter.MODEL, llm) { _, _, _, _ ->
                LayerRead.Read(if (n++ < 2) example.first else example.second)
            }
        }
    }

    fun evaluate(a: String, b: String, start: String, observations: String, control: String, reply: Boolean = false): String {
        val month = runCatching { YearMonth.parse(start.trim()) }.getOrNull()
            ?.takeIf { it.year in 1900..9998 } ?: return "Введите месяц в виде 2026-05."
        val loaded = snapshot
        val original = if (loaded == null) simulation(a.trim(), b.trim(), month) else {
            if (loaded.a != a || loaded.b != b || month != loaded.month)
                return "Пара или месяц изменены. Откройте снимок снова или выберите учебные ответы."
            loaded.result
        }
        val result = if (reply) comparison.explain(original, a.trim(), b.trim(), month, true) else original
        val overview = result.describe()
        val read = result.reading ?: return overview.trim()
        val s = read.schedule ?: return overview + read.reason.message
        val dates = s.dates
        fun rows(text: String) = text.lineSequence().filter { it.isNotBlank() }.take(65).toList()
        val known = rows(observations)
        val hidden = rows(control)
        if (known.size > 64 || hidden.size > 64) return "Слишком много строк. В каждом поле допустимо до 64."
        val open = known.mapIndexed { i, value -> court.observations(s, CourtStudy.row(3L + i, value)) }
        val count = open.count { it.isNotEmpty() }
        val held = hidden.mapIndexedNotNull { i, value -> court.evidence(s, CourtStudy.row(100L + i, value), true) }
        val complete = count == known.size && held.size == hidden.size
        val report = CourtBoards.examine(s.versions, s.open, open.flatten(), if (complete) held else emptyList())
        return overview + "\n" + buildString {
            appendLine("Доска А    •    Из ${s.versions.size} версий осталось ${report.remaining.size}")
            if (report.remaining.isNotEmpty()) appendLine(report.remaining.joinToString("   /   "))
            appendLine("Доска Б    •    Учтено строк $count из ${known.size}")
            if (report.counterexample != null) appendLine("Расхождение на дату ${dates[report.counterexample]}.")
            appendLine(report.stop.text + ".")
            report.question?.let { appendLine(s.question(it)) }
            appendLine()
            appendLine("Для подбора    ${s.open.joinToString("   ") { dates[it].toString() }}")
            appendLine("Для контроля    ${dates[4]}   ${dates[5]}")
            if (known.size > count) appendLine("Часть строк не подошла. Проверьте действие, форму и дату.")
            if (held.size < hidden.size) appendLine("Есть непрочитанные строки контроля.")
        }.trim()
    }

    fun demo() = evaluate(CourtStudy.FIRST, CourtStudy.SECOND, "2026-05", OPEN, CONTROL)

    fun checkCollision() {
        votes = "miss"
        check("Расхождение" in demo() && "Доска" !in demo())
        votes = "11"
        fun someone(reply: Boolean) = evaluate("Я дежурю.", "Ты не дежуришь.", "2026-05", "", "", reply)
        check(PersonReview.Note.ASK.message in someone(false))
        check(PersonReview.Note.SAME.message in someone(true))
        votes = "44"
    }

    fun panel(): JPanel {
        val canvas = Color(244, 247, 248)
        val ink = Color(25, 47, 54)
        val accent = Color(10, 96, 93)
        fun label(text: String, size: Int = 14) = JLabel(text).apply {
            foreground = ink
            font = Font(Font.SANS_SERIF, Font.BOLD, size)
        }
        fun field(text: String, lines: Int) = JTextArea(text, lines, 27).apply {
            font = Font(Font.SANS_SERIF, Font.PLAIN, 16)
            foreground = ink
            lineWrap = true
            wrapStyleWord = true
            margin = Insets(8, 10, 8, 10)
        }
        fun block(title: String, component: JComponent) = JPanel(BorderLayout(0, 6)).apply {
            isOpaque = false
            add(label(title), BorderLayout.NORTH)
            add(JScrollPane(component))
        }
        val first = field(CourtStudy.FIRST, 2)
        val second = field(CourtStudy.SECOND, 2)
        val open = field(OPEN, 3)
        val held = field(CONTROL, 3)
        val start = JTextField("2026-05", 8).apply { font = first.font }
        val answer = field("", 12).apply { isEditable = false; foreground = accent }
        val reply = JCheckBox("Вторая запись — ответ Александра собеседнику").apply { isOpaque = false }
        fun run() {
            answer.text = evaluate(first.text, second.text, start.text, open.text, held.text, reply.isSelected)
            answer.caretPosition = 0
        }
        reply.addActionListener { run() }
        val orders = ('1'..'4').flatMap { x -> ('1'..'4').map { y -> "$x$y" } }.filter { it != "44" }
        val options = listOf("44", "—", "miss") + orders
        val choices = JComboBox(options.map {
            when (it) {
                "—" -> "Без модели"
                "miss" -> "Пример пропуска"
                else -> "Опыт   ${it[0]} / ${it[1]}"
            }
        }.toTypedArray())
        choices.toolTipText = "Сначала А и Б, затем Б и А. 1 — спор, 2 — согласие, 3 — разные темы, 4 — мало сведений."
        val status = label("Учебные ответы заданы вручную. Модель не запущена.", 13)
        choices.addActionListener {
            if (choices.selectedIndex >= 0) {
                snapshot = null
                votes = options[choices.selectedIndex]
                status.text = when (votes) {
                    "—" -> "Только отбор и спектрометр."
                    "miss" -> "Имитация пропуска. Оба ответа и показания слоя заданы искусственно."
                    else -> "Учебные ответы заданы вручную. Модель не запущена."
                }
                run()
            }
        }
        val load = JButton("Снимок…").apply {
            addActionListener {
                val picker = JFileChooser()
                if (picker.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return@addActionListener
                val file = picker.selectedFile
                val data = try {
                    require(file.isFile && file.length() in 1..160000L)
                    file.inputStream().buffered().use { CourtSession.run(it, comparison) }
                } catch (_: Exception) {
                    answer.text = CourtSession.INVALID + " Предыдущие поля оставлены без изменений."
                    return@addActionListener
                }
                choices.selectedIndex = -1
                reply.isSelected = false
                snapshot = data
                first.text = data.a
                second.text = data.b
                start.text = data.month.toString()
                open.text = ""
                held.text = ""
                status.text = "Повтор снимка   /   Заявленные веса ${data.model.take(12)}…   /   Модель не запущена"
                run()
            }
        }
        val compare = JButton("Сравнить").apply {
            font = label("").font
            addActionListener { run() }
        }
        val clear = JButton("Убрать примеры").apply {
            addActionListener { open.text = ""; held.text = ""; run() }
        }
        val listen = object : javax.swing.event.DocumentListener {
            fun dirty() { answer.text = "Данные изменились. Нажмите «Сравнить»." }
            override fun insertUpdate(e: javax.swing.event.DocumentEvent) = dirty()
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) = dirty()
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) = dirty()
        }
        listOf(first, second, open, held, start).forEach { it.document.addDocumentListener(listen) }
        run()
        return JPanel(BorderLayout(0, 14)).apply {
            background = canvas
            border = EmptyBorder(20, 22, 18, 22)
            add(JPanel(GridLayout(0, 1, 0, 3)).apply {
                isOpaque = false
                add(label("Сравнение судей   /   Автор первой записи — владелец", 20))
                add(reply)
                add(status)
            }, BorderLayout.NORTH)
            add(JPanel(BorderLayout(0, 12)).apply {
                isOpaque = false
                add(JPanel(GridLayout(2, 2, 14, 8)).apply {
                    isOpaque = false
                    add(block("Первая запись", first))
                    add(block("Вторая запись", second))
                    add(block("Открытые факты по одному в строке", open))
                    add(block("Контроль из отдельного источника", held))
                }, BorderLayout.NORTH)
                add(block("Результат опыта    ·    Без записи в память", answer))
            })
            add(JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                isOpaque = false
                add(compare)
                add(clear)
                add(choices)
                add(load)
                add(label("Месяц"))
                add(start)
            }, BorderLayout.SOUTH)
        }
    }
}

/** Локальный повтор снятых показаний. Отпечаток и подача заявлены
 * поставщиком снимка. Самих весов и доступа к движку здесь нет. */
private fun replay(dir: File, meter: ForkMeter) {
    fun vector(name: String): FloatArray {
        val file = File(dir, name)
        require(file.length() == 3072L * 4) { "Ожидается одно состояние слоя в $name" }
        val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(3072) { bytes.float }
    }
    val lines = File(dir, "context.txt").readLines()
    require(lines.size == 4)
    println(meter.describe(ForkMeter.Snapshot(lines[0], lines[1].toInt(), lines[2], lines[3],
        vector("dispute.f32"), vector("fork.f32"), vector("reply.f32"))))
}

fun main(args: Array<String>) {
    val lexicon = asset("lemma_forms.txt").bufferedReader().useLines { LemmaDictionary.read(it) }
    PersonForm.lemmas = lexicon
    PersonForm.verbs = asset("verb_person_stems.txt").bufferedReader().useLines { RetellTable.readStems(it) }
    PersonForm.words = asset("word_stencil6.bin").use { WordDamage.read(it) }
    val raw = asset(Razvilka.ASSET).bufferedReader().use { it.readText() }
    val meter = ForkMeter((RazvilkaDirection.parse(raw) as RazvilkaDirection.Parsed.Ok).direction)
    val directions = asset(DirectJudge.ASSET).bufferedReader().use { it.readText() }
    val vectors = asset("meaning_vectors.bin").use { MeaningVectors.read(it) }
    val comparison = CourtComparison(lexicon, vectors, DirectJudgeDirections.parse(directions))
    val stand = Stand(ShadowCourt(lexicon), comparison)
    fun series() = when (args.drop(1)) {
        emptyList<String>() -> FalconStudy.Series.MAIN
        listOf("forge") -> FalconStudy.Series.FORGE
        listOf("retelling") -> FalconStudy.Series.RETELLING
        listOf("reserve") -> FalconStudy.Series.RESERVE
        listOf("dialogue") -> FalconStudy.Series.DIALOGUE
        listOf("fast") -> FalconStudy.Series.FAST
        listOf("fork") -> FalconStudy.Series.FORK
        listOf("gaps") -> FalconStudy.Series.GAPS
        listOf("context") -> FalconStudy.Series.CONTEXT
        listOf("people") -> FalconStudy.Series.PEOPLE
        else -> error("Неизвестная серия измерений")
    }
    when (args.firstOrNull()) {
        "--session", "--compare" -> {
            val connected = args[0] == "--session"
            val input = if (connected) System.`in` else File(args[1]).inputStream()
            val data = try {
                input.buffered().use { CourtSession.run(it, comparison, if (connected) System.out else null) }
            } catch (_: Exception) {
                System.err.println(CourtSession.INVALID)
                kotlin.system.exitProcess(2)
            }
            val text = data.result.describe() + (data.result.reading?.reason?.message ?: "")
            if (connected) println("done\t" + java.util.Base64.getEncoder().encodeToString(text.toByteArray()))
            else print(text)
        }
        "--dialogue-revisions" -> print(RevisionDialogue.replay(comparison, File(args[1])))
        "--words" -> wordStudy(File(args[1]), File(args[2]), File(args[3]), File(args[4]), File(args[5]))
        "--questions" -> FalconStudy.questions(java.io.DataOutputStream(System.out), series())
        "--report" -> print(FalconStudy.report(java.io.DataInputStream(System.`in`.buffered()), comparison, series(),
            directions, meter, ShadowCourt(lexicon)))
        "--forge-live" -> {
            require(args.size in 2..3 && args[1] in listOf("full", "short", "text"))
            ForgeBench.live(comparison, java.io.DataInputStream(System.`in`), java.io.DataOutputStream(System.out),
                args[1], args.getOrNull(2))
        }
        "--selection" -> print(ForgeBench.selection(comparison))
        "--forge-demo" -> print(forgeDemo(comparison, directions))
        "--episodes" -> {
            try {
                val control = when (args.drop(1)) {
                    emptyList<String>() -> EpisodeCourt.Control.ONE
                    listOf("double") -> EpisodeCourt.Control.TWO
                    else -> throw IllegalArgumentException()
                }
                val bytes = System.`in`.readNBytes(131073)
                require(bytes.size <= 131072)
                print(EpisodeStudy.run(lexicon, bytes.decodeToString(throwOnInvalidSequence = true), control))
            } catch (_: IllegalArgumentException) {
                System.err.println("Проверьте поля и размер пакета эпизода.")
                kotlin.system.exitProcess(2)
            } catch (_: java.nio.charset.CharacterCodingException) {
                System.err.println("Нужен текст UTF-8.")
                kotlin.system.exitProcess(2)
            }
        }
        "--dissent" -> print(DissentStudy.run(comparison.shadow))
        "--expected-day" -> print(ExpectedStudy.run(comparison.shadow))
        "--absence" -> print(AbsenceStudy.run(comparison.shadow))
        "--revisions" -> print(RevisionStudy.replay(comparison, File(args[1])))
        "--late" -> print(LateStudy.demo(comparison) + LateStudy.cycles())
        "--lessons" -> {
            try {
                require(args.size == 2)
                val data = System.`in`.readNBytes(1024 * 1024 + 1)
                require(data.size <= 1024 * 1024)
                val text = data.decodeToString(throwOnInvalidSequence = true)
                print(LessonReplay.run(File(args[1]).toPath(), comparison.shadow,
                    text.reader().buffered().lineSequence()))
            } catch (_: Exception) {
                System.err.println("Пакет отклонён. Проверьте журнал, порядок номеров, формат полей и доступ к файлу.")
                kotlin.system.exitProcess(2)
            }
        }
        "--horizon" -> print(LessonStudy.horizon())
        "--reconsider" -> print(LessonStudy.demo() + LessonStudy.experiment())
        "--learning" -> print(QuestionStudy.describe())
        "--state-selection" -> print(ForgeBench.stateSelection(comparison, lexicon))
        "--predicates" -> print(immediate { PredicateStudy(lexicon).report(comparison) })
        "--advance-context" -> print(immediate { AdvanceStudy.report(comparison, PredicateStudy(lexicon), PairGround(lexicon), context = true) })
        "--advance-cost" -> print(immediate { AdvanceStudy.report(comparison, PredicateStudy(lexicon), PairGround(lexicon), cost = true) })
        "--advance" -> print(immediate { AdvanceStudy.report(comparison, PredicateStudy(lexicon), PairGround(lexicon)) })
        "--coverage" -> print(immediate { CourtTransfer.measure(comparison) }.describe())
        "--test" -> {
            CourtStudy.run(lexicon, raw)
            EpisodeStudy.verify(lexicon)
            immediate { AdvanceStudy.report(comparison, PredicateStudy(lexicon), PairGround(lexicon), cost = true, context = true) }
            AbsenceStudy.run(comparison.shadow)
            ExpectedStudy.run(comparison.shadow)
            DissentStudy.run(comparison.shadow)
            RevisionStudy.verify(comparison)
            LateStudy.demo(comparison)
            LessonStudy.demo()
            LessonStudy.horizon()
            stand.checkCollision()
            forgeDemo(comparison, directions)
            check(CourtBoards.Stop.FIT.text in stand.demo())
            check(CourtBoards.Stop.VETO.text in stand.evaluate(CourtStudy.FIRST, CourtStudy.SECOND,
                "2026-05", OPEN, "Я не работал 2026-06-20."))
            check(CourtBoards.Stop.QUESTION.text in stand.evaluate(CourtStudy.FIRST, CourtStudy.SECOND,
                "2026-05", "", ""))
            check(CourtBoards.Stop.NO_CONTROL.text in stand.evaluate(CourtStudy.FIRST, CourtStudy.SECOND,
                "2026-05", OPEN, CONTROL + "\nНеразобранная строка."))
            check(CourtBoards.Stop.NO_CONTROL.text in stand.evaluate(CourtStudy.FIRST, CourtStudy.SECOND,
                "2026-05", OPEN + "\nЯ работал над отчётом за май.", CONTROL))
            RevisionDialogue.verify(comparison)
            println("Проверки стенда прошли.")
        }
        "--replay" -> replay(File(args[1]), meter)
        "--demo" -> println("Учебный пример. Показания 4 / 4 заданы вручную.\n" + stand.demo() + "\n" + meter.describe(null))
        else -> if (GraphicsEnvironment.isHeadless()) println("Учебный пример. Модель не запущена.\n" + stand.demo()) else SwingUtilities.invokeLater {
            JFrame("Александр  /  Стенд суда").apply {
                defaultCloseOperation = JFrame.EXIT_ON_CLOSE
                contentPane = stand.panel()
                pack()
                val bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
                setSize(minOf(width, bounds.width), minOf(height, bounds.height))
                setLocationRelativeTo(null)
                isVisible = true
            }
        }
    }
}
