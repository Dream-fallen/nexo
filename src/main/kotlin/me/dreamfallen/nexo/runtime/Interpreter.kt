// Executes AST nodes and handles operator overloading
package me.dreamfallen.nexo.runtime

import me.dreamfallen.nexo.lang.ast.Expr
import me.dreamfallen.nexo.lang.ast.Stmt
import me.dreamfallen.nexo.lang.lexer.Token
import me.dreamfallen.nexo.lang.lexer.TokenType.*
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.floor
import kotlin.math.pow

class Interpreter(
    private val plugin: JavaPlugin,
    val globals: Environment,
    val scriptContext: ScriptContext
) {
    companion object {
        @Volatile
        var MAX_LOOP_ITERATIONS = 100_000

         private val DURATION_REGEX = Regex(
        """^(\d+(?:\.\d+)?)\s*(t|tick|ticks|ms|s|sec|second|seconds|m|min|minute|minutes|h|hr|hour|hours)?$"""
         )
        private class RefCountedLock {
            val lock = ReentrantLock()
            val refs = java.util.concurrent.atomic.AtomicInteger(0)
        }
        private val namedLocks = ConcurrentHashMap<String, RefCountedLock>()

    }

    // Control-flow unwind signals
    private class ReturnSignal(val value: NexoValue) : RuntimeException(null, null, false, false)
    private object BreakSignal : RuntimeException(null, null, false, false)
    private object ContinueSignal : RuntimeException(null, null, false, false)

    fun executeBlock(statements: List<Stmt>, env: Environment) {
        for (stmt in statements) {
            execute(stmt, env)
        }
    }

    fun execute(stmt: Stmt, env: Environment) {
        when (stmt) {
            is Stmt.UsingDirective,
            is Stmt.NamespaceDirective,
            is Stmt.AutoReloadDirective,
            is Stmt.MetadataDirective -> Unit // Handled during ScriptManager pre-pass

            is Stmt.RequireModule -> scriptContext.loadModule(stmt, env)

            is Stmt.RequireDependency -> {
                for (reqPlugin in stmt.plugins) {
                    if (!Bukkit.getPluginManager().isPluginEnabled(reqPlugin)) {
                        throw ScriptSkipException("Missing required plugin '$reqPlugin'")
                    }
                }
            }

            is Stmt.ImportScript -> scriptContext.importScript(stmt, env)

            is Stmt.ConfigEntry -> {
                val defaultVal = evaluate(stmt.defaultValue, env)
                val resolved = scriptContext.resolveConfig(stmt.key, defaultVal)
                env.define(stmt.key, resolved)
            }

            is Stmt.Expression -> evaluate(stmt.expr, env)

            is Stmt.VarDecl -> {
                val value = stmt.initializer?.let { evaluate(it, env) } ?: NexoValue.Null
                env.define(stmt.name.lexeme, value, stmt.isConst, stmt.storageKind)
                if (stmt.isExported) {
                    scriptContext.exports[stmt.name.lexeme] = value
                }
            }

            is Stmt.Block -> {
                val blockEnv = Environment(env)
                executeBlock(stmt.statements, blockEnv)
            }

            is Stmt.If -> {
                if (evaluate(stmt.condition, env).isTruthy()) {
                    execute(stmt.thenBranch, env)
                } else if (stmt.elseBranch != null) {
                    execute(stmt.elseBranch, env)
                }
            }

            is Stmt.ParseIf -> {
                if (evaluate(stmt.condition, env).isTruthy()) {
                    execute(stmt.thenBranch, env)
                } else if (stmt.elseBranch != null) {
                    execute(stmt.elseBranch, env)
                }
            }

            is Stmt.Match -> {
                val subject = evaluate(stmt.subject, env)
                var matched = false
                for (case in stmt.cases) {
                    if (case.patterns.any { valuesEqual(subject, evaluate(it, env)) }) {
                        execute(case.body, env)
                        matched = true
                        break
                    }
                }
                if (!matched && stmt.defaultBranch != null) {
                    execute(stmt.defaultBranch, env)
                }
            }

            is Stmt.While -> {
                var iterations = 0
                if (stmt.isDoWhile) {
                    do {
                        guardLoop(++iterations, stmt.line)
                        try {
                            execute(stmt.body, env)
                        } catch (_: BreakSignal) {
                            break
                        } catch (_: ContinueSignal) {
                            // proceed to condition check
                        }
                    } while (evaluate(stmt.condition, env).isTruthy())
                } else {
                    while (evaluate(stmt.condition, env).isTruthy()) {
                        guardLoop(++iterations, stmt.line)
                        try {
                            execute(stmt.body, env)
                        } catch (_: BreakSignal) {
                            break
                        } catch (_: ContinueSignal) {
                            continue
                        }
                    }
                }
            }

            is Stmt.Repeat -> {
                val count = evaluate(stmt.count, env).asDouble("repeat count").toInt()
                for (i in 0 until count) {
                    guardLoop(i + 1, stmt.line)
                    try {
                        execute(stmt.body, env)
                    } catch (_: BreakSignal) {
                        break
                    } catch (_: ContinueSignal) {
                        continue
                    }
                }
            }

            is Stmt.ForEach -> {
                val iterable = evaluate(stmt.iterable, env)
                val items: Iterable<NexoValue> = when (iterable) {
                    is NexoValue.ListVal -> iterable.elements
                    is NexoValue.MapVal -> iterable.entries.keys.map { NexoValue.Str(it) }
                    is NexoValue.Str -> iterable.value.map { NexoValue.Str(it.toString()) }
                    else -> throw NexoRuntimeException(
                        "Object of type ${iterable::class.simpleName} is not iterable.",
                        stmt.line
                    )
                }
                var iterations = 0
                for (item in items) {
                    guardLoop(++iterations, stmt.line)
                    val loopEnv = Environment(env)
                    loopEnv.define(stmt.variable.lexeme, item)
                    try {
                        execute(stmt.body, loopEnv)
                    } catch (_: BreakSignal) {
                        break
                    } catch (_: ContinueSignal) {
                        continue
                    }
                }
            }

            is Stmt.LoopBlocks -> {
                val p1 = extractLocation(evaluate(stmt.pos1, env), stmt.line)
                val p2 = extractLocation(evaluate(stmt.pos2, env), stmt.line)
                val world = p1.world
                    ?: throw NexoRuntimeException("World cannot be null in loop blocks.", stmt.line)

                val minX = minOf(p1.blockX, p2.blockX)
                val maxX = maxOf(p1.blockX, p2.blockX)
                val minY = minOf(p1.blockY, p2.blockY)
                val maxY = maxOf(p1.blockY, p2.blockY)
                val minZ = minOf(p1.blockZ, p2.blockZ)
                val maxZ = maxOf(p1.blockZ, p2.blockZ)

                var count = 0
                outer@ for (x in minX..maxX) {
                    for (y in minY..maxY) {
                        for (z in minZ..maxZ) {
                            guardLoop(++count, stmt.line)
                            val loopEnv = Environment(env)
                            loopEnv.define(
                                stmt.variable.lexeme,
                                scriptContext.wrapBukkit(world.getBlockAt(x, y, z))
                            )
                            try {
                                execute(stmt.body, loopEnv)
                            } catch (_: BreakSignal) {
                                break@outer
                            } catch (_: ContinueSignal) {
                                continue
                            }
                        }
                    }
                }
            }

            is Stmt.LoopEntities -> {
                val radius = evaluate(stmt.radius, env).asDouble("radius")
                val center = extractLocation(evaluate(stmt.center, env), stmt.line)
                val world = center.world
                    ?: throw NexoRuntimeException("World cannot be null in loop entities.", stmt.line)
                val nearby = world.getNearbyEntities(center, radius, radius, radius)

                for (entity in nearby) {
                    val loopEnv = Environment(env)
                    loopEnv.define(stmt.variable.lexeme, scriptContext.wrapBukkit(entity))
                    try {
                        execute(stmt.body, loopEnv)
                    } catch (_: BreakSignal) {
                        break
                    } catch (_: ContinueSignal) {
                        continue
                    }
                }
            }

            is Stmt.Break -> throw BreakSignal
            is Stmt.Continue -> throw ContinueSignal
            is Stmt.Return -> throw ReturnSignal(
                stmt.value?.let { evaluate(it, env) } ?: NexoValue.Null
            )

            is Stmt.TryCatch -> {
                try {
                    execute(stmt.tryBlock, env)
                } catch (signal: ReturnSignal) {
                    throw signal
                } catch (signal: BreakSignal) {
                    throw signal
                } catch (signal: ContinueSignal) {
                    throw signal
                } catch (ex: Exception) {
                    if (stmt.catchBlock != null) {
                        val catchEnv = Environment(env)
                        if (stmt.catchVar != null) {
                            catchEnv.define(
                                stmt.catchVar.lexeme,
                                NexoValue.Str(ex.message ?: ex.toString())
                            )
                        }
                        execute(stmt.catchBlock, catchEnv)
                    }
                } finally {
                    stmt.finallyBlock?.let { execute(it, env) }
                }
            }
            is Stmt.WithContext -> {
                val ctxVal = evaluate(stmt.contextExpr, env)
                val lockName = (ctxVal as? NexoValue.Str)?.value
                if (lockName != null && lockName.startsWith("lock:")) {
                    val entry = namedLocks.computeIfAbsent(lockName) { RefCountedLock() }
                    entry.refs.incrementAndGet()
                    try {
                        entry.lock.withLock {
                            execute(stmt.body, env)
                        }
                    } finally {
                        if (entry.refs.decrementAndGet() <= 0) {
                            namedLocks.remove(lockName, entry)
                        }
                    }
                } else {
                    val scoped = Environment(env)
                    if (stmt.alias != null) {
                        scoped.define(stmt.alias.lexeme, ctxVal)
                    }
                    execute(stmt.body, scoped)
                }
            }

            
            is Stmt.Delay -> {
                val ticks = parseTicks(evaluate(stmt.durationExpr, env), stmt.line)
                val capturedEnv = Environment(env)
                val task = Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                    try {
                        execute(stmt.body, capturedEnv)
                    } catch (e: Exception) {
                        plugin.logger.warning(
                            "[Nexo:${scriptContext.scriptName}] Error in delayed block: ${e.message}"
                        )
                    }
                }, ticks)
                scriptContext.trackTask(task.taskId)
            }

            is Stmt.Every -> {
                val intervalTicks = parseTicks(
                    evaluate(stmt.intervalExpr, env),
                    stmt.line
                ).coerceAtLeast(1L)
                val maxTicks = stmt.durationExpr?.let {
                    parseTicks(evaluate(it, env), stmt.line)
                }
                var elapsedTicks = 0L
                val capturedEnv = Environment(env)
                val taskHolder = object {
                    @Volatile
                    var id: Int = -1
                }

                val task = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
                    elapsedTicks += intervalTicks
                    if (maxTicks != null && elapsedTicks > maxTicks) {
                        if (taskHolder.id != -1) Bukkit.getScheduler().cancelTask(taskHolder.id)
                        return@Runnable
                    }

                    if (stmt.whileCondition != null) {
                        val condMet = try {
                            evaluate(stmt.whileCondition, capturedEnv).isTruthy()
                        } catch (e: Exception) {
                            if (taskHolder.id != -1) Bukkit.getScheduler().cancelTask(taskHolder.id)
                            plugin.logger.warning(
                                "[Nexo:${scriptContext.scriptName}] Error evaluating every-while condition (line ${stmt.line}): ${e.message}"
                            )
                            return@Runnable
                        }
                        if (!condMet) {
                            if (taskHolder.id != -1) Bukkit.getScheduler().cancelTask(taskHolder.id)
                            return@Runnable
                        }
                    }

                    try {
                        execute(stmt.body, capturedEnv)
                    } catch (_: BreakSignal) {
                        if (taskHolder.id != -1) Bukkit.getScheduler().cancelTask(taskHolder.id)
                    } catch (e: Exception) {
                        plugin.logger.warning(
                            "[Nexo:${scriptContext.scriptName}] Error in every-timer (line ${stmt.line}): ${e.message}"
                        )
                    }
                }, intervalTicks, intervalTicks)

                taskHolder.id = task.taskId
                scriptContext.trackTask(task.taskId)
            }

            is Stmt.Async -> {
                val capturedEnv = Environment(env)
                val task = Bukkit.getScheduler().runTaskAsynchronously(plugin, Runnable {
                    try {
                        execute(stmt.body, capturedEnv)
                    } catch (e: Exception) {
                        plugin.logger.warning(
                            "[Nexo:${scriptContext.scriptName}] Error in async block: ${e.message}"
                        )
                    }
                })
                scriptContext.trackTask(task.taskId)
            }

            is Stmt.Sync -> {
                val capturedEnv = Environment(env)
                if (Bukkit.isPrimaryThread()) {
                    execute(stmt.body, capturedEnv)
                } else {
                    val task = Bukkit.getScheduler().runTask(plugin, Runnable {
                        try {
                            execute(stmt.body, capturedEnv)
                        } catch (e: Exception) {
                            plugin.logger.warning(
                                "[Nexo:${scriptContext.scriptName}] Error in sync block: ${e.message}"
                            )
                        }
                    })
                    scriptContext.trackTask(task.taskId)
                }
            }

            is Stmt.FunctionDecl -> {
                val fn = createFunction(
                    stmt.name.lexeme,
                    stmt.params,
                    stmt.body,
                    stmt.isAsync,
                    env
                )
                env.define(stmt.name.lexeme, fn)
                if (stmt.isExported) {
                    scriptContext.exports[stmt.name.lexeme] = fn
                }
            }

            is Stmt.ClassDecl -> {
                val constructor = NexoValue.Func(
                    stmt.name.lexeme
                ) { _, args, namedArgs ->
                    val instanceFields = mutableMapOf<String, NexoValue>()
                    val instanceEnv = Environment(env)

                    for (field in stmt.fields) {
                        val initVal = namedArgs[field.name.lexeme]
                            ?: field.initializer?.let { evaluate(it, instanceEnv) }
                            ?: NexoValue.Null
                        instanceFields[field.name.lexeme] = initVal
                    }

                    object : NexoValue.BoundObject(stmt.name.lexeme) {
                        override fun getProperty(name: String): NexoValue? {
                            if (instanceFields.containsKey(name)) {
                                return instanceFields[name]
                            }

                            val method = stmt.methods.find { it.name.lexeme == name }
                                ?: return null
                            val selfInstance = this
                            val selfEnv = Environment(env).apply {
                                define("self", selfInstance)
                                define("this", selfInstance)
                            }
                            return createFunction(
                                name,
                                method.params,
                                method.body,
                                method.isAsync,
                                selfEnv
                            )
                        }

                        override fun setProperty(name: String, value: NexoValue) {
                            instanceFields[name] = value
                        }
                    }
                }

                env.define(stmt.name.lexeme, constructor)
            }

            // Declarative Bukkit Registrations delegated cleanly to ScriptContext bridges
            is Stmt.EventDecl -> scriptContext.registerEvent(stmt, this, env)
            is Stmt.CommandDecl -> scriptContext.registerCommand(stmt, this, env)
            is Stmt.SubcommandDecl -> scriptContext.registerSubcommand(stmt, this, env)
            is Stmt.TabCompleteDecl -> scriptContext.registerTabComplete(stmt, this, env)
            is Stmt.GuiDecl -> scriptContext.registerGui(stmt, this, env)
            is Stmt.ScoreboardDecl -> scriptContext.registerScoreboard(stmt, this, env)
            is Stmt.RecipeDecl -> scriptContext.registerRecipe(stmt, this, env)
            is Stmt.PlaceholderDecl -> scriptContext.registerPlaceholder(stmt, this, env)
        }
    }

    // =========================================================================
    // EXPRESSION EVALUATION
    // =========================================================================

    fun evaluate(expr: Expr, env: Environment): NexoValue {
        return when (expr) {
            is Expr.Literal -> expr.value
            is Expr.ListLiteral -> NexoValue.ListVal(
                expr.elements.map { evaluate(it, env) }.toMutableList()
            )
            is Expr.MapLiteral -> {
                val map = LinkedHashMap<String, NexoValue>()
                for ((k, v) in expr.entries) {
                    map[evaluate(k, env).asString()] = evaluate(v, env)
                }
                NexoValue.MapVal(map)
            }
            is Expr.InterpolatedString -> {
                NexoValue.Str(
                    expr.parts.joinToString("") { evaluate(it, env).asString() }
                )
            }
            is Expr.Variable -> env.get(expr.name.lexeme)

            is Expr.Assign -> {
                val rhs = evaluate(expr.value, env)
                val finalVal = if (expr.operator.type == EQUAL) {
                    rhs
                } else {
                    applyCompoundOp(
                        env.get(expr.name.lexeme),
                        expr.operator,
                        rhs
                    )
                }
                env.assign(expr.name.lexeme, finalVal)
                finalVal
            }

            is Expr.GetProp -> {
                val target = evaluate(expr.target, env)
                if (target is NexoValue.Null && expr.optional) {
                    return NexoValue.Null
                }
                resolveProperty(target, expr.name.lexeme, expr.line)
            }

            is Expr.SetProp -> {
                val target = evaluate(expr.target, env)
                val rhs = evaluate(expr.value, env)
                val finalVal = if (expr.operator.type == EQUAL) {
                    rhs
                } else {
                    applyCompoundOp(
                        resolveProperty(target, expr.name.lexeme, expr.line),
                        expr.operator,
                        rhs
                    )
                }
                when (target) {
                    is NexoValue.BoundObject ->
                        target.setProperty(expr.name.lexeme, finalVal)
                    is NexoValue.MapVal ->
                        target.entries[expr.name.lexeme] = finalVal
                    else -> throw NexoRuntimeException(
                        "Cannot set property '${expr.name.lexeme}' on ${target::class.simpleName}.",
                        expr.line
                    )
                }
                finalVal
            }

            is Expr.GetIndex -> {
                val target = evaluate(expr.target, env)
                val index = evaluate(expr.index, env)
                when (target) {
                    is NexoValue.ListVal -> {
                        val rawIdx = index.asDouble("list index").toInt()
                        val idx =
                            if (rawIdx < 0) target.elements.size + rawIdx else rawIdx
                        target.elements.getOrElse(idx) {
                            throw NexoRuntimeException(
                                "List index $rawIdx out of bounds (size ${target.elements.size}).",
                                expr.line
                            )
                        }
                    }
                    is NexoValue.MapVal ->
                        target.entries[index.asString()] ?: NexoValue.Null
                    is NexoValue.Str -> {
                        val rawIdx = index.asDouble("string index").toInt()
                        val idx =
                            if (rawIdx < 0) target.value.length + rawIdx else rawIdx
                        if (idx !in target.value.indices) {
                            throw NexoRuntimeException(
                                "String index $rawIdx out of bounds.",
                                expr.line
                            )
                        }
                        NexoValue.Str(target.value[idx].toString())
                    }
                    else -> throw NexoRuntimeException(
                        "Type ${target::class.simpleName} does not support indexing.",
                        expr.line
                    )
                }
            }

            is Expr.SetIndex -> {
                val target = evaluate(expr.target, env)
                val index = evaluate(expr.index, env)
                val rhs = evaluate(expr.value, env)
                when (target) {
                    is NexoValue.ListVal -> {
                        val rawIdx = index.asDouble("list index").toInt()
                        val idx =
                            if (rawIdx < 0) target.elements.size + rawIdx else rawIdx
                        if (idx !in target.elements.indices) {
                            throw NexoRuntimeException(
                                "List index $rawIdx out of bounds.",
                                expr.line
                            )
                        }
                        val finalVal = if (expr.operator.type == EQUAL) {
                            rhs
                        } else {
                            applyCompoundOp(
                                target.elements[idx],
                                expr.operator,
                                rhs
                            )
                        }
                        target.elements[idx] = finalVal
                        finalVal
                    }
                    is NexoValue.MapVal -> {
                        val key = index.asString()
                        val currentVal = target.entries[key] ?: NexoValue.Null
                        val finalVal = if (expr.operator.type == EQUAL) {
                            rhs
                        } else {
                            applyCompoundOp(currentVal, expr.operator, rhs)
                        }
                        target.entries[key] = finalVal
                        finalVal
                    }
                    else -> throw NexoRuntimeException(
                        "Type ${target::class.simpleName} does not support index assignment.",
                        expr.line
                    )
                }
            }

            is Expr.Unary -> {
                val right = evaluate(expr.right, env)
                when (expr.operator.type) {
                    NOT -> NexoValue.Bool(!right.isTruthy())
                    MINUS -> NexoValue.Num(-right.asDouble("unary '-'"))
                    PLUS -> NexoValue.Num(+right.asDouble("unary '+'"))
                    else -> throw NexoRuntimeException(
                        "Unsupported unary operator '${expr.operator.lexeme}'.",
                        expr.line
                    )
                }
            }

            is Expr.Logical -> {
                val left = evaluate(expr.left, env)
                if (expr.operator.type == OR) {
                    if (left.isTruthy()) left else evaluate(expr.right, env)
                } else {
                    if (!left.isTruthy()) left else evaluate(expr.right, env)
                }
            }

            is Expr.Ternary -> {
                if (evaluate(expr.condition, env).isTruthy()) {
                    evaluate(expr.thenBranch, env)
                } else {
                    evaluate(expr.elseBranch, env)
                }
            }

            is Expr.Binary -> evaluateBinary(expr, env)

            is Expr.Call -> {
                val callee = evaluate(expr.callee, env)
                val posArgs = mutableListOf<NexoValue>()
                val namedArgs = LinkedHashMap<String, NexoValue>()
                for (arg in expr.arguments) {
                    val evaluated = evaluate(arg.value, env)
                    if (arg.name != null) {
                        namedArgs[arg.name] = evaluated
                    } else {
                        posArgs.add(evaluated)
                    }
                }
                invokeCallable(callee, posArgs, namedArgs, expr.line)
            }

            is Expr.Lambda -> createFunction(
                "",
                expr.params,
                expr.body,
                expr.isAsync,
                env
            )
        }
    }

    private fun evaluateBinary(
        expr: Expr.Binary,
        env: Environment
    ): NexoValue {
        val left = evaluate(expr.left, env)
        val right = evaluate(expr.right, env)

        return when (expr.operator.type) {
            PLUS -> when {
                left is NexoValue.Str || right is NexoValue.Str ->
                    NexoValue.Str(left.asString() + right.asString())
                left is NexoValue.ListVal && right is NexoValue.ListVal ->
                    NexoValue.ListVal(
                        (left.elements + right.elements).toMutableList()
                    )
                left is NexoValue.Vec3 && right is NexoValue.Vec3 ->
                    NexoValue.Vec3(
                        org.joml.Vector3d(left.value).add(right.value)
                    )
                else ->
                    NexoValue.Num(left.asDouble() + right.asDouble())
            }

            MINUS -> when {
                left is NexoValue.Vec3 && right is NexoValue.Vec3 ->
                    NexoValue.Vec3(
                        org.joml.Vector3d(left.value).sub(right.value)
                    )
                else ->
                    NexoValue.Num(left.asDouble() - right.asDouble())
            }

            STAR -> when {
                left is NexoValue.Str && right is NexoValue.Num ->
                    NexoValue.Str(
                        left.value.repeat(right.asInt().coerceAtLeast(0))
                    )
                left is NexoValue.Vec3 && right is NexoValue.Num ->
                    NexoValue.Vec3(
                        org.joml.Vector3d(left.value).mul(right.value)
                    )
                else ->
                    NexoValue.Num(left.asDouble() * right.asDouble())
            }

            SLASH -> {
                val denom = right.asDouble()
                if (denom == 0.0) {
                    throw NexoRuntimeException("Division by zero.", expr.line)
                }
                NexoValue.Num(left.asDouble() / denom)
            }

            DOUBLE_SLASH -> {
                val denom = right.asDouble()
                if (denom == 0.0) {
                    throw NexoRuntimeException("Floor division by zero.", expr.line)
                }
                NexoValue.Num(floor(left.asDouble() / denom))
            }

            PERCENT ->
                NexoValue.Num(left.asDouble() % right.asDouble())

            DOUBLE_STAR ->
                NexoValue.Num(left.asDouble().pow(right.asDouble()))

            EQUAL_EQUAL ->
                NexoValue.Bool(valuesEqual(left, right))

            BANG_EQUAL ->
                NexoValue.Bool(!valuesEqual(left, right))

            LESS ->
                NexoValue.Bool(left.asDouble() < right.asDouble())

            LESS_EQUAL ->
                NexoValue.Bool(left.asDouble() <= right.asDouble())

            GREATER ->
                NexoValue.Bool(left.asDouble() > right.asDouble())

            GREATER_EQUAL ->
                NexoValue.Bool(left.asDouble() >= right.asDouble())

            IN -> NexoValue.Bool(
                when (right) {
                    is NexoValue.ListVal ->
                        right.elements.any { valuesEqual(it, left) }
                    is NexoValue.MapVal ->
                        right.entries.containsKey(left.asString())
                    is NexoValue.Str ->
                        right.value.contains(left.asString())
                    else -> throw NexoRuntimeException(
                        "Right operand of 'in' must be a list, map, or string.",
                        expr.line
                    )
                }
            )

            else -> throw NexoRuntimeException(
                "Unsupported binary operator '${expr.operator.lexeme}'.",
                expr.line
            )
        }
    }

    private fun applyCompoundOp(
        current: NexoValue,
        op: Token,
        rhs: NexoValue
    ): NexoValue {
        return when (op.type) {
            PLUS_EQUAL -> if (
                current is NexoValue.Str ||
                rhs is NexoValue.Str
            ) {
                NexoValue.Str(current.asString() + rhs.asString())
            } else {
                NexoValue.Num(current.asDouble() + rhs.asDouble())
            }

            MINUS_EQUAL ->
                NexoValue.Num(current.asDouble() - rhs.asDouble())

            STAR_EQUAL ->
                NexoValue.Num(current.asDouble() * rhs.asDouble())

            SLASH_EQUAL ->
                NexoValue.Num(current.asDouble() / rhs.asDouble())

            PERCENT_EQUAL ->
                NexoValue.Num(current.asDouble() % rhs.asDouble())

            else -> rhs
        }
    }

    private fun resolveProperty(
        target: NexoValue,
        name: String,
        line: Int
    ): NexoValue {
        return when (target) {
            is NexoValue.BoundObject -> target.getProperty(name)
                ?: throw NexoRuntimeException(
                    "Unknown property or method '$name' on ${target.typeName}.",
                    line
                )

            is NexoValue.MapVal ->
                target.entries[name] ?: NexoValue.Null

            is NexoValue.Vec3 -> when (name) {
                "x" -> NexoValue.Num(target.value.x)
                "y" -> NexoValue.Num(target.value.y)
                "z" -> NexoValue.Num(target.value.z)
                else -> throw NexoRuntimeException(
                    "Unknown property '$name' on vec3.",
                    line
                )
            }

            is NexoValue.Vec2 -> when (name) {
                "x" -> NexoValue.Num(target.value.x)
                "y", "z" -> NexoValue.Num(target.value.y)
                else -> throw NexoRuntimeException(
                    "Unknown property '$name' on vec2.",
                    line
                )
            }

            is NexoValue.ListVal -> when (name) {
                "length", "size" ->
                    NexoValue.Num(target.elements.size.toDouble())
                "append", "push", "add" -> NexoValue.Func(name) { _, args, _ ->
                    target.elements.addAll(args)
                    NexoValue.Null
                }
                else -> throw NexoRuntimeException(
                    "Unknown list property '$name'.",
                    line
                )
            }

            is NexoValue.Str -> when (name) {
                "length" -> NexoValue.Num(target.value.length.toDouble())
                else -> throw NexoRuntimeException(
                    "Unknown string property '$name'.",
                    line
                )
            }

            else -> throw NexoRuntimeException(
                "Cannot access property '$name' on ${target::class.simpleName}.",
                line
            )
        }
    }

    fun invokeCallable(
        callee: NexoValue,
        posArgs: List<NexoValue>,
        namedArgs: Map<String, NexoValue>,
        line: Int
    ): NexoValue {
        val fn = callee as? NexoValue.Func
            ?: throw NexoRuntimeException(
                "Value '$callee' is not callable.",
                line
            )

        return try {
            fn.callable.call(this, posArgs, namedArgs)
        } catch (e: NexoRuntimeException) {
            if (e.line <= 0) {
                throw NexoRuntimeException(e.message ?: "Runtime error", line)
            }
            throw e
        }
    }

    fun requireMainThread(action: String, line: Int = -1) {
        if (!Bukkit.isPrimaryThread()) {
            throw NexoRuntimeException(
                "Cannot perform '$action' off the main server thread (wrap in a 'sync' block first).",
                line
            )
        }
    }

    fun createFunction(
        name: String,
        params: List<Expr.Param>,
        body: List<Stmt>,
        isAsync: Boolean,
        closure: Environment
    ): NexoValue.Func {
        return NexoValue.Func(name) { _, posArgs, namedArgs ->
            val callEnv = Environment(closure)

            for ((index, param) in params.withIndex()) {
                val pName = param.name.lexeme
                val value = when {
                    param.isVararg ->
                        NexoValue.ListVal(
                            posArgs.drop(index).toMutableList()
                        )
                    index < posArgs.size ->
                        posArgs[index]
                    namedArgs.containsKey(pName) ->
                        namedArgs.getValue(pName)
                    param.defaultValue != null ->
                        evaluate(param.defaultValue, closure)
                    else ->
                        NexoValue.Null
                }
                callEnv.define(pName, value)
            }

            if (isAsync) {
                val task = Bukkit.getScheduler().runTaskAsynchronously(
                    plugin,
                    Runnable {
                        try {
                            executeBlock(body, callEnv)
                        } catch (_: ReturnSignal) {
                            // async return ignored
                        } catch (e: Exception) {
                            plugin.logger.warning(
                                "[Nexo:${scriptContext.scriptName}] " +
                                    "Async function '$name' failed: ${e.message}"
                            )
                        }
                    }
                )
                scriptContext.trackTask(task.taskId)
                NexoValue.Null
            } else {
                try {
                    executeBlock(body, callEnv)
                    NexoValue.Null
                } catch (ret: ReturnSignal) {
                    ret.value
                }
            }
        }
    }

    private fun valuesEqual(a: NexoValue, b: NexoValue): Boolean = when {
        a is NexoValue.Null && b is NexoValue.Null -> true
        a is NexoValue.Bool && b is NexoValue.Bool -> a.value == b.value
        a is NexoValue.Num && b is NexoValue.Num -> a.value == b.value
        a is NexoValue.Str && b is NexoValue.Str -> a.value == b.value
        else -> a == b
    }

    private fun guardLoop(iterations: Int, line: Int) {
        if (iterations > MAX_LOOP_ITERATIONS) {
            throw NexoRuntimeException(
                "Loop exceeded safety cap of $MAX_LOOP_ITERATIONS iterations.",
                line
            )
        }
    }

    private fun extractLocation(value: NexoValue, line: Int): Location {
        if (value is NexoValue.BoundObject) {
            val raw = (value as? BukkitWrapper)?.unwrap()
            if (raw is Location) return raw
        }
        throw NexoRuntimeException("Expected a Location, got $value.", line)
    }

    fun parseTicks(value: NexoValue, line: Int): Long {
        if (value is NexoValue.Num) return value.asLong()

        val str = value.asString().trim().lowercase()
        val match = DURATION_REGEX.matchEntire(str)
            ?: throw NexoRuntimeException("Invalid duration format '$str'.", line)

        val amount = match.groupValues[1].toDouble()
        return when (match.groupValues[2]) {
            "", "t", "tick", "ticks" -> amount.toLong()
            "ms" -> (amount / 50.0).toLong()
            "s", "sec", "second", "seconds" -> (amount * 20.0).toLong()
            "m", "min", "minute", "minutes" -> (amount * 1200.0).toLong()
            "h", "hr", "hour", "hours" -> (amount * 72000.0).toLong()
            else -> amount.toLong()
        }
    }

    interface BukkitWrapper {
        fun unwrap(): Any
    }
}

class ScriptSkipException(val reason: String) : RuntimeException(reason)
