package com.uroboros.will.forge

import java.io.File
import java.util.zip.ZipFile
import kotlin.system.exitProcess

private fun local(profile: ForgeCore.Profile): Counterexamples.Local {
    val source = checkNotNull(ForgeCore::class.java.getResourceAsStream("/fixture.kt"))
        .bufferedReader().use { it.readText() }
    return checkNotNull(Counterexamples.local(source, profile)) { "Неверный шаблон в JAR" }
}

private fun shortlist(profile: ForgeCore.Profile, first: ShortlistProbe? = null): ShortlistStudy.Local {
    val source = checkNotNull(ForgeCore::class.java.getResourceAsStream("/continuation.kt"))
        .bufferedReader().use { it.readText() }
    return checkNotNull(ShortlistStudy.local(source, profile, first)) { "Контракт LocalContinuation не подтверждён" }
}

private fun show(r: ForgeCore.Result) {
    println("${r.status} · узлов ${r.nodes} · отсев ${r.rejected} · повторных тупиков ${r.reused}")
    println("От входа ${r.forward} · от выхода ${r.backward} · полных проверок ${r.checks}")
    for (f in r.failures) println("Вход ${f.input} дал ${f.actual}, требуется ${f.expected}")
    if (r.status == ForgeCore.Status.MATCH)
        println(r.program.joinToString("  ") { "${it[0]}→${it[1]}" }.ifEmpty { "Без замен" })
}

// Сравнение текста. Не извлекаем файлы, не загружаем классы и не доверяем квитанции.
private fun inspect(file: File, expected: ByteArray) {
    require(file.isFile && file.length() in 1..65536L) { "Ожидается ZIP до 64 КиБ" }
    ZipFile(file).use { zip ->
        val names = zip.entries().asSequence().map { it.name }.toList()
        require(names.size == 2 && names.toSet() == setOf("report.json", "final.kt")) { "Состав ZIP" }
        val entry = zip.getEntry("final.kt")
        require(entry.size == expected.size.toLong() && zip.getInputStream(entry).use {
            it.readNBytes(expected.size + 1).contentEquals(expected)
        }) { "final.kt отличается от локального решения" }
    }
    println("Текст final.kt совпал с решением DESKTOP. Квитанция и факт компиляции не проверялись.")
}

fun main(args: Array<String>) {
    try {
        when {
            args.contentEquals(arrayOf("python-spectrum")) -> PackedSpectrum.run()
            args.contentEquals(arrayOf("dictionaries")) -> DictionaryRun.run()
            args.isEmpty() || args.contentEquals(arrayOf("demo")) -> {
                val phone = local(ForgeCore.Profile.MOBILE)
                val desktop = local(ForgeCore.Profile.DESKTOP)
                check(phone.draft == desktop.draft)
                println("Учебный TextFold · MOBILE и DESKTOP получили один текст")
                println(phone.initial.describe())
                show(phone.search)
                println(checkNotNull(Counterexamples.check(desktop.draft)).describe())
                println("Дополнительная задача DESKTOP с обратной связью")
                val r = ForgeCore.solve(ForgeCore.Task("abcdx", "dxca", "adda", "dcdabccbxdbx", 5),
                    ForgeCore.Profile.DESKTOP)
                show(r)
                check(r.status == ForgeCore.Status.MATCH && r.failures.isNotEmpty())
            }
            args.contentEquals(arrayOf("shortlist")) -> {
                val result = shortlist(ForgeCore.Profile.DESKTOP)
                check(result == shortlist(ForgeCore.Profile.MOBILE))
                println("LocalContinuation · совпали обе копии · ${result.search.decision}")
                println("Узлов ${result.search.nodes} · отсев ${result.search.rejected} · проверок ${result.controls}")
                result.evidence(ForgeCore.Profile.MOBILE).forEach(::println)
                val repeat = shortlist(ForgeCore.Profile.MOBILE, result.next)
                check(repeat == shortlist(ForgeCore.Profile.DESKTOP, result.next))
                check(repeat.draft == result.draft)
                println("Повтор в том же процессе")
                repeat.evidence(ForgeCore.Profile.MOBILE).forEach(::println)
                println("Сверены условия. Для проверки скомпилированного кода нужен отдельный запуск.")
            }
            args.contentEquals(arrayOf("shortlist-source")) ->
                System.out.write(shortlist(ForgeCore.Profile.DESKTOP).draft.toByteArray())
            args.size == 2 && args[0] == "inspect" ->
                inspect(File(args[1]), local(ForgeCore.Profile.DESKTOP).draft.toByteArray())
            args.size == 2 && args[0] == "inspect-shortlist" ->
                inspect(File(args[1]), shortlist(ForgeCore.Profile.DESKTOP).draft.toByteArray())
            args.size in 6..7 && args[0] in setOf("solve", "order") -> {
                val p = ForgeCore.Profile.DESKTOP
                val task = ForgeCore.Task(args[1], args[2], args[3], args[4], args[5].toInt())
                if (args[0] == "order") require(task.alphabet.all { it in 'a'..'z' })
                val r = ForgeCore.solve(task, p, args.getOrNull(6)?.toInt() ?: p.budget)
                if (args[0] == "order") {
                    // Протокол стенда ограничен буквами. Ни пути, ни команды
                    // из заказа не интерпретируются. Контрольные строки остаются у стенда.
                    println("FORGE1 ${r.status} ${r.nodes} ${r.program.joinToString("").ifEmpty { "-" }}")
                } else show(r)
                when (r.status) {
                    ForgeCore.Status.MATCH -> Unit
                    ForgeCore.Status.EXHAUSTED -> exitProcess(3)
                    ForgeCore.Status.BUDGET -> exitProcess(4)
                }
            }
            else -> error("demo | shortlist | shortlist-source | inspect FILE.zip | inspect-shortlist FILE.zip | solve/order ALPHABET INPUT GOAL RULES STEPS [BUDGET]")
        }
    } catch (e: Exception) {
        System.err.println("Остановка · " + e.message)
        exitProcess(2)
    }
}
