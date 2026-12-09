// Resolves 'require(...) with alias/with priority'
package me.dreamfallen.nexo.modules

import me.dreamfallen.nexo.lang.ast.Stmt
import me.dreamfallen.nexo.runtime.Environment
import me.dreamfallen.nexo.runtime.NexoRuntimeException
import me.dreamfallen.nexo.runtime.NexoValue
import me.dreamfallen.nexo.runtime.ScriptContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages available Nexo modules and enforces conflict resolution rules:
 * - `require(mod) with alias x` -> binds all exports under namespace `x.*`
 * - `require(mod) with priority 1..5` -> resolves global symbol collisions (1 = highest, 5 = lowest)
 */
class ModuleRegistry {
    private val modules = ConcurrentHashMap<String, NexoModule>()

    // Tracks per-script global symbol priorities so higher-priority modules override lower ones
    private val scriptPriorities = ConcurrentHashMap<ScriptContext, MutableMap<String, Pair<Int, String>>>()

    fun register(module: NexoModule) {
        modules[module.name.lowercase()] = module
    }

    fun get(name: String): NexoModule? = modules[name.lowercase()]

    fun installInto(stmt: Stmt.RequireModule, context: ScriptContext, env: Environment) {
        val modName = stmt.moduleName.lexeme
        val module = get(modName)
            ?: throw NexoRuntimeException("Unknown module '$modName'.", stmt.line)

        if (stmt.alias != null && stmt.priority != null) {
            throw NexoRuntimeException(
                "Cannot combine 'with alias' and 'with priority' on module '$modName'.",
                stmt.line
            )
        }

        val exports = LinkedHashMap<String, NexoValue>()
        module.populate(context, exports)

        // 1. Namespaced import: require(tuske) with alias ske
        val alias = stmt.alias
        if (alias != null) {
            val namespaceObj = object : NexoValue.BoundObject("Module<$modName>") {
                override fun getProperty(name: String): NexoValue? = exports[name]
            }
            env.define(alias.lexeme, namespaceObj, isConst = true)
            return
        }

        // 2. Global import with priority resolution (1 = highest, 5 = lowest, default = 3)
        val priority = stmt.priority ?: 3
        if (priority !in 1..5) {
            throw NexoRuntimeException("Module priority must be between 1 (highest) and 5 (lowest), got $priority.", stmt.line)
        }

        val activePriorities = scriptPriorities.computeIfAbsent(context) { ConcurrentHashMap() }
        for ((symbol, value) in exports) {
            val existing = activePriorities[symbol]
            if (existing == null || priority < existing.first) {
                activePriorities[symbol] = priority to modName
                env.define(symbol, value)
            } else if (priority == existing.first && existing.second != modName) {
                throw NexoRuntimeException(
                    "Symbol collision for '$symbol' between modules '${existing.second}' and '$modName' (both priority $priority). Use 'with alias' or distinct 'with priority'.",
                    stmt.line
                )
            }
        }
    }

    fun clearContext(context: ScriptContext) {
        scriptPriorities.remove(context)
    }
}
