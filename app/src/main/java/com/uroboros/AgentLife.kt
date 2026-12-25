package com.uroboros

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Прибор жизни агента: жив ли он сейчас, с какого момента и сколько раз
 * поднимался заново.
 *
 * ЗАЧЕМ. Агент живёт в службе ([AgentService]), и её смерть — кома: процесс
 * выгрузила система, убила прошивка, перезагрузился телефон, поставилась новая
 * сборка. Служба поднимается снова сама, и снаружи непрерывная жизнь и жизнь с
 * провалами выглядят одинаково — уведомление висит в обоих случаях. Различает
 * их только счёт подъёмов, и он хранится ВНЕ процесса, иначе умирал бы вместе
 * с тем, что считает.
 *
 * ПОДЪЁМ — ЭТО СОЗДАНИЕ СЛУЖБЫ. Первый подъём после установки — рождение, все
 * последующие — выход из комы, какой бы ни была её причина: счёт видит только,
 * что жизнь прерывалась. Когда и отчего — записи Android ([comas], ComaCause);
 * где стоял экран при «завис» — снимок потоков при той же записи ([readHang],
 * HangPlace).
 *
 * ЧЕГО НЕ УМЕЕТ:
 *  - сам не знает, когда агент упал — упавший записать этого не успевает; это
 *    знает только Android, если сохранил ([comas]);
 *  - «Автозапуск» и ограничения батареи прошивки MIUI у системы не спросить;
 *    строка показывает только оптимизацию батареи самого Android, а настройки
 *    MIUI проверяются руками;
 *  - счёт живёт в настройках приложения: очистка данных приложения его
 *    обнуляет вместе со всем остальным.
 */
object AgentLife {

    /** Счёт подъёмов на момент чтения. */
    data class Record(
        /** Сколько раз служба создавалась с установки; 0 — ни разу. */
        val starts: Int,
        /** Когда поднялась в последний раз, мс; null — ни разу. */
        val lastStartAt: Long?,
    ) {
        /** Подъёмы после первого — выходы из комы. */
        val revivals: Int get() = if (starts > 0) starts - 1 else 0
    }

    /** Отметить подъём службы. Зовёт только сама служба, при создании. */
    fun recordStart(context: Context, now: Long = System.currentTimeMillis()) {
        val prefs = prefs(context)
        prefs.edit()
            .putInt(KEY_STARTS, prefs.getInt(KEY_STARTS, 0) + 1)
            .putLong(KEY_LAST_START_AT, now)
            .apply()
    }

    fun read(context: Context): Record {
        val prefs = prefs(context)
        val starts = prefs.getInt(KEY_STARTS, 0)
        return Record(
            starts = starts,
            lastStartAt = if (starts > 0) prefs.getLong(KEY_LAST_START_AT, 0L) else null,
        )
    }

    /**
     * Оптимизирует ли Android батарею приложения: true — да, то есть может
     * усыплять и выгружать; null — спросить не удалось.
     */
    fun batteryOptimized(context: Context): Boolean? = try {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(context.packageName).not()
    } catch (t: Throwable) {
        null
    }

    /**
     * Строка для экрана. Отдельно от чтения, чтобы проверяться без Android.
     *
     * @param alive служба жива в этом процессе прямо сейчас;
     * @param failure почему последняя попытка поднять службу не удалась, если
     *        не удалась. Печатается, только когда служба не жива: у живой
     *        неудачный повторный вызов ничего не значит, а у мёртвой это и есть
     *        ответ, почему она мертва.
     */
    fun line(alive: Boolean, record: Record, batteryOptimized: Boolean?, failure: String?): String =
        buildString {
            when {
                alive -> append("Жив с ").append(record.lastStartAt?.let { moment(it) } ?: "?")
                failure != null -> append("Агент не поднялся: ").append(failure)
                else -> append("Агент не жив — служба не запущена")
            }
            append(" · подъёмов после комы: ").append(record.revivals)
            append(" · оптимизация батареи: ")
            append(
                when (batteryOptimized) {
                    true -> "вкл (может усыплять)"
                    false -> "выкл"
                    null -> "?"
                }
            )
        }

