#!/usr/bin/env bash
# JavaCrash: один запуск в корне репозитория agent-mobile. Без построчной вставки.
set -euo pipefail
test -f app/src/main/java/com/uroboros/UroborosApp.kt || { echo "Запусти в корне репо agent-mobile"; exit 1; }

cat > app/src/main/java/com/uroboros/JavaCrash.kt <<'KOTLIN_EOF'
package com.uroboros

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Перехват необработанного Java-исключения: пишет стек в файл ДО смерти процесса.
 *  Система для REASON_CRASH стек не хранит (ComaCause берёт только description).
 *  Чистый JVM: каталог передаёт вызвавший. Падение НЕ глотает — зовёт прежний
 *  обработчик, процесс умирает штатно, кому система фиксирует. Только запись/чтение. */
internal object JavaCrash {
    private const val KEEP = 3

    fun install(dir: File) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { write(dir, t, e) }
            prev?.uncaughtException(t, e)
        }
    }

    fun write(dir: File, thread: Thread, error: Throwable, now: Long = System.currentTimeMillis()) {
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        File(dir, "java-$stamp-$now.txt").writeText("поток: ${thread.name}\n" + error.stackTraceToString())
        dir.listFiles()?.sortedByDescending { it.name }?.drop(KEEP)?.forEach { it.delete() }
    }

    fun latest(dir: File): String? =
        dir.listFiles()?.maxByOrNull { it.name }?.let { runCatching { it.readText() }.getOrNull() }
}
KOTLIN_EOF

cat > app/src/test/java/com/uroboros/JavaCrashTest.kt <<'KOTLIN_EOF'
package com.uroboros

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class JavaCrashTest {
    private fun dir(): File = Files.createTempDirectory("javacrash").toFile()

    @Test fun `пишет поток и стек, читает последний`() {
        val d = dir()
        JavaCrash.write(d, Thread.currentThread(), IllegalStateException("проверка"), now = 1000L)
        val text = JavaCrash.latest(d)
        assertNotNull(text)
        assertTrue(text!!, text.contains("IllegalStateException: проверка"))
        assertTrue(text.contains("поток:"))
    }

    @Test fun `держит последние три, старое убирает`() {
        val d = dir()
        repeat(5) { i -> JavaCrash.write(d, Thread.currentThread(), RuntimeException("ошибка $i"), now = 1000L + i) }
        assertEquals(3, d.listFiles()!!.size)
        assertTrue(JavaCrash.latest(d)!!.contains("ошибка 4"))
    }

    @Test fun `пустой каталог — краша нет`() {
        assertNull(JavaCrash.latest(dir()))
    }
}
KOTLIN_EOF

python3 - <<'PY'
import pathlib, sys
root = pathlib.Path(".")
def guard(rel, marker):
    return marker in (root/rel).read_text(encoding="utf-8")
def insert_after(rel, marker, body):
    p = root/rel
    if guard(rel, body.strip().splitlines()[0].strip()):
        print("пропуск (уже есть):", rel); return
    lines = p.read_text(encoding="utf-8").splitlines(keepends=True)
    for i,l in enumerate(lines):
        if marker in l:
            ind = l[:len(l)-len(l.lstrip())]
            lines.insert(i+1, ind + body + "\n")
            p.write_text("".join(lines), encoding="utf-8"); print("правка:", rel); return
    sys.exit("якорь не найден в "+rel+": "+marker)
def insert_before(rel, marker, block):
    p = root/rel
    if guard(rel, "javaCrashText"):
        print("пропуск (уже есть):", rel); return
    lines = p.read_text(encoding="utf-8").splitlines(keepends=True)
    for i,l in enumerate(lines):
        if marker in l:
            lines.insert(i, block)
            p.write_text("".join(lines), encoding="utf-8"); print("правка:", rel); return
    sys.exit("якорь не найден в "+rel+": "+marker)
def replace(rel, old, new):
    p = root/rel
    s = p.read_text(encoding="utf-8")
    if new in s: print("пропуск (уже есть):", rel); return
    if old not in s: sys.exit("якорь не найден в "+rel)
    p.write_text(s.replace(old, new, 1), encoding="utf-8"); print("правка:", rel)

U = "app/src/main/java/com/uroboros/UroborosApp.kt"
insert_after(U, "import android.app.Application", "import java.io.File")
insert_after(U, "super.onCreate()", 'JavaCrash.install(File(filesDir, "crash"))')

A = "app/src/main/java/com/uroboros/AgentLife.kt"
block = (
"    @Volatile\n"
"    private var javaCrashText: String? = null\n\n"
"    /** Только на потоке ввода-вывода. Последний Java-краш прошлого процесса (JavaCrash). */\n"
"    @Synchronized\n"
"    internal fun readJavaCrash(context: Context) {\n"
"        if (javaCrashText != null) return\n"
"        javaCrashText = JavaCrash.latest(java.io.File(context.filesDir, \"crash\"))\n"
"            ?.let { \"Java-сбой (последний):\\n$it\" } ?: \"\"\n"
"    }\n\n"
)
insert_before(A, "fun hangLine()", block)
replace(A,
  'return listOfNotNull(ComaCause.lines(reading, ::moment), before, native?.takeIf { it.isNotEmpty() })\n            .joinToString("\\n")',
  'return listOfNotNull(\n            ComaCause.lines(reading, ::moment),\n            before,\n            native?.takeIf { it.isNotEmpty() },\n            javaCrashText?.takeIf { it.isNotEmpty() },\n        ).joinToString("\\n")')

insert_after("app/src/main/java/com/uroboros/MainActivity.kt",
             "AgentLife.readNativeCrashes(applicationContext)",
             "AgentLife.readJavaCrash(applicationContext)")
replace(".github/workflows/audit.yml",
        '"NativeCrash.kt":"L4",', '"NativeCrash.kt":"L4","JavaCrash.kt":"L4",')
insert_after("tools/brain-jvm/must-compile.txt", "NativeCrash.kt", "JavaCrash.kt")
print("Готово.")
PY

echo
echo "Дальше:"
echo "  git checkout -b java-crash-catch"
echo "  git add -A && git commit -m 'JavaCrash: перехват Java-падений, стек в Комы без adb'"
echo "  git push -u origin java-crash-catch   # затем PR в main"
