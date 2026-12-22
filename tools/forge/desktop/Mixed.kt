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
private fun allowed(e: KtExpression?, names: Set<String>, functions: Calls? = null): Boolean = when (e) {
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
    is KtCallExpression -> functions != null && functions.direct(e.calleeExpression?.text) &&
        functions.arguments(e, names)
    is KtDotQualifiedExpression -> functions != null && functions.member(e, names)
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
private val types = setOf("String", "Boolean", "Int")

private class Calls(
    val top: Set<String>,
    val methods: Map<String, Set<String>>,
    val owner: String?,
    val fields: Set<String> = emptySet(),
    val namedTarget: KtCallExpression? = null
) {
    val receivers = mutableMapOf<String, String>()

    fun direct(name: String?) = name in top || name in methods || name in methods[owner].orEmpty()

    fun member(e: KtDotQualifiedExpression, locals: Set<String>): Boolean {
        val target = when (val receiver = e.receiverExpression) {
            is KtThisExpression -> owner
            is KtNameReferenceExpression -> receivers[receiver.text]
            is KtCallExpression -> {
                if (!allowed(receiver, locals, this)) return false
                receiver.calleeExpression?.text
            }
            else -> null
        } ?: return false
        if (e.receiverExpression is KtThisExpression && e.selectorExpression is KtNameReferenceExpression)
            return e.selectorExpression?.text in fields
        val call = e.selectorExpression as? KtCallExpression ?: return false
        return call.calleeExpression?.text in methods[target].orEmpty() && arguments(call, locals)
    }

    fun arguments(call: KtCallExpression, locals: Set<String>): Boolean =
        call.calleeExpression is KtNameReferenceExpression && call.typeArguments.isEmpty() &&
            call.lambdaArguments.isEmpty() && call.valueArguments.all {
                (!it.isNamed() || call === namedTarget) && !it.isSpread && allowed(it.getArgumentExpression(), locals, this)
            }
}

// Именованная передача только для прямого вызова двух числовых параметров.
// Допуск относится к одному узлу PSI. Все аргументы всё равно проходят allowed.
private fun namedTarget(fn: KtNamedFunction, declarations: Map<String, KtNamedFunction>): KtCallExpression? {
    fun inputs(f: KtNamedFunction, count: Int): Set<String>? {
        if (f.typeReference?.text != "Int" || f.valueParameters.size != count ||
            f.valueParameters.any { it.typeReference?.text != "Int" || it.hasDefaultValue() }) return null
        return f.valueParameters.mapNotNull { it.name }.toSet().takeIf { it.size == count }
    }
    val body = fn.bodyExpression as? KtBinaryExpression ?: return null
    if (body.operationReference.text !in setOf("-", "+", "*")) return null
    val locals = inputs(fn, 3) ?: return null
    if ((body.right as? KtNameReferenceExpression)?.text !in locals) return null
    val call = body.left as? KtCallExpression ?: return null
    val name = call.calleeExpression?.text ?: return null
    if (name in locals || call.valueArguments.size != 2) return null
    val target = declarations[name] ?: return null
    val expected = inputs(target, 2) ?: return null
    if (call.valueArguments.map { it.getArgumentName()?.asName?.asString() ?: return null }.toSet() != expected ||
        call.valueArguments.any { (it.getArgumentExpression() as? KtNameReferenceExpression)?.text !in locals }) return null
    return call
}

private fun validParameter(p: KtParameter, allowArray: Boolean = false) =
    p.modifierList == null && !p.hasDefaultValue() &&
        (p.typeReference?.text in types || allowArray && p.typeReference?.text == "IntArray")

// Состояние живёт только внутри созданного на этом входе объекта.
// Запись разрешена в собственное поле Int, слагаемое — числовой параметр метода.
private fun validUpdate(e: KtBinaryExpression, f: KtNamedFunction, mutable: Set<String>): Boolean {
    if (e.operationReference.text !in setOf("+=", "-=")) return false
    val field = when (val lhs = e.left) {
        is KtNameReferenceExpression -> lhs.text
        is KtDotQualifiedExpression -> if (lhs.receiverExpression is KtThisExpression &&
            lhs.selectorExpression is KtNameReferenceExpression) lhs.selectorExpression?.text else null
        else -> null
    }
    val arg = (e.right as? KtNameReferenceExpression)?.text ?: return false
    return field in mutable && f.valueParameters.any { it.name == arg && it.typeReference?.text == "Int" }
}

// Обход только переданного массива. Без произвольных диапазонов и вложенных циклов.
private fun validLoop(loop: KtForExpression, arrays: Set<String>, locals: Set<String>, calls: Calls): Boolean {
    val sequence = (loop.loopRange as? KtNameReferenceExpression)?.text ?: return false
    val variable = loop.loopParameter?.name ?: return false
    if (sequence !in arrays || variable in locals || loop.loopParameter?.typeReference != null) return false
    val body = loop.body
    val action = if (body is KtBlockExpression) body.statements.singleOrNull() else body
    val member = action as? KtDotQualifiedExpression ?: return false
    val receiver = member.receiverExpression as? KtNameReferenceExpression ?: return false
    val call = member.selectorExpression as? KtCallExpression ?: return false
    val arg = call.valueArguments.singleOrNull()?.getArgumentExpression() as? KtNameReferenceExpression
    return arg?.text == variable && receiver.text in calls.receivers && calls.member(member, locals + variable)
}

private fun validFunction(f: KtNamedFunction, fields: Set<String>, calls: Calls,
                          mutable: Set<String> = emptySet()): Boolean {
    if (f.modifierList != null || f.typeParameters.isNotEmpty() || f.receiverTypeReference != null ||
        f.typeReference != null && f.typeReference?.text !in types ||
        f.valueParameters.any { !validParameter(it, calls.owner == null) }) return false
    val arrays = f.valueParameters.filter { it.typeReference?.text == "IntArray" }.mapNotNull { it.name }.toSet()
    val locals = f.valueParameters.mapNotNull { it.name }.toMutableSet()
    locals.removeAll(arrays)
    locals.addAll(fields)
    val block = f.bodyBlockExpression ?: return allowed(f.bodyExpression, locals, calls)
    val only = block.statements.singleOrNull()
    if (only is KtBinaryExpression && mutable.isNotEmpty()) return validUpdate(only, f, mutable)
    var loopSeen = false
    for (statement in block.statements.dropLast(1)) {
        if (statement is KtForExpression) {
            if (loopSeen || !validLoop(statement, arrays, locals, calls)) return false
            loopSeen = true
            continue
        }
        val v = statement as? KtProperty ?: return false
        if (v.isVar || v.modifierList != null || v.hasDelegate() || v.accessors.isNotEmpty() ||
            v.typeReference != null && v.typeReference?.text !in types ||
            !allowed(v.initializer, locals, calls)) return false
        val name = v.name ?: return false
        val constructor = (v.initializer as? KtCallExpression)?.calleeExpression?.text
        if (constructor != null && constructor in calls.methods) calls.receivers[name] = constructor
        locals.add(name)
    }
    val last = block.statements.lastOrNull() as? KtReturnExpression ?: return false
    return allowed(last.returnedExpression, locals, calls)
}

private fun admitProject(sources: List<File>): Boolean {
    val lifetime = Disposer.newDisposable()
    try {
        val env = KotlinCoreEnvironment.createForProduction(
            lifetime, CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES)
        val factory = KtPsiFactory(env.project, false)
        val declarations = sources.flatMap { source ->
            val file = factory.createFile(source.name, source.readText())
            if (!file.packageFqName.isRoot || file.importDirectives.isNotEmpty() ||
                file.annotationEntries.isNotEmpty() ||
                PsiTreeUtil.findChildOfType(file, PsiErrorElement::class.java) != null) return false
            file.declarations
        }
        val functions = declarations.filterIsInstance<KtNamedFunction>()
        val classes = declarations.filterIsInstance<KtClass>()
        if (functions.size + classes.size != declarations.size) return false
        val names = functions.mapNotNull { it.name }.toSet()
        val methods = mutableMapOf<String, Set<String>>()
        if (names.size != functions.size) return false
        for (cls in classes) {
            val name = cls.name ?: return false
            // Изменяемые поля только для накопления целых чисел. Блоки init и тела свойств не допускаются.
            if (name in methods || name in names || cls.modifierList != null || cls.isInterface() ||
                cls.superTypeListEntries.isNotEmpty() || cls.typeParameters.isNotEmpty() ||
                cls.primaryConstructor?.modifierList != null ||
                cls.primaryConstructorParameters.any { !it.hasValOrVar() || !validParameter(it) ||
                    it.isMutable && it.typeReference?.text != "Int" })
                return false
            val members = cls.declarations.map { (it as? KtNamedFunction)?.name ?: return false }.toSet()
            if (members.size != cls.declarations.size) return false
            methods[name] = members
        }
        val byName = functions.associateBy { requireNotNull(it.name) }
        for (f in functions) {
            val calls = Calls(names, methods, null, namedTarget = namedTarget(f, byName))
            if (!validFunction(f, emptySet(), calls)) return false
        }
        for (cls in classes) {
            val fields = cls.primaryConstructorParameters.mapNotNull { it.name }.toSet()
            val mutable = cls.primaryConstructorParameters.filter { it.isMutable }.mapNotNull { it.name }.toSet()
            for (method in cls.declarations.filterIsInstance<KtNamedFunction>()) {
                if (method.name in methods ||
                    !validFunction(method, fields, Calls(names, methods, cls.name, fields), mutable))
                    return false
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
        if (s.startsWith("a")) {
            val values = if (s.length == 1) emptyList() else s.substring(1).split(',')
            require(values.size <= 64)
            values.map { it.toInt() }.toIntArray()
        } else if (s.startsWith("i")) s.substring(1).toInt()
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
