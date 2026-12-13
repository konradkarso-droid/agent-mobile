package com.uroboros.safety

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Показания телефона для сторожа ([SafetySensors]): подписка на тепловой статус
 * Android, сообщение о батарее, опрос теплового запаса. Решений здесь нет, все
 * пороги живут в [DeviceSafetyWatchdog].
 */
class AndroidSafetySensors(private val context: Context) : SafetySensors {

    private val powerManager =
        context.getSystemService(Context.POWER_SERVICE) as PowerManager

    override fun thermalStatus(): Flow<Int> = callbackFlow {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                trySend(status)
            }
            powerManager.addThermalStatusListener(listener)
            trySend(powerManager.currentThermalStatus)
            awaitClose { powerManager.removeThermalStatusListener(listener) }
        } else {
            trySend(PowerManager.THERMAL_STATUS_NONE)
            awaitClose { }
        }
    }

    /**
     * Разбор сообщения о батарее. Вынесен из приёмника, потому что читают его
     * ДВА пути: подписка и опрос ([pollPowerState]). Две копии разбора со
     * временем разошлись бы молча, и тогда опрос сравнивал бы доставленное не
     * с тем же самым, а со своим прочтением тех же байтов — то есть врал бы
     * ровно в той роли, ради которой заведён.
     *
     * Отсутствие показания здесь НЕ достраивается до правдоподобного числа:
     * пришло сообщение без температуры — так и записываем. Достройка в этом
     * месте необратима, потому что дальше по дороге уже не видно, было ли
     * число прочитано или придумано.
     */
    private fun readPowerState(intent: Intent): PowerState {
        val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
        val temperatureKnown = tenths >= 0
        val celsius = if (temperatureKnown) tenths / 10.0 else 0.0

        // Шкала не всегда 100: считаем процент честно, через scale.
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val percent = if (level >= 0 && scale > 0) {
            (level * 100) / scale
        } else {
            PowerState.UNKNOWN_PERCENT
        }

        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)

        return PowerState(
            temperatureCelsius = celsius,
            percent = percent,
            charging = plugged != 0,
            temperatureKnown = temperatureKnown,
        )
    }

    /**
     * Одно сообщение ACTION_BATTERY_CHANGED несёт и температуру, и заряд, и
     * подключение к питанию — поэтому поток один, а не три.
     */
    override fun powerState(): Flow<PowerState> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                trySend(readPowerState(intent))
            }
        }
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        awaitClose { context.unregisterReceiver(receiver) }
    }

    override val headroomReadable: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    override fun headroom(): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Float.NaN
        return try {
            powerManager.getThermalHeadroom(0)
        } catch (t: Throwable) {
            Float.NaN
        }
    }

    /**
     * Пороги запаса, заданные производителем для каждого статуса, — строкой.
     *
     * Вызов через отражение: метод есть с Android 15, а сборка идёт против
     * Android 14 (compileSdk 34). Поднимать compileSdk ради одной строки
     * прибора — правка всей сборки; отражение здесь ничего не решает, только
     * показывает, и при любой ошибке говорит её словами.
     */
    override fun headroomThresholdsText(): String {
        if (Build.VERSION.SDK_INT < 35) return "только с Android 15"
        return try {
            val raw = PowerManager::class.java.getMethod("getThermalHeadroomThresholds").invoke(powerManager) as Map<*, *>
            val map = raw.entries.mapNotNull { (k, v) -> ((k as? Int) ?: return@mapNotNull null) to ((v as? Float) ?: return@mapNotNull null) }.toMap()
            ThermalStatus.thresholdsLine(map)
        } catch (t: Throwable) {
            "не прочитались — ${(t.cause ?: t).javaClass.simpleName}"
        }
    }

    override fun pollThermalStatus(): Int? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                powerManager.currentThermalStatus
            } catch (t: Throwable) {
                null
            }
        } else {
            null
        }

    /**
     * Сообщение о батарее в Android залипающее: система хранит последнее и
     * отдаёт его при регистрации. Регистрация с пустым приёмником как раз и
     * означает «отдай последнее, подписывать меня не надо». Что оно приходит
     * при регистрации, видно на замерах — первое событие батареи появляется в
     * первые же секунды, когда меняться ещё нечему.
     *
     * Показания разбираются той же [readPowerState], что и в подписке.
     */
    override fun pollPowerState(): PowerState? = try {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.let { readPowerState(it) }
    } catch (t: Throwable) {
        // Прибор наблюдения не имеет права уронить экран, на котором он живёт.
        null
    }
}
