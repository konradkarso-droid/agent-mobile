package com.uroboros.memory.judge.lab

import com.uroboros.llm.WordDamage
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

private class Stand(private val court: ShadowCourt) {
    fun evaluate(a: String, b: String, start: String, observations: String, control: String): String {
        val month = runCatching { YearMonth.parse(start.trim()) }.getOrNull()
            ?.takeIf { it.year in 1900..9998 } ?: return "Введите месяц в виде 2026-05."
        val read = court.read(CourtStudy.row(1, a.trim()), CourtStudy.row(2, b.trim()), "44", month)
        val s = read.schedule ?: return read.reason.message + "\nСравнение графиков не запущено."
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
        return buildString {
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
        val answer = field("", 9).apply { isEditable = false; foreground = accent }
        fun run() {
            answer.text = evaluate(first.text, second.text, start.text, open.text, held.text)
            answer.caretPosition = 0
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
                add(label("Суд при неопределённости", 22))
                add(label("Учебный режим   /   Один автор   /   Ответы 4 и 4 заданы   /   Без записи в память", 13))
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
                add(block("Проверка двух досок", answer))
            })
            add(JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                isOpaque = false
                add(compare)
                add(clear)
                add(label("Первый месяц"))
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
    val stand = Stand(ShadowCourt(lexicon))
    when (args.firstOrNull()) {
        "--test" -> {
            CourtStudy.run(lexicon, raw)
            check(CourtBoards.Stop.FIT.text in stand.demo())
            check(CourtBoards.Stop.VETO.text in stand.evaluate(CourtStudy.FIRST, CourtStudy.SECOND,
                "2026-05", OPEN, "Я не работал 2026-06-20."))
            check(CourtBoards.Stop.QUESTION.text in stand.evaluate(CourtStudy.FIRST, CourtStudy.SECOND,
                "2026-05", "", ""))
            check(CourtBoards.Stop.NO_CONTROL.text in stand.evaluate(CourtStudy.FIRST, CourtStudy.SECOND,
                "2026-05", OPEN, CONTROL + "\nНеразобранная строка."))
            check(CourtBoards.Stop.NO_CONTROL.text in stand.evaluate(CourtStudy.FIRST, CourtStudy.SECOND,
                "2026-05", OPEN + "\nЯ работал над отчётом за май.", CONTROL))
            println("Проверки стенда прошли.")
        }
        "--replay" -> replay(File(args[1]), meter)
        "--demo" -> println(stand.demo() + "\n" + meter.describe(null))
        else -> if (GraphicsEnvironment.isHeadless()) println(stand.demo()) else SwingUtilities.invokeLater {
            JFrame("Александр  /  Стенд суда").apply {
                defaultCloseOperation = JFrame.EXIT_ON_CLOSE
                contentPane = stand.panel()
                pack()
                setLocationRelativeTo(null)
                isVisible = true
            }
        }
    }
}
