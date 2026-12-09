// Brace-based lexer
package me.dreamfallen.nexo.lang.lexer

import me.dreamfallen.nexo.lang.lexer.TokenType.*

class JsLexer(private val source: String) {

    private val tokens = mutableListOf<Token>()
    private var start = 0
    private var current = 0
    private var line = 1
    private var lineStart = 0

    fun tokenize(): List<Token> {
        while (!isAtEnd()) {
            start = current
            scanToken()
        }
        tokens.add(Token(EOF, "", null, line, column()))
        return tokens
    }

    private fun scanToken() {
        val c = advance()
        when (c) {
            ' ', '\t', '\r' -> Unit
            '\n' -> {
                line++
                lineStart = current
            }
            '(' -> addToken(LEFT_PAREN)
            ')' -> addToken(RIGHT_PAREN)
            '{' -> addToken(LEFT_BRACE)
            '}' -> addToken(RIGHT_BRACE)
            '[' -> addToken(LEFT_BRACKET)
            ']' -> addToken(RIGHT_BRACKET)
            ',' -> addToken(COMMA)
            '.' -> addToken(DOT)
            ':' -> addToken(COLON)
            ';' -> addToken(SEMICOLON)
            '@' -> addToken(AT)
            '?' -> addToken(QUESTION)

            '+' -> addToken(if (match('=')) PLUS_EQUAL else PLUS)
            '-' -> addToken(if (match('=')) MINUS_EQUAL else MINUS)
            '*' -> when {
                match('*') -> addToken(DOUBLE_STAR)
                match('=') -> addToken(STAR_EQUAL)
                else -> addToken(STAR)
            }
            '/' -> when {
                match('/') -> while (!isAtEnd() && peek() != '\n') advance()
                match('*') -> scanBlockComment()
                match('=') -> addToken(SLASH_EQUAL)
                else -> addToken(SLASH)
            }
            '%' -> addToken(if (match('=')) PERCENT_EQUAL else PERCENT)

            '=' -> when {
                match('>') -> addToken(ARROW)
                match('=') -> {
                    match('=') // Consume optional 3rd '=' in '==='
                    addToken(EQUAL_EQUAL)
                }
                else -> addToken(EQUAL)
            }
            '!' -> when {
                match('=') -> {
                    match('=') // Consume optional 3rd '=' in '!=='
                    addToken(BANG_EQUAL)
                }
                else -> addToken(NOT)
            }
            '&' -> {
                if (match('&')) addToken(AND)
                else throw LexException("Unexpected '&' (did you mean '&&'?)", line, column())
            }
            '|' -> {
                if (match('|')) addToken(OR)
                else throw LexException("Unexpected '|' (did you mean '||'?)", line, column())
            }
            '<' -> addToken(if (match('=')) LESS_EQUAL else LESS)
            '>' -> addToken(if (match('=')) GREATER_EQUAL else GREATER)

            '"', '\'', '`' -> scanString(c)
            else -> when {
                c.isDigit() -> scanNumber()
                isIdentStart(c) -> scanIdentifier()
                else -> throw LexException("Unexpected character '$c'", line, column())
            }
        }
    }

    private fun scanBlockComment() {
        val startLine = line
        val startCol = column()
        while (!isAtEnd()) {
            if (peek() == '*' && peekNext() == '/') {
                advance()
                advance()
                return
            }
            if (advance() == '\n') {
                line++
                lineStart = current
            }
        }
        throw LexException("Unterminated block comment", startLine, startCol)
    }

    private fun scanString(quote: Char) {
        val sb = StringBuilder()
        val startLine = line
        val startCol = column()
        val isTemplate = quote == '`'

        while (!isAtEnd() && peek() != quote) {
            val ch = advance()
            if (ch == '\n') {
                if (!isTemplate) throw LexException("Unterminated string literal", startLine, startCol)
                line++
                lineStart = current
                sb.append('\n')
            } else if (ch == '\\' && !isAtEnd()) {
                sb.append(LexerUtils.unescapeChar(advance()))
            } else {
                sb.append(ch)
            }
        }

        if (isAtEnd()) {
            throw LexException("Unterminated string literal", startLine, startCol)
        }
        advance() // Closing quote
        addToken(STRING, sb.toString())
    }

    private fun scanNumber() {
        while (peek().isDigit() || peek() == '_') advance()
        if (peek() == '.' && peekNext().isDigit()) {
            advance()
            while (peek().isDigit() || peek() == '_') advance()
        }
        if (peek() == 'e' || peek() == 'E') {
            advance()
            if (peek() == '+' || peek() == '-') advance()
            while (peek().isDigit()) advance()
        }
        val clean = source.substring(start, current).replace("_", "")
        addToken(NUMBER, clean.toDouble())
    }

