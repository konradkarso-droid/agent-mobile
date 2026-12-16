package com.uroboros.memory.judge

import com.uroboros.llm.GenerationEnd

/**
 * Прогон генерации оборвался ошибкой движка.
 *
 * Отдельное исключение, а не пустой ответ: пустой ответ судья прочитал бы как
 * «модель промолчала», то есть как свойство пары, и записал бы это в хранилище.
 * Поломка движка и молчание модели — разные вещи, и снаружи их потом не
 * различить.
 */
class JudgeGenerationException(message: String, val end: GenerationEnd? = null) : RuntimeException(message)
