package com.uroboros.will.forge

import java.io.File
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class ExpenseApkTest {
    private val source = "a".repeat(64)
    private val cert = "b".repeat(64)
    private val request = ExpenseApk.Request(emptyArray(), source, cert)
    private val bytes = byteArrayOf(80, 75, 3, 4, 17)
    private fun reply(data: ByteArray = bytes) = "FORGE_APK1 $source $cert " +
        ExpenseApk.digest(data) + " " + Base64.getEncoder().encodeToString(data)

    @Test fun eitherVariantUsesOnlyLocalAssetsAndSeparateArguments() {
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
        for (chart in listOf(false, true)) {
            val text = "Сделай мне приложение для учёта расходов на Android " +
                if (chart) "с диаграммой" else "без диаграмм"
            val project = requireNotNull(ExpenseProject.from(ApplicationPlan.design(text)))
            val req = ExpenseApk.request(project, null) { File(assets, it).readText() }
            val args = req.arguments
            assertEquals(if (chart) "diagram" else "simple", args.last())
            assertEquals("first", args[7])
            assertEquals(req.digest, args[6])
            assertEquals(req.digest, ExpenseApk.digest(Base64.getDecoder().decode(args[5])))
            assertFalse(args.any { text in it })
            assertEquals(File(assets, "forge-apk/expenses.sh").readText(), args[3])
        }
    }

    @Test fun firstUseAndSameCertificate() {
        for (pin in listOf(null, cert)) {
            val apk = ExpenseApk.parse(request.copy(pinned = pin), 0, reply() + "\n")
            assertEquals(cert, apk.certificate)
            assertArrayEquals(bytes, apk.bytes)
        }
    }

    @Test fun rejectOtherJobWrongKeyBrokenDataAndOversize() {
        for (bad in listOf(reply().replace(source, cert), reply().replace(cert, source),
            reply().replace(ExpenseApk.digest(bytes), source), reply().dropLast(2),
            reply() + "!", reply(byteArrayOf(1,2,3,4)), reply(bytes + ByteArray(65532)),
            reply() + " ".repeat(91000), "FORGE_APK1")) {
            assertThrows(IllegalStateException::class.java) { ExpenseApk.parse(request, 0, bad) }
        }
    }

    @Test fun unreadableCertificateIsNotReportedAsAChangedKey() {
        fun message(code: String): String {
            val error = assertThrows(IllegalStateException::class.java) {
                ExpenseApk.parse(request, 1, "FORGE_ERR $code\n")
            }
            return requireNotNull(error.message)
        }
        assertTrue(message("stored").contains("сохранённый отпечаток"))
        assertTrue(message("signer").contains("запомненного агентом"))
        assertTrue(message("certificate").contains("apksigner"))
        assertTrue(message("signature").contains("подписанного APK"))
        assertFalse(message("certificate").contains("прежний ключ"))
    }

    @Test fun failedBuildNeverPublishesOrEchoesOutput() {
        for (message in listOf(reply(), "FORGE_ERR key", "FORGE_ERR signer", "FORGE_ERR private-data")) {
            val err = assertThrows(IllegalStateException::class.java) { ExpenseApk.parse(request, 1, message) }
            assertFalse(err.message.orEmpty().contains(message))
        }
    }
}
