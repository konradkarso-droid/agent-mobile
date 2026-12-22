import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.TokenType
import com.intellij.psi.util.PsiTreeUtil
import com.uroboros.util.LexemeSpectrum
import com.uroboros.util.FragmentContracts
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.config.KotlinCompilerVersion
import org.jetbrains.kotlin.lexer.KotlinLexer
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.*
import java.io.File
import java.util.Base64
import java.security.MessageDigest
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files

/** Desktop only: работа с установленным Kotlin compiler, не с APK.
 * PSI даёт синтаксические границы, не резолвит типы и не исполняет исходник. */
private data class Lexeme(val type: String, val offset: Int)
private data class UnitOfCode(val kind: String, val name: String, val start: Int, val end: Int, val tokens: List<Lexeme>)
private data class Symbol(val kind: String, val name: String, val start: Int, val end: Int)
private data class Statement(val owner: String, val kind: String, val start: Int, val end: Int)
private data class Parsed(val units: List<UnitOfCode>, val symbols: List<Symbol>, val statements: List<Statement>, val contracts: List<FragmentContracts.Contract>, val errors: Int)

private class KotlinAnalysis(private val factory: KtPsiFactory) {
    fun parse(name: String, source: String): Pair<KtFile, Int> {
        val file = factory.createFile(name, source)
        return file to PsiTreeUtil.findChildrenOfType(file, PsiErrorElement::class.java).size
    }

    fun read(name: String, source: String, path: String = name, sha: String = hash(source.toByteArray())): Parsed {
        val (file, errors) = parse(name, source)
        if (errors != 0) return Parsed(emptyList(), emptyList(), emptyList(), emptyList(), errors)
        val units = file.declarations.mapNotNull { declaration ->
            val start = declaration.textRange.startOffset
            val end = declaration.textRange.endOffset
            val lexer = KotlinLexer()
            lexer.start(source, start, end)
            val tokens = buildList {
                while (lexer.tokenType != null) {
                    val type = lexer.tokenType!!
                    if (type != TokenType.WHITE_SPACE && !KtTokens.COMMENTS.contains(type))
                        add(Lexeme(type.toString(), lexer.tokenStart))
                    lexer.advance()
                }
            }
            tokens.takeIf { it.isNotEmpty() }?.let {
                UnitOfCode(declaration.javaClass.simpleName, (declaration as? KtNamedDeclaration)?.name.orEmpty(),
                    start, end, it)
            }
        }
        val symbols = PsiTreeUtil.findChildrenOfType(file, KtNamedDeclaration::class.java).mapNotNull { declaration ->
            if (declaration !is KtNamedFunction && declaration !is KtClassOrObject &&
                declaration !is KtProperty && declaration !is KtTypeAlias) return@mapNotNull null
            val n = declaration.name ?: return@mapNotNull null
            Symbol(declaration.javaClass.simpleName, n, declaration.textRange.startOffset, declaration.textRange.endOffset)
        }
        // Вложенные предложения индексируются отдельно (не второй раз в обучении):
        // прямые операторы каждого PSI-блока, с областью именованного объявления.
        val statements = PsiTreeUtil.findChildrenOfType(file, KtBlockExpression::class.java).flatMap { block ->
            val owner = PsiTreeUtil.getParentOfType(block, KtNamedDeclaration::class.java)?.name.orEmpty()
            block.statements.map { Statement(owner, it.javaClass.simpleName, it.textRange.startOffset, it.textRange.endOffset) }
        }
        val contracts = PsiTreeUtil.findChildrenOfType(file, KtNamedFunction::class.java).mapNotNull { function ->
            val n = function.name ?: return@mapNotNull null
            val owner = generateSequence(function.parent) { it.parent }.filterIsInstance<KtNamedDeclaration>()
                .mapNotNull { it.name }.toList().asReversed().joinToString(".")
            val calls = PsiTreeUtil.findChildrenOfType(function, KtCallExpression::class.java)
                .mapNotNull { (it.calleeExpression as? KtNameReferenceExpression)?.getReferencedName() }
                .distinct().sorted()
            val marks = buildSet {
                if (function.parent is KtFile) add(FragmentContracts.Mark.TOP_LEVEL)
                if (function.hasModifier(KtTokens.PRIVATE_KEYWORD)) add(FragmentContracts.Mark.PRIVATE)
                if (function.typeParameters.isNotEmpty()) add(FragmentContracts.Mark.GENERIC)
                if (!function.hasBody()) add(FragmentContracts.Mark.NO_BODY)
                if (function.hasModifier(KtTokens.SUSPEND_KEYWORD)) add(FragmentContracts.Mark.SUSPEND)
                if (PsiTreeUtil.findChildOfType(function, KtReturnExpression::class.java) != null) add(FragmentContracts.Mark.RETURN)
                if (PsiTreeUtil.findChildOfType(function, KtThrowExpression::class.java) != null) add(FragmentContracts.Mark.THROW)
                if (PsiTreeUtil.findChildrenOfType(function, KtBinaryExpression::class.java)
                        .any { KtTokens.ALL_ASSIGNMENTS.contains(it.operationToken) }) add(FragmentContracts.Mark.ASSIGNMENT)
                if (calls.any { it in setOf("require", "requireNotNull", "check", "checkNotNull") })
                    add(FragmentContracts.Mark.GUARD_LIKE)
            }
            FragmentContracts.Contract(path, sha, function.textRange.startOffset, function.textRange.endOffset,
                owner, n, function.receiverTypeReference?.text, function.typeReference?.text, marks,
                function.valueParameters.map { p ->
                    FragmentContracts.Parameter(p.name ?: "<destructured>", p.typeReference?.text,
                        p.isVarArg, p.hasDefaultValue())
                }, calls)
        }
        return Parsed(units, symbols, statements, contracts, 0)
    }
}

