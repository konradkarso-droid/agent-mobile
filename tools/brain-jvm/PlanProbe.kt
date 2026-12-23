package com.uroboros.will.tasks

import com.uroboros.documents.ChatDocuments
import com.uroboros.documents.DocumentText
import com.uroboros.safety.SafetyZone
import com.uroboros.safety.SafetyZoneSource
import com.uroboros.search.SearchCommand
import com.uroboros.search.SearchRoute
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Проверяем исполнимый путь из чата без телефона, сетевого клиента, модели и запуска программ. */
fun main() {
    val dialogue = ForgeDialogue()
    fun say(text: String): ForgeDialogue.Reply? {
        val reply = ChatTaskPlan.receiveForge(dialogue, text, ChatTaskPlan.forgeBuildRequest(text))
        // Уточнение и черновик плана не дают права на запуск и выбор файла.
        if (reply != null) check(reply.task == null && reply.selected == null && reply.project == null)
        return reply
    }

    check(say("Создай приложение https://example.org") == null)
    check(say("«Сделай приложение для заметок»") == null)
    check(!dialogue.active)
    checkNotNull(say("Сделай приложение для Android на Python"))
    check(dialogue.active)
    checkNotNull(say("Для заметок без интернета"))
    val plan = checkNotNull(say("Например, записал слово и увидел его после перезапуска"))
    check(!dialogue.active && "Отключить сеть" in plan.message && "Python" in plan.message)
    checkNotNull(say("Создай приложение для заметок"))
    check(dialogue.active)
    checkNotNull(say("Отмена"))
    check(!dialogue.active && say("Например, две записи") == null)

    check(ChatTaskPlan.webQueries("Поищи в интернете данные и сравни, но без сети").isEmpty())
    val request = SearchCommand.fromOwnerWords("Найди на N+1 материалы о телескопах") as SearchCommand.Find
    val route = SearchRoute.parse(request.query)
    check(route.source?.name == "N+1" && route.publication.subject == "телескопах")
    localTask()
    println("План из чата на JVM · уточнение, пример, отмена и разбор источника без сети прошли.")
}

/** Зона и хранилище принадлежат только тесту. Данные не выходят за пределы процесса. */
private fun localTask() = runBlocking {
    val records = ConcurrentHashMap<String, String>()
    val store = object : ChatTasks.Storage {
        override fun keys() = records.keys
        override fun read(key: String) = records[key]
        override fun write(key: String, value: String) { records[key] = value }
    }
    val guard = object : SafetyZoneSource { override val zone = MutableStateFlow(SafetyZone.COMFORT) }
    val tasks = ChatTasks(this, guard, store, safeToWork = { true }, modelReady = { false },
        recall = { _, _ -> error("память") }, web = { _, _ -> error("сеть") },
        deliver = { _, _, _ -> error("отправка") }, judge = { error("суд") },
        infer = { _, _ -> error("модель") })
    check("не запущена" in tasks.submit("Запусти Кузницу", ""))
    check(records.isEmpty())
    val request = "Замени «завтра» на «сегодня» в документе"
    val original = ChatDocuments.Attachment("Срок.docx", "docx", "Срок завтра")
    check(tasks.accepts(request))
    tasks.submit(request, "", appDocument = original, newAppAttachment = true)
    withTimeout(5000) { while (!tasks.hasAppFile()) delay(5) }
    val (name, bytes) = checkNotNull(tasks.appFile())
    check(name == "result.docx" && DocumentText.read("docx", bytes) == "Срок сегодня")
    check(original.text == "Срок завтра")
    println("Поручение на JVM · запуск без согласия остановлен, копия DOCX исправлена и прочитана.")
}