    /**
     * Прошлые комы по записям Android ([ComaCause]). Читается один раз за жизнь
     * процесса: концы, случившиеся до его подъёма, за его жизнь не меняются, а
     * своего конца процесс не увидит. Только главный процесс приложения.
     */
    fun comas(context: Context): ComaCause.Reading {
        comas?.let { return it }
        val read = readComas(context)
        // Сбой запомнить нельзя: следующий показ экрана спросит снова.
        if (read !is ComaCause.Reading.Failed) comas = read
        return read
    }

    @Volatile
    private var comas: ComaCause.Reading? = null

    /** Строки прошлых ком для экрана — со временем в той же записи, что «Жив с». */
    fun comaLines(context: Context): String {
        val reading = comas(context)
        val lastAt = (reading as? ComaCause.Reading.Exits)?.list?.firstOrNull()?.atMs
        // Замер памяти перед прошлой смертью — было ли «мало» (safety.MemoryPressure.beforeComa).
        val before = lastAt?.let { com.uroboros.safety.MemoryPressure.beforeComa(com.uroboros.safety.MemoryWatch.beforeDeath(context), it) }
        val native = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            reading is ComaCause.Reading.Exits && reading.list.any { it.kind == ComaCause.Kind.CRASH_NATIVE }
        ) "Стек нативного сбоя доступен с Android 12" else nativeText
        return listOfNotNull(
            ComaCause.lines(reading, ::moment),
            before,
            native?.takeIf { it.isNotEmpty() },
            javaCrashText?.takeIf { it.isNotEmpty() },
        ).joinToString("\n")
    }

    @Volatile
    private var nativeText: String? = null

    /**
     * Только на потоке ввода-вывода. Читаем два последних нативных сбоя
     * основного процесса для сравнения мест падения. В кэше только строки
     * для экрана. Отсутствие снимка у одного сбоя не скрывает второй.
     */
    @Synchronized
    internal fun readNativeCrashes(context: Context) {
        if (nativeText != null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val name = context.packageName
        val exits = try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.getHistoricalProcessExitReasons(name, 0, 0)
                .filter { it.processName == name && it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE }
                .sortedByDescending { it.timestamp }
                .take(2)
        } catch (_: Exception) {
            nativeText = "Не удалось запросить у Android снимки нативных сбоев"
            return
        }
        nativeText = exits.joinToString("\n") { exit ->
            val summary = try {
                exit.traceInputStream?.use { NativeCrash.read(it, exit.pid) }
                    ?: "Android не отдал снимок"
            } catch (_: Exception) {
                "не удалось прочитать снимок"
            }
            val time = SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(Date(exit.timestamp))
            "Нативный сбой $time · $summary"
        }
    }

    /**
     * Где стоял экран при последнем «завис» ([HangPlace]) — готовая строка, если
     * снимок уже прочитан ([readHang]); иначе слова о том, что ещё нет.
     */
    @Volatile
    private var javaCrashText: String? = null

    /** Только на потоке ввода-вывода. Последний Java-краш прошлого процесса (JavaCrash). */
    @Synchronized
    internal fun readJavaCrash(context: Context) {
        if (javaCrashText != null) return
        javaCrashText = JavaCrash.latest(java.io.File(context.filesDir, "crash"))
            ?.let { "Java-сбой (последний):\n$it" } ?: ""
    }

    fun hangLine(): String = hangText ?: "Где стоял экран: снимок ещё не прочитан"

    @Volatile
    private var hangText: String? = null

    @Volatile
    private var hangSettled = false

    /**
     * Прочитать снимок потоков последнего «завис» и собрать строку. Удачное
     * чтение — раз за жизнь процесса, по той же причине, что [comas]; сбой
     * спрашивается снова при следующем вызове.
     *
     * Звать НЕ с главного потока: снимок — файл в сотни килобайт, который
     * отдаёт система, а разбор идёт по всему прочитанному.
     */
    fun readHang(context: Context) {
        if (hangSettled) return
        val reading =
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) HangPlace.Reading.Unavailable("Android до 11 снимков не хранит")
            else hangOf(context)
        hangText = HangPlace.lines(reading, ::moment)
        hangSettled = reading !is HangPlace.Reading.Unavailable
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun hangOf(context: Context): HangPlace.Reading {
        val found = try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val name = context.packageName
            am.getHistoricalProcessExitReasons(name, 0, 0)
                .filter { it.processName == name && it.reason == ApplicationExitInfo.REASON_ANR }
                .maxByOrNull { it.timestamp }
        } catch (t: Throwable) {
            return HangPlace.Reading.Unavailable(t.javaClass.simpleName)
        }
        val anr = found ?: return HangPlace.Reading.NoHang
        return try {
            val stream = anr.traceInputStream
                ?: return HangPlace.Reading.NoTrace(anr.timestamp, "Android снимка потоков не сохранил")
            val (text, truncated) = stream.use { readUpTo(it, HangPlace.MAX_TRACE_CHARS) }
            HangPlace.Reading.Trace(anr.timestamp, text, truncated)
        } catch (t: Throwable) {
            HangPlace.Reading.NoTrace(anr.timestamp, "снимок не прочитался — ${t.javaClass.simpleName}")
        }
    }

    /** Начало потока не длиннее [limit] знаков и было ли за ним ещё. */
    private fun readUpTo(input: InputStream, limit: Int): Pair<String, Boolean> {
        val reader = input.bufferedReader(Charsets.UTF_8)
        val out = StringBuilder()
        val buf = CharArray(8192)
        while (out.length < limit) {
            val n = reader.read(buf, 0, minOf(buf.size, limit - out.length))
            if (n < 0) return out.toString() to false
            out.appendRange(buf, 0, n)
        }
        return out.toString() to (reader.read() >= 0)
    }

    private fun readComas(context: Context): ComaCause.Reading =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) ComaCause.Reading.TooOld else exitsOf(context)

    @RequiresApi(Build.VERSION_CODES.R)
    private fun exitsOf(context: Context): ComaCause.Reading {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val name = context.packageName
            val list = am.getHistoricalProcessExitReasons(name, 0, 0)
                .filter { it.processName == name }
                .sortedByDescending { it.timestamp }
                .map { ComaCause.Exit(it.timestamp, kindOf(it.reason), it.status, it.description, it.rss) }
            ComaCause.Reading.Exits(list)
        } catch (t: Throwable) {
            ComaCause.Reading.Failed(t.javaClass.simpleName)
        }
    }

    /** Соответствие причин Android словам [ComaCause] — по именам, а не по числам. */
    private fun kindOf(reason: Int): ComaCause.Kind = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> ComaCause.Kind.EXIT_SELF
        ApplicationExitInfo.REASON_SIGNALED -> ComaCause.Kind.SIGNALED
        ApplicationExitInfo.REASON_LOW_MEMORY -> ComaCause.Kind.LOW_MEMORY
        ApplicationExitInfo.REASON_CRASH -> ComaCause.Kind.CRASH
        ApplicationExitInfo.REASON_CRASH_NATIVE -> ComaCause.Kind.CRASH_NATIVE
        ApplicationExitInfo.REASON_ANR -> ComaCause.Kind.ANR
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> ComaCause.Kind.INITIALIZATION_FAILURE
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> ComaCause.Kind.PERMISSION_CHANGE
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> ComaCause.Kind.EXCESSIVE_RESOURCE_USAGE
        ApplicationExitInfo.REASON_USER_REQUESTED -> ComaCause.Kind.USER_REQUESTED
        ApplicationExitInfo.REASON_USER_STOPPED -> ComaCause.Kind.USER_STOPPED
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> ComaCause.Kind.DEPENDENCY_DIED
        ApplicationExitInfo.REASON_FREEZER -> ComaCause.Kind.FREEZER
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> ComaCause.Kind.PACKAGE_STATE_CHANGE
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> ComaCause.Kind.PACKAGE_UPDATED
        ApplicationExitInfo.REASON_OTHER -> ComaCause.Kind.OTHER
        else -> ComaCause.Kind.UNKNOWN
    }

    private fun moment(millis: Long): String =
        SimpleDateFormat("dd.MM HH:mm", Locale.US).format(Date(millis))

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val PREFS = "agent_life"
    private const val KEY_STARTS = "starts"
    private const val KEY_LAST_START_AT = "last_start_at"
}
