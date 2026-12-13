// ============================================================================
// Архитектурный прибор: аудитор зависимостей мозга (каналы A и C).
// tools/audit/Audit.kt. Запуск: ./tools/audit/run.sh из корня репозитория.
// Чистый Kotlin на JVM, без Android и без сети. Приложение его не импортирует.
//
// ЧТО ПРОВЕРЯЕТ (логика восстановлена 1:1 из полной версии прибора, коммит
// a23bb86, .github/workflows/audit.yml; проверена локально 1:1 в PR #215/#216):
//   - ПАРИТЕТ N/M: N — файлы .kt/.java, найденные в каталоге исходников,
//     M — файлы, объявленные в MAP (единственное место истины о слоях —
//     .github/workflows/audit.yml). Паритет = точное совпадение множеств:
//     ни необъявленных, ни пропавших. Правило перенесено как есть.
//   - КАНАЛ A «андроид-импорт в мозге»: файл слоя L1/L3 импортирует android.*
//     или androidx.* (или содержит Thread()). Блокировщик переноса мозга на
//     десктоп. java.io.File блокировщиком НЕ считается: он есть и в JVM на
//     десктопе, поэтому идёт в «долг шва» ([IO]); путь к файлу мозгу должен
//     приходить снаружи.
//   - КАНАЛ C «мозг конструирует/ест строку из чужого файла»: файл L1/L3
//     ссылается в коде (без комментариев/строк) на имя класса с @Entity,
//     определённого в ДРУГОМ файле. Каналы A и C — РАЗНЫЕ блокировщики,
//     в один балл не сводятся; файл может быть в обоих.
//   - K — число строк Room: классы с @Entity, список строится СНИЗУ из
//     признака @Entity в файле, не руками. Пустой K при живом Room = прибор
//     сломан (красный), молчание отличимо от поломки.
//
// ЧЕГО ПРИБОР НЕ УМЕЕТ (CHECKLIST п.8, границы лежат рядом с механизмом):
//   - НЕ видит reflection и динамические импорты;
//   - не видит путь, зашитый строкой: файл мозга с java.io.File и без
//     android-импорта проходит как долг шва, даже если путь годится только
//     телефону (путь из Context поймает импорт Context);
//   - вырезание комментариев/строк для канала C может пропустить ссылку
//     внутри строкового литерала;
//   - канал C не различает «конструирует vs читает поля»;
//   - класс-имя внутри строкового литерала может дать ложное определение
//     строки (лишнее, терпимо); накопитель промахивается только в лишнее;
//   - строки, объявленные L0 в карте, физически могут лежать в L3-папках
//     (dream/...): при переносе их надо вынести в отдельный L0-модуль, иначе
//     канал C чист, а компиляция L3 всё равно требует Room;
//   - слой берётся ТОЛЬКО из явной карты MAP, не выводится по имени/пакету;
//     карта предварительна.
//
// БАЗЛАЙН: tools/audit/baseline-A.txt — список файлов канала A, снятый
// прибором (--emit-baseline) как существующий долг. CI валит PR
// только если в канале A появился файл, которого НЕТ в базлайне (регрессия),
// или сломался паритет N/M, или прибор упал/промолчал. Уменьшение канала A —
// правка baseline-A.txt, видимая в диффе PR. После мерджа чисток канала A
// базлайн переснимается прогоном на свежем main.
//
// ПОЧЕМУ ПРИБОР УСЕЧЛИ (коммит 3a8a140, PR #213, 2026-12-04): правка из
// веб-интерфейса GitHub («Update audit.yml») несла починку regex @Entity для
// многострочных аргументов (tableName/primaryKeys на своих строках — старый
// regex пропускал 4 из 26 строк) и обновлённый заголовок, но ТЕЛО прибора
// потерял: файл оборвался на комментарии «Список строк СНИЗУ…», скрипт
// остался синтаксически валиден, молча выходил с кодом 0 и печатал пустоту.
// Свидетельство случайности, а не причины: сообщение коммита без обоснования,
// удалённый код — только stdlib Python, ничего его не заменило, уцелевший
// текст — точный префикс старого файла. Восстановление безопасно: причина
// усечения не была реальным ограничением (ни лимита CI, ни зависимости, ни
// секретов), починка regex воплощена здесь, а молчание закрыто fail-closed
// кодами выхода и CI-проверкой сигнатуры (см. README.md рядом).
//
// КОДЫ ВЫХОДА (fail-closed, «тихо пропустить канал» не бывает):
//   0 — всё посчитано, паритет цел, регрессий канала A нет;
//   1 — паритет N/M сломан (необъявленные и/или пропавшие файлы);
//   2 — MAP не найден/не читается/пуст (с причиной);
//   3 — каталог исходников не найден;
//   4 — N=0: исходники не найдены (пустая таблица невозможна);
//   5 — K=0 при живом Room (сканер строк сломан);
//   6 — регрессия канала A: файл в канале A вне базлайна;
//   7 — базлайн не найден/пуст;
//   64 — неверные аргументы.
//
// ПЕРЕСЪЁМ БАЗЛАЙНА: ./tools/audit/run.sh --emit-baseline tools/audit/baseline-A.txt
// — прибор сам записывает список канала A (не руками), регрессия в этом
// прогоне не сверяется. Числа последнего снимка — в tools/audit/README.md.
// ============================================================================

