// Shared recursive-descent parser (reads 'using py' or 'using js' first!)
package me.dreamfallen.nexo.lang.parser

import me.dreamfallen.nexo.lang.ast.Expr
import me.dreamfallen.nexo.lang.ast.Stmt
import me.dreamfallen.nexo.lang.ast.Stmt.SyntaxMode
import me.dreamfallen.nexo.lang.lexer.Token
import me.dreamfallen.nexo.lang.lexer.TokenType
import me.dreamfallen.nexo.lang.lexer.TokenType.*
import me.dreamfallen.nexo.runtime.Environment.StorageKind
import me.dreamfallen.nexo.runtime.NexoValue

class Parser(
    private val tokens: List<Token>,
    private val mode: SyntaxMode
) {
    private var current = 0

    fun parse(): List<Stmt> {
        val statements = mutableListOf<Stmt>()
        skipTrivia()
        while (!isAtEnd()) {
            statements.add(declaration())
            skipTrivia()
        }
        return statements
    }

    // =========================================================================
    // TOP-LEVEL DECLARATIONS & DIRECTIVES
    // =========================================================================

    private fun declaration(): Stmt {
        val line = peek().line

        // Top-level syntax mode header
        if (match(USING)) {
            val modeToken = advance()
            val parsedMode = when (modeToken.type) {
                PY -> SyntaxMode.PYTHON
                JS -> SyntaxMode.JAVASCRIPT
                else -> throw error(modeToken, "Expected 'py' or 'js' after 'using'.")
            }
            consumeStatementEnd()
            return Stmt.UsingDirective(parsedMode, line)
        }

        // Python-style decorators: @on(...), @command(...), @gui(...), @every(...), @auto_reload(...)
        if (match(AT)) {
            return decoratorDeclaration()
        }

        val isExported = match(EXPORT)

        return when {
            match(REQUIRE) -> requireStatement(line)
            match(IMPORT) -> importStatement(line)
            match(FROM) -> fromImportStatement(line)
            match(NAMESPACE) -> {
                consume(LEFT_PAREN, "Expected '(' after 'namespace'.")
                val name = consumeStringOrIdent("Expected namespace name.")
                consume(RIGHT_PAREN, "Expected ')' after namespace name.")
                consumeStatementEnd()
                Stmt.NamespaceDirective(name)
            }
            match(CONFIG, OPTIONS) -> configBlock(line)
            match(PERSISTENT, GLOBAL) -> varDeclaration(StorageKind.PERSISTENT, isConst = false, isExported)
            match(SESSION, STATE) -> varDeclaration(StorageKind.SESSION, isConst = false, isExported)
            match(CONST) -> varDeclaration(StorageKind.LOCAL, isConst = true, isExported)
            match(LET, VAR) -> varDeclaration(StorageKind.LOCAL, isConst = false, isExported)
            match(DEF, FUNCTION) -> functionDeclaration(isAsync = false, isExported = isExported)
            check(ASYNC) && (checkNext(DEF) || checkNext(FUNCTION)) -> {
                advance() // consume async
                advance() // consume def/function
                functionDeclaration(isAsync = true, isExported = isExported)
            }
            match(CLASS, STRUCT) -> classDeclaration()
            else -> statement()
        }
    }

    private fun decoratorDeclaration(): Stmt {
        val decorator = advance()
        val line = decorator.line
        val args = if (match(LEFT_PAREN)) parseCallArguments() else emptyList()
        consumeStatementEnd()

        return when (decorator.type) {
            AUTO_RELOAD -> {
                val enabled = (args.firstOrNull()?.value as? Expr.Literal)?.value?.isTruthy() ?: true
                Stmt.AutoReloadDirective(enabled, 500L, line)
            }
            METADATA -> {
                val map = extractStringMap(args)
                Stmt.MetadataDirective(map, line)
            }
            ON, EVENT -> {
                val eventName = extractFirstString(args, decorator)
                val opts = extractOptionsMap(args, startIndex = 1)
                val (param, body) = parseDecoratedFunctionOrBlock(defaultParam = "event")
                Stmt.EventDecl(eventName, opts, param, body, line)
            }
            COMMAND -> {
                val cmdName = extractFirstString(args, decorator)
                val opts = extractOptionsMap(args, startIndex = 1)
                val (param, body) = parseDecoratedFunctionOrBlock(defaultParam = "ctx")
                Stmt.CommandDecl(cmdName, opts, param, body, line)
            }
            SUBCOMMAND -> {
                if (args.size < 2) throw error(decorator, "@subcommand requires parent command and subcommand name.")
                val parent = (args[0].value as? Expr.Literal)?.value?.asString()
                    ?: throw error(decorator, "Parent command name must be a string literal.")
                val sub = (args[1].value as? Expr.Literal)?.value?.asString()
                    ?: throw error(decorator, "Subcommand name must be a string literal.")
                val opts = extractOptionsMap(args, startIndex = 2)
                val (param, body) = parseDecoratedFunctionOrBlock(defaultParam = "ctx")
                Stmt.SubcommandDecl(parent, sub, opts, param, body, line)
            }
            TAB_COMPLETE -> {
                val cmdName = extractFirstString(args, decorator)
                val (param, body) = parseDecoratedFunctionOrBlock(defaultParam = "ctx")
                Stmt.TabCompleteDecl(cmdName, param, body, line)
            }
            GUI, MENU -> {
                val id = extractFirstString(args, decorator)
                val opts = extractOptionsMap(args, startIndex = 1)
                val (param, body) = parseDecoratedFunctionOrBlock(defaultParam = "menu")
                Stmt.GuiDecl(id, opts, param, body, line)
            }
            SCOREBOARD, SIDEBAR -> {
                val id = extractFirstString(args, decorator)
                val opts = extractOptionsMap(args, startIndex = 1)
                val (param, body) = parseDecoratedFunctionOrBlock(defaultParam = "player")
                Stmt.ScoreboardDecl(id, opts, param, body, line)
            }
            RECIPE -> {
                val id = extractFirstString(args, decorator)
                val opts = extractOptionsMap(args, startIndex = 1)
                Stmt.RecipeDecl(id, opts, line)
            }
            PLACEHOLDER -> {
                if (args.size < 2) throw error(decorator, "@placeholder requires identifier and key.")
                val ident = (args[0].value as? Expr.Literal)?.value?.asString()
                    ?: throw error(decorator, "Placeholder identifier must be a string.")
                val key = (args[1].value as? Expr.Literal)?.value?.asString()
                    ?: throw error(decorator, "Placeholder key must be a string.")
                val (param, body) = parseDecoratedFunctionOrBlock(defaultParam = "player")
                Stmt.PlaceholderDecl(ident, key, param, body, line)
            }
            EVERY -> {
                val interval = args.firstOrNull()?.value
                    ?: throw error(decorator, "@every requires an interval expression.")
                val (_, body) = parseDecoratedFunctionOrBlock(defaultParam = null)
                Stmt.Every(interval, null, null, Stmt.Block(body, line), line)
            }
            else -> throw error(decorator, "Unknown decorator '@${decorator.lexeme}'.")
        }
    }

    private fun parseDecoratedFunctionOrBlock(defaultParam: String?): Pair<Token?, List<Stmt>> {
        skipTrivia()
        if (match(ASYNC)) { /* allow async def on handlers */ }
        if (match(DEF, FUNCTION)) {
            if (check(IDENTIFIER)) advance() // optional handler function name
            consume(LEFT_PAREN, "Expected '(' in handler signature.")
            val param = if (check(IDENTIFIER)) advance() else null
            while (!check(RIGHT_PAREN) && !isAtEnd()) advance()
            consume(RIGHT_PAREN, "Expected ')' after handler parameters.")
            val body = parseBlockStatements()
            val resolvedParam = param ?: defaultParam?.let { Token(IDENTIFIER, it, null, peek().line, 1) }
            return resolvedParam to body
        }
        val body = parseBlockStatements()
        val resolvedParam = defaultParam?.let { Token(IDENTIFIER, it, null, peek().line, 1) }
        return resolvedParam to body
    }

    private fun requireStatement(line: Int): Stmt {
        consume(LEFT_PAREN, "Expected '(' after 'require'.")
        // Module import: require(skbee) [with alias ske | with priority 1]
        if (check(IDENTIFIER) && !checkNext(EQUAL)) {
            val moduleName = advance()
            consume(RIGHT_PAREN, "Expected ')' after module name.")
            var alias: Token? = null
            var priority: Int? = null
            if (match(WITH)) {
                when {
                    match(ALIAS) -> alias = consume(IDENTIFIER, "Expected alias identifier.")
                    match(PRIORITY) -> {
                        val num = consume(NUMBER, "Expected priority number (1-5).")
                        priority = (num.literal as Double).toInt()
                    }
                    else -> throw error(peek(), "Expected 'alias' or 'priority' after 'with'.")
                }
            }
            consumeStatementEnd()
            return Stmt.RequireModule(moduleName, alias, priority)
        }

        // Dependency guard: require(plugins=["Vault"], mc_version="1.20.6")
        val args = parseCallArguments()
        consumeStatementEnd()
        val plugins = mutableListOf<String>()
        var mcVer: String? = null
        for (arg in args) {
            when (arg.name) {
                "plugins" -> {
                    if (arg.value is Expr.ListLiteral) {
                        arg.value.elements.mapNotNullTo(plugins) { (it as? Expr.Literal)?.value?.asString() }
                    }
                }
                "mc_version", "mcVersion" -> {
                    mcVer = (arg.value as? Expr.Literal)?.value?.asString()
                }
            }
        }
        return Stmt.RequireDependency(plugins, mcVer, line)
    }

    private fun importStatement(line: Int): Stmt {
        val target = consumeStringOrIdent("Expected module or script path after 'import'.")
        var alias: Token? = null
        if (match(AS)) {
            alias = consume(IDENTIFIER, "Expected alias after 'as'.")
        }
        consumeStatementEnd()
        return Stmt.ImportScript(target.lexeme.trim('"'), emptyList(), alias, line)
    }

    private fun fromImportStatement(line: Int): Stmt {
        val pathToken = consumeStringOrIdent("Expected script path after 'from'.")
        consume(IMPORT, "Expected 'import' after path.")
        val symbols = mutableListOf<Token>()
        do {
            symbols.add(consume(IDENTIFIER, "Expected symbol name to import."))
        } while (match(COMMA))
        consumeStatementEnd()
        return Stmt.ImportScript(pathToken.lexeme.trim('"'), symbols, null, line)
    }

    private fun configBlock(line: Int): Stmt {
        val stmts = parseBlockStatements()
        return Stmt.Block(stmts, line)
    }

    private fun varDeclaration(kind: StorageKind, isConst: Boolean, isExported: Boolean): Stmt {
        val name = consume(IDENTIFIER, "Expected variable name.")
        val initializer = if (match(EQUAL)) expression() else null
        consumeStatementEnd()
        return Stmt.VarDecl(name, initializer, isConst, kind, isExported)
    }

    private fun functionDeclaration(isAsync: Boolean, isExported: Boolean): Stmt {
        val name = consume(IDENTIFIER, "Expected function name.")
        val params = parseParameterList()
        val body = parseBlockStatements()
        return Stmt.FunctionDecl(name, params, body, isAsync, isExported)
    }

    private fun classDeclaration(): Stmt {
        val name = consume(IDENTIFIER, "Expected class/struct name.")
        val body = parseBlockStatements()
        val fields = body.filterIsInstance<Stmt.VarDecl>()
        val methods = body.filterIsInstance<Stmt.FunctionDecl>()
        return Stmt.ClassDecl(name, fields, methods)
    }

    // =========================================================================
    // STATEMENTS & SECTIONS
    // =========================================================================

    private fun statement(): Stmt {
        val line = peek().line
        return when {
            match(IF) -> ifStatement(line)
            match(UNLESS) -> {
                val cond = expression()
                val body = parseBlockAsStmt()
                Stmt.If(Expr.Unary(Token(NOT, "not", null, line, 1), cond), body, null, line)
            }
            check(PARSE) && checkNext(IF) -> {
                advance(); advance()
                parseIfStatement(line)
            }
            match(MATCH, SWITCH) -> matchStatement(line)
            match(WHILE) -> whileStatement(line)
            match(DO) -> doWhileStatement(line)
            match(REPEAT) -> repeatStatement(line)
            match(FOR) -> forStatement(line)
            match(LOOP) -> loopMinecraftStatement(line)
            match(DELAY, AFTER) -> {
                val duration = expression()
                val body = parseBlockAsStmt()
                Stmt.Delay(duration, body, line)
            }
            match(EVERY) -> everyStatement(line)
            match(ASYNC) -> Stmt.Async(parseBlockAsStmt(), line)
            match(SYNC) -> Stmt.Sync(parseBlockAsStmt(), line)
            match(TRY) -> tryCatchStatement(line)
            match(WITH) -> withStatement(line)
            match(RETURN) -> {
                val kw = previous()
                val value = if (!isAtStatementEnd()) expression() else null
                consumeStatementEnd()
                Stmt.Return(kw, value)
            }
            match(BREAK) -> {
                val kw = previous()
                consumeStatementEnd()
                Stmt.Break(kw)
            }
            match(CONTINUE) -> {
                val kw = previous()
                consumeStatementEnd()
                Stmt.Continue(kw)
            }
            else -> expressionOrTopLevelCall()
        }
    }

    private fun ifStatement(line: Int): Stmt {
        val cond = expression()
        val thenBranch = parseBlockAsStmt()
        skipTrivia()
        val elseBranch = when {
            match(ELIF) -> ifStatement(peek().line)
            match(ELSE) -> {
                if (match(IF)) ifStatement(peek().line) else parseBlockAsStmt()
            }
            else -> null
        }
        return Stmt.If(cond, thenBranch, elseBranch, line)
    }

    private fun parseIfStatement(line: Int): Stmt {
        val cond = expression()
        val thenBranch = parseBlockAsStmt()
        skipTrivia()
        val elseBranch = if (match(ELSE)) {
            if (match(IF)) parseIfStatement(peek().line) else parseBlockAsStmt()
        } else null
        return Stmt.ParseIf(cond, thenBranch, elseBranch, line)
    }

    private fun matchStatement(line: Int): Stmt {
        val subject = expression()
        val cases = mutableListOf<Stmt.MatchCase>()
        var defaultBranch: Stmt? = null
        if (mode == SyntaxMode.PYTHON) {
            consume(COLON, "Expected ':' after match expression.")
            consume(NEWLINE, "Expected newline after ':'.")
            consume(INDENT, "Expected indented match cases.")
        } else {
            consume(LEFT_BRACE, "Expected '{' after switch expression.")
        }
        skipTrivia()
        while (!isAtEnd() && !checkBlockEnd()) {
            when {
                match(CASE) -> {
                    if (check(IDENTIFIER) && peek().lexeme == "_") {
                        advance()
                        defaultBranch = parseBlockAsStmt()
                    } else {
                        val patterns = mutableListOf<Expr>()
                        do {
                            patterns.add(expression())
                        } while (match(COMMA))
                        val body = parseBlockAsStmt()
                        cases.add(Stmt.MatchCase(patterns, body))
                    }
                }
                match(DEFAULT) -> {
                    defaultBranch = parseBlockAsStmt()
                }
                else -> throw error(peek(), "Expected 'case' or 'default' inside match/switch block.")
            }
            skipTrivia()
        }
        consumeBlockEnd()
        return Stmt.Match(subject, cases, defaultBranch, line)
    }

    private fun whileStatement(line: Int): Stmt {
        val cond = expression()
        val body = parseBlockAsStmt()
        return Stmt.While(cond, body, isDoWhile = false, line = line)
    }

    private fun doWhileStatement(line: Int): Stmt {
        val body = parseBlockAsStmt()
        skipTrivia()
        consume(WHILE, "Expected 'while' after 'do' block.")
        val cond = expression()
        consumeStatementEnd()
        return Stmt.While(cond, body, isDoWhile = true, line = line)
    }

    private fun repeatStatement(line: Int): Stmt {
        val count = expression()
        val body = parseBlockAsStmt()
        return Stmt.Repeat(count, body, line)
    }

    private fun forStatement(line: Int): Stmt {
        val hasParen = match(LEFT_PAREN)
        match(CONST, LET, VAR)
        val varName = consume(IDENTIFIER, "Expected loop variable name.")
        if (!match(IN, OF)) {
            throw error(peek(), "Expected 'in' or 'of' in for-each loop.")
        }
        val iterable = expression()
        if (hasParen) consume(RIGHT_PAREN, "Expected ')' after for-loop header.")
        val body = parseBlockAsStmt()
        return Stmt.ForEach(varName, iterable, body, line)
    }

    private fun loopMinecraftStatement(line: Int): Stmt {
        return when {
            match(BLOCKS) -> {
                consume(IN, "Expected 'in' after 'loop blocks'.")
                val pos1 = expression()
                consume(COMMA, "Expected ',' between pos1 and pos2.")
                val pos2 = expression()
                val varName = if (match(AS)) consume(IDENTIFIER, "Expected variable name after 'as'.")
                else Token(IDENTIFIER, "block", null, line, 1)
                val body = parseBlockAsStmt()
                Stmt.LoopBlocks(pos1, pos2, varName, isAsync = false, body = body, line = line)
            }
            match(ENTITIES) -> {
                consume(IN, "Expected 'in' after 'loop entities'.")
                val radius = expression()
                consume(AROUND, "Expected 'around' after radius.")
                val center = expression()
                val varName = if (match(AS)) consume(IDENTIFIER, "Expected variable name after 'as'.")
                else Token(IDENTIFIER, "entity", null, line, 1)
                val body = parseBlockAsStmt()
                Stmt.LoopEntities(radius, center, varName, body, line)
            }
            else -> throw error(peek(), "Expected 'blocks' or 'entities' after 'loop'.")
        }
    }

    private fun everyStatement(line: Int): Stmt {
        val interval = expression()
        var duration: Expr? = null
        var whileCond: Expr? = null
        if (match(FOR)) duration = expression()
        if (match(WHILE)) whileCond = expression()
        val body = parseBlockAsStmt()
        return Stmt.Every(interval, duration, whileCond, body, line)
    }

    private fun tryCatchStatement(line: Int): Stmt {
        val tryBlock = parseBlockAsStmt()
        skipTrivia()
        var catchVar: Token? = null
        var catchBlock: Stmt? = null
        var finallyBlock: Stmt? = null
        if (match(CATCH, EXCEPT)) {
            if (match(LEFT_PAREN)) {
                catchVar = consume(IDENTIFIER, "Expected exception variable name.")
                consume(RIGHT_PAREN, "Expected ')' .")
            } else if (check(IDENTIFIER)) {
                catchVar = advance()
            }
            catchBlock = parseBlockAsStmt()
            skipTrivia()
        }
        if (match(FINALLY)) {
            finallyBlock = parseBlockAsStmt()
        }
        return Stmt.TryCatch(tryBlock, catchVar, catchBlock, finallyBlock, line)
    }

    private fun withStatement(line: Int): Stmt {
        val expr = expression()
        val alias = if (match(AS)) consume(IDENTIFIER, "Expected alias after 'as'.") else null
        val body = parseBlockAsStmt()
        return Stmt.WithContext(expr, alias, body, line)
    }

    private fun expressionOrTopLevelCall(): Stmt {
        val expr = expression()
        consumeStatementEnd()
        return Stmt.Expression(expr)
    }

    // =========================================================================
    // EXPRESSIONS (PRATT / PRECEDENCE CLIMBING)
    // =========================================================================

    private fun expression(): Expr = assignment()

    private fun assignment(): Expr {
        val expr = ternary()
        if (match(EQUAL, PLUS_EQUAL, MINUS_EQUAL, STAR_EQUAL, SLASH_EQUAL, PERCENT_EQUAL)) {
            val op = previous()
            val value = assignment()
            return when (expr) {
                is Expr.Variable -> Expr.Assign(expr.name, op, value)
                is Expr.GetProp -> Expr.SetProp(expr.target, expr.name, op, value)
                is Expr.GetIndex -> Expr.SetIndex(expr.target, expr.index, op, value, op.line)
                else -> throw error(op, "Invalid assignment target.")
            }
        }
        return expr
    }

    private fun ternary(): Expr {
        val expr = logicalOr()
        if (match(QUESTION)) {
            val thenBranch = expression()
            consume(COLON, "Expected ':' in ternary expression.")
            val elseBranch = ternary()
            return Expr.Ternary(expr, thenBranch, elseBranch, expr.line)
        }
        return expr
    }

    private fun logicalOr(): Expr {
        var expr = logicalAnd()
        while (match(OR)) {
            val op = previous()
            expr = Expr.Logical(expr, op, logicalAnd())
        }
        return expr
    }

    private fun logicalAnd(): Expr {
        var expr = equality()
        while (match(AND)) {
            val op = previous()
            expr = Expr.Logical(expr, op, equality())
        }
        return expr
    }

    private fun equality(): Expr {
        var expr = comparison()
        while (match(EQUAL_EQUAL, BANG_EQUAL)) {
            val op = previous()
            expr = Expr.Binary(expr, op, comparison())
        }
        return expr
    }

    private fun comparison(): Expr {
        var expr = term()
        while (match(LESS, LESS_EQUAL, GREATER, GREATER_EQUAL, IN)) {
            val op = previous()
            expr = Expr.Binary(expr, op, term())
        }
        return expr
    }

    private fun term(): Expr {
        var expr = factor()
        while (match(PLUS, MINUS)) {
            val op = previous()
            expr = Expr.Binary(expr, op, factor())
        }
        return expr
    }

    private fun factor(): Expr {
        var expr = power()
        while (match(STAR, SLASH, DOUBLE_SLASH, PERCENT)) {
            val op = previous()
            expr = Expr.Binary(expr, op, power())
        }
        return expr
    }

    private fun power(): Expr {
        val expr = unary()
        if (match(DOUBLE_STAR)) {
            val op = previous()
            return Expr.Binary(expr, op, power()) // Right-associative
        }
        return expr
    }

    private fun unary(): Expr {
        if (match(NOT, MINUS, PLUS)) {
            val op = previous()
            return Expr.Unary(op, unary())
        }
        return postfix()
    }

    private fun postfix(): Expr {
        var expr = primary()
        while (true) {
            expr = when {
                match(LEFT_PAREN) -> {
                    val paren = previous()
                    val args = parseCallArguments()
                    Expr.Call(expr, paren, args)
                }
                match(DOT) -> {
                    val name = consumeIdentifierOrKeyword("Expected property or method name after '.'.")
                    Expr.GetProp(expr, name, optional = false)
                }
                check(QUESTION) && checkNext(DOT) -> {
                    advance(); advance()
                    val name = consumeIdentifierOrKeyword("Expected property or method name after '?.'.")
                    Expr.GetProp(expr, name, optional = true)
                }
                match(LEFT_BRACKET) -> {
                    val bracket = previous()
                    val index = expression()
                    consume(RIGHT_BRACKET, "Expected ']' after index.")
                    Expr.GetIndex(expr, index, bracket.line)
                }
                else -> break
            }
        }
        return expr
    }

    private fun primary(): Expr {
        val token = peek()
        return when {
            match(BOOLEAN) -> Expr.Literal(NexoValue.Bool(previous().literal as Boolean), token.line)
            match(NUMBER) -> Expr.Literal(NexoValue.Num(previous().literal as Double), token.line)
            match(STRING) -> Expr.Literal(NexoValue.Str(previous().literal as String), token.line)
            match(FSTRING) -> parseInterpolatedFString(previous().literal as String, token.line)
            match(NULL) -> Expr.Literal(NexoValue.Null, token.line)
            // JS Arrow Function: () => { ... } or (a, b) => expr
            check(LEFT_PAREN) && isArrowFunctionAhead() -> parseArrowFunction(isAsync = false)
            check(ASYNC) && checkNext(LEFT_PAREN) -> {
                advance()
                parseArrowFunction(isAsync = true)
            }
            match(LEFT_PAREN) -> {
                val expr = expression()
                consume(RIGHT_PAREN, "Expected ')' after grouped expression.")
                expr
            }
            match(LEFT_BRACKET) -> parseListLiteral(token.line)
            match(LEFT_BRACE) -> parseMapLiteral(token.line)
            // Single-param JS Arrow Function without parens: e => { ... }
            check(IDENTIFIER) && checkNext(ARROW) -> {
                val param = advance()
                advance() // consume =>
                val body = parseArrowBody(param.line)
                Expr.Lambda(listOf(Expr.Param(param)), body, isAsync = false, line = param.line)
            }
            // Allow Minecraft keywords when invoked as functions/constructors (e.g., on(...), command(...), gui(...))
            match(IDENTIFIER, ON, EVENT, COMMAND, GUI, MENU, SCOREBOARD, RECIPE, PLACEHOLDER, EVERY, CONFIG) -> {
                Expr.Variable(previous())
            }
            else -> throw error(token, "Expected expression.")
        }
    }

    // =========================================================================
    // HELPERS: BLOCKS, ARGUMENTS, LAMBDAS, LITERALS
    // =========================================================================

    private fun parseBlockAsStmt(): Stmt {
        val line = peek().line
        return Stmt.Block(parseBlockStatements(), line)
    }

    private fun parseBlockStatements(): List<Stmt> {
        val statements = mutableListOf<Stmt>()
        if (mode == SyntaxMode.PYTHON) {
            consume(COLON, "Expected ':' before indented block.")
            if (!match(NEWLINE)) {
                // Single-line Python suite: if x: return 1
                statements.add(statement())
                return statements
            }
            skipTrivia()
            consume(INDENT, "Expected indented block.")
            while (!isAtEnd() && !check(DEDENT)) {
                statements.add(declaration())
                skipTrivia()
            }
            consume(DEDENT, "Expected dedent after block.")
        } else {
            consume(LEFT_BRACE, "Expected '{' before block.")
            skipTrivia()
            while (!isAtEnd() && !check(RIGHT_BRACE)) {
                statements.add(declaration())
                skipTrivia()
            }
            consume(RIGHT_BRACE, "Expected '}' after block.")
        }
        return statements
    }
    
    private fun parseCallArguments(): List<Expr.CallArg> {
        val args = mutableListOf<Expr.CallArg>()
        if (!check(RIGHT_PAREN)) {
            do {
                if (check(RIGHT_PAREN)) break // trailing comma support
                if ((check(IDENTIFIER) || check(PRIORITY)) && checkNext(EQUAL)) {
                    val argName = advance().lexeme
                    advance() // consume '='
                    args.add(Expr.CallArg(argName, expression()))
                } else {
                    args.add(Expr.CallArg(null, expression()))
                }
            } while (match(COMMA))
        }
        consume(RIGHT_PAREN, "Expected ')' after arguments.")
        return args
    }

    private fun parseParameterList(): List<Expr.Param> {
        consume(LEFT_PAREN, "Expected '(' for parameter list.")
        val params = mutableListOf<Expr.Param>()
        if (!check(RIGHT_PAREN)) {
            do {
                if (check(RIGHT_PAREN)) break
                val isVararg = match(STAR)
                val name = consume(IDENTIFIER, "Expected parameter name.")
                val defaultVal = if (match(EQUAL)) expression() else null
                params.add(Expr.Param(name, defaultVal, isVararg))
            } while (match(COMMA))
        }
        consume(RIGHT_PAREN, "Expected ')' after parameters.")
        return params
    }

    private fun parseArrowFunction(isAsync: Boolean): Expr {
        val line = peek().line
        val params = parseParameterList()
        consume(ARROW, "Expected '=>' in arrow function.")
        val body = parseArrowBody(line)
        return Expr.Lambda(params, body, isAsync, line)
    }

    private fun parseArrowBody(line: Int): List<Stmt> {
        return if (check(LEFT_BRACE)) {
            parseBlockStatements()
        } else {
            listOf(Stmt.Return(Token(RETURN, "return", null, line, 1), expression()))
        }
    }

    private fun isArrowFunctionAhead(): Boolean {
        var depth = 0
        var idx = current
        while (idx < tokens.size) {
            when (tokens[idx].type) {
                LEFT_PAREN -> depth++
                RIGHT_PAREN -> {
                    depth--
                    if (depth == 0) {
                        return idx + 1 < tokens.size && tokens[idx + 1].type == ARROW
                    }
                }
                EOF -> return false
                else -> Unit
            }
            idx++
        }
        return false
    }

    private fun parseListLiteral(line: Int): Expr {
        val elements = mutableListOf<Expr>()
        if (!check(RIGHT_BRACKET)) {
            do {
                if (check(RIGHT_BRACKET)) break
                elements.add(expression())
            } while (match(COMMA))
        }
        consume(RIGHT_BRACKET, "Expected ']' after list literal.")
        return Expr.ListLiteral(elements, line)
    }

    private fun parseMapLiteral(line: Int): Expr {
        val entries = mutableListOf<Pair<Expr, Expr>>()
        if (!check(RIGHT_BRACE)) {
            do {
                if (check(RIGHT_BRACE)) break
                val key = if (check(IDENTIFIER) && checkNext(COLON)) {
                    val tok = advance()
                    Expr.Literal(NexoValue.Str(tok.lexeme), tok.line)
                } else {
                    expression()
                }
                consume(COLON, "Expected ':' between map key and value.")
                val value = expression()
                entries.add(key to value)
            } while (match(COMMA))
        }
        consume(RIGHT_BRACE, "Expected '}' after map literal.")
        return Expr.MapLiteral(entries, line)
    }

    private fun parseInterpolatedFString(raw: String, line: Int): Expr {
        val parts = mutableListOf<Expr>()
        val literalBuf = StringBuilder()
        var i = 0

        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '{') {
                if (i + 1 < raw.length && raw[i + 1] == '{') {
                    literalBuf.append('{')
                    i += 2
                    continue
                }
                if (literalBuf.isNotEmpty()) {
                    parts.add(Expr.Literal(NexoValue.Str(literalBuf.toString()), line))
                    literalBuf.clear()
                }
                val closeIdx = findMatchingBrace(raw, i)
                if (closeIdx == -1) {
                    throw ParseException("Unterminated '{' in f-string.", Token(FSTRING, raw, raw, line, 1))
                }
                val exprSrc = raw.substring(i + 1, closeIdx)
                val subTokens = when (mode) {
                    SyntaxMode.PYTHON -> PythonLexer(exprSrc).tokenize()
                    SyntaxMode.JAVASCRIPT -> JsLexer(exprSrc).tokenize()
                }
                val subStmts = Parser(subTokens, mode).parse()
                val exprStmt = subStmts.firstOrNull() as? Stmt.Expression
                    ?: throw ParseException("Expected expression inside f-string {...}.", Token(FSTRING, exprSrc, exprSrc, line, 1))
                parts.add(exprStmt.expr)
                i = closeIdx + 1
            } else if (ch == '}' && i + 1 < raw.length && raw[i + 1] == '}') {
                literalBuf.append('}')
                i += 2
            } else {
                literalBuf.append(ch)
                i++
            }
        }

        if (literalBuf.isNotEmpty()) {
            parts.add(Expr.Literal(NexoValue.Str(literalBuf.toString()), line))
        }

        return Expr.InterpolatedString(parts, line)
    }

    private fun findMatchingBrace(src: String, openIndex: Int): Int {
        var depth = 0
        for (idx in openIndex until src.length) {
            when (src[idx]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return idx
                }
            }
        }
        return -1
    }

    private fun extractFirstString(args: List<Expr.CallArg>, decorator: Token): String {
        val lit = args.firstOrNull()?.value as? Expr.Literal
            ?: throw error(decorator, "@${decorator.lexeme} expects a string literal as its first argument.")
        return lit.value.asString()
    }

    private fun extractOptionsMap(args: List<Expr.CallArg>, startIndex: Int): Map<String, Expr> {
        val map = mutableMapOf<String, Expr>()
        for (i in startIndex until args.size) {
            val arg = args[i]
            if (arg.name != null) {
                map[arg.name] = arg.value
            } else if (arg.value is Expr.MapLiteral) {
                for ((k, v) in arg.value.entries) {
                    val keyStr = (k as? Expr.Literal)?.value?.asString() ?: continue
                    map[keyStr] = v
                }
            }
        }
        return map
    }

    private fun extractStringMap(args: List<Expr.CallArg>): Map<String, String> =
        extractOptionsMap(args, 0).mapValues { (_, v) ->
            (v as? Expr.Literal)?.value?.asString() ?: v.toString()
        }

    private fun configBlock(line: Int): Stmt {
        val entries = mutableListOf<Stmt>()
        if (mode == SyntaxMode.PYTHON) {
            consume(COLON, "Expected ':' after config block.")
            consume(NEWLINE, "Expected newline after ':'.")
            consume(INDENT, "Expected indented config entries.")
            while (!isAtEnd() && !check(DEDENT)) {
                skipTrivia()
                if (check(DEDENT) || isAtEnd()) break
                entries.add(parseConfigEntry())
                skipTrivia()
            }
            consume(DEDENT, "Expected dedent after config block.")
        } else {
            consume(LEFT_BRACE, "Expected '{' after config block.")
            while (!isAtEnd() && !check(RIGHT_BRACE)) {
                skipTrivia()
                if (check(RIGHT_BRACE) || isAtEnd()) break
                entries.add(parseConfigEntry())
                skipTrivia()
            }
            consume(RIGHT_BRACE, "Expected '}' after config block.")
        }
        return Stmt.Block(entries, line)
    }

    private fun parseConfigEntry(): Stmt.ConfigEntry {
        val keyToken = consumeStringOrIdent("Expected config key.")
        val key = if (keyToken.type == STRING) keyToken.literal as String else keyToken.lexeme
        if (!match(EQUAL, COLON)) {
            throw error(peek(), "Expected '=' or ':' after config key '$key'.")
        }
        val defaultExpr = expression()
        consumeStatementEnd()
        return Stmt.ConfigEntry(key, defaultExpr, keyToken.line)
    }

    // =========================================================================
    // TOKEN STREAM NAVIGATION
    // =========================================================================

    private fun skipTrivia() {
        while (match(NEWLINE, SEMICOLON)) { /* skip empty lines and extra semicolons */ }
    }

    private fun consumeStatementEnd() {
        if (isAtEnd() || check(DEDENT) || check(RIGHT_BRACE)) return
        if (match(NEWLINE, SEMICOLON)) {
            skipTrivia()
            return
        }
        if (mode == SyntaxMode.JAVASCRIPT) return // ASI (Automatic Semicolon Insertion)
        throw error(peek(), "Expected end of statement (newline or ';').")
    }

    private fun isAtStatementEnd(): Boolean =
        isAtEnd() || check(NEWLINE) || check(SEMICOLON) || check(DEDENT) || check(RIGHT_BRACE)

    private fun checkBlockEnd(): Boolean =
        if (mode == SyntaxMode.PYTHON) check(DEDENT) else check(RIGHT_BRACE)

    private fun consumeBlockEnd() {
        if (mode == SyntaxMode.PYTHON) consume(DEDENT, "Expected dedent at end of block.")
        else consume(RIGHT_BRACE, "Expected '}' at end of block.")
    }

    private fun consumeStringOrIdent(message: String): Token {
        if (match(STRING, IDENTIFIER)) return previous()
        throw error(peek(), message)
    }

    private fun consumeIdentifierOrKeyword(message: String): Token {
        val tok = peek()
        if (tok.type == IDENTIFIER || tok.lexeme.firstOrNull()?.isLetter() == true) {
            return advance()
        }
        throw error(tok, message)
    }

    private fun match(vararg types: TokenType): Boolean {
        for (type in types) {
            if (check(type)) {
                advance()
                return true
            }
        }
        return false
    }

    private fun consume(type: TokenType, message: String): Token {
        if (check(type)) return advance()
        throw error(peek(), message)
    }

    private fun check(type: TokenType): Boolean = !isAtEnd() && peek().type == type

    private fun checkNext(type: TokenType): Boolean =
        current + 1 < tokens.size && tokens[current + 1].type == type

    private fun advance(): Token {
        if (!isAtEnd()) current++
        return previous()
    }

    private fun isAtEnd(): Boolean = peek().type == EOF

    private fun peek(): Token = tokens[current]

    private fun previous(): Token = tokens[current - 1]

    private fun error(token: Token, message: String): ParseException = ParseException(message, token)
}
