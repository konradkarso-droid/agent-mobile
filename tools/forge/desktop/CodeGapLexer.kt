import com.intellij.psi.TokenType
import org.jetbrains.kotlin.lexer.KotlinLexer
import org.jetbrains.kotlin.lexer.KtTokens
import java.util.Base64

/** Локальное окружение знака без имён функций и без строковых значений.
 * При совпадении двух таких окон различать владельцев придётся по PSI. */
object CodeGapLexer {
    @JvmStatic
    fun main(args: Array<String>) {
        val signs = setOf("+", "-", "*", ">", "<", ">=", "<=", "+=", "-=")
        System.`in`.bufferedReader().forEachLine { row ->
            val lexer = KotlinLexer()
            lexer.start(Base64.getDecoder().decode(row).toString(Charsets.UTF_8))
            val tokens = buildList {
                while (lexer.tokenType != null) {
                    val type = lexer.tokenType!!
                    if (type != TokenType.WHITE_SPACE && !KtTokens.COMMENTS.contains(type)) {
                        val sign = lexer.tokenText.takeIf { it in signs && KtTokens.OPERATIONS.contains(type) }
                        add(type.toString() to sign)
                    }
                    lexer.advance()
                }
            }
            println(tokens.windowed(3).mapNotNull { (a, b, c) ->
                b.second?.let { "${a.first}:$it:${c.first}" }
            }.joinToString(" "))
        }
    }
}
