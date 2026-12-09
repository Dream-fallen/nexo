// Interface for modules (core, math, skbee, tuske, etc.)
package me.dreamfallen.nexo.modules

import me.dreamfallen.nexo.runtime.Interpreter
import me.dreamfallen.nexo.runtime.NexoValue
import me.dreamfallen.nexo.runtime.ScriptContext

/**
 * Contract for built-in and addon Nexo modules (core, string, math, skbee, tuske, etc.).
 */
interface NexoModule {
    val name: String

    /**
     * Populates [exports] with all functions and constants provided by this module
     * for the given [context].
     */
    fun populate(context: ScriptContext, exports: MutableMap<String, NexoValue>)
}

/**
 * Helper base class providing a clean DSL for registering module functions and constants.
 */
abstract class BaseNexoModule(override val name: String) : NexoModule {

    protected class ModuleBuilder(
        private val exports: MutableMap<String, NexoValue>
    ) {
        fun fn(
            vararg names: String,
            impl: (interpreter: Interpreter, args: List<NexoValue>, named: Map<String, NexoValue>) -> NexoValue
        ) {
            val primary = names.first()
            val func = NexoValue.Func(primary) { interp, args, named -> impl(interp, args, named) }
            for (n in names) {
                exports[n] = func
            }
        }

        fun constant(vararg names: String, value: NexoValue) {
            for (n in names) {
                exports[n] = value
            }
        }
    }

    protected fun buildExports(exports: MutableMap<String, NexoValue>, block: ModuleBuilder.() -> Unit) {
        ModuleBuilder(exports).block()
    }
}
