package com.uroboros.llm

/** Чтение для Зеркала и инициативы. Нет полномочий менять ленту или запускать модель. */
interface ConversationHistory {
    fun history(): List<ConversationJournal.Turn>
    suspend fun readArchive(): List<JournalArchiveTurn>?

    data class LastTalk(val turns: List<ConversationJournal.Turn>, val archiveIndex: Int?)

    /**
     * Открытая лента приоритетна. Пока она не поднята с диска, виден только
     * архив. Пустая история и недоступный архив дают разные исходы.
     */
    suspend fun lastTalk(): LastTalk? {
        val live = history()
        if (live.isNotEmpty()) return LastTalk(live, null)
        val archive = readArchive() ?: return null
        val lastIndex = archive.maxOfOrNull { it.archiveIndex } ?: return LastTalk(emptyList(), null)
        val turns = archive.filter { it.archiveIndex == lastIndex }
            .sortedBy { it.turnIndex }
            .map { ConversationJournal.Turn(it.userContent, it.agentContent, it.question, at = it.at) }
        return LastTalk(turns, lastIndex)
    }
}
