package com.uroboros.search

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class OutlineCoverageTest {
    @Test
    fun complementarySectionReachesReadingAtEveryPosition() = runBlocking {
        val fact = "Цена билета — 50 рублей."
        val counts = listOf("Вход со двора.", "Музей предлагает вход со двора.").map { repeated ->
            var found = 0
            for (position in 1..31) {
                val body = (1..31).joinToString("\n") { "# Раздел $it\n" + if (it == position) fact else repeated }
                var calls = 0
                val reader = PageReader { _, input ->
                    calls++
                    val data = JSONObject(input)
                    val outline = data.optJSONArray("разделы")
                    if (outline != null) {
                        assertEquals(24, outline.length())
                        val rows = (0 until outline.length()).map(outline::getJSONObject)
                        val ids = rows.map { it.getInt("id") }
                        assertEquals(ids.distinct().sorted(), ids)
                        rows.firstOrNull { it.getString("preview") == fact }?.getInt("id")?.toString()
                            ?: ids.first().toString()
                    } else {
                        val text = data.getJSONArray("источники").getJSONObject(0).getString("text")
                        if (text == fact) "50 рублей [1]." else "Сведений нет"
                    }
                }
                val answer = reader.answer("Музей вход цена", listOf(IndexedPage("https://example.org", "Гид", body)))
                if (answer == "50 рублей [1].") found++
                assertEquals(2, calls)
            }
            found
        }
        assertEquals(listOf(31, 31), counts)
    }

    @Test
    fun onlyVisibleGainsReplaceRepeatsAndFallbackStaysTheSame() = runBlocking {
        val body = buildString {
            repeat(23) { appendLine("# Зал ${it + 1}\nМузей открыт.") }
            appendLine("# Вход\nСо двора.")
            appendLine("# " + "Архив ".repeat(18) + "Цена\nУстарело.")
            appendLine("# Цена\n50 рублей.")
            appendLine("# Метро\nСеверная.")
        }
        val page = IndexedPage("https://example.org", "Гид", body)
        val reader = PageReader { _, input ->
            val data = JSONObject(input)
            val outline = data.optJSONArray("разделы")
            if (outline != null) {
                val ids = (0 until outline.length()).map { outline.getJSONObject(it).getInt("id") }
                assertEquals((1..21).toList() + listOf(24, 26, 27), ids)
                "неверный выбор"
            } else {
                val read = data.getJSONArray("источники")
                val titles = (0 until read.length()).map { read.getJSONObject(it).getString("section") }
                assertEquals(listOf("Зал 1", "Зал 2", "Зал 3"), titles)
                "Сведений нет"
            }
        }
        assertEquals(UNCONFIRMED_READING, reader.answer("Музей вход цена метро", listOf(page)))
    }

    @Test
    fun noNewWordsKeepsOriginalOrderAndNeverRetriesAStoppedSelection() = runBlocking {
        val body = (1..30).joinToString("\n") { "# Зал $it\nМузей открыт." }
        val page = IndexedPage("https://example.org", "Гид", body)
        for (query in listOf("Музей", "Музей цена", "Цена")) {
            var calls = 0
            val reader = PageReader { _, input ->
                calls++
                val outline = JSONObject(input).getJSONArray("разделы")
                val ids = (0 until outline.length()).map { outline.getJSONObject(it).getInt("id") }
                assertEquals((1..24).toList(), ids)
                null
            }
            assertEquals(null, reader.answer(query, listOf(page)))
            assertEquals(1, calls)
        }
    }
}
