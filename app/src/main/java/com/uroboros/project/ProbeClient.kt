package com.uroboros.project

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import com.uroboros.memory.ActionProvenance
import com.uroboros.memory.ActionRequest
import com.uroboros.memory.ActionType
import com.uroboros.memory.GateResult
import com.uroboros.memory.GatedAction
import com.uroboros.memory.evaluate
import com.uroboros.will.forge.ProbePlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** Один вызов на подходящую функцию. Содержимое функции и входы в журнал не передаются. */
internal object ProbeClient {
    private val lock = Mutex()
    private const val STOPPED = "Проверка остановлена. Проверьте допуск и температуру."
    private const val UNAVAILABLE = "Изоляция не подтверждена. Проверка не засчитана."

    suspend fun check(context: Context, plan: ProbePlan, origin: ActionProvenance, allowed: () -> Boolean): String =
        withContext(Dispatchers.Main.immediate) {
            if (!lock.tryLock()) return@withContext "Уже идёт проверка."
            try {
                val app = context.applicationContext
                if (!allowed()) return@withContext STOPPED
                val verdict = GatedAction.evaluate(app, ActionRequest(
                    type = ActionType.EXTERNAL_PROCESS, requestedBy = "ProbeClient.check",
                    provenance = origin, crossesDeviceBoundary = false, isReversible = true
                ))
                if (verdict.result != GateResult.ALLOW) return@withContext verdict.reason
                if (!allowed()) return@withContext STOPPED
                withTimeoutOrNull(ProbeService.LIMIT_MS) {
                    exchange(app, plan, allowed)
                } ?: "Время проверки истекло. Результат не засчитан."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                UNAVAILABLE
            } finally {
                lock.unlock()
            }
        }

    private suspend fun exchange(app: Context, plan: ProbePlan, allowed: () -> Boolean): String {
        val deadline = SystemClock.elapsedRealtime() + ProbeService.LIMIT_MS
        val pending = CompletableDeferred<String>()
        val job = currentCoroutineContext()
        fun current() = job.isActive && pending.isActive && SystemClock.elapsedRealtime() < deadline && allowed()
        // Отдельный адрес ответа для каждой редакции. Старый адрес отзывается
        // в finally даже при отмене привязки до запуска исполнителя.
        val callback = Messenger(Handler(Looper.getMainLooper()) { msg ->
            if (current()) {
                val answer = when {
                    msg.sendingUid < 0 || msg.sendingUid == Process.myUid() -> UNAVAILABLE
                    Build.VERSION.SDK_INT >= 34 && !Process.isIsolatedUid(msg.sendingUid) -> UNAVAILABLE
                    msg.what == ProbeService.UNSUPPORTED ->
                        "Проверьте форму выражения, деление на ноль и диапазон чисел. Оценки нет."
                    msg.what != ProbeService.RESULT -> UNAVAILABLE
                    else -> msg.data.getIntArray(ProbeService.VALUES)?.let(plan::report) ?: UNAVAILABLE
                }
                pending.complete(answer)
            }
            true
        })
        val connection = object : ServiceConnection {
            private var sent = false
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (!current() || sent) return
                sent = true
                try {
                    Messenger(service).send(Message.obtain().apply {
                        what = ProbeService.REQUEST
                        replyTo = callback
                        data = Bundle().apply {
                            putLong(ProbeService.DEADLINE, deadline)
                            putString(ProbeService.SOURCE, plan.source)
                            putIntArray(ProbeService.INPUTS, plan.inputs)
                        }
                    })
                } catch (_: Exception) {
                    pending.complete(UNAVAILABLE)
                }
            }
            override fun onServiceDisconnected(name: ComponentName) { pending.complete(UNAVAILABLE) }
            override fun onNullBinding(name: ComponentName) { pending.complete(UNAVAILABLE) }
            override fun onBindingDied(name: ComponentName) { pending.complete(UNAVAILABLE) }
        }
        val intent = Intent(app, ProbeService::class.java)
        val instance = UUID.randomUUID().toString().replace("-", "")
        try {
            if (!app.bindIsolatedService(intent, Context.BIND_AUTO_CREATE, instance, app.mainExecutor, connection))
                return UNAVAILABLE
            // Объявленный шаг проверки допуска только до завершения одного запроса.
            while (current()) delay(100)
            if (SystemClock.elapsedRealtime() >= deadline) return "Время проверки истекло. Результат не засчитан."
            if (!allowed() || !pending.isCompleted) return STOPPED
            return pending.await()
        } finally {
            pending.cancel()
            try {
                app.unbindService(connection)
            } catch (_: IllegalArgumentException) {
                // Android мог отклонить саму привязку.
            }
        }
    }
}
