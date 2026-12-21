package com.uroboros.will.forge

import com.uroboros.util.TextFold
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Исходники отдельного приложения. Из разговора берём только выбор частей.
 * Имена файлов, содержимое кода и сценарий задаёт поставка агента. Проект
 * ещё не прошёл сборку на устройстве, поэтому в архив прогонов не попадает.
 */
internal class ExpenseProject private constructor(private val parts: List<String>) {
    val chart = "chart" in parts
    val summary = "Готов вариант для Android на Kotlin. В нём ввод сумм, общий итог, " +
        "местное хранение и отмена последней записи" + (if (chart) ", а также диаграмма." else ".") +
        " Можно собрать установочный APK в подготовленном Termux или сохранить ZIP с исходниками и проверочным примером."

    fun files(read: (String) -> String): Map<String, String> {
        fun source(name: String) = read("forge-expenses/$name").also {
            check(it.isNotBlank()) { "Пустая часть проекта $name" }
        }
        fun insert(text: String, marker: String, replacement: String): String {
            check(text.indexOf(marker) >= 0 && text.indexOf(marker) == text.lastIndexOf(marker)) {
                "Изменился исходный образец проекта"
            }
            return text.replace(marker, replacement)
        }
        val destination = "app/src/main/java/org/forge/expenses"
        val files = linkedMapOf(
            "settings.gradle.kts" to source("settings.gradle.kts"),
            "build.gradle.kts" to source("build.gradle.kts"),
            "app/build.gradle.kts" to source("app.gradle.kts"),
            "app/src/main/AndroidManifest.xml" to source("AndroidManifest.xml"),
            "README.md" to source("README.md"),
        )
        for (id in parts) {
            when (id) {
                "input" -> files["$destination/Amount.kt"] = source("Amount.kt")
                "store" -> files["$destination/Storage.kt"] = source("Storage.kt")
                "logic" -> files["$destination/Ledger.kt"] = source("Ledger.kt")
                "chart" -> files["$destination/Chart.kt"] = source("Chart.kt")
                "result" -> files["$destination/MainActivity.kt"] = insert(source("MainActivity.kt"),
                    "emptyList() // CHART", if (chart) "bars(items)" else "emptyList()")
                "check" -> files["checks/Check.kt"] = insert(source("Check.kt"), "// CHECK_CHART",
                    if (chart) "check(bars(again.entries) == listOf(1000, 666))" else "")
                else -> error("Нет исходника для части проекта")
            }
        }
        return files
    }

    fun zip(read: (String) -> String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((path, text) in files(read)) {
                zip.putNextEntry(ZipEntry("Expenses/$path").apply { time = 0L })
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    companion object {
        private val designOnly = Regex("""(?<!\p{L})(спроектируй|план|проектирование|опиши|не надо|не делай|не создавай|не собирай)(?!\p{L})""")

        fun from(plan: ApplicationPlan): ExpenseProject? {
            if (plan.target !in setOf(ApplicationPlan.Target.ANDROID, ApplicationPlan.Target.OPEN) ||
                plan.languages.any { it != "Kotlin" } || designOnly.containsMatchIn(TextFold.fold(plan.goal))) return null
            val wanted = plan.modules.acceptance
            if (wanted.value != ApplicationModules.Data.TOTAL || !wanted.store) return null
            return ExpenseProject(plan.modules.order.map { it.id })
        }
    }
}
