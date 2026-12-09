// AST statement nodes (if, while, for, @event, require, return)
package me.dreamfallen.nexo.lang.ast

import me.dreamfallen.nexo.lang.lexer.Token
import me.dreamfallen.nexo.runtime.Environment.StorageKind

sealed class Stmt(val line: Int) {

    // Top-Level File Directives
    enum class SyntaxMode { PYTHON, JAVASCRIPT }

    class UsingDirective(val mode: SyntaxMode, line: Int) : Stmt(line)

    class RequireModule(
        val moduleName: Token,
        val alias: Token? = null,
        val priority: Int? = null
    ) : Stmt(moduleName.line)

    class RequireDependency(
        val plugins: List<String>,
        val minMcVersion: String?,
        line: Int
    ) : Stmt(line)

    class ImportScript(
        val path: String,
        val symbols: List<Token>, // empty = import entire module/namespace
        val alias: Token? = null,
        line: Int
    ) : Stmt(line)

    class NamespaceDirective(val name: Token) : Stmt(name.line)
    class AutoReloadDirective(val enabled: Boolean, val delayMs: Long, line: Int) : Stmt(line)
    class MetadataDirective(val entries: Map<String, String>, line: Int) : Stmt(line)
    class ConfigEntry(val key: String, val defaultValue: Expr, line: Int) : Stmt(line)

    // Core Statements & Variables
    class Expression(val expr: Expr) : Stmt(expr.line)

    class VarDecl(
        val name: Token,
        val initializer: Expr?,
        val isConst: Boolean = false,
        val storageKind: StorageKind = StorageKind.LOCAL,
        val isExported: Boolean = false
    ) : Stmt(name.line)

    class Block(val statements: List<Stmt>, line: Int) : Stmt(line)

    // Control Flow & Compile-Time Branching
    class If(
        val condition: Expr,
        val thenBranch: Stmt,
        val elseBranch: Stmt?,
        line: Int
    ) : Stmt(line)

    class ParseIf(
        val condition: Expr,
        val thenBranch: Stmt,
        val elseBranch: Stmt?,
        line: Int
    ) : Stmt(line)

    data class MatchCase(val patterns: List<Expr>, val body: Stmt)
    class Match(
        val subject: Expr,
        val cases: List<MatchCase>,
        val defaultBranch: Stmt?,
        line: Int
    ) : Stmt(line)

    // Loops & Spatial Iteration
    class While(val condition: Expr, val body: Stmt, val isDoWhile: Boolean = false, line: Int) : Stmt(line)
    class ForEach(val variable: Token, val iterable: Expr, val body: Stmt, line: Int) : Stmt(line)
    class Repeat(val count: Expr, val body: Stmt, line: Int) : Stmt(line)

    class LoopBlocks(
        val pos1: Expr,
        val pos2: Expr,
        val variable: Token,
        val isAsync: Boolean,
        val body: Stmt,
        line: Int
    ) : Stmt(line)

    class LoopEntities(
        val radius: Expr,
        val center: Expr,
        val variable: Token,
        val body: Stmt,
        line: Int
    ) : Stmt(line)

    class Break(val keyword: Token) : Stmt(keyword.line)
    class Continue(val keyword: Token) : Stmt(keyword.line)
    class Return(val keyword: Token, val value: Expr?) : Stmt(keyword.line)

    // Error Handling & Context Scopes
    class TryCatch(
        val tryBlock: Stmt,
        val catchVar: Token?,
        val catchBlock: Stmt?,
        val finallyBlock: Stmt?,
        line: Int
    ) : Stmt(line)

    class WithContext(val contextExpr: Expr, val alias: Token?, val body: Stmt, line: Int) : Stmt(line)

    // Concurrency & Bukkit Scheduler Sections
    class Delay(val durationExpr: Expr, val body: Stmt, line: Int) : Stmt(line)

    class Every(
        val intervalExpr: Expr,
        val durationExpr: Expr?,
        val whileCondition: Expr?,
        val body: Stmt,
        line: Int
    ) : Stmt(line)

    class Async(val body: Stmt, line: Int) : Stmt(line)
    class Sync(val body: Stmt, line: Int) : Stmt(line)

    // Functions & Custom Types
    class FunctionDecl(
        val name: Token,
        val params: List<Expr.Param>,
        val body: List<Stmt>,
        val isAsync: Boolean = false,
        val isExported: Boolean = false
    ) : Stmt(name.line)

    class ClassDecl(
        val name: Token,
        val fields: List<VarDecl>,
        val methods: List<FunctionDecl>
    ) : Stmt(name.line)

    // Declarative Minecraft Top-Level Structures
    class EventDecl(
        val eventName: String,
        val options: Map<String, Expr>, // priority, ignore_cancelled, worlds, cooldown, chance, filters
        val paramName: Token?,
        val body: List<Stmt>,
        line: Int
    ) : Stmt(line)

    class CommandDecl(
        val name: String,
        val options: Map<String, Expr>, // permission, aliases, usage, cooldown, args
        val ctxParam: Token?,
        val body: List<Stmt>,
        line: Int
    ) : Stmt(line)

    class SubcommandDecl(
        val parentCommand: String,
        val subName: String,
        val options: Map<String, Expr>,
        val ctxParam: Token?,
        val body: List<Stmt>,
        line: Int
    ) : Stmt(line)

    class TabCompleteDecl(
        val commandName: String,
        val ctxParam: Token?,
        val body: List<Stmt>,
        line: Int
    ) : Stmt(line)

    class GuiDecl(
        val id: String,
        val options: Map<String, Expr>, // title, rows, type
        val menuParam: Token?,
        val body: List<Stmt>,
        line: Int
    ) : Stmt(line)

    class ScoreboardDecl(
        val id: String,
        val options: Map<String, Expr>, // interval, title, lines
        val playerParam: Token?,
        val body: List<Stmt>,
        line: Int
    ) : Stmt(line)

    class RecipeDecl(
        val id: String,
        val options: Map<String, Expr>, // type, result, shape, ingredients
        line: Int
    ) : Stmt(line)

    class PlaceholderDecl(
        val identifier: String,
        val paramKey: String,
        val playerParam: Token?,
        val body: List<Stmt>,
        line: Int
    ) : Stmt(line)
}