import java.io.File
import kotlin.system.exitProcess

private const val EXIT_OK = 0
private const val EXIT_PARITY = 1
private const val EXIT_MAP = 2
private const val EXIT_ROOT = 3
private const val EXIT_NO_SOURCES = 4
private const val EXIT_K_ZERO = 5
private const val EXIT_A_REGRESSION = 6
private const val EXIT_BASELINE = 7
private const val EXIT_USAGE = 64

/** Импорт «андроида» в файле: android.*, androidx.*, java.io.File (последний — только долг шва). */
private val IMP = Regex(
    """^\s*import\s+(android\.[\w.]+|androidx\.[\w.]+|java\.io\.File)\s*$""",
    setOf(RegexOption.MULTILINE)
)
/** Конструктор потока без импорта — тоже андроид-шов. */
private val THR = Regex("""\bThread\s*\(""")
/** UI-импорты: допустимы только в L5. */
private val UI = Regex("""android\.(widget|view)\.|androidx\.appcompat|databinding""")
/** Стандартная библиотека JVM: на десктопе работает, поэтому не блокировщик канала A. */
private const val JVM_FILE = "java.io.File"
/** Долг шва (перенос не блокируют, но в адаптер их придётся унести). */
private val IO = setOf(JVM_FILE, "android.os.Handler", "Thread()")
/** Что разрешено в L0: Room, Context, аннотации androidx. */
private fun ok0(h: String) =
    h.startsWith("androidx.room") || h == "android.content.Context" || h.startsWith("androidx.annotation")

/** Запись MAP: "путь/Файл.kt":"Lx". Читается ТОЛЬКО из audit.yml. */
private val ENTRY = Regex("\"([^\"]+\\.(?:kt|java))\"\\s*:\\s*\"(L\\d)\"")

private val ENTITY_ANCHOR = Regex("""@Entity\b""")
private val IDENT = Regex("""[A-Za-z_]\w*""")
private val MODIFIERS = setOf("data", "internal", "private", "public", "sealed", "value", "abstract")

private fun fail(code: Int, msg: String): Nothing {
    System.err.println("🚨 ПРИБОР УПАЛ (код $code): $msg")
    exitProcess(code)
}

/*
 * Срезка комментариев и строк — ручные сканеры, побуквенно повторяющие
 * поведение паттернов полной версии (Python re): та же последовательность
 * проходов и та же семантика открытия/закрытия. Java-regex рекурсивен
 * на длинных файлах и падал переполнением стека — потому сканеры ручные.
 */