private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it.toInt() and 0xff) }

// TSV fields never contain embedded line/column separators; raw string and comment
// contents are not passed here. Declaration names may legally use backticks.
private fun field(value: Any?) = value.toString().replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")
private fun row(vararg fields: Any?) = fields.joinToString("\t") { field(it) }
private class Lines(text: String) {
    private val starts = buildList {
        add(0)
        text.forEachIndexed { index, c -> if (c == '\n') add(index + 1) }
    }
    fun at(offset: Int): Int {
        val found = starts.binarySearch(offset)
        return if (found >= 0) found + 1 else -found - 1
    }
}
private fun utf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    .decode(ByteBuffer.wrap(bytes)).toString()

private fun selfTest(analysis: KotlinAnalysis) {
    val parsed = analysis.read("Probe.kt", """
        /* fun falseName() {} /* nested */ */
        class Probe {
            fun answer(): Int {
                val text = "fun alsoFalse() {}"
                return 6 * 7
            }
        }
        fun second() = 42
    """.trimIndent())
    check(parsed.errors == 0 && parsed.units.size == 2)
    check(parsed.symbols.any { it.name == "answer" && it.kind == "KtNamedFunction" })
    check(parsed.symbols.none { it.name == "falseName" || it.name == "alsoFalse" })
    check(parsed.statements.any { it.owner == "answer" && it.kind == "KtReturnExpression" })
    val tokens = parsed.units.flatMap { it.tokens.map(Lexeme::type) }
    check(tokens.count { it == "fun" } == 2)
    val mul = tokens.indexOf("MUL")
    check(mul >= 0 && tokens[mul + 1] == "INTEGER_LITERAL")
    val signatures = analysis.read("Signatures.kt", """
        fun parse(source: String): Int { require(source.isNotEmpty()); return source.length }
        fun format(number: Int): Long = number.toLong()
        fun inferred() = 3
        private fun hidden(): Long = 1L
        fun <T> generic(value: T): T = value
        suspend fun waiting(): Long = 1L
        fun String.extension(n: Int = 0): Boolean = n == 0
    """.trimIndent())
    check(signatures.errors == 0)
    val parse = signatures.contracts.single { it.name == "parse" }
    check(parse.parameters.single().type == "String" && parse.output == "Int")
    check("require" in parse.calls && FragmentContracts.Mark.GUARD_LIKE in parse.marks)
    check(signatures.contracts.single { it.name == "inferred" }.output == null)
    val ext = signatures.contracts.single { it.name == "extension" }
    check(ext.receiver == "String" && ext.parameters.single().default)
    val index = FragmentContracts.Index.read(sequenceOf(FragmentContracts.header(KotlinCompilerVersion.VERSION)) +
        signatures.contracts.asSequence().flatMap { FragmentContracts.encode(it).asSequence() } +
        sequenceOf(FragmentContracts.footer(signatures.contracts.size)))
    val plan = index.plan("Long", setOf("String"), 3, 10)
    check(plan.status == FragmentContracts.PlanStatus.CANDIDATE && plan.steps.map { it.name } == listOf("parse", "format"))
    val broken = analysis.read("Broken.kt", "fun broken( {")
    check(broken.errors > 0 && broken.units.isEmpty())
    println("Штатный KotlinLexer/PSI: лексемы, границы, ошибка, паспорта и план от результата — OK")
}

