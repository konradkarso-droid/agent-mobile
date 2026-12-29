package com.uroboros.project

import android.Manifest
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import com.uroboros.will.forge.ProbePlan

/**
 * Один процесс на одну пробу. Вход — текст ограниченного выражения и числа.
 * Ни загрузки классов, ни внешнего компилятора. Успех возвращает только числа.
 */
class ProbeService : Service() {
    internal companion object {
        const val SOURCE = "source"
        const val INPUTS = "inputs"
        const val VALUES = "values"
        const val DEADLINE = "deadline"
        const val REQUEST = 1
        const val RESULT = 2
        const val UNSUPPORTED = 3

        // Объявленный предел на холодный старт и один расчёт, не замер скорости.
        const val LIMIT_MS = 5_000L
    }

    private var used = false

    override fun onBind(intent: Intent): IBinder? {
        val owner = applicationInfo.uid
        if (!Process.isIsolated() || Process.myUid() == owner ||
            checkSelfPermission(Manifest.permission.INTERNET) != PackageManager.PERMISSION_DENIED) return null
        return Messenger(Handler(Looper.getMainLooper()) { message ->
            if (!used && message.what == REQUEST && message.sendingUid == owner) {
                used = true
                handle(message)
            }
            true
        }).binder
    }

    private fun handle(message: Message) {
        val destination = message.replyTo ?: return
        val data = message.data
        val deadline = data.getLong(DEADLINE)
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining !in 1..LIMIT_MS) return
        val code = data.getString(SOURCE) ?: return
        val inputs = data.getIntArray(INPUTS) ?: return
        // Сторож живёт в изолированном процессе. Отмена ожидания в приложении
        // сама по себе не остановила бы зависшее вычисление в другом процессе.
        val guard = Thread {
            try {
                Thread.sleep(remaining)
                if (Process.isIsolated()) Process.killProcess(Process.myPid())
            } catch (_: InterruptedException) {
                // Проверка завершилась до срока.
            }
        }
        guard.start()
        try {
            val result = ProbePlan.compute(code, inputs)
            if (SystemClock.elapsedRealtime() >= deadline) return
            val reply = Message.obtain().apply {
                what = if (result == null) UNSUPPORTED else RESULT
                if (result != null) this.data = Bundle().apply { putIntArray(VALUES, result) }
            }
            destination.send(reply)
        } catch (_: android.os.RemoteException) {
            // Получатель закрыл пробу. Повторной доставки нет.
        } finally {
            guard.interrupt()
        }
    }
}