/** Блочный комментарий до БЛИЖАЙШЕГО закрывающего (lazy-семантика Python). */
private fun stripBlockComments(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        if (s.startsWith("/*", i)) {
            val end = s.indexOf("*/", i + 2)
            if (end >= 0) {
                i = end + 2
            } else {
                out.append(s[i]); i++
            }
        } else {
            out.append(s[i]); i++
        }
    }
    return out.toString()
}

/** Строчный комментарий — до конца строки, без самого перевода строки. */
private fun stripLineComments(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        if (s.startsWith("//", i)) {
            while (i < s.length && s[i] != '\n') i++
        } else {
            out.append(s[i]); i++
        }
    }
    return out.toString()
}

/** Тройные кавычки-строка: от «три кавычки» до следующих «три кавычки», заменяется на пустую пару кавычек. */
private fun stripTripleStrings(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        if (s.startsWith("\"\"\"", i)) {
            val end = s.indexOf("\"\"\"", i + 3)
            if (end >= 0) {
                out.append("\"\"")
                i = end + 3
            } else {
                out.append(s[i]); i++
            }
        } else {
            out.append(s[i]); i++
        }
    }
    return out.toString()
}

/**
 * Обычная строка в кавычках (или в апостофах): пара «бэкслеш + символ» —
 * только если символ не перевод строки (точка в Python без DOTALL не ест
 * новую строку); незакрытая кавычка — не совпадение, сканирование
 * продолжается со следующего символа, как в regex-движке.
 */
private fun stripQuoted(s: String, quote: Char): String {
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        if (s[i] == quote) {
            var j = i + 1
            var closed = false
            while (j < s.length) {
                val c = s[j]
                if (c == quote) { closed = true; break }
                if (c == '\\') {
                    if (j + 1 < s.length && s[j + 1] != '\n') j += 2 else break
                } else {
                    j++
                }
            }
            if (closed) {
                out.append(quote).append(quote)
                i = j + 1
            } else {
                out.append(s[i]); i++
            }
        } else {
            out.append(s[i]); i++
        }
    }
    return out.toString()
}

/** Вырезает комментарии и строковые литералы — для канала C. */
private fun strip(s: String): String {
    var t = stripBlockComments(s)
    t = stripLineComments(t)
    t = stripTripleStrings(t)
    t = stripQuoted(t, '"')
    t = stripQuoted(t, '\'')
    return t
}

private fun skipWs(t: String, i: Int): Int {
    var j = i
    while (j < t.length && (t[j] == ' ' || t[j] == '\t' || t[j] == '\r' || t[j] == '\n')) j++
    return j
}

/** Индекс после скобки ')', парной открывающей в t[start]=='('. Незакрытая — конец текста. */
private fun skipBalanced(t: String, start: Int): Int {
    var depth = 0
    var j = start
    while (j < t.length) {
        when (t[j]) {
            '(' -> depth++
            ')' -> {
                depth--
                if (depth == 0) return j + 1
            }
        }
        j++
    }
    return j
}

/**
 * Сканер строк Room: @Entity → имя класса. Правка, заявленная в 3a8a140:
 * ловит МНОГОСТРОЧНЫЕ аргументы @Entity( tableName/primaryKeys на своих
 * строках) и все формы модификаторов class, чтобы не пропустить настоящую
 * строку; имя класса внутри строкового литерала может дать лишнее — терпимо.
 */
