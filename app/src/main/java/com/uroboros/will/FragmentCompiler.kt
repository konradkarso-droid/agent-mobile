package com.uroboros.will

/** Вызывающая сторона не получает доступа к командам или файлам компилятора. */
interface FragmentCompiler : BytecodeMeter {
    suspend fun compile(fragment: String): CompileResult
}

/** Для сравнения двух версий достаточно знать размер или причину отказа. */
fun interface BytecodeMeter {
    suspend fun measureBytecodeSize(fragment: String): BytecodeMeasurement
}

sealed class CompileResult {
    data class Success(val stdout: String, val rawStderr: String? = null, val clipped: Boolean = false) : CompileResult()
    data class CompileFailure(val stdout: String, val stderr: String, val exitCode: Int, val rawStderr: String = stderr, val clipped: Boolean = false) : CompileResult()
    data class Unavailable(val reason: String, val rawStderr: String? = null, val clipped: Boolean = false, val exitCode: Int? = null) : CompileResult()
    data class Denied(val reason: String) : CompileResult()
}

/** Измерение размера скомпилированного фрагмента для спорного сокращения кода. */
sealed class BytecodeMeasurement {
    data class Success(val jarSizeBytes: Long) : BytecodeMeasurement()
    data class CompileFailure(val stderr: String) : BytecodeMeasurement()
    data class Unavailable(val reason: String) : BytecodeMeasurement()
    data class Denied(val reason: String) : BytecodeMeasurement()
}
