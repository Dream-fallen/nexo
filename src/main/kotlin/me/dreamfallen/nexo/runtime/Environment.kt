// Scoped variable storage and closures
package me.dreamfallen.nexo.runtime

/**
 * Lexical scope chain supporting:
 * - Standard mutable variables (let / var / Python assignment)
 * - Immutable constants (const)
 * - Session variables (survive /nexo reload, cleared on server restart)
 * - Persistent variables (backed by disk storage, survive reload & restart)
 */
class Environment(
    val parent: Environment? = null,
    private val sessionStore: MutableMap<String, NexoValue>? = null,
    private val persistentStore: PersistentBackingStore? = null,
    private val onRootMutation: ((String, NexoValue) -> Unit)? = null
) {
    private data class Binding(
        var value: NexoValue,
        val isConst: Boolean = false,
        val storageKind: StorageKind = StorageKind.LOCAL
    )

    enum class StorageKind { LOCAL, SESSION, PERSISTENT }

    private val values = mutableMapOf<String, Binding>()

    fun define(
        name: String,
        value: NexoValue,
        isConst: Boolean = false,
        kind: StorageKind = StorageKind.LOCAL
    ) {
        when (kind) {
            StorageKind.SESSION -> {
                val rootSession = findSessionStore()
                val existing = rootSession?.get(name)
                val resolved = existing ?: value.also { rootSession?.put(name, it) }
                values[name] = Binding(resolved, isConst = false, storageKind = StorageKind.SESSION)
            }
            StorageKind.PERSISTENT -> {
                val store = findPersistentStore()
                val existing = store?.get(name)
                val resolved = existing ?: value.also { store?.set(name, it) }
                values[name] = Binding(resolved, isConst = false, storageKind = StorageKind.PERSISTENT)
            }
            StorageKind.LOCAL -> {
                values[name] = Binding(value, isConst = isConst, storageKind = StorageKind.LOCAL)
            }
        }
    }

    fun get(name: String): NexoValue {
        val binding = values[name]
        if (binding != null) {
            return when (binding.storageKind) {
                StorageKind.SESSION -> findSessionStore()?.get(name) ?: binding.value
                StorageKind.PERSISTENT -> findPersistentStore()?.get(name) ?: binding.value
                StorageKind.LOCAL -> binding.value
            }
        }
        if (parent != null) return parent.get(name)
        throw NexoRuntimeException("Undefined identifier '$name'.")
    }

    fun assign(name: String, value: NexoValue) {
        val binding = values[name]
        if (binding != null) {
            if (binding.isConst) {
                throw NexoRuntimeException("Cannot reassign constant '$name'.")
            }
            binding.value = value
            when (binding.storageKind) {
                StorageKind.SESSION -> findSessionStore()?.put(name, value)
                StorageKind.PERSISTENT -> findPersistentStore()?.set(name, value)
                StorageKind.LOCAL -> Unit
            }
            if (parent == null) {
                onRootMutation?.invoke(name, value)
            }
            return
        }
        if (parent != null && parent.exists(name)) {
            parent.assign(name, value)
            return
        }
        // Python-style implicit local declaration in the current scope if not found anywhere above
        define(name, value)
    }

    fun exists(name: String): Boolean =
        values.containsKey(name) || (parent?.exists(name) ?: false)

    private fun findSessionStore(): MutableMap<String, NexoValue>? =
        sessionStore ?: parent?.findSessionStore()

    private fun findPersistentStore(): PersistentBackingStore? =
        persistentStore ?: parent?.findPersistentStore()

    interface PersistentBackingStore {
        fun get(key: String): NexoValue?
        fun set(key: String, value: NexoValue)
    }
}