private fun scanEntities(t: String): List<String> {
    val out = mutableListOf<String>()
    for (m in ENTITY_ANCHOR.findAll(t)) {
        var i = skipWs(t, m.range.last + 1)
        if (i < t.length && t[i] == '(') i = skipBalanced(t, i)
        // прочие аннотации на следующих строках (@PrimaryKey и т.п.)
        while (true) {
            val j = skipWs(t, i)
            if (j < t.length && t[j] == '@') {
                var k = j + 1
                val id = IDENT.matchAt(t, k)
                if (id != null) k += id.value.length
                k = skipWs(t, k)
                if (k < t.length && t[k] == '(') k = skipBalanced(t, k)
                i = k
            } else {
                i = j
                break
            }
        }
        // модификаторы class (data/internal/…)
        while (true) {
            val j = skipWs(t, i)
            val id = if (j < t.length) IDENT.matchAt(t, j) else null
            if (id != null && id.value in MODIFIERS) i = j + id.value.length
            else {
                i = j
                break
            }
        }
        i = skipWs(t, i)
        if (t.startsWith("class", i) && (i + 5 >= t.length || t[i + 5].isWhitespace())) {
            val k = skipWs(t, i + 5)
            val name = if (k < t.length) IDENT.matchAt(t, k) else null
            if (name != null) out.add(name.value)
        }
    }
    return out
}

/** Одна строка полной таблицы — как в полной версии прибора. */
private data class Row(val rel: String, val layer: String, val hits: List<String>, val bad: List<String>, val verdict: String)

