// Indentation-aware lexer (INDENT/DEDENT)
package me.dreamfallen.nexo.lang.lexer

import me.dreamfallen.nexo.lang.lexer.TokenType.*

class PythonLexer(private val source: String) {

    private val tokens = mutableListOf<Token>()
    private val indentStack = ArrayDeque<Int>().apply { addLast(0) }

    private var start = 0
    private var current = 0
    private var line = 1
    private var lineStart = 0
    private var atLineStart = true
    private var parenDepth = 0

    fun tokenize(): List<Token> {
        while (!isAtEnd()) {
            if (atLineStart && parenDepth == 0) {
                handleIndentation()
                if (isAtEnd()) break
            }
            start = current
            scanToken()
        }

        if (tokens.isNotEmpty() && tokens.last().type != NEWLINE) {
            tokens.add(Token(NEWLINE, "\\n", null, line, column()))
        }

        while (indentStack.size > 1) {
            indentStack.removeLast()
            tokens.add(Token(DEDENT, "", null, line, column()))
        }

        tokens.add(Token(EOF, "", null, line, column()))
        return tokens
    }

    private fun handleIndentation() {
        var spaces = 0
        while (!isAtEnd()) {
            when (peek()) {
                ' ' -> { spaces++; advance() }
                '\t' -> { spaces += 4; advance() }
                '\r' -> advance()
                '\n' -> {
                    advance()
                    line++
                    lineStart = current
                    spaces = 0
                }
                '#' -> {
                    while (!isAtEnd() && peek() != '\n') advance()
                }
                else -> break
            }
        }

        if (isAtEnd()) return
        atLineStart = false

        val currentIndent = indentStack.last()
        if (spaces > currentIndent) {
            indentStack.addLast(spaces)
            tokens.add(Token(INDENT, "", null, line, 1))
        } else if (spaces < currentIndent) {
            while (indentStack.size > 1 && indentStack.last() > spaces) {
                indentStack.removeLast()
                tokens.add(Token(DEDENT, "", null, line, 1))
            }
            if (indentStack.last() != spaces) {
                throw LexException("Inconsistent indentation (got $spaces spaces, expected ${indentStack.last()})", line, 1)
            }
        }
    }

    private fun scanToken() {
        val c = advance()
        when (c) {
            ' ', '\t', '\r' -> Unit
            '\n' -> {
                if (parenDepth == 0 && tokens.isNotEmpty() && tokens.last().type != NEWLINE) {
                    addToken(NEWLINE)
                }
                line++
                lineStart = current
                atLineStart = true
            }
            '#' -> {
                while (!isAtEnd() && peek() != '\n') advance()
            }
            '(' -> { parenDepth++; addToken(LEFT_PAREN) }
            ')' -> { parenDepth = (parenDepth - 1).coerceAtLeast(0); addToken(RIGHT_PAREN) }
            '[' -> { parenDepth++; addToken(LEFT_BRACKET) }
            ']' -> { parenDepth = (parenDepth - 1).coerceAtLeast(0); addToken(RIGHT_BRACKET) }
            '{' -> { parenDepth++; addToken(LEFT_BRACE) }
            '}' -> { parenDepth = (parenDepth - 1).coerceAtLeast(0); addToken(RIGHT_BRACE) }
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
                match('/') -> addToken(DOUBLE_SLASH)
                match('=') -> addToken(SLASH_EQUAL)
                else -> addToken(SLASH)
            }
            '%' -> addToken(if (match('=')) PERCENT_EQUAL else PERCENT)
            '=' -> addToken(if (match('=')) EQUAL_EQUAL else EQUAL)
            '!' -> {
                if (match('=')) addToken(BANG_EQUAL)
                else throw LexException("Unexpected character '!' (use 'not' in Python mode)", line, column())
            }
            '<' -> addToken(if (match('=')) LESS_EQUAL else LESS)
            '>' -> addToken(if (match('=')) GREATER_EQUAL else GREATER)

            '"', '\'' -> scanString(c)
            else -> when {
                c.isDigit() -> scanNumber()
                isIdentStart(c) -> scanIdentifier()
                else -> throw LexException("Unexpected character '$c'", line, column())
            }
        }
    }

    private fun scanString(quote: Char) {
        val sb = StringBuilder()
        val startLine = line
        val startCol = column() - 1

        // Support triple-quoted multiline strings
        val isTriple = peek() == quote && peekNext() == quote
        if (isTriple) {
            advance()
            advance()
        }

        while (!isAtEnd()) {
            if (isTriple) {
                if (peek() == quote && peekNext() == quote && peekAt(2) == quote) {
                    advance(); advance(); advance()
                    addToken(STRING, sb.toString())
                    return
                }
            } else if (peek() == quote) {
                advance()
                addToken(STRING, sb.toString())
                return
            }

            val ch = advance()
            if (ch == '\n') {
                if (!isTriple) throw LexException("Unterminated string literal", startLine, startCol)
                line++
                lineStart = current
                sb.append('\n')
            } else if (ch == '\\' && !isAtEnd()) {
                sb.append(LexerUtils.unescapeChar(advance()))
            } else {
                sb.append(ch)
            }
        }
        throw LexException("Unterminated string literal", startLine, startCol)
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
        // Handle Python f-strings: f"..." or f'...'
        if ((text == "f" || text == "F") && (peek() == '"' || peek() == '\'')) {
            val quote = advance()
            scanFString(quote)
            return
        }
        val type = LexerUtils.KEYWORDS[text] ?: IDENTIFIER
        val literal = when (type) {
            BOOLEAN -> text == "true" || text == "True"
            NULL -> null
            else -> null
        }
        addToken(type, literal)
    }

    private fun scanFString(quote: Char) {
        val sb = StringBuilder()
        val startLine = line
        val startCol = column() - 2

        while (!isAtEnd() && peek() != quote) {
            val ch = advance()
            if (ch == '\n') {
                throw LexException("Unterminated f-string literal", startLine, startCol)
            } else if (ch == '\\' && !isAtEnd()) {
                sb.append(LexerUtils.unescapeChar(advance()))
            } else {
                sb.append(ch)
            }
        }

        if (isAtEnd()) {
            throw LexException("Unterminated f-string literal", startLine, startCol)
        }
        advance() // closing quote
        addToken(FSTRING, sb.toString())
    }

    private fun isAtEnd(): Boolean = current >= source.length
    private fun advance(): Char = source[current++]
    private fun peek(): Char = if (isAtEnd()) '\u0000' else source[current]
    private fun peekNext(): Char = if (current + 1 >= source.length) '\u0000' else source[current + 1]
    private fun peekAt(offset: Int): Char = if (current + offset >= source.length) '\u0000' else source[current + offset]
    private fun match(expected: Char): Boolean {
        if (isAtEnd() || source[current] != expected) return false
        current++
        return true
    }

    private fun column(): Int = (start - lineStart) + 1
    private fun isIdentStart(c: Char): Boolean = c.isLetter() || c == '_'
    private fun isIdentPart(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

    private fun addToken(type: TokenType, literal: Any? = null) {
        val text = source.substring(start, current)
        tokens.add(Token(type, text, literal, line, column()))
    }
}

