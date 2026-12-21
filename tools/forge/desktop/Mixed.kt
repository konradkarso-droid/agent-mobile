import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import org.jetbrains.kotlin.cli.common.ExitCode
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.KotlinCompilerVersion
import org.jetbrains.kotlin.psi.*
import java.io.File
import java.io.OutputStream
import java.io.PrintStream
import java.net.URLClassLoader
import java.util.Base64

// Этот обработчик работает только внутри уже изолированного процесса.
// У прежней одиночной проверки нет разрешения вызывать другие функции.
private fun allowed(e: KtExpression?, names: Set<String>, functions: Set<String>? = null): Boolean = when (e) {
    is KtNameReferenceExpression -> e.text in names
    is KtConstantExpression -> e.text in setOf("true", "false") || (functions != null && e.text.toIntOrNull() != null)
    is KtStringTemplateExpression -> e.entries.all {
        it is KtLiteralStringTemplateEntry || it is KtEscapeStringTemplateEntry ||
            it is KtStringTemplateEntryWithExpression && it.expression is KtNameReferenceExpression &&
            it.expression?.text in names
    }
    is KtIfExpression -> allowed(e.condition, names, functions) && allowed(e.then, names, functions) && allowed(e.`else`, names, functions)
    is KtParenthesizedExpression -> allowed(e.expression, names, functions)
    is KtPrefixExpression -> (e.operationReference.text == "!" ||
        functions != null && e.operationReference.text == "-") && allowed(e.baseExpression, names, functions)
    is KtCallExpression -> functions != null && e.calleeExpression is KtNameReferenceExpression &&
        e.calleeExpression?.text in functions && e.typeArguments.isEmpty() && e.lambdaArguments.isEmpty() &&
        e.valueArguments.all { !it.isNamed() && !it.isSpread && allowed(it.getArgumentExpression(), names, functions) }
    is KtBinaryExpression -> (e.operationReference.text in setOf("==", "!=") ||
        functions != null && e.operationReference.text in setOf("+", "-", "*", "/", "%", "<", ">", "<=", ">=", "&&", "||")) &&
        allowed(e.left, names, functions) && allowed(e.right, names, functions)
    else -> false
}

private fun admit(source: String, name: String): Boolean {
    val lifetime = Disposer.newDisposable()
    try {
        val env = KotlinCoreEnvironment.createForProduction(
            lifetime, CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES)
        val file = KtPsiFactory(env.project, false).createFile("Part.kt", source)
        val f = file.declarations.singleOrNull() as? KtNamedFunction ?: return false
        val params = f.valueParameters
        val types = setOf("String", "Boolean")
        return file.packageFqName.isRoot && file.importDirectives.isEmpty() && file.annotationEntries.isEmpty() &&
            PsiTreeUtil.findChildOfType(file, PsiErrorElement::class.java) == null &&
            f.name == name && f.modifierList == null && f.typeParameters.isEmpty() &&
            f.receiverTypeReference == null && f.typeReference?.text in types && !f.hasBlockBody() &&
            params.all { it.modifierList == null && !it.hasDefaultValue() && it.typeReference?.text in types } &&
            allowed(f.bodyExpression, params.mapNotNull { it.name }.toSet())
    } finally {
        Disposer.dispose(lifetime)
    }
}

