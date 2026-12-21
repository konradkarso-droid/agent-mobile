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
// Разрешаем конечные выражения без вызовов функций и доступа к объектам.
private fun allowed(e: KtExpression?, names: Set<String>): Boolean = when (e) {
    is KtNameReferenceExpression -> e.text in names
    is KtConstantExpression -> e.text in setOf("true", "false")
    is KtStringTemplateExpression -> e.entries.all {
        it is KtLiteralStringTemplateEntry || it is KtEscapeStringTemplateEntry ||
            it is KtStringTemplateEntryWithExpression && it.expression is KtNameReferenceExpression &&
            it.expression?.text in names
    }
    is KtIfExpression -> allowed(e.condition, names) && allowed(e.then, names) && allowed(e.`else`, names)
    is KtParenthesizedExpression -> allowed(e.expression, names)
    is KtPrefixExpression -> e.operationReference.text == "!" && allowed(e.baseExpression, names)
    is KtBinaryExpression -> e.operationReference.text in setOf("==", "!=") &&
        allowed(e.left, names) && allowed(e.right, names)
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

private fun decode(s: String): Any = when (s) {
    "t" -> true
    "f" -> false
    else -> {
        require(s.startsWith("s"))
        Base64.getDecoder().decode(s.substring(1)).decodeToString(throwOnInvalidSequence = true)
    }
}

private fun encode(x: Any?): String = when (x) {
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
    val source = File("/tmp/Part.kt")
    if (!admit(source.readText(), name)) return 2
    val output = File("/tmp/classes")
    val code = PrintStream(OutputStream.nullOutputStream()).use {
        K2JVMCompiler().exec(it, "-no-stdlib", "-no-reflect", "-classpath",
            "/model/kotlin/lib/kotlin-stdlib.jar", "-d", output.path, source.path)
    }
    if (code != ExitCode.OK) return 3
    URLClassLoader(arrayOf(output.toURI().toURL()), K2JVMCompiler::class.java.classLoader).use { loader ->
        val method = loader.loadClass("PartKt").declaredMethods.single { it.name == name }
        File("/tmp/result").bufferedWriter().use { out ->
            for (row in rows.drop(1)) {
                val args = if (row.isEmpty()) emptyArray() else row.split('\t').map(::decode).toTypedArray()
                out.appendLine(encode(method.invoke(null, *args)))
            }
        }
    }
    return 0
}
