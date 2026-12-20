package com.uroboros.project

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document

/** Временный доступ через системный выбор папки. Внешние провайдеры
 * могут скачать файл при открытии, поэтому допускаем только локальный. */
internal class ProjectFolder(private val app: Context, private val tree: Uri) {
    fun permitted() = tree.scheme == "content" && tree.authority == "com.android.externalstorage.documents" &&
        DocumentsContract.isTreeUri(tree) && app.checkUriPermission(tree, Process.myPid(), Process.myUid(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun list(guard: () -> Unit): List<LocalProject.Source> {
        guard()
        val root = DocumentsContract.getTreeDocumentId(tree)
        require(root.substringAfter(':', "").split('/').all { LocalProject.validPart(it) }) {
            "Выберите папку проекта внутри накопителя"
        }
        val files = mutableListOf<LocalProject.Source>()
        val pending = ArrayDeque<Pair<String, String>>()
        pending.add(root to "")
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        var entries = 0
        while (pending.isNotEmpty()) {
            val (dir, prefix) = pending.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir)
            guard()
            checkNotNull(app.contentResolver.query(children, columns, null, null, null)) {
                "Каталог недоступен"
            }.use { cursor ->
                while (true) {
                    guard()
                    if (!cursor.moveToNext()) break
                    require(++entries <= ENTRIES) { "Слишком много записей. Выберите вложенную папку" }
                    val name = cursor.getString(1)
                    val id = cursor.getString(0)
                    require(LocalProject.validPart(name) && id == "$dir/$name") { "Не удалось проверить путь" }
                    if (name.startsWith('.')) continue
                    val path = prefix + name
                    if (cursor.getString(2) == Document.MIME_TYPE_DIR) {
                        if (name in SKIP) continue
                        require(path.count { it == '/' } < DEPTH) { "Слишком глубокое дерево папок" }
                        pending.add(id to "$path/")
                    } else if (name.endsWith(".kt")) {
                        require(files.size < LocalProject.FILES) { "Больше 128 файлов Kotlin. Выберите подпапку" }
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        files.add(LocalProject.Source(path) {
                            guard()
                            checkNotNull(app.contentResolver.openInputStream(uri)) { "Файл недоступен" }
                        })
                    }
                }
            }
        }
        return files
    }

    private companion object {
        const val DEPTH = 12
        const val ENTRIES = 2048
        val SKIP = setOf("build", "out", "node_modules", "target")
    }
}
