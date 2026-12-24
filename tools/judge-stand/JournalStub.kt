package com.uroboros.llm

// WordDamage ссылается на запасную фразу в журнале. Стенд не строит
// ответы и не создаёт журнал. Эта заглушка нужна только отдельной сборке.
internal object ConversationJournal { const val STUB = "" }
