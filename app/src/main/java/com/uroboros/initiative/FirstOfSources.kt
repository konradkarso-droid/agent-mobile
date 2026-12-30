package com.uroboros.initiative

/**
 * Сопоставляем готовый результат исследования и первый доступный личный
 * повод. У результата ограниченный срок. Если ради него отложили личный
 * источник, тот получает преимущество в следующем споре. Очередь принадлежит
 * источнику, а не сохранённому тексту. Новый повод проверяется заново.
 *
 * Служба проверяет поводы и до, и после загрузки модели. Выбор сам по себе
 * не двигает очередь. До конца жизни службы помним только источник, ждавший
 * при записи хода в ленту. Это не оценка реакции человека или доставки в сеть.
 */
class FirstOfSources(
    private val sources: List<InitiativeSource>,
    private val study: InitiativeSource? = null,
    private val fallback: InitiativeSource? = null,
    private val fits: (String) -> Boolean = { true },
) : InitiativeSource {
    private var waiting: InitiativeSource? = null

    override suspend fun offer() = offer(fallback)

    /** Для этой проверки служба передаёт запасной вопрос с уже измеренной паузой. */
    suspend fun offer(fallback: InitiativeSource?): InitiativeSource.Offer {
        val reasons = ArrayList<String>()
        var tooLong = false
        suspend fun ready(source: InitiativeSource): InitiativeSource.Offer.Say? {
            when (val offer = source.offer()) {
                is InitiativeSource.Offer.Silent -> reasons += offer.reason
                is InitiativeSource.Offer.Say -> {
                    if (fits(offer.line)) return offer
                    tooLong = true
                }
            }
            return null
        }

        val result = study?.let { ready(it) }
        val personal = sources.firstNotNullOfOrNull { source -> ready(source)?.let { source to it } }
        val both = result != null && personal != null
        val report = result != null && (personal == null || personal.first !== waiting)
        val chosen = when {
            report -> result
            personal != null -> personal.second
            // Нехватка места для конкретного повода не оправдывает общий вопрос.
            !tooLong && fallback != null -> ready(fallback)
            else -> null
        }
        if (chosen == null) {
            if (tooLong) reasons += "для сообщения не хватает места в ленте"
            return InitiativeSource.Offer.Silent(reasons.joinToString("; "))
        }
        if (!both && waiting == null && !tooLong) return chosen
        val reason = when {
            both && report -> " · новый результат раньше личной темы"
            both -> " · очередь ожидавшего источника"
            tooLong -> " · другой повод не помещается"
            else -> ""
        }
        return InitiativeSource.Offer.Say(
            line = chosen.line,
            what = chosen.what + reason,
            onSent = chosen.onSent,
            onAppended = {
                waiting = if (report) personal?.first else null
                chosen.onAppended()
            },
            dreamNote = chosen.dreamNote,
            gapQuestion = chosen.gapQuestion,
        )
    }
}
