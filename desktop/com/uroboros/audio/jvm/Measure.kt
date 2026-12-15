package com.uroboros.audio.jvm

import com.uroboros.audio.AudioKind
import com.uroboros.audio.Fingerprint
import com.uroboros.audio.Heard
import com.uroboros.audio.Wav
import java.io.File
import kotlin.math.roundToInt

/**
 * Замер порогов «Слуха» и «Отпечатка» на каталоге размеченных файлов —
 * прибор для живой разметки из docs/audio.md («Порядок работ», п.4, по
 * образцу Meaning.THRESHOLD): собирает измерения в таблицу, матрицу
 * метка×вердикт и блок для CHECKLIST PR. Пороги НЕ правит: замер печатает
 * числа, решение об их правке — за владельцем.
 *
 * ЗАЧЕМ. Пороги приборов объявлены, а не подобраны; живой замер — единственный
 * честный способ их сверить: владелец кладёт в каталог живые файлы с меткой
 * в имени, прибор гоняет по ним СВОИ ЖЕ приборы (не копию логики) и печатает
 * таблицу измерений.
 *
 * КАК ЗОВУТСЯ ФАЙЛЫ. Метка — префикс до первого «_»: «речь_…», «музыка_…»,
 * «тишина_…» (для отпечатка любой). Группа «та же запись» — имя до «__»:
 * «песня__копия1.ogg», «песня__копия2.ogg» — одна запись, между ними
 * сходство обязано держать порог SAME; файлы разных групп — обязано НЕ
 * держать. Форматы: WAV моно PCM16 и Ogg/Opus (Concentus, см. OggOpus).
 *
 * ЧЕГО НЕ УМЕЕТ: синтетика в каталоге — дым стенда, не живая разметка
 * (живые голосовые Telegram — единственный зачёт); пороги и веса не
 * переписывает; «неясно» в метке не ждёт — метка говорит, что ПОЛОЖЕНО
 * услышать, а неясно — это промах прибора, и матрица его покажет.
 *
 * Запуск: AudioBench --замер каталог
 */
object Measure {

    fun run(dirPath: String) {
        val dir = File(dirPath)
        val files = dir.listFiles()?.filter {
            it.isFile && (it.name.endsWith(".wav") || it.name.endsWith(".ogg") ||
                it.name.endsWith(".oga") || it.name.endsWith(".opus"))
        }?.sortedBy { it.name } ?: emptyList()
        if (files.isEmpty()) {
            println("замер: в $dirPath нет файлов .wav/.ogg/.opus — разметка пуста, мерить нечем")
            return
        }
        if (!OggOpus.present()) {
            println("замер: Concentus нет — Ogg-файлы откажут декодом; скачай: tools/audio/get_concentus.sh")
        }
        println("ЗАМЕР «СЛУХ» — каталог: $dirPath (${files.size} файлов)")
        println()
        val rows = ArrayList<Row>()
        for (f in files) {
            val pcm = load(f) ?: continue // load уже напечатал причину отказа
            val r = AudioKind.meter(pcm.first, pcm.second)
            val label = f.name.substringBefore('_')
            rows.add(Row(f.name, label, kind(r), r.dipShare, r.topShare, r.loudShare, r.frames))
        }
        println("| файл | метка | вердикт | провалы | тональность | громкие | кадров |")
        println("|---|---|---|---|---|---|---|")
        for (r in rows) {
            println(
                "| ${r.name} | ${r.label} | ${r.verdict} | ${pct(r.dip)} | ${pct(r.top)} | " +
                    "${pct(r.loud)} | ${r.frames} |",
            )
        }
        println()
        println("Матрица (строка — метка владельца, столбец — вердикт прибора):")
        val labels = rows.map { it.label }.distinct().sorted()
        val verdicts = rows.map { it.verdict }.distinct().sorted()
        print("            ")
        for (v in verdicts) print("%-9s ".format(short(v)))
        println()
        for (l in labels) {
            print("%-10s  ".format(l))
            for (v in verdicts) {
                val n = rows.count { it.label == l && it.verdict == v }
                print("%-9s ".format(if (n == 0) "·" else n.toString()))
            }
            println()
        }
        println()
        val hearing = rows.filter { it.label == "речь" || it.label == "музыка" || it.label == "тишина" }
        val ok = hearing.count { same(it.label, it.verdict) }
        val outside = rows.size - hearing.size
        println(
            "Совпадений с меткой: $ok из ${hearing.size} по слуховым меткам (речь/музыка/тишина) " +
                "на чертах самого прибора (музыка — тональность ≥ ${pct(AudioKind.MUSIC_TOP)}, " +
                "речь — провалы ≥ ${pct(AudioKind.PAUSE_MIN)}, тишина — громкие < ${pct(AudioKind.SILENCE_SHARE)});" +
                if (outside > 0) " ещё $outside файлов — группы отпечатков, метки вне слуха, не в зачёте" else "",
        )
        println("Правка порогов — решение владельца по этой таблице, не прибора.")
        println()
        feedLines(files)
        println()
        fingerprint(files)
        println()
        println("Блок выше — таблица для CHECKLIST PR живой разметки (скопировать как есть).")
    }

    // ------------------------------------------------------------------ строка ленты

    /** Декодер-шов стенда: Concentus подставляется тем же контрактом, что и MediaCodec в приложении.
     *  Ручей слов на столе — тот же бокс: стенд меряет ПРИБОРЫ (слух), слова
     *  через этот шов не идут (живая проверка слов — WhisperEngine напрямую
     *  на WAV, см. docs/checklist/SLOVA_WHISPER_2026-12-13.md). */
    private val oggDecoder = Heard.OpusDecoder { stream, head ->
        when (val d = OggOpus.decode(stream, head)) {
            is OggOpus.Result.Ok -> Heard.Decode.Pcm(d.pcm, d.pcm)
            is OggOpus.Result.Refuse -> Heard.Decode.Refused(d.reason)
        }
    }

