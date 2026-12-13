package com.uroboros.memory

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * Замок сохранения (см. «ПОТОК И ЗАМОК» у [HourglassMemory.saveEventChecked]).
 *
 * ГЛАВНАЯ ПРОВЕРКА — на молчание: две одновременные записи одного текста
 * дают одну вставку и один повтор. Без замка обе прочли бы пул до чужой
 * вставки, и обе вставились бы: сбоя нет, ошибки нет, а второй экземпляр
 * записи никто не заметит.
 *
 * ЧЕГО ЭТОТ ФАЙЛ НЕ ДОКАЗЫВАЕТ: что на устройстве главный поток свободен от
 * счёта. Подделка отвечает мгновенно и ничего не считает по-настоящему; это
 * видно в «Подробно», раздел «Комы»: меньше «завис», и в «Где стоял экран»
 * нет кадров RiskTrigger и OwnCorrection.
 */
class SaveLockTest {

    @Test
    fun `две одновременные записи одного текста — одна вставка и один повтор`() {
        val stored = java.util.Collections.synchronizedList(mutableListOf<Sticker>())
        val ids = AtomicLong(100L)
        val dao = FakeStickerDao().apply {
            onGetExpired = { emptyList() }
            onGetByTagInLayers = { _, _ ->
                val snapshot = synchronized(stored) { stored.toList() }
                // Окно между чтением пула и вставкой: без замка вторая запись
                // успела бы прочесть пул именно в нём.
                Thread.sleep(50)
                snapshot
            }
            onInsert = { sticker ->
                val id = ids.incrementAndGet()
                stored.add(sticker.copy(id = id))
                id
            }
        }
        val memory = HourglassMemory(dao)

        val outcomes = runBlocking(Dispatchers.Default) {
            List(2) {
                async {
                    memory.saveEventChecked(
                        Sticker(
                            id = 0L,
                            content = "У паука восемь ног",
                            createdAt = 1_000L,
                            lastAccessedAt = 1_000L,
                            layer = Layer.GREEN.name,
                        ),
                    )
                }
            }.awaitAll()
        }

        assertEquals("одна запись вставлена", 1, outcomes.count { it is HourglassMemory.SaveOutcome.Saved })
        assertEquals("вторая названа повтором", 1, outcomes.count { it is HourglassMemory.SaveOutcome.Duplicate })
        assertEquals("в пуле одна запись", 1, stored.size)
    }
}
