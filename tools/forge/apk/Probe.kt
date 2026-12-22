package com.uroboros.will.forge

import java.io.File

/** Проверяем границу запроса и ответа. Android и доставку через PendingIntent проверяем на телефоне. */
fun main() {
    var cert: String? = null
    for ((name, detail) in listOf("diagram" to "с диаграммой", "simple" to "без диаграмм")) {
        val goal = "Сделай мне программу"
        check(ApplicationPlan.needsPurpose(goal))
        val order = "$goal Для учёта расходов на Android $detail без интернета"
        check(!ApplicationPlan.needsPurpose(order))
        val plan = ApplicationPlan.design(order)
        val item = requireNotNull(ExpenseProject.from(plan))
        check(item.chart == (name == "diagram"))
        val req = ExpenseApk.request(item, cert) { File("app/src/main/assets", it).readText() }
        fun run(args: Array<String>): Pair<Int, String> {
            val process = ProcessBuilder(listOf("bash") + args).redirectError(ProcessBuilder.Redirect.INHERIT).start()
            val out = process.inputStream.bufferedReader().use { it.readText() }
            return process.waitFor() to out
        }
        check(run(req.arguments.copyOf().apply { set(6, "0".repeat(64)) }) == (1 to "FORGE_ERR source\n"))
        check(run(req.arguments.copyOf().apply { set(7, "0".repeat(64)) }) == (1 to "FORGE_ERR signer\n"))
        val (exit, out) = run(req.arguments)
        val apk = ExpenseApk.parse(req, exit, out)
        cert = apk.certificate
        File(System.getenv("HOME"), "$name.apk").writeBytes(apk.bytes)
        println("$name APK " + apk.bytes.size + " bytes, reply " + out.length)
    }
}
