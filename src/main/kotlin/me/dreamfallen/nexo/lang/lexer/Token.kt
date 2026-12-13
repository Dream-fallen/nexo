// Token types & source line/column metadata
package me.dreamfallen.nexo.lang.lexer

enum class TokenType {
    // Structural & Delimiters (Unified for Python INDENT/DEDENT and JS Braces)
    LEFT_PAREN, RIGHT_PAREN,
    LEFT_BRACE, RIGHT_BRACE,
    LEFT_BRACKET, RIGHT_BRACKET,
    COMMA, DOT, COLON, SEMICOLON, AT, ARROW, // =>
    NEWLINE, INDENT, DEDENT, EOF,

    // Operators
    PLUS, MINUS, STAR, SLASH, DOUBLE_SLASH, PERCENT, DOUBLE_STAR, // + - * / // % **
    EQUAL, PLUS_EQUAL, MINUS_EQUAL, STAR_EQUAL, SLASH_EQUAL, PERCENT_EQUAL,
    EQUAL_EQUAL, BANG_EQUAL,
    LESS, LESS_EQUAL, GREATER, GREATER_EQUAL,
    AND, OR, NOT, // && / and, || / or, ! / not
    QUESTION, // ? (nullable types / optional chaining)

    // Literals & Identifiers
    IDENTIFIER, STRING, FSTRING, NUMBER, BOOLEAN, NULL,

    // Header & Module Keywords
    USING, PY, JS,
    REQUIRE, WITH, ALIAS, PRIORITY,
    IMPORT, FROM, EXPORT, AS,
    NAMESPACE, CONFIG, OPTIONS, AUTO_RELOAD, METADATA,

    // Control Flow & Sections
    IF, ELIF, ELSE, UNLESS, PARSE,
    MATCH, SWITCH, CASE, DEFAULT,
    FOR, IN, OF, WHILE, DO, REPEAT,
    BREAK, CONTINUE, RETURN,
    TRY, CATCH, EXCEPT, FINALLY, THROW,

    // Scheduler & Concurrency Sections
    DELAY, AFTER, EVERY, ASYNC, SYNC,

    // Declarations & State
    DEF, FUNCTION, CLASS, STRUCT,
    LET, VAR, CONST, GLOBAL, PERSISTENT, SESSION, STATE,

    // Minecraft Declarative Blocks
    ON, EVENT, COMMAND, SUBCOMMAND, TAB_COMPLETE,
    GUI, MENU, SCOREBOARD, SIDEBAR, RECIPE, PLACEHOLDER,
    LOOP, BLOCKS, ENTITIES, AROUND
}

data class Token(
    val type: TokenType,
    val lexeme: String,
    val literal: Any? = null,
    val line: Int,
    val column: Int
) {
    override fun toString(): String = "[$line:$column] $type ($lexeme)"
}
