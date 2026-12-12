package com.uroboros.audio

/**
 * Прибор «трек»: опознать вход, если есть чем — ярусами, по порядку, и
 * объяснить строкой, почему не опознал. Аналог прибора «смысл» (nav.Meaning):
 * модели ничего не подаётся, отбор ответа от прибора не зависит, строка
 * показывает и удачу, и причину молчания. Чистая логика.
 *
 * ЗАЧЕМ ЯРУСЫ. Опознавать «всё и сразу» = таскать чужую базу (гигабайты
 * по сети) ради трека, у которого имя вшито в файл. Ярусы идут от лёгкого:
 *  1. ТЕГИ ([Source.TAGS]) — имя из самого файла (audio.Tags): ноль веса,
 *     ноль сети; не всегда честные, но прибор показывает источник, а не
 *     «истину»;
 *  2. КОЛЛЕКЦИЯ ([Source.LIBRARY]) — отпечаток против того, что агент уже
 *     видел и владелец уже сохранил (audio.Fingerprint): ноль сети;
 *  3. ЧУЖАЯ БАЗА ([Source.CLOUD]) — не в этом приборе и не в этом весе:
 *     интерфейс [Cloud] зарезервирован, реализация — когда живой поток
 *     покажет, что огрызки без тегов приходят часто (см. docs/audio.md).
 *
 * КАК РЕШАЕТСЯ. Теги с именем ([Tags.TrackTags.displayName]) — ответ яруса 1,
 * остальные не спрашиваются: перекодированный файл с живыми тегами узнаётся
 * ими, а отпечаток лишь повторил бы то же дороже. Тегов нет — отпечаток
 * против коллекции: совпадение ≥ [Fingerprint.SAME] — ответ яруса 2 с долей
 * перекрытия. Ничего — [Result.Unnamed] с причиной: «тегов нет, в коллекции
 * не нашлось», и это не сбой, а честный ответ прибора. Сохранение в
 * коллекцию — ВОЛЕЙ ПОТРЕБИТЕЛЯ ([remember]): что опознано, не пишется само,
 * память не бесплатна (BIBLE: целостность памяти).
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - тегам не верит проверкой: «artist» может врать, прибор честен только
 *    источником ([Source]); граница доверия тегам — дело потребителя;
 *  - находки яруса 1 и яруса 2 не сличает: если тег назвал, а отпечаток
 *    узнал в коллекции другое — обе правды не показываются, показана
 *    первая по порядку ярусов; свернуть их в строку — после живой разметки;
 *  - тексты песен не тянет: LRCLIB и MusicBrainz — сетевые потребители
 *    находки, не сам прибор (см. docs/audio.md).
 *
 * Где сверено: TracksTest — теги с именем обгоняют коллекцию, безымянный
 * отпечаток находится в коллекции по порогу, пустой вход не врёт. Живых
 * треков в руках не было: строку «Трек:» на входящих владельца собрать
 * после подключения (см. AudioKind, «ГДЕ СВЕРЕНО»).
 */
object Tracks {

    /** Чем опознано — источник, а не «истина»: прибор показывает, откуда имя. */
    enum class Source { TAGS, LIBRARY, CLOUD }

    /** Опознанный трек: имя и откуда оно. */
    data class Track(
        val name: String,
        val artist: String? = null,
        val title: String? = null,
        val album: String? = null,
        val durationSec: Double? = null,
        val source: Source,
        /** Доля перекрытия отпечатков для [Source.LIBRARY]; иначе null. */
        val overlap: Double? = null,
    )

    /** Чем кончилось. Причина молчания — в строке, ход от прибора не зависит. */
    sealed class Result {
        /** Опознан — ярусом 1 или 2. */
        data class Found(val track: Track) : Result()

        /** Тегов нет, отпечаток в коллекции не нашёлся. [overlap] — лучший. */
        data class Unnamed(val bestOverlap: Double?) : Result()

        /** Считать нечем: тегов нет, отпечаток короток. */
        object NoMeans : Result()
    }

