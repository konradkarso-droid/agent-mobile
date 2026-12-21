package com.uroboros.will

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Base64
import com.uroboros.memory.ActionProvenance
import com.uroboros.memory.ActionRequest
import com.uroboros.memory.ActionType
import com.uroboros.memory.GateResult
import com.uroboros.memory.GatedAction
import com.uroboros.memory.evaluate
import com.uroboros.util.DataSieve
import com.uroboros.util.EnvironmentNoise
import com.uroboros.will.forge.ExpenseApk
import com.uroboros.will.forge.ExpenseProject
import com.uroboros.will.forge.KotlinModule
import com.uroboros.will.forge.ForgeIntake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

sealed class CompileResult {
    data class Success(val stdout: String, val rawStderr: String? = null, val clipped: Boolean = false) : CompileResult()
    data class CompileFailure(val stdout: String, val stderr: String, val exitCode: Int, val rawStderr: String = stderr, val clipped: Boolean = false) : CompileResult()
    data class Unavailable(val reason: String, val rawStderr: String? = null, val clipped: Boolean = false, val exitCode: Int? = null) : CompileResult()
    data class Denied(val reason: String) : CompileResult()
}

/**
 * Item 8a stage B result — bytecode size of a standalone-compiled fragment,
 * used by BytecodeShrinkEscalator to refine stage C's gray-zone verdicts.
 */
sealed class BytecodeMeasurement {
    data class Success(val jarSizeBytes: Long) : BytecodeMeasurement()
    data class CompileFailure(val stderr: String) : BytecodeMeasurement()
    data class Unavailable(val reason: String) : BytecodeMeasurement()
    data class Denied(val reason: String) : BytecodeMeasurement()
}

class TermuxKotlinCompiler(private val context: Context) {

    private var callsSinceCleanup = 0

    suspend fun compile(fragment: String): CompileResult = compileTogether(fragment, emptyList())

    internal suspend fun compileTogether(fragment: String, dependencies: List<String>): CompileResult {
        require(dependencies.isEmpty() || KotlinModule.fitsBundle(fragment, dependencies)) {
            KotlinModule.SIZE_MESSAGE
        }
        val encoded = encode(listOf(fragment) + dependencies)
        return compileCommand(arrayOf("-c", COMPILE_SCRIPT, "_", UUID.randomUUID().toString(), *encoded))
    }

