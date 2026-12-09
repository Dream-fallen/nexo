// Shared recursive-descent parser (reads 'using py' or 'using js' first!)
package me.dreamfallen.nexo.lang.parser

import me.dreamfallen.nexo.lang.lexer.Token

class ParseException(
    message: String,
    val token: Token? = null
) : RuntimeException(
    if (token != null) "[Line ${token.line}:${token.column}] Parse error near '${token.lexeme}': $message"
    else "Parse error: $message"
)
