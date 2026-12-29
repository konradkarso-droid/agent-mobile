package com.uroboros.project

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

/** Проверяет регистрацию, но не поведение ОС на конкретном телефоне. */
class ProbeServiceTest {
    @Test fun androidMustIsolateTheSinglePrivateEntry() {
        val manifest = listOf("src/main", "app/src/main").map { File(it, "AndroidManifest.xml") }.first { it.isFile }
        val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(manifest)
        val services = document.getElementsByTagName("service")
        fun Element.attr(name: String) = getAttributeNS("http://schemas.android.com/apk/res/android", name)
        val probe = (0 until services.length).map { services.item(it) as Element }
            .single { it.attr("name") == ".project.ProbeService" }
        assertEquals("true", probe.attr("isolatedProcess"))
        assertEquals("false", probe.attr("exported"))
        assertTrue(probe.attr("process").startsWith(":"))
        assertEquals(0, probe.getElementsByTagName("intent-filter").length)
    }
}
