package com.uroboros.util

object TextFold {
    fun fold(text: String): String =
        text.lowercase()
            .replace('Ё', 'е')
            .replace('ë', 'е')
}
