// Friendly script error formatting with line numbers and optional verbosity
package me.dreamfallen.nexo.lang.parser

import me.dreamfallen.nexo.lang.lexer.Token

class ParseException(
    val rawMessage: String,
    val token: Token? = null
) : RuntimeException(formatMessage(rawMessage, token)) {

    companion object {
        @Volatile
        var verbose: Boolean = false

        fun formatMessage(message: String, token: Token?): String {
            if (token == null) return "Parse error: $message"

            val base = "[Line ${token.line}:${token.column}] Parse error near '${token.lexeme}': $message"
            if (!verbose) return base

            val literalInfo = token.literal?.let { ", literal=$it" } ?: ""
            return "$base [tokenType=${token.type}$literalInfo]"
        }
    }
}