    /** Коллекция: отпечатки того, что агент видел и владелец сохранил. */
    class Collection {
        private val entries = ArrayList<Entry>()

        private data class Entry(val id: Long, val track: Track, val fingerprint: String)

        /** Запомнить трек с отпечатком. Волей потребителя, не автоматически. */
        fun remember(id: Long, track: Track, fingerprint: String) {
            if (fingerprint.isBlank()) return
            entries.removeAll { it.id == id }
            entries.add(Entry(id, track, fingerprint))
        }

        /** Лучшее совпадение коллекции: трек и перекрытие. */
        fun match(fingerprint: String): Pair<Track, Double>? {
            val best = bestOverlap(fingerprint) ?: return null
            return entries.firstOrNull { Fingerprint.overlap(fingerprint, it.fingerprint) == best }
                ?.let { it.track to best }
        }

        /** Лучшее перекрытие с любым из сохранённых, даже ниже порога; null — пусто. */
        fun bestOverlap(fingerprint: String): Double? {
            if (fingerprint.isBlank() || entries.isEmpty()) return null
            var best = 0.0
            for (e in entries) {
                val o = Fingerprint.overlap(fingerprint, e.fingerprint)
                if (o > best) best = o
            }
            return best
        }

        val size: Int get() = entries.size
    }

    /** Чужая база (AcoustID и подобные) — контракт на потом, не в этом весе. */
    interface Cloud {
        fun identify(fingerprint: String): Track?
    }

    /**
     * Весь прибор одним вызовом: теги и отпечаток входа против коллекции.
     * Теги с именем отвечают первыми, безымянный отпечаток ищется в
     * коллекции. Отпечаток пуст — значит короче [Fingerprint.MIN_WORDS],
     * это «коротко», не «чужой».
     */
    fun resolve(tags: Tags.TrackTags?, fingerprint: String?, collection: Collection): Result {
        val name = tags?.displayName
        if (name != null) {
            return Result.Found(Track(
                name = name,
                artist = tags.artist?.takeIf { it.isNotBlank() },
                title = tags.title?.takeIf { it.isNotBlank() },
                album = tags.album?.takeIf { it.isNotBlank() },
                durationSec = tags.durationSec,
                source = Source.TAGS,
            ))
        }
        // сюда попали, когда имени в тегах нет; отпечаток короток — считать
        // нечем вовсе, безымянные теги равны их отсутствию
        if (fingerprint.isNullOrBlank()) return Result.NoMeans
        val best = collection.match(fingerprint)
            ?: return Result.Unnamed(collection.bestOverlap(fingerprint))
        return Result.Found(best.first.copy(source = Source.LIBRARY, overlap = best.second))
    }

    /**
     * Строка «Подробно»: чем опознано и откуда, или почему не опознано.
     * По образцу строк Meaning: прибор показывает и молчание с причиной.
     */
    fun line(r: Result, millis: Long): String {
        val head = "Трек (модели не подаётся): "
        val tail = " · ${millis} мс"
        return head + when (r) {
            is Result.Found -> {
                val src = when (r.track.source) {
                    Source.TAGS -> "опознал по тегам"
                    Source.LIBRARY -> "узнал в коллекции, перекрытие ${"%.2f".format(r.track.overlap ?: 0.0)}"
                    Source.CLOUD -> "опознал в чужой базе"
                }
                val dur = r.track.durationSec?.let { " · ${"%.1f".format(it)} с" } ?: ""
                "$src — «${r.track.name}»$dur$tail"
            }
            is Result.Unnamed -> {
                val overlap = r.bestOverlap?.let { "лучшее перекрытие ${"%.2f".format(it)}" }
                    ?: "лучшего в коллекции нет"
                "не опознан: тегов нет, $overlap при пороге ${"%.2f".format(Fingerprint.SAME)}$tail"
            }
            Result.NoMeans -> "не опознан: тегов нет, отпечаток короче нормы$tail"
        }
    }
}