// Для сверки берём только явные типы обычных функций верхнего уровня.
// Написание типа не доказывает разрешение имени или фактический тип результата.
private fun signature(fn: KtNamedFunction): String {
    if (fn.parent !is KtFile || !fn.hasBody() || fn.receiverTypeReference != null ||
        fn.typeParameters.isNotEmpty() || fn.contextReceivers.isNotEmpty() ||
        fn.modifierList?.text !in listOf(null, "public") ||
        fn.valueParameters.any { it.isVarArg || it.hasDefaultValue() || it.modifierList != null }) return "-"
    val types = fn.valueParameters.map { it.typeReference } + fn.typeReference
    return types.map {
        when (it?.text) {
            "String", "kotlin.String" -> "text"
            "Boolean", "kotlin.Boolean" -> "boolean"
            else -> return "-"
        }
    }.joinToString(",")
}

// Передаём только операцию, позиции параметров и признак пустой строки.
// Разрешение имён и исполнение не нужны. Неизвестная форма не даёт подсказки.
private fun unwrapped(node: KtExpression?): KtExpression? {
    var current = node
    while (current is KtParenthesizedExpression) current = current.expression
    return current
}

private fun comparisonShape(fn: KtNamedFunction, predicate: Boolean): String {
    val file = fn.parent as? KtFile ?: return "-"
    if (file.declarations.size != 1 || !file.packageFqName.isRoot ||
        file.importDirectives.isNotEmpty() || file.annotationEntries.isNotEmpty() ||
        fn.modifierList != null || fn.hasBlockBody()) return "-"
    val names = fn.valueParameters.map { it.name ?: return "-" }
    if (names.size != 2 || names[0] == names[1]) return "-"
    fun index(e: KtExpression?) =
        names.indexOf((unwrapped(e) as? KtNameReferenceExpression)?.getReferencedName() ?: "")
    fun empty(e: KtExpression?) = (unwrapped(e) as? KtStringTemplateExpression)?.entries?.isEmpty() == true
    val body = unwrapped(fn.bodyExpression)
    val choice = body as? KtIfExpression
    val condition = if (predicate) body else unwrapped(choice?.condition)
    val inverted = condition is KtPrefixExpression && condition.operationReference.text == "!"
    val test = (if (inverted) unwrapped((condition as KtPrefixExpression).baseExpression)
                else condition) as? KtBinaryExpression ?: return "-"
    val equality = when (test.operationToken) {
        KtTokens.EQEQ -> true
        KtTokens.EXCLEQ -> false
        else -> return "-"
    }
    val op = if (equality != inverted) "eq" else "ne"
    val arg = when {
        empty(test.left) -> index(test.right)
        empty(test.right) -> index(test.left)
        else -> {
            val a = index(test.left)
            val b = index(test.right)
            return if (predicate && a >= 0 && b >= 0 && a != b) "$op:0:1" else "-"
        }
    }
    if (arg < 0) return "-"
    if (predicate) return "$op:$arg:empty"
    if (choice == null) return "-"
    val yes = index(choice.then)
    val no = index(choice.`else`)
    if (yes < 0 || no < 0) return "-"
    return "$op:$arg:$yes:$no"
}