    private fun encode(files: List<String>) = files.map {
        Base64.encodeToString(it.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    }.toTypedArray()

    /** В Termux остаются три сменяемых JAR. Сопоставление с исходниками
     * хранится у агента. Даже при совпадении Termux сверяет файл и инструменты. */
    internal suspend fun compileStage(slot: Int, files: List<String>, dependencies: List<String>): CompileResult =
        withContext(Dispatchers.IO) {
            require(files.size in 1 until KotlinModule.MAX_FILES)
            if (slot == 0) {
                require(files.size == 1 && KotlinModule.fitsBundle(files.single(), emptyList()) &&
                    dependencies.size in 2..3 && dependencies.all(KotlinModule.receipt::matches))
            } else {
                require(slot in 1..3 && dependencies.isEmpty() && KotlinModule.fitsBundle("entry", files))
            }
            val script = context.assets.open("forge/module.sh").bufferedReader().use { it.readText() }
            val encoded = encode(files)
            val key = ForgeIntake.checklistRef(script + "\n$slot\n" + encoded.joinToString("\n"))
            val cache = context.getSharedPreferences("forge-compile-parts", Context.MODE_PRIVATE)
            val saved = cache.getString("part$slot", null)
            val prior = if (slot == 0) dependencies.joinToString(",")
                else saved?.takeIf { it.startsWith("$key ") }?.substringAfter(' ')
                    ?.takeIf(KotlinModule.receipt::matches) ?: "-"
            val result = compileCommand(arrayOf("-c", script, "_", slot.toString(), prior, *encoded))
            if (result !is CompileResult.Success || slot == 0) return@withContext result
            val line = result.stdout.trim()
            val proof = line.substringAfter(' ', "")
            if (!KotlinModule.receipt.matches(proof) ||
                !(line == "BUILT $proof" || (line == "REUSED $proof" && proof == prior))) {
                return@withContext CompileResult.Unavailable("Termux не подтвердил часть сборки")
            }
            // Потеря подсказки лишь вынудит собрать эту часть заново.
            if (line.startsWith("BUILT ")) cache.edit().putString("part$slot", "$key $proof").apply()
            result
        }

    private suspend fun compileCommand(arguments: Array<String>): CompileResult {
        // Дыра №3 (аудит 2026-08-21): проход теперь через GatedAction, а не напрямую
        // через ActionGate — сам вердикт тот же, но каждая проверка (ALLOW и DENY)
        // попадает в action_evidence. Раньше след не писался нигде.
        val verdict = GatedAction.evaluate(context, compilationRequest())
        if (verdict.result != GateResult.ALLOW) {
            return CompileResult.Denied(verdict.reason)
        }

        val availability = checkTermuxAvailability()
        if (availability != null) {
            return CompileResult.Unavailable(availability)
        }

        val result = try {
            runCommand(arguments, TOTAL_TIMEOUT_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return CompileResult.Unavailable("не удалось запустить Termux: ${e.javaClass.simpleName}: ${e.message}")
        } ?: return CompileResult.Unavailable("Termux не ответил вовремя (${TOTAL_TIMEOUT_MS}мс) — возможно, неверный ключ PendingIntent extra или allow-external-apps не включён")

        maybeCleanup()

        val cappedStdout = DataSieve.capBytes(result.stdout, MAX_OUTPUT_BYTES)
        val rawStderr = DataSieve.capBytes(result.stderr, MAX_OUTPUT_BYTES)
        val clipped = rawStderr != result.stderr
        val cleanedStderr = EnvironmentNoise.strip(rawStderr)

        return when {
            result.exitCode == 0 -> CompileResult.Success(cappedStdout, rawStderr, clipped)
            // После вычистки шума ничего осмысленного не осталось — значит, упал
            // сам инструмент/окружение (например, jansi), а не код. Не отдаём это
            // модели как "ошибку в коде", иначе она начнёт "чинить" системный мусор.
            cleanedStderr.isBlank() || EnvironmentNoise.isInfrastructureFailure(cleanedStderr) ->
                CompileResult.Unavailable("сбой компилятора/окружения (не код): ${rawStderr.take(300)}", rawStderr, clipped, result.exitCode)
            else -> CompileResult.CompileFailure(cappedStdout, cleanedStderr, result.exitCode, rawStderr, clipped)
        }
    }

    private suspend fun runCommand(arguments: Array<String>, timeoutMs: Long): TermuxCommandResult? {
        val (requestId, deferred) = TermuxResultService.registerWait()
        try {
            val pendingIntent = android.app.PendingIntent.getService(
                context, requestId,
                Intent(context, TermuxResultService::class.java)
                    .putExtra(TermuxResultService.EXTRA_REQUEST_ID, requestId),
                android.app.PendingIntent.FLAG_ONE_SHOT or
                    (if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
                        android.app.PendingIntent.FLAG_MUTABLE else 0)
            )

            val runIntent = Intent().apply {
                setClassName("com.termux", "com.termux.app.RunCommandService")
                action = "com.termux.RUN_COMMAND"
                putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                putExtra(
                    "com.termux.RUN_COMMAND_ARGUMENTS",
                    arguments
                )
                putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pendingIntent)
            }
            context.startForegroundService(runIntent)
            return withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            TermuxResultService.cancelWait(requestId)
        }
    }

    /** Только встроенный проект после выбора владельца. Закрытый ключ остаётся в Termux. */
    internal suspend fun buildExpenseApk(project: ExpenseProject): ByteArray {
        check(apkLock.tryLock()) { "Уже собираю APK" }
        try {
            val verdict = GatedAction.evaluate(context, ActionRequest(
                type = ActionType.EXTERNAL_PROCESS, requestedBy = "TermuxKotlinCompiler.buildExpenseApk",
                provenance = ActionProvenance.USER, crossesDeviceBoundary = true, isReversible = true
            ))
            check(verdict.result == GateResult.ALLOW) { verdict.reason }
            checkTermuxAvailability()?.let { error(it) }
            val pins = context.getSharedPreferences("forge-apk", Context.MODE_PRIVATE)
            val request = ExpenseApk.request(project, pins.getString("expenses", null)) { path ->
                context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            val result = runCommand(request.arguments, 225_000L) ?: error("Termux не ответил за время сборки APK")
            check(result.internalErr <= 0) { "Termux отклонил сборку. Проверьте подготовку F31." }
            val apk = ExpenseApk.parse(request, result.exitCode, result.stdout)
            verifyExpenseApk(context, apk)
            // Первое доверие только после проверки подписи и манифеста на стороне Android.
            if (request.pinned == null) {
                check(pins.edit().putString("expenses", apk.certificate).commit()) { "Не удалось запомнить ключ" }
            }
            return apk.bytes
        } finally {
            apkLock.unlock()
        }
    }

    /**
     * Item 8a stage B: компилирует [fragment] изолированно (как и compile()) и
     * измеряет размер получившегося .jar в байтах — реальный сигнал объёма
     * скомпилированной логики, не поддающийся косметическому переформатированию
     * текста. Используется BytecodeShrinkEscalator только для серой зоны stage C.
     */
    suspend fun measureBytecodeSize(fragment: String): BytecodeMeasurement {
        val verdict = GatedAction.evaluate(
            context,
            ActionRequest(
                type = ActionType.EXTERNAL_PROCESS,
                requestedBy = "TermuxKotlinCompiler.measureBytecodeSize",
                provenance = ActionProvenance.MODEL_OUTPUT,
                crossesDeviceBoundary = true,
                isReversible = true
            )
        )
        if (verdict.result != GateResult.ALLOW) {
            return BytecodeMeasurement.Denied(verdict.reason)
        }

        val availability = checkTermuxAvailability()
        if (availability != null) {
            return BytecodeMeasurement.Unavailable(availability)
        }

        val fragmentId = UUID.randomUUID().toString()
        val encoded = Base64.encodeToString(fragment.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        val script = buildString {
            append("mkdir -p ~/uroboros_tote && ")
            append("export JDK_JAVA_OPTIONS=\"-Dorg.fusesource.jansi.internal.CLibrary.disable=true\" && ")
            append("echo \"\$1\" | base64 -d > ~/uroboros_tote/\$2.kt && ")
            append("timeout 60s kotlinc ~/uroboros_tote/\$2.kt -include-runtime ")
            append("-d ~/uroboros_tote/\$2.jar 2>~/uroboros_tote/\$2.err; ")
            append("EXIT=\$?; ")
            append("if [ \$EXIT -eq 0 ]; then SIZE=\$(wc -c < ~/uroboros_tote/\$2.jar); echo \"BYTECODE_SIZE:\$SIZE\"; fi; ")
            append("cat ~/uroboros_tote/\$2.err >&2; ")
            append("rm -f ~/uroboros_tote/\$2.kt ~/uroboros_tote/\$2.jar ~/uroboros_tote/\$2.err; ")
            append("exit \$EXIT")
        }

        val (requestId, deferred) = TermuxResultService.registerWait()

        val pendingIntent = android.app.PendingIntent.getService(
            context, requestId,
            Intent(context, TermuxResultService::class.java)
                .putExtra(TermuxResultService.EXTRA_REQUEST_ID, requestId),
            android.app.PendingIntent.FLAG_ONE_SHOT or
                (if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
                    android.app.PendingIntent.FLAG_MUTABLE else 0)
        )

        val runIntent = Intent().apply {
            setClassName("com.termux", "com.termux.app.RunCommandService")
            action = "com.termux.RUN_COMMAND"
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            putExtra(
                "com.termux.RUN_COMMAND_ARGUMENTS",
                arrayOf("-c", script, "_", encoded, fragmentId)
            )
            putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pendingIntent)
        }

        try {
            context.startForegroundService(runIntent)
        } catch (e: Exception) {
            TermuxResultService.cancelWait(requestId)
            return BytecodeMeasurement.Unavailable("не удалось запустить Termux: ${e.javaClass.simpleName}: ${e.message}")
        }

        val result = withTimeoutOrNull(TOTAL_TIMEOUT_MS) { deferred.await() }
        if (result == null) {
            TermuxResultService.cancelWait(requestId)
            return BytecodeMeasurement.Unavailable("Termux не ответил вовремя (${TOTAL_TIMEOUT_MS}мс)")
        }

        maybeCleanup()

        val stdout = DataSieve.capBytes(result.stdout, MAX_OUTPUT_BYTES)
        val rawStderr = DataSieve.capBytes(result.stderr, MAX_OUTPUT_BYTES)

        if (result.exitCode != 0) {
            return BytecodeMeasurement.CompileFailure(EnvironmentNoise.strip(rawStderr))
        }

        val sizeLine = stdout.lineSequence().firstOrNull { it.startsWith("BYTECODE_SIZE:") }
        val size = sizeLine?.removePrefix("BYTECODE_SIZE:")?.trim()?.toLongOrNull()
        return if (size != null) {
            BytecodeMeasurement.Success(size)
        } else {
            BytecodeMeasurement.Unavailable("не удалось разобрать размер байткода из вывода: ${stdout.take(200)}")
        }
    }

    /** Возвращает null если всё ок, иначе точную причину недоступности. */
    private fun checkTermuxAvailability(): String? {
        val packageFound = try {
            context.packageManager.getPackageInfo("com.termux", 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
        if (!packageFound) {
            return "пакет com.termux не найден (Termux не установлен или установлен под другим package name)"
        }

        val permissionState = context.packageManager.checkPermission(
            "com.termux.permission.RUN_COMMAND",
            context.packageName
        )
        if (permissionState != PackageManager.PERMISSION_GRANTED) {
            return "пакет com.termux найден, но com.termux.permission.RUN_COMMAND НЕ выдано " +
                "(checkPermission вернул $permissionState, нужно ${PackageManager.PERMISSION_GRANTED}). " +
                "Проверь Настройки → Приложения → ${context.packageName} → Разрешения"
        }

        return null
    }

    private suspend fun maybeCleanup() {
        callsSinceCleanup++
        if (callsSinceCleanup < CLEANUP_EVERY_N_CALLS) return
        callsSinceCleanup = 0

        val (requestId, deferred) = TermuxResultService.registerWait()
        val pendingIntent = android.app.PendingIntent.getService(
            context, requestId,
            Intent(context, TermuxResultService::class.java)
                .putExtra(TermuxResultService.EXTRA_REQUEST_ID, requestId),
            android.app.PendingIntent.FLAG_ONE_SHOT or
                (if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
                    android.app.PendingIntent.FLAG_MUTABLE else 0)
        )
        val cleanupIntent = Intent().apply {
            setClassName("com.termux", "com.termux.app.RunCommandService")
            action = "com.termux.RUN_COMMAND"
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            putExtra(
                "com.termux.RUN_COMMAND_ARGUMENTS",
                arrayOf("-c", "find ~/uroboros_tote -type f -mmin +60 -delete 2>/dev/null; exit 0")
            )
            putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pendingIntent)
        }
        try {
            context.startForegroundService(cleanupIntent)
            withTimeoutOrNull(CLEANUP_TIMEOUT_MS) { deferred.await() }
        } catch (e: Exception) {
            // best-effort
        } finally {
            TermuxResultService.cancelWait(requestId)
        }
    }

    companion object {
        private val apkLock = Mutex()

        // Для каждой попытки нужен собственный запрос и собственная запись действия.
        internal fun compilationRequest() = ActionRequest(
            type = ActionType.EXTERNAL_PROCESS,
            requestedBy = "TermuxKotlinCompiler",
            provenance = ActionProvenance.MODEL_OUTPUT,
            crossesDeviceBoundary = true,
            isReversible = true
        )


        // Только UUID и base64 в аргументах. Пути из заказа не передаются в shell.
        // Файлы .dep-N.kt следуют порядку подтверждения и отчёта. Очистка и при ошибке.
        internal const val COMPILE_SCRIPT =
            "set -e; mkdir -p ~/uroboros_tote; " +
            "export JDK_JAVA_OPTIONS=-Dorg.fusesource.jansi.internal.CLibrary.disable=true; " +
            "base=~/uroboros_tote/\$1; shift; files=(); n=0; " +
            "trap 'rm -f -- \"\${files[@]}\"' EXIT; " +
            "for data in \"\$@\"; do " +
            "file=\$base.kt; if (( n )); then file=\$base.dep-\$n.kt; fi; " +
            "files+=(\"\$file\"); printf '%s' \"\$data\" | base64 -d > \"\$file\"; n=\$((n+1)); done; " +
            "timeout 60s kotlinc \"\${files[@]}\" -include-runtime -d \"\$base.jar\""

        private const val TOTAL_TIMEOUT_MS = 70_000L
        private const val CLEANUP_TIMEOUT_MS = 15_000L
        private const val MAX_OUTPUT_BYTES = 8_000
        private const val CLEANUP_EVERY_N_CALLS = 20
    }
}