    private fun scanIdentifier() {
        while (isIdentPart(peek())) advance()
        val text = source.substring(start, current)
        val type = LexerUtils.KEYWORDS[text] ?: IDENTIFIER
        val literal = when (type) {
            BOOLEAN -> text == "true" || text == "True"
            NULL -> null
            else -> null
        }
        addToken(type, literal)
    }

    private fun isAtEnd(): Boolean = current >= source.length
    private fun advance(): Char = source[current++]
    private fun peek(): Char = if (isAtEnd()) '\u0000' else source[current]
    private fun peekNext(): Char = if (current + 1 >= source.length) '\u0000' else source[current + 1]
    private fun match(expected: Char): Boolean {
        if (isAtEnd() || source[current] != expected) return false
        current++
        return true
    }

    private fun column(): Int = (start - lineStart) + 1
    private fun isIdentStart(c: Char): Boolean = c.isLetter() || c == '_' || c == '$'
    private fun isIdentPart(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '$'

    private fun addToken(type: TokenType, literal: Any? = null) {
        val text = source.substring(start, current)
        tokens.add(Token(type, text, literal, line, column()))
    }
}

/**
 * Shared keyword table, escape decoder, and lexical error type for Python & JS lexers.
 */
object LexerUtils {
    val KEYWORDS: Map<String, TokenType> = mapOf(
        // Mode & Module Directives
        "using" to USING, "py" to PY, "js" to JS,
        "require" to REQUIRE, "with" to WITH, "alias" to ALIAS, "priority" to PRIORITY,
        "import" to IMPORT, "from" to FROM, "export" to EXPORT, "as" to AS,
        "namespace" to NAMESPACE, "config" to CONFIG, "options" to OPTIONS,
        "auto_reload" to AUTO_RELOAD, "autoReload" to AUTO_RELOAD, "metadata" to METADATA,

        // Booleans & Null (Python + JS spellings)
        "true" to BOOLEAN, "True" to BOOLEAN,
        "false" to BOOLEAN, "False" to BOOLEAN,
        "null" to NULL, "None" to NULL, "undefined" to NULL,

        // Logical Words (Python)
        "and" to AND, "or" to OR, "not" to NOT,

        // Control Flow
        "if" to IF, "elif" to ELIF, "else" to ELSE, "unless" to UNLESS, "parse" to PARSE,
        "match" to MATCH, "switch" to SWITCH, "case" to CASE, "default" to DEFAULT,
        "for" to FOR, "in" to IN, "of" to OF, "while" to WHILE, "do" to DO, "repeat" to REPEAT,
        "break" to BREAK, "continue" to CONTINUE, "return" to RETURN,
        "try" to TRY, "catch" to CATCH, "except" to EXCEPT, "finally" to FINALLY, "throw" to THROW,

        // Concurrency & Scheduler
        "delay" to DELAY, "after" to AFTER, "every" to EVERY, "async" to ASYNC, "sync" to SYNC,

        // Declarations & Storage
        "def" to DEF, "function" to FUNCTION, "class" to CLASS, "struct" to STRUCT,
        "let" to LET, "var" to VAR, "const" to CONST,
        "global" to GLOBAL, "persistent" to PERSISTENT, "session" to SESSION, "state" to STATE,

        // Minecraft Declarative Keywords
        "on" to ON, "event" to EVENT, "command" to COMMAND, "subcommand" to SUBCOMMAND,
        "tab_complete" to TAB_COMPLETE, "tabComplete" to TAB_COMPLETE,
        "gui" to GUI, "menu" to MENU, "scoreboard" to SCOREBOARD, "sidebar" to SIDEBAR,
        "recipe" to RECIPE, "placeholder" to PLACEHOLDER,
        "loop" to LOOP, "blocks" to BLOCKS, "entities" to ENTITIES, "around" to AROUND
    )

    fun unescapeChar(escaped: Char): Char = when (escaped) {
        'n' -> '\n'
        't' -> '\t'
        'r' -> '\r'
        '\\' -> '\\'
        '"' -> '"'
        '\'' -> '\''
        '`' -> '`'
        '0' -> '\u0000'
        else -> escaped
    }
}

class LexException(message: String, val line: Int, val column: Int) :
    RuntimeException("[Line $line:$column] $message")