// Для проекта сначала собираем имена во всех файлах. Тела проверяем до компиляции.
private fun admitProject(sources: List<File>): Boolean {
    val lifetime = Disposer.newDisposable()
    try {
        val env = KotlinCoreEnvironment.createForProduction(
            lifetime, CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES)
        val factory = KtPsiFactory(env.project, false)
        val functions = sources.flatMap { source ->
            val file = factory.createFile(source.name, source.readText())
            if (!file.packageFqName.isRoot || file.importDirectives.isNotEmpty() ||
                file.annotationEntries.isNotEmpty() ||
                PsiTreeUtil.findChildOfType(file, PsiErrorElement::class.java) != null) return false
            file.declarations.map { it as? KtNamedFunction ?: return false }
        }
        val names = functions.mapNotNull { it.name }.toSet()
        val types = setOf("String", "Boolean", "Int")
        if (names.size != functions.size) return false
        for (f in functions) {
            if (f.modifierList != null || f.typeParameters.isNotEmpty() || f.receiverTypeReference != null ||
                f.typeReference != null && f.typeReference?.text !in types ||
                f.valueParameters.any { it.modifierList != null || it.hasDefaultValue() ||
                    it.typeReference?.text !in types }) return false
            val locals = f.valueParameters.mapNotNull { it.name }.toMutableSet()
            val block = f.bodyBlockExpression
            if (block == null) {
                if (!allowed(f.bodyExpression, locals, names)) return false
            } else {
                for (statement in block.statements.dropLast(1)) {
                    val v = statement as? KtProperty ?: return false
                    if (v.isVar || v.modifierList != null || v.hasDelegate() || v.accessors.isNotEmpty() ||
                        v.typeReference != null && v.typeReference?.text !in types ||
                        !allowed(v.initializer, locals, names)) return false
                    locals.add(v.name ?: return false)
                }
                val last = block.statements.lastOrNull() as? KtReturnExpression ?: return false
                if (!allowed(last.returnedExpression, locals, names)) return false
            }
        }
        return true
    } finally {
        Disposer.dispose(lifetime)
    }
}

private fun decode(s: String): Any = when (s) {
    "t" -> true
    "f" -> false
    else -> {
        if (s.startsWith("i")) s.substring(1).toInt()
        else {
            require(s.startsWith("s"))
            Base64.getDecoder().decode(s.substring(1)).decodeToString(throwOnInvalidSequence = true)
        }
    }
}

private fun encode(x: Any?): String = when (x) {
    is Int -> "i$x"
    is Boolean -> if (x) "t" else "f"
    is String -> {
        require(x.length <= 2048)
        "s" + Base64.getEncoder().encodeToString(x.encodeToByteArray(throwOnInvalidSequence = true))
    }
    else -> error("Неизвестный тип")
}

// Числовой статус вместо текста исключения, в котором может оказаться закрытый вход.
fun runChecks(): Int {
    check(KotlinCompilerVersion.VERSION == "1.9.22")
    val rows = File("/tmp/args").readLines()
    val name = rows.first()
    val project = name == "<project>"
    val sources = if (project) List(rows[1].toInt()) { File("/tmp/Part$it.kt") }
        else listOf(File("/tmp/Part.kt"))
    if (project) {
        if (!admitProject(sources)) return 2
    } else if (!admit(sources.single().readText(), name)) return 2
    val output = File("/tmp/classes")
    val code = PrintStream(OutputStream.nullOutputStream()).use {
        K2JVMCompiler().exec(it, "-no-stdlib", "-no-reflect", "-classpath",
            "/model/kotlin/lib/kotlin-stdlib.jar", "-d", output.path, *sources.map { it.path }.toTypedArray())
    }
    if (code != ExitCode.OK) return 3
    URLClassLoader(arrayOf(output.toURI().toURL()), K2JVMCompiler::class.java.classLoader).use { loader ->
        val methods = sources.flatMap {
            val cls = it.nameWithoutExtension + "Kt"
            if (File(output, "$cls.class").exists()) loader.loadClass(cls).declaredMethods.toList()
            else emptyList()
        }
        File("/tmp/result").bufferedWriter().use { out ->
            for (row in rows.drop(if (project) 2 else 1)) {
                val parts = if (row.isEmpty()) emptyList() else row.split('\t')
                val target = if (project) parts.first() else name
                val method = methods.single { it.name == target }
                val args = (if (project) parts.drop(1) else parts).map(::decode).toTypedArray()
                out.appendLine(encode(method.invoke(null, *args)))
            }
        }
    }
    return 0
}