fun main(args: Array<String>) {
    var mapPath = ".github/workflows/audit.yml"
    var rootPath = "app/src/main/java/com/uroboros"
    var baselinePath = "tools/audit/baseline-A.txt"
    var emitBaselinePath: String? = null
    var i = 0
    while (i < args.size) {
        when (args[i]) {
            "--map" -> {
                if (i + 1 >= args.size) fail(EXIT_USAGE, "у --map нет значения")
                mapPath = args[i + 1]; i += 2
            }
            "--root" -> {
                if (i + 1 >= args.size) fail(EXIT_USAGE, "у --root нет значения")
                rootPath = args[i + 1]; i += 2
            }
            "--baseline" -> {
                if (i + 1 >= args.size) fail(EXIT_USAGE, "у --baseline нет значения")
                baselinePath = args[i + 1]; i += 2
            }
            "--emit-baseline" -> {
                if (i + 1 >= args.size) fail(EXIT_USAGE, "у --emit-baseline нет значения")
                emitBaselinePath = args[i + 1]; i += 2
            }
            else -> fail(EXIT_USAGE, "неизвестный аргумент: ${args[i]} (допустимы --map, --root, --baseline, --emit-baseline)")
        }
    }

    // --- MAP: единственное место истины о слоях ---
    val mapFile = File(mapPath)
    if (!mapFile.isFile) {
        fail(EXIT_MAP, "MAP не найден: $mapPath. Единственное место истины о слоях — .github/workflows/audit.yml (см. tools/audit/README.md).")
    }
    val mapText = try {
        mapFile.readText()
    } catch (e: Exception) {
        fail(EXIT_MAP, "MAP не читается: $mapPath — ${e.message}")
    }
    val MAP = LinkedHashMap<String, String>()
    for (m in ENTRY.findAll(mapText)) {
        val rel = m.groupValues[1]
        val first = MAP.putIfAbsent(rel, m.groupValues[2])
        if (first != null && first != m.groupValues[2]) {
            fail(EXIT_MAP, "MAP противоречив: файл '$rel' объявлен дважды с разными слоями ($first и ${m.groupValues[2]})")
        }
    }
    if (MAP.isEmpty()) {
        fail(EXIT_MAP, "MAP пуст: в $mapPath не распознано ни одной записи вида \"путь/Файл.kt\":\"Lx\".")
    }

    // --- исходники ---
    val srcRoot = File(rootPath)
    if (!srcRoot.isDirectory) {
        fail(EXIT_ROOT, "каталог исходников не найден: $rootPath (ожидается корень com/uroboros).")
    }
    val found = LinkedHashMap<String, String>()
    for (f in srcRoot.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }) {
        val rel = f.toRelativeString(srcRoot).replace(File.separatorChar, '/')
        found[rel] = try {
            f.readText()
        } catch (e: Exception) {
            fail(EXIT_MAP, "не читается файл исходника $rel — ${e.message}")
        }
    }
    if (found.isEmpty()) {
        fail(EXIT_NO_SOURCES, "N=0: в $rootPath не найдено ни одного .kt/.java — пустая таблица невозможна, молчание отличимо от поломки.")
    }

    // --- строки Room снизу из признака @Entity ---
    val entityDef = LinkedHashMap<String, String>() // имя строки -> файл-определитель
    for (rel in found.keys) {
        for (name in scanEntities(found[rel]!!)) {
            entityDef.putIfAbsent(name, rel)
        }
    }
    val roomAlive = found.values.any { it.contains("androidx.room") }
    if (entityDef.isEmpty() && roomAlive) {
        fail(EXIT_K_ZERO, "K=0 при живом Room (импорты androidx.room есть, а @Entity-строк не найдено) — сканер строк сломан.")
    }

    val declared = MAP.keys.toSet()
    val foundSet = found.keys.toSet()
    val undeclared = (foundSet - declared).toSortedSet()
    val missing = (declared - foundSet).toSortedSet()

    // --- каналы и вердикты, как в полной версии ---
    val rows = mutableListOf<Row>()
    val chanA = mutableListOf<Row>()
    val chanC = mutableListOf<Pair<String, List<String>>>()
    var nBrain = 0
    var nCoupling = 0
    var nDataUi = 0
    var nDebt = 0
    val blocked = mutableSetOf<String>()
    for (rel in found.keys.toList()) {
        val txt = found[rel]!!
        val layer = MAP[rel]
        var hits = IMP.findAll(txt).map { it.groupValues[1] }.distinct().sorted().toMutableList()
        if (THR.containsMatchIn(txt)) hits.add("Thread()")
        if (layer == null) {
            rows.add(Row(rel, "?", hits, emptyList(), "⚠️ слой не объявлен в карте"))
            continue
        }
        val pureBad = if (layer == "L1" || layer == "L3") hits.filter { it != JVM_FILE } else emptyList()
        val uiBad = if (layer != "L5") hits.filter { UI.containsMatchIn(it) } else emptyList()
        val l0Bad = if (layer == "L0") hits.filter { !ok0(it) } else emptyList()
        val ioBad = if (layer in setOf("L0", "L1", "L2", "L3")) hits.filter { it in IO } else emptyList()
        // канал C: мозг (L1/L3) конструирует/ест строку из чужого файла
        val coupling = mutableListOf<String>()
        if (layer == "L1" || layer == "L3") {
            val code = strip(txt)
            for ((entity, defRel) in entityDef) {
                if (defRel != rel && Regex("""\b${Regex.escape(entity)}\b""").containsMatchIn(code)) {
                    coupling.add(entity)
                }
            }
            coupling.sort()
        }
        val chanAF = pureBad.isNotEmpty()
        val chanCF = coupling.isNotEmpty()
        if (chanAF || chanCF) blocked.add(rel)
        if (chanAF) nBrain++
        if (chanCF) nCoupling++
        val verdict: String
        var bad: List<String> = emptyList()
        when {
            pureBad.isNotEmpty() -> {
                bad = pureBad; verdict = "нарушение мозга (android-импорт): требуется адаптер"
            }
            uiBad.isNotEmpty() -> {
                bad = uiBad; verdict = "нарушение: UI только в L5"; nDataUi++
            }
            l0Bad.isNotEmpty() -> {
                bad = l0Bad; verdict = "нарушение: в L0 только Room/Context"; nDataUi++
            }
            ioBad.isNotEmpty() -> {
                bad = ioBad; verdict = "долг шва: File/Thread/Handler в адаптер"; nDebt++
            }
            hits.isEmpty() && coupling.isEmpty() -> verdict = "чисто"
            else -> verdict = "ОК для Android-слоя"
        }
        val v = if (coupling.isNotEmpty()) {
            verdict + " + 🔗 coupling мозга к строке: " + coupling.joinToString(", ")
        } else verdict
        val row = Row(rel, layer, hits, bad, v)
        rows.add(row)
        if (chanAF) chanA.add(row)
        if (chanCF) chanC.add(rel to coupling.toList())
    }

    // --- базлайн канала A (снимок/сверка) ---
    val chanAPaths = chanA.map { it.rel }.toSortedSet()
    if (emitBaselinePath != null) {
        // Пересъём базлайна: список канала A пишется прибором (не руками),
        // регрессия в этом прогоне не сверяется — снимок и есть предмет сверки.
        val shot = buildString {
            appendLine("# Базлайн канала A (android-импорт в мозге L1/L3).")
            appendLine("# Снят прибором ./tools/audit/run.sh --emit-baseline на main в момент снимка.")
            appendLine("# Уменьшение — правка этого файла в диффе PR; это существующий долг, не регрессия.")
            appendLine("# Новые файлы вне этого списка = регрессия канала A = красный CI.")
            for (p in chanAPaths) appendLine(p)
        }
        try {
            File(emitBaselinePath).writeText(shot)
        } catch (e: Exception) {
            fail(EXIT_BASELINE, "не удалось записать базлайн: $emitBaselinePath — ${e.message}")
        }
    }
    var newInA: Set<String> = emptySet()
    var goneFromA: Set<String> = emptySet()
    var baselineCount = -1
    if (emitBaselinePath == null) {
        val baselineFile = File(baselinePath)
        if (!baselineFile.isFile) {
            fail(EXIT_BASELINE, "базлайн канала A не найден: $baselinePath (снимок: ./tools/audit/run.sh --emit-baseline <путь>, см. tools/audit/README.md).")
        }
        val baselineLines = try {
            baselineFile.readLines().map { it.trim() }
        } catch (e: Exception) {
            fail(EXIT_BASELINE, "базлайн не читается: $baselinePath — ${e.message}")
        }
        val baseline = baselineLines.filter { it.isNotEmpty() && !it.startsWith("#") }.toSortedSet()
        // Пустой список законен: так выглядит снимок, когда канал A = 0. Порченый
        // файл отличаем по шапке: прибор пишет её при каждом снимке, а обрезанный
        // или стёртый файл остаётся без неё.
        if (baseline.isEmpty() && baselineLines.none { it.startsWith("# Базлайн канала A") }) {
            fail(EXIT_BASELINE, "базлайн пуст и без шапки (порчен?): $baselinePath")
        }
        baselineCount = baseline.size
        newInA = (chanAPaths - baseline).toSortedSet()
        goneFromA = (baseline - chanAPaths).toSortedSet()
    }

    // ================= ПЕЧАТЬ =================
    val n = foundSet.size
    val m = declared.size
    val parityOk = undeclared.isEmpty() && missing.isEmpty()
    println("## 📊 Аудит слоёв (без LLM, 0 ₽)")
    println()
    println("📡 ПРИБОР: N=$n, M=$m, N−M=${n - m}, K=${entityDef.size}. MAP прочитан из $mapPath (${m} записей).")
    if (parityOk) println("ПАРИТЕТ N/M: ✅ N=M — необъявленных нет, пропавших нет.")
    else println("ПАРИТЕТ N/M: ❌ СЛОМАН — правило из полной версии: множества найденных и объявленных должны совпадать точно.")
    println()
    println("🧱 K — строки Room (@Entity, список снизу из признака в файле): ${entityDef.size}")
    for ((name, defRel) in entityDef.entries.sortedBy { it.key }) {
        println("   $name — $defRel")
    }
    println()
    println("### 🧠 КАНАЛ A — android-импорт в мозге L1/L3: ${chanA.size} ${if (chanA.size == 1) "файл" else "файлов"}")
    for (row in chanA) {
        println("- ${row.rel} (${row.layer}): ${row.hits.joinToString(", ")}")
    }
    println()
    println("### 🔗 КАНАЛ C — мозг конструирует/ест строку из чужого файла: ${chanC.size} ${if (chanC.size == 1) "файл" else "файлов"}")
    for ((rel, entities) in chanC) {
        println("- $rel: ${entities.joinToString(", ")}")
    }
    println()
    if (undeclared.isNotEmpty()) {
        println("### ⚠️ Не объявлены в карте (N>M):")
        for (p in undeclared) println("- $p")
        println()
    }
    if (missing.isNotEmpty()) {
        println("### ⚠️ В карте, но нет на диске (N<M):")
        for (p in missing) println("- $p")
        println()
    }
    println("Каналы проблем (не сведены в один балл):")
    println("- 🧠 Канал A — android-импорт в мозге L1/L3: **$nBrain**")
    println("- 🔗 Канал C — мозг конструирует строку из чужого файла: **$nCoupling**")
    println("- 🚫 Всего блокировщиков переноса мозга (A ∪ C): **${blocked.size}**")
    println("- 🗄 Нарушений слоёв данных/UI (L0/L5): **$nDataUi**")
    println("- 🔧 Долгов шва (File/Thread/Handler, перенос не блокируют): **$nDebt**")
    println("- ⚠️ Необъявленных слоёв: **${undeclared.size}**")
    println()
    println("### 📋 Полная таблица (всего файлов: ${rows.size})")
    println("| Путь к файлу | Слой | Нарушения (импорты) | Вердикт |")
    println("|---|---|---|---|")
    for (r in rows) {
        val impCell = if (r.bad.isNotEmpty()) r.bad.joinToString(", ")
        else if (r.hits.isEmpty()) "—"
        else r.hits.joinToString(", ")
        println("| ${r.rel} | ${r.layer} | $impCell | ${r.verdict} |")
    }
    println()
    println("### 📦 По пакетам")
    println("| Пакет | Файлов | 🧠 A | 🔗 C | 🚫 A∪C | 🗄 Данные/UI | 🔧 Долг | ⚠️ Необъявл. |")
    println("|---|---|---|---|---|---|---|---|")
    fun pkg(rel: String) = if ('/' in rel) rel.substringBefore('/') else "(root)"
    val byPkg = rows.groupBy { pkg(it.rel) }
    for ((p, group) in byPkg.entries.sortedBy { it.key }) {
        val aCount = group.count { it in chanA }
        val cCount = group.count { g -> chanC.any { it.first == g.rel } }
        val bCount = group.count { it.rel in blocked }
        val dCount = group.count { (it.verdict.startsWith("нарушение:") || it.verdict.startsWith("нарушение: в")) && !it.verdict.startsWith("нарушение мозга") }
        val gCount = group.count { it.verdict.startsWith("долг шва") }
        val xCount = group.count { it.layer == "?" }
        println("| $p | ${group.size} | $aCount | $cCount | $bCount | $dCount | $gCount | $xCount |")
    }
    println()
    if (emitBaselinePath != null) {
        println("📎 БАЗЛАЙН ПЕРЕСНЯТ: ${chanAPaths.size} файлов канала A записано в $emitBaselinePath (регрессия в этом прогоне не сверялась — снимок и есть предмет сверки).")
    } else {
        println("### 🎯 Базлайн канала A: $baselinePath (${baselineCount} файлов)")
        if (newInA.isNotEmpty()) {
            println("🚨 РЕГРЕССИЯ КАНАЛА A: файлы в канале A вне базлайна:")
            for (p in newInA) println("- $p")
        } else {
            println("✅ Регрессий канала A нет: каждый файл канала A есть в базлайне (существующий долг не краснеет).")
        }
        if (goneFromA.isNotEmpty()) {
            println("✂ УШЛИ ИЗ КАНАЛА A (долг уменьшился — базлайн устарел, пересними после мерджа: ./tools/audit/run.sh --emit-baseline tools/audit/baseline-A.txt):")
            for (p in goneFromA) println("- $p")
        }
    }

    // ================= ВЫХОД =================
    when {
        !parityOk -> exitProcess(EXIT_PARITY)
        newInA.isNotEmpty() -> exitProcess(EXIT_A_REGRESSION)
        else -> exitProcess(EXIT_OK)
    }
}