    /** Строка ленты гейта целиком (контейнер→декод→слух→строка) на тех же файлах. */
    private fun feedLines(files: List<File>) {
        val voiceFiles = files.filter {
            it.name.endsWith(".ogg") || it.name.endsWith(".oga") || it.name.endsWith(".opus")
        }
        if (voiceFiles.isEmpty()) return
        println("СТРОКА ЛЕНТЫ (Heard.voiceLine + декодер стенда) — голосовые Ogg/Opus:")
        var ok = 0
        for (f in voiceFiles) {
            val line = Heard.voiceLine(f.readBytes(), oggDecoder)
            val label = f.name.substringBefore('_')
            val hit = when (label) {
                "речь" -> line.contains("слух: речь")
                "музыка" -> line.contains("слух: музыка")
                "тишина" -> line.contains("слух: тишина")
                else -> true
            }
            if (hit) ok++
            println("  ${f.name}: $line" + if (hit) "" else "  ← РАСХОЖДЕНИЕ")
        }
        println("Строка ленты сходится с меткой: $ok из ${voiceFiles.size}.")
    }

    // ------------------------------------------------------------------ отпечаток

    private fun fingerprint(files: List<File>) {
        val groups = files.filter { "__" in it.name }
            .groupBy { it.name.substringBefore("__") }
            .filter { it.value.size >= 2 }
        if (groups.isEmpty()) {
            println("ЗАМЕР «ОТПЕЧАТОК» — нет групп «имя__копияN»: пар не с чем сравнить")
            return
        }
        println("ЗАМЕР «ОТПЕЧАТОК» (порог SAME = ${Fingerprint.SAME}, группы «та же запись»):")
        val fp = HashMap<String, String>()
        for (g in groups.values.flatten()) {
            val pcm = load(g) ?: continue
            val f = Fingerprint.of(pcm.first, pcm.second)
            if (f.isBlank()) println("  ${g.name}: короче ${Fingerprint.MIN_WORDS} слов — отпечаток не считается")
            fp[g.name] = f
        }
        val inside = ArrayList<Double>()
        val names = groups.keys.sorted()
        for (n in names) {
            val members = groups[n]!!.filter { fp[it.name]?.isNotBlank() == true }
            for (i in 0 until members.size) {
                for (j in i + 1 until members.size) {
                    val s = Fingerprint.overlap(fp[members[i].name]!!, fp[members[j].name]!!)
                    inside.add(s)
                    println("  ${members[i].name} × ${members[j].name}: %.3f".format(s))
                }
            }
        }
        val between = ArrayList<Double>()
        for (a in 0 until names.size) {
            for (b in a + 1 until names.size) {
                val fa = groups[names[a]]!!.mapNotNull { fp[it.name]?.takeIf { s -> s.isNotBlank() } }
                val fb = groups[names[b]]!!.mapNotNull { fp[it.name]?.takeIf { s -> s.isNotBlank() } }
                for (x in fa) for (y in fb) between.add(Fingerprint.overlap(x, y))
            }
        }
        if (inside.isNotEmpty()) {
            val min = inside.min(); val med = inside.sorted()[inside.size / 2]
            println(
                "  внутри групп: пар ${inside.size} · min %.3f · медиана %.3f — %s".format(
                    min, med,
                    if (min >= Fingerprint.SAME) "порог держит" else "ПОРОГ РВЁТСЯ — смотреть пары выше",
                ),
            )
        }
        if (between.isNotEmpty()) {
            println(
                "  между группами: пар ${between.size} · max %.3f — %s".format(
                    between.max(),
                    if (between.max() < Fingerprint.SAME) "различение держит" else "СКЛЕЙКА ЧУЖИХ — смотреть пары",
                ),
            )
        }
        println("Решение о пороге SAME — за владельцем по этим числам, не за прибором.")
    }

    // ------------------------------------------------------------------ служебное

    private class Row(
        val name: String,
        val label: String,
        val verdict: String,
        val dip: Double,
        val top: Double,
        val loud: Double,
        val frames: Int,
    )

    private fun load(f: File): Pair<DoubleArray, Int>? {
        val bytes = f.readBytes()
        val wav = Wav.read(bytes)
        if (wav != null) return wav
        return when (val d = OggOpus.decode(bytes)) {
            is OggOpus.Result.Ok -> d.pcm to d.sampleRate
            is OggOpus.Result.Refuse -> { println("  ${f.name}: ${d.reason}"); null }
        }
    }

    private fun kind(r: AudioKind.Result): String = when (r.kind) {
        AudioKind.Kind.SPEECH -> "речь"
        AudioKind.Kind.MUSIC -> "музыка"
        AudioKind.Kind.SILENCE -> "тишина"
        AudioKind.Kind.UNCLEAR -> "неясно"
        AudioKind.Kind.NOT_ENOUGH -> "коротко"
    }

    /** Метка и вердикт — про одно ли: для счёта совпадений. */
    private fun same(label: String, verdict: String): Boolean = when (label) {
        "речь" -> verdict.startsWith("речь")
        "музыка" -> verdict.startsWith("музыка")
        "тишина" -> verdict.startsWith("тишина")
        else -> false // чужая метка — вне зачёта, но в таблице
    }

    private fun short(v: String): String = when {
        v.startsWith("речь") -> "речь"
        v.startsWith("музыка") -> "музыка"
        v.startsWith("тишина") -> "тишина"
        else -> v
    }

    private fun pct(x: Double): String = "${(x * 100).roundToInt()}%"
}
