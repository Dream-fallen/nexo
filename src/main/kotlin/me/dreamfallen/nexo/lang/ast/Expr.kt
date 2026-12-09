// AST expression nodes (literals, binary ops, calls, member access)
package me.dreamfallen.nexo.lang.ast

import me.dreamfallen.nexo.lang.lexer.Token
import me.dreamfallen.nexo.runtime.NexoValue

sealed class Expr(val line: Int) {

    // Literals & Collections
    class Literal(val value: NexoValue, line: Int) : Expr(line)
    class ListLiteral(val elements: List<Expr>, line: Int) : Expr(line)
    class MapLiteral(val entries: List<Pair<Expr, Expr>>, line: Int) : Expr(line)
    class InterpolatedString(val parts: List<Expr>, line: Int) : Expr(line)

    // Variables & Mutation
    class Variable(val name: Token) : Expr(name.line)
    class Assign(val name: Token, val operator: Token, val value: Expr) : Expr(name.line)

    // Property & Index Access / Mutation (obj.prop, obj.prop += val, arr[i] = val)
    class GetProp(val target: Expr, val name: Token, val optional: Boolean = false) : Expr(name.line)
    class SetProp(val target: Expr, val name: Token, val operator: Token, val value: Expr) : Expr(name.line)
    class GetIndex(val target: Expr, val index: Expr, line: Int) : Expr(line)
    class SetIndex(val target: Expr, val index: Expr, val operator: Token, val value: Expr, line: Int) : Expr(line)

    // Operators
    class Unary(val operator: Token, val right: Expr) : Expr(operator.line)
    class Binary(val left: Expr, val operator: Token, val right: Expr) : Expr(operator.line)
    class Logical(val left: Expr, val operator: Token, val right: Expr) : Expr(operator.line)
    class Ternary(val condition: Expr, val thenBranch: Expr, val elseBranch: Expr, line: Int) : Expr(line)

    // Calls & Lambdas (supports positional + named args like amount=1)
    data class CallArg(val name: String?, val value: Expr)
    class Call(val callee: Expr, val paren: Token, val arguments: List<CallArg>) : Expr(paren.line)

    class Lambda(
        val params: List<Param>,
        val body: List<Stmt>,
        val isAsync: Boolean = false,
        line: Int
    ) : Expr(line)

    data class Param(
        val name: Token,
        val defaultValue: Expr? = null,
        val isVararg: Boolean = false
    )
}
