package dialogue

import com.uroboros.gate.ChatFeed
import com.uroboros.memory.nav.TestVerbs
import dialogue.RevisionScenes.Scene

private fun prompt(scene: Scene): Messages {
    if (scene.channel == "APP")
        return messages(Channel.APP, scene.lines.dropLast(1).map { Turn(it.text, "Понял.") }, scene.lines.last().text)
    val rows = mutableListOf<ChatFeed.Line>()
    fun add(agent: Boolean, name: String, text: String) {
        val id = rows.size + 1L
        rows += ChatFeed.Line(agent, name, text, true, id, id, name, !agent)
    }
    for ((i, line) in scene.lines.withIndex()) {
        add(false, line.who, line.text)
        if (i != scene.lines.lastIndex) add(true, "Агент", "Понял.")
    }
    val place = if (scene.channel == "GROUP") "Групповая переписка" else "Личная переписка"
    return ChatFeed.messages(ChatFeed.window(rows, 0), place, null, null, null)
}

fun main(args: Array<String>) {
    require(args.size == 2)
    TestVerbs.install()
    val process = ProcessBuilder(args[0], "dialogue", args[1]).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    try {
        val engine = Falcon(process)
        for ((i, scene) in RevisionScenes.cases.withIndex()) {
            val reply = engine.ask(prompt(scene))
            println("${i+1}\t${scene.channel}\t${visible(reply)}")
        }
        process.outputStream.close()
        check(process.waitFor() == 0)
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}