// Один процесс на снимок. Кузница передаёт содержимое выбранных файлов
// без путей. Имена в Base64 не могут добавить строку отчёта.
// Координаты в теле выбранной функции. Объявления вложенных функций
// и тела лямбд не считаем безусловной частью пути внешней функции.
// Для F33 различаем методы по владельцу. Вывод типа ограничен прямым созданием объекта.
// По произвольному выражению или параметру выбирать класс лишь по имени метода нельзя.
private fun KtExpression?.calledName() =
    ((this as? KtCallExpression)?.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()

// Передаём имена только для связи вызова с объявлением из другого файла.
// В итоговом отчёте остаются номера входов. Имена не меняют формат строки.
private fun pairLabels(names: List<String>): String? {
    if (names.size != 2 || names.distinct().size != 2 || names.any { it.length !in 1..96 }) return null
    return names.joinToString(":") { Base64.getEncoder().encodeToString(it.toByteArray()) }
}

// Порядок параметров принадлежит объявлению и не меняет координаты
// оператора, по которым Зеркало находит тот же участок исходника.
private fun parameterLabels(fn: KtNamedFunction): String {
    if (fn.parent !is KtFile || fn.receiverTypeReference != null || fn.valueParameters.size != 2 ||
        fn.typeReference?.text != "Int" || fn.valueParameters.any {
            it.typeReference?.text != "Int" || it.isVarArg || it.hasDefaultValue()
        }) return ""
    return pairLabels(fn.valueParameters.map { it.name ?: return "" })?.let { "\tparams:$it" } ?: ""
}

// Уточнение для F33 только в подробном разборе. Три позиции относятся к
// двум аргументам прямого вызова и правому операнду вычитания. Сохраняем
// повторы, иначе изменение одного входа можно принять за независимый шаг.
private fun argumentRoles(fn: KtNamedFunction, body: KtBinaryExpression): String {
    if (fn.parent !is KtFile || fn.receiverTypeReference != null ||
        fn.typeReference?.text != "Int" ||
        fn.valueParameters.any { it.typeReference?.text != "Int" || it.isVarArg || it.hasDefaultValue() }) return ""
    val names = fn.valueParameters.map { it.name ?: return "" }
    if (body.operationToken != KtTokens.MINUS || names.size != 3 || names.distinct().size != 3) return ""
    val call = if (!fn.hasBlockBody()) {
        if (unwrapped(fn.bodyExpression) !== body) return ""
        unwrapped(body.left) as? KtCallExpression ?: return ""
    } else {
        // Идём от возвращаемого значения к единственному источнику.
        // Перезапись, затенение входа и промежуточный расчёт меняют смысл.
        val statements = fn.bodyBlockExpression?.statements ?: return ""
        if (statements.size != 2) return ""
        val local = statements.first() as? KtProperty ?: return ""
        val result = statements.last() as? KtReturnExpression ?: return ""
        val ref = unwrapped(body.left) as? KtNameReferenceExpression ?: return ""
        if (unwrapped(result.returnedExpression) !== body || local.isVar ||
            local.hasDelegate() || local.modifierList != null || local.accessors.isNotEmpty() ||
            local.typeReference?.text?.let { it != "Int" } == true || local.name in names ||
            local.name != ref.getReferencedName()) return ""
        unwrapped(local.initializer) as? KtCallExpression ?: return ""
    }
    val args = call.valueArguments
    if (call.calledName() == null || call.calledName() in names || args.size != 2 || call.lambdaArguments.isNotEmpty() ||
        args.any { it.getSpreadElement() != null }) return ""
    // Читаем снаружи внутрь. Правый операнд бывает цепочкой из двух
    // вызовов или вызовом с последующей операцией над целой константой.
    var operand = unwrapped(body.right)
    var suffix = ""
    if (operand is KtBinaryExpression) {
        val op = operand.operationReference.text
        val number = (unwrapped(operand.right) as? KtConstantExpression)?.text ?: return ""
        if (op !in setOf("+", "-", "*") || !number.matches(Regex("0|[1-9][0-9]{0,8}"))) return ""
        suffix = ":tail:$op:$number"
        operand = unwrapped(operand.left) as? KtCallExpression ?: return ""
    }
    val limit = if (suffix.isEmpty()) 2 else 1
    repeat(limit) {
        val via = operand as? KtCallExpression ?: return@repeat
        val arg = via.valueArguments.singleOrNull() ?: return ""
        val name = via.calledName() ?: return ""
        if (via.lambdaArguments.isNotEmpty() || arg.isNamed() || arg.getSpreadElement() != null ||
            name in names) return ""
        suffix += ":via:" + Base64.getEncoder().encodeToString(name.toByteArray())
        operand = unwrapped(arg.getArgumentExpression())
    }
    val positions = (args.map { it.getArgumentExpression() } + operand).map {
        val ref = unwrapped(it) as? KtNameReferenceExpression ?: return ""
        names.indexOf(ref.getReferencedName()).takeIf { i -> i >= 0 } ?: return ""
    }
    val order = positions.joinToString("")
    if (args.none { it.isNamed() }) return ":args:$order$suffix"
    val labels = pairLabels(args.map { it.getArgumentName()?.asName?.asString() ?: return "" }) ?: return ""
    return ":named:$order:$labels$suffix"
}

private fun locations(fn: KtNamedFunction, lines: Lines, detail: Boolean, repairText: String?,
                      graph: Boolean, owner: KtClassOrObject?, fileNames: Set<String>?,
                      nested: MutableList<String>? = null): String {
    val result = mutableListOf<String>()
    val body = fn.bodyExpression ?: return ""
    val bindings = mutableMapOf<String, String>()
    if (graph && body is KtBlockExpression) {
        for (local in body.statements.filterIsInstance<KtProperty>()) {
            val name = local.name ?: continue
            if (!local.isVar) local.initializer.calledName()?.let { bindings[name] = it }
        }
    }
    // Объект из другого файла ищется только при навигации. Параметр или
    // местное имя могут заслонить объект. В таком случае перехода по имени нет.
    val shadowed = if (fileNames != null) buildSet {
        fn.valueParameters.mapNotNullTo(this) { it.name }
        owner?.declarations?.filterIsInstance<KtProperty>()?.mapNotNullTo(this) { it.name }
        (owner as? KtClass)?.primaryConstructorParameters?.mapNotNullTo(this) { it.name }
        PsiTreeUtil.findChildrenOfType(body, KtParameter::class.java).mapNotNullTo(this) { it.name }
        PsiTreeUtil.findChildrenOfType(body, KtProperty::class.java).mapNotNullTo(this) { it.name }
    } else emptySet()
    val methods = owner?.declarations?.filterIsInstance<KtNamedFunction>()?.map { it.name }.orEmpty()
    body.accept(object : KtTreeVisitorVoid() {
        // Обход с увеличением повторяет прямые связи. У лямбд собственный
        // предел и номера мест, чтобы ни одна из прежних координат не сдвинулась.
        private val scopes = mutableListOf<Set<String>>()

        override fun visitElement(element: com.intellij.psi.PsiElement) {
            if (element is KtNamedFunction || element is KtClassOrObject) return
            if (result.size > 64 && (nested == null || nested.size > 64)) return
            if (element is KtLambdaExpression) {
                if (nested == null || nested.size > 64) return
                val names = element.valueParameters.mapNotNull { it.name }.toMutableSet()
                if (!element.functionLiteral.hasParameterSpecification()) names.add("it")
                element.bodyExpression?.statements?.filterIsInstance<KtProperty>()?.mapNotNullTo(names) { it.name }
                scopes.add(names)
                super.visitElement(element)
                scopes.removeAt(scopes.lastIndex)
                return
            }
            // В правку идут узлы PSI. Тот же текст в строке или комментарии не подходит.
            if (repairText != null) {
                val op: KtExpression? = when (element) {
                    is KtBinaryExpression -> element.operationReference.takeIf {
                        it.text in setOf("+=", "-=", "+", "-", "*", "/", "%", ">", "<", ">=", "<=", "==", "!=", "&&", "||")
                    }
                    is KtConstantExpression -> element.takeIf { it.text == "true" || it.text == "false" }
                    else -> null
                }
                if (op != null) {
                    val offset = op.textOffset
                    val start = repairText.lastIndexOf('\n', offset - 1) + 1
                    val roles = if (element is KtBinaryExpression && op.text == "-") argumentRoles(fn, element) else ""
                    result.add("${lines.at(offset)}:edit:${repairText.codePointCount(start, offset)}:${op.text}$roles")
                }
            }
            val tag = when (element) {
                is KtCallExpression -> {
                    val name = element.calledName()
                    val parent = (element.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == element }
                    val receiver = parent?.receiverExpression
                    var qualified = false
                    val target = when {
                        name == null -> null
                        !graph -> name
                        parent == null && scopes.any { name in it } -> null
                        scopes.isNotEmpty() && receiver is KtThisExpression -> null
                        parent == null -> if (owner != null && name in methods) "${owner.name}.$name" else name
                        parent !is KtDotQualifiedExpression -> null
                        receiver is KtThisExpression -> owner?.name?.let { "$it.$name" }
                        receiver is KtNameReferenceExpression -> {
                            val ref = receiver.getReferencedName()
                            val bound = bindings[receiver.text]
                            when {
                                scopes.any { ref in it } -> null
                                bound != null -> "$bound.$name"
                                fileNames != null && ref !in shadowed && ref !in fileNames -> {
                                    qualified = true
                                    "$ref.$name"
                                }
                                else -> null
                            }
                        }
                        else -> receiver.calledName()?.let { "$it.$name" }
                    }
                    if (target == null || target.length > 96) "dynamic"
                    else {
                        val kind = when {
                            qualified || (owner is KtObjectDeclaration && (receiver is KtThisExpression ||
                                parent == null && name in methods)) -> "qualified"
                            parent != null && !graph -> "member"
                            else -> "call"
                        }
                        "$kind:" + Base64.getEncoder().encodeToString(target.toByteArray())
                    }
                }
                is KtIfExpression, is KtWhenExpression -> "branch"
                is KtThrowExpression -> "raise"
                is KtReturnExpression -> "return"
                is KtLoopExpression -> "loop"
                else -> null
            }
            if (tag != null && (detail || ':' in tag || tag == "dynamic")) {
                val site = "${lines.at(element.textOffset)}:$tag"
                if (scopes.isEmpty()) {
                    if (result.size <= 64) result.add(site)
                } else if (nested != null && nested.size <= 64) {
                    nested.add("${scopes.size}:$site")
                }
            }
            super.visitElement(element)
        }
    })
    return result.joinToString(";")
}

private fun inventory(analysis: KotlinAnalysis, choices: Boolean, trace: String?) {
    val decoder = Base64.getDecoder()
    val encoder = Base64.getEncoder()
    var total = 0
    System.`in`.bufferedReader(Charsets.US_ASCII).forEachLine { row ->
        val bytes = decoder.decode(row)
        total += bytes.size
        require(bytes.size <= 256 * 1024 && total <= 2 * 1024 * 1024)
        val text = utf8(bytes).removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val (file, errors) = analysis.parse("Source.kt", text)
        val functions = if (errors == 0) PsiTreeUtil.findChildrenOfType(file, KtNamedFunction::class.java)
            .filter { it.name != null } else emptyList()
        val lines = Lines(text)
        val cloud = trace == "--cloud" || trace == "--layers"
        val graph = cloud || trace == "--graph" || trace == "--repair"
        val fileNames: Set<String>? = if (cloud) buildSet {
            file.importDirectives.mapNotNullTo(this) { it.aliasName }
            file.declarations.filterIsInstance<KtProperty>().mapNotNullTo(this) { it.name }
        } else null
        println("${errors}\t${functions.size}")
        for (fn in functions) {
            // Начало диапазона PSI может захватить комментарий перед объявлением.
            val start = fn.funKeyword?.textOffset ?: fn.textOffset
            val container = (fn.parent as? KtClassBody)?.parent
            val owner = when {
                cloud && container is KtObjectDeclaration && container.parent is KtFile -> container
                graph && container is KtClass -> container
                else -> null
            }
            val key = owner?.let { "${it.name}.${fn.name}" } ?: requireNotNull(fn.name)
            val name = encoder.encodeToString(key.toByteArray())
            val types = signature(fn)
            val extra = if (!choices) "" else "\t" + when (types) {
                "text,text,text" -> comparisonShape(fn, false)
                "text,text,boolean" -> comparisonShape(fn, true)
                else -> "-"
            }
            val labels = when {
                trace == "--repair" -> parameterLabels(fn)
                owner is KtObjectDeclaration -> "\tobject"
                else -> ""
            }
            val sites = if (trace == null) "" else "\t" + locations(fn, lines, trace == "--detail", text.takeIf { trace == "--repair" }, graph, owner, fileNames)
            val layers = if (trace == "--layers") {
                val nested = mutableListOf<String>()
                val outer = locations(fn, lines, false, null, graph, owner, fileNames, nested)
                "\t$outer\t" + nested.joinToString(";")
            } else ""
            println("${lines.at(start)}\t${fn.valueParameters.size}\t$name\t$types$extra$labels$sites$layers")
        }
    }
}

fun main(args: Array<String>) {
    System.getenv("KOTLIN_ANALYSIS_EXPECTED")?.let { expected ->
        require(KotlinCompilerVersion.VERSION == expected) {
            "Версия PSI ${KotlinCompilerVersion.VERSION} не совпадает с пином $expected"
        }
    }
    val choices = args.contentEquals(arrayOf("--inventory", "--choices"))
    val trace = args.getOrNull(1)?.takeIf { args.size == 2 && args[0] == "--inventory" && it in setOf("--trace", "--detail", "--graph", "--repair", "--cloud", "--layers") }
    if (args.contentEquals(arrayOf("--self-test")) || args.contentEquals(arrayOf("--inventory")) || choices || trace != null) {
        val disposable = Disposer.newDisposable()
        try {
            val env = KotlinCoreEnvironment.createForProduction(disposable, CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES)
            val analysis = KotlinAnalysis(KtPsiFactory(env.project, false))
            if (args[0] == "--inventory") inventory(analysis, choices, trace) else selfTest(analysis)
        } finally { Disposer.dispose(disposable) }
        return
    }
    require(args.size == 3) { "Использование: <каталог корпуса> <отложенный .kt> <каталог вывода>" }
    val root = File(args[0]).canonicalFile
    val holdout = File(args[1]).canonicalFile
    val output = File(args[2]).canonicalFile
    require(root.isDirectory && holdout.isFile && holdout.extension == "kt") { "Нужны каталог и один контрольный .kt" }
    require(!output.isFile && (output.isDirectory || output.mkdirs())) { "Не удалось создать каталог вывода" }
    require(output.list()?.isEmpty() == true) { "Каталог вывода должен быть пуст, чтобы не принять старый отчёт за новый" }
    val heldBytes = holdout.readBytes()
    val heldHash = hash(heldBytes)
    val heldText = utf8(heldBytes)
    val heldLines = Lines(heldText)
    val disposable = Disposer.newDisposable()
    try {
        val env = KotlinCoreEnvironment.createForProduction(disposable, CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES)
        val analysis = KotlinAnalysis(KtPsiFactory(env.project, false))
        val held = analysis.read(holdout.name, heldText)
        require(held.errors == 0 && held.units.isNotEmpty()) { "Контрольный файл не разобран: ошибок PSI ${held.errors}, единиц ${held.units.size}" }
        val trainer = LexemeSpectrum.Trainer()
        var files = 0; var rejected = 0; var excluded = 0; var units = 0; var tokens = 0L
        var contractCount = 0; var unknownOutputs = 0
        output.resolve("manifest.tsv").bufferedWriter().use { manifest ->
            output.resolve("symbols.tsv").bufferedWriter().use { symbols ->
                output.resolve("statements.tsv").bufferedWriter().use { statements ->
                  output.resolve("contracts.tsv").bufferedWriter().use { contracts ->
                    contracts.appendLine(FragmentContracts.header(KotlinCompilerVersion.VERSION))
                    manifest.appendLine(row("compiler", KotlinCompilerVersion.VERSION))
                    manifest.appendLine(row("holdout", holdout.name, heldHash))
                    manifest.appendLine(row("status", "path", "sha256", "detail"))
                    symbols.appendLine(row("path", "kind", "name", "startLine", "endLine", "startOffset", "endOffset"))
                    statements.appendLine(row("path", "owner", "kind", "startLine", "endLine", "startOffset", "endOffset"))
                    for (file in root.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }
                        .filter { it.isFile && it.extension == "kt" && !Files.isSymbolicLink(it.toPath()) }
                        .sortedBy { it.relativeTo(root).path }) {
                        val rel = file.relativeTo(root).invariantSeparatorsPath
                        val bytes = file.readBytes()
                        val sha = hash(bytes)
                        if (file.canonicalFile == holdout || sha == heldHash) {
                            excluded++
                            manifest.appendLine(row("holdout-excluded", rel, sha, "контрольный файл/точная копия"))
                            continue
                        }
                        val text = try { utf8(bytes) } catch (_: java.nio.charset.CharacterCodingException) {
                            rejected++
                            manifest.appendLine(row("not-trained", rel, sha, "некорректный UTF-8"))
                            continue
                        }
                        val lines = Lines(text)
                        val parsed = analysis.read(file.name, text, rel, sha)
                        if (parsed.errors != 0 || parsed.units.isEmpty()) {
                            rejected++
                            manifest.appendLine(row("not-trained", rel, sha, "ошибок PSI ${parsed.errors}, единиц ${parsed.units.size}"))
                            continue
                        }
                        files++
                        units += parsed.units.size
                        manifest.appendLine(row("trained", rel, sha, "единиц ${parsed.units.size}"))
                        for (unit in parsed.units) {
                            trainer.accept(unit.tokens.map { it.type })
                            tokens += unit.tokens.size
                        }
                        for (contract in parsed.contracts) {
                            FragmentContracts.encode(contract).forEach { contracts.appendLine(it) }
                            contractCount++
                            if (contract.output == null) unknownOutputs++
                        }
                        for (symbol in parsed.symbols) symbols.appendLine(row(rel, symbol.kind, symbol.name,
                            lines.at(symbol.start), lines.at((symbol.end - 1).coerceAtLeast(symbol.start)), symbol.start, symbol.end))
                        for (statement in parsed.statements) statements.appendLine(row(rel, statement.owner, statement.kind,
                            lines.at(statement.start), lines.at((statement.end - 1).coerceAtLeast(statement.start)), statement.start, statement.end))
                    }
                    contracts.appendLine(FragmentContracts.footer(contractCount))
                  }
                }
            }
        }
        require(files > 0) { "Нет обучающего корпуса; прогноз не построен" }
        val spectrum = trainer.snapshot()
        output.resolve("lexemes.tsv").bufferedWriter().use { out ->
            out.appendLine(row("compiler", KotlinCompilerVersion.VERSION))
            out.appendLine(row("kind", "previous2", "previous", "token", "count"))
            for (l in spectrum.lexemes()) out.appendLine(row("lexeme", "", "", l.token, l.count))
            for ((context, candidates) in spectrum.contexts())
                for (candidate in candidates)
                    out.appendLine(row("continuation", context.previous2 ?: "", context.previous, candidate.token, candidate.count))
        }
        var score = LexemeSpectrum.Score()
        output.resolve("trace.tsv").bufferedWriter().use { out ->
            out.appendLine(row("file", "unit", "line", "tokenIndex", "previous2", "previous", "contextLength", "expected", "observations", "actual", "comparison"))
            for (unit in held.units) {
                score += spectrum.evaluate(unit.tokens.map { it.type }) { point ->
                    val offset = unit.tokens.getOrNull(point.index)?.offset ?: unit.end
                    out.appendLine(row(holdout.name, "${unit.kind}:${unit.name}", heldLines.at(offset), point.index,
                        point.context.previous2, point.context.previous, point.prediction.contextLength, point.prediction.expected ?: "", point.prediction.observations,
                        point.actual, point.comparison.name))
                }
            }
        }
        val summary = """
            Kotlin ${KotlinCompilerVersion.VERSION}; корпус: $files файлов, $units деклараций, $tokens лексем.
            Не обучались: $rejected файлов (нет разобранных единиц); контрольный файл/копии исключены: $excluded.
            Типов лексем: ${spectrum.lexemes().size}; контекстов продолжения: ${spectrum.contexts().size}.
            Паспортов функций: $contractCount; выход не объявлен: $unknownOutputs.
            Отложенный ${holdout.name}: ${held.units.size} единиц, ${score.total} точек (включая конец единицы).
            Совпало ${score.matches}; разошлось ${score.deviations}; ничья ${score.ties}; неизвестно ${score.unknown}.
            Это частоты токенов, НЕ предсказание смысла, компиляции или допустимости.
        """.trimIndent()
        output.resolve("summary.txt").writeText(summary + "\n")
        println(summary)
        println("Библиотека и сверка: ${output.path}")
    } finally { Disposer.dispose(disposable) }
}
