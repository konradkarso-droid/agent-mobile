package com.uroboros.project

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class LocalProjectTest {
    private fun box(value: Int = 1, path: String = "src/Box.kt") = LocalProject.Source(path) {
        "object Box { fun value(): Int = $value }".byteInputStream()
    }
    private val caller = LocalProject.Source("src/Use.kt") {
        "object Use { fun call() = Box.value() }".byteInputStream()
    }
    private fun project(key: String, vararg files: LocalProject.Source) =
        LocalProject(key) { true }.apply { index { files.toList() } }

    @Test fun noAccessBeforeConsentOrAfterDisconnect() {
        var list = 0
        var opened = 0
        var allowed = false
        val p = LocalProject("id") { allowed }
        fun scan() = p.index {
            list++
            listOf(LocalProject.Source("Box.kt") { opened++; box().open() })
        }
        assertThrows(IllegalStateException::class.java) { scan() }
        assertEquals(0, list)
        allowed = true
        scan()
        val a = p.find("value").single()
        allowed = false
        assertThrows(IllegalStateException::class.java) { p.summary() }
        assertThrows(IllegalStateException::class.java) { p.describe(a) }
        p.revoke()
        allowed = true
        assertThrows(IllegalStateException::class.java) { p.find("value") }
        assertThrows(IllegalStateException::class.java) { scan() }
        assertEquals(1, list)
        assertEquals(1, opened)
    }

    @Test fun revokeDuringListingAvoidsOpen() {
        val p = LocalProject("id") { true }
        assertThrows(IllegalStateException::class.java) {
            p.index {
                p.revoke()
                listOf(LocalProject.Source("One.kt") { throw AssertionError() })
            }
        }
    }

    @Test fun revokeDuringReadClosesStreamAndDiscardsSnapshot() {
        val p = LocalProject("id") { true }
        var closed = false
        var reads = 0
        val first = LocalProject.Source("A.kt") {
            object : ByteArrayInputStream("fun start() = 1".toByteArray()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    reads++
                    p.revoke()
                    return super.read(b, off, len)
                }
                override fun close() { closed = true; super.close() }
            }
        }
        assertThrows(IllegalStateException::class.java) {
            p.index { listOf(first, LocalProject.Source("B.kt") { throw AssertionError() }) }
        }
        assertTrue(closed)
        assertEquals(1, reads)
        assertThrows(IllegalStateException::class.java) { p.summary() }
    }

    @Test fun samePathAndSymbolAreScopedToBothProjectAndRevision() {
        val a = project("a", box(), caller)
        val b = project("b", caller, box())
        val changed = project("a", box(2), caller)
        val ref = a.find("Box.value").single()
        assertTrue(a.describe(ref).contains("Use.call"))
        assertEquals(ref, project("a", caller, box()).find("value").single())
        assertEquals(ref.revision, b.find("value").single().revision)
        assertNotEquals(ref.project, b.find("value").single().project)
        assertNotEquals(ref.revision, changed.find("value").single().revision)
        assertThrows(IllegalArgumentException::class.java) { b.describe(ref) }
        assertThrows(IllegalArgumentException::class.java) { changed.describe(ref) }
    }

    @Test fun duplicateSymbolsKeepBothPaths() {
        val p = project("p", box(), box(2, "other/Box.kt"))
        val hits = p.find("value")
        assertEquals(listOf("other/Box.kt", "src/Box.kt"), hits.map { it.path })
        for (hit in hits) assertTrue(p.describe(hit).contains(hit.path))
    }

    @Test fun testSourceSetsAreSeparateFromProductionOutsideAppModule() {
        for (root in listOf("src/test", "library/src/test", "feature/src/androidTest")) {
            val test = LocalProject.Source("$root/kotlin/Use.kt", caller.open)
            val p = project(root, box(), test)
            val report = p.describe(p.find("value").single())
            assertTrue(report.lineSequence().single { it.startsWith("Из тестов") }.contains("Use.call"))
        }
        assertFalse(ProjectGraph.FileNode("lib/src/main/java/test/Test.kt", "", emptyList(),
            emptyList(), emptyList()).test)
    }

    @Test fun tooManySourcesAreRejectedBeforeOpeningAnyFile() {
        val p = LocalProject("p") { true }
        assertThrows(IllegalArgumentException::class.java) {
            p.index { List(LocalProject.FILES + 1) { LocalProject.Source("$it.kt") { throw AssertionError() } } }
        }
    }

    @Test fun invalidInputNeverPublishesPartialIndex() {
        for (bad in listOf(box(path = "../Box.kt"), box(path = "fake.kts"), box(),
            LocalProject.Source("Z.kt") { ByteArray(LocalProject.FILE_BYTES + 1).inputStream() },
            LocalProject.Source("Z.kt") { byteArrayOf(-1).inputStream() })) {
            val p = LocalProject("p") { true }
            assertThrows(Exception::class.java) { p.index { listOf(box(), bad) } }
            assertThrows(IllegalStateException::class.java) { p.find("value") }
        }
    }
}
