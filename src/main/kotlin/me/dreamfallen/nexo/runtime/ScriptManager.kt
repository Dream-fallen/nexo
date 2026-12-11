// Loads, caches, unloads, and reloads .nx files
package me.dreamfallen.nexo.runtime

import me.dreamfallen.nexo.lang.ast.Stmt
import me.dreamfallen.nexo.lang.ast.Stmt.SyntaxMode
import me.dreamfallen.nexo.lang.lexer.JsLexer
import me.dreamfallen.nexo.lang.lexer.PythonLexer
import me.dreamfallen.nexo.lang.parser.Parser
import org.bukkit.Bukkit
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class ScriptManager(
    private val plugin: JavaPlugin,
    private val scriptsFolder: File,
    private val baseEnvironmentFactory: (ScriptContext) -> Environment
) {
    private val loadedScripts = ConcurrentHashMap<String, LoadedScript>()
    private val sessionStores = ConcurrentHashMap<String, MutableMap<String, NexoValue>>()
    private val persistentStore = JsonPersistentStore(plugin, File(plugin.dataFolder, "persistent_vars.yml"))


    data class LoadedScript(
        val name: String,
        val file: File,
        val mode: SyntaxMode,
        val context: ScriptContext,
        val interpreter: Interpreter
    )

    fun loadAll(): Int {
        unloadAll()
        persistentStore.load()
        val saveIntervalTicks = (plugin.config.getLong("runtime.persistent-autosave-seconds", 30L) * 20L).coerceAtLeast(20L)
        persistentStore.startAutoSave(saveIntervalTicks)

        if (!scriptsFolder.exists()) return 0

        val files = scriptsFolder.walkTopDown()
            .filter { it.isFile && it.extension.equals("nx", ignoreCase = true) && !it.name.startsWith("-") }
            .sortedBy { it.path }
            .toList()

        for (file in files) {
            loadScript(file)
        }
        return loadedScripts.size
    }

    fun loadScript(file: File): Boolean {
        val scriptName = file.relativeTo(scriptsFolder).path.removeSuffix(".nx")
        unloadScript(scriptName)
        val startTime = System.nanoTime()

        return try {
            val source = file.readText()
            val mode = detectSyntaxMode(source, scriptName)

            val tokens = when (mode) {
                SyntaxMode.PYTHON -> PythonLexer(source).tokenize()
                SyntaxMode.JAVASCRIPT -> JsLexer(source).tokenize()
            }

            val ast = Parser(tokens, mode).parse()
            val sessionBucket = sessionStores.computeIfAbsent(scriptName) { ConcurrentHashMap() }
            val context = ScriptContext(plugin, scriptName, file, sessionBucket, persistentStore, this)
            val rootEnv = baseEnvironmentFactory(context)
            val interpreter = Interpreter(plugin, rootEnv, context)

            interpreter.executeBlock(ast, rootEnv)
            context.fireOnLoad()

            loadedScripts[scriptName] = LoadedScript(scriptName, file, mode, context, interpreter)
            val elapsedMs = (System.nanoTime() - startTime) / 1_000_000.0
            val timingSuffix = if (plugin.config.getBoolean("debug.log-timings", false)) {
                " in ${"%.2f".format(elapsedMs)}ms"
            } else ""
            plugin.logger.info("Loaded script '$scriptName.nx' (${mode.name.lowercase()} mode)$timingSuffix.")
            true
        } catch (skip: ScriptSkipException) {
            plugin.logger.info("Skipped script '$scriptName.nx': ${skip.reason}")
            false
        } catch (e: Exception) {
            plugin.logger.severe("Failed to load script '$scriptName.nx': ${e.message}")
            if (me.dreamfallen.nexo.lang.parser.ParseException.verbose) {
                e.printStackTrace()
            }
            false
        }
    }

    fun unloadScript(scriptName: String) {
        val existing = loadedScripts.remove(scriptName) ?: return
        existing.context.cleanup()
    }

    fun unloadAll() {
        for (name in loadedScripts.keys.toList()) {
            unloadScript(name)
        }
        persistentStore.stopAndFlush()
    }


    fun getLoadedScripts(): Collection<LoadedScript> = loadedScripts.values

    fun getExportsFor(scriptPath: String): Map<String, NexoValue>? {
        val normalized = scriptPath.removeSuffix(".nx")
        return loadedScripts[normalized]?.context?.exports
    }

    private fun detectSyntaxMode(source: String, scriptName: String): SyntaxMode {
        val firstCodeLine = source.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
            ?: throw IllegalArgumentException("Script '$scriptName.nx' is empty.")

        return when {
            firstCodeLine.startsWith("using py") -> SyntaxMode.PYTHON
            firstCodeLine.startsWith("using js") -> SyntaxMode.JAVASCRIPT
            else -> when (plugin.config.getString("scripts.default-mode", "none")?.lowercase()) {
                "py", "python" -> SyntaxMode.PYTHON
                "js", "javascript" -> SyntaxMode.JAVASCRIPT
                else -> throw IllegalArgumentException(
                    "Script '$scriptName.nx' must start with 'using py' or 'using js' on its first line."
                )
            }
        }
    }

/**
 * Tracks all Bukkit resources (listeners, tasks, commands, recipes, hooks) owned by a single .nx script
 * so they can be cleanly unregistered on /nexo reload or plugin disable.
 */
class ScriptContext(
    val plugin: JavaPlugin,
    val scriptName: String,
    val file: File,
    val sessionStore: MutableMap<String, NexoValue>,
    val persistentStore: Environment.PersistentBackingStore,
    private val scriptManager: ScriptManager
) {
    val exports = ConcurrentHashMap<String, NexoValue>()
    private val taskIds = CopyOnWriteArrayList<Int>()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val cleanupHooks = CopyOnWriteArrayList<() -> Unit>()
    private val onLoadHooks = CopyOnWriteArrayList<() -> Unit>()

    // Bridge hooks injected by bukkit/ layer
    var eventBinder: ((Stmt.EventDecl, Interpreter, Environment) -> Listener)? = null
    var commandBinder: ((Stmt.CommandDecl, Interpreter, Environment) -> () -> Unit)? = null
    var objectWrapper: ((Any) -> NexoValue)? = null
    var moduleLoader: ((Stmt.RequireModule, Environment) -> Unit)? = null

    fun trackTask(taskId: Int) {
        if (taskId != -1) taskIds.add(taskId)
    }

    fun trackListener(listener: Listener) {
        listeners.add(listener)
    }

    fun onCleanup(hook: () -> Unit) {
        cleanupHooks.add(hook)
    }

    fun onLoad(hook: () -> Unit) {
        onLoadHooks.add(hook)
    }

    fun fireOnLoad() {
        onLoadHooks.forEach { it() }
    }

    fun cleanup() {
        cleanupHooks.forEach { runCatching { it() } }
        cleanupHooks.clear()

        taskIds.forEach { Bukkit.getScheduler().cancelTask(it) }
        taskIds.clear()

        listeners.forEach { HandlerList.unregisterAll(it) }
        listeners.clear()
    }

    fun wrapBukkit(raw: Any): NexoValue =
        objectWrapper?.invoke(raw) ?: NexoValue.of(raw)

    fun loadModule(stmt: Stmt.RequireModule, env: Environment) {
        moduleLoader?.invoke(stmt, env)
            ?: throw NexoRuntimeException("Module registry is not initialized.", stmt.line)
    }

    fun importScript(stmt: Stmt.ImportScript, env: Environment) {
        val exported = scriptManager.getExportsFor(stmt.path)
            ?: throw NexoRuntimeException("Cannot import '${stmt.path}': script not loaded or has no exports.", stmt.line)

        if (stmt.symbols.isEmpty()) {
            val nsObj = NexoValue.MapVal(exported.toMutableMap())
            val bindName = stmt.alias?.lexeme ?: stmt.path.substringAfterLast('/').removeSuffix(".nx")
            env.define(bindName, nsObj)
        } else {
            for (sym in stmt.symbols) {
                val value = exported[sym.lexeme]
                    ?: throw NexoRuntimeException("Symbol '${sym.lexeme}' is not exported by '${stmt.path}'.", stmt.line)
                env.define(sym.lexeme, value)
            }
        }
    }

    fun resolveConfig(key: String, defaultValue: NexoValue): NexoValue {
        val cfgFile = File(plugin.dataFolder, "configs/$scriptName.yml")
        val yaml = if (cfgFile.exists()) YamlConfiguration.loadConfiguration(cfgFile) else YamlConfiguration()
        if (!yaml.contains(key)) {
            cfgFile.parentFile?.mkdirs()
            yaml.set(key, toRawYaml(defaultValue))
            yaml.save(cfgFile)
            return defaultValue
        }
        return NexoValue.of(yaml.get(key))
    }

    fun registerEvent(stmt: Stmt.EventDecl, interpreter: Interpreter, env: Environment) {
        val binder = eventBinder ?: throw NexoRuntimeException("EventBridge not initialized.", stmt.line)
        trackListener(binder(stmt, interpreter, env))
    }

    fun registerCommand(stmt: Stmt.CommandDecl, interpreter: Interpreter, env: Environment) {
        val binder = commandBinder ?: throw NexoRuntimeException("CommandBridge not initialized.", stmt.line)
        onCleanup(binder(stmt, interpreter, env))
    }

    fun registerSubcommand(stmt: Stmt.SubcommandDecl, interpreter: Interpreter, env: Environment) {
        // Delegated to CommandBridge
    }

    fun registerTabComplete(stmt: Stmt.TabCompleteDecl, interpreter: Interpreter, env: Environment) {
        // Delegated to CommandBridge
    }

    fun registerGui(stmt: Stmt.GuiDecl, interpreter: Interpreter, env: Environment) {
        // Delegated to GuiBridge
    }

    fun registerScoreboard(stmt: Stmt.ScoreboardDecl, interpreter: Interpreter, env: Environment) {
        // Delegated to ScoreboardBridge
    }

    fun registerRecipe(stmt: Stmt.RecipeDecl, interpreter: Interpreter, env: Environment) {
        // Delegated to RecipeBridge
    }

    fun registerPlaceholder(stmt: Stmt.PlaceholderDecl, interpreter: Interpreter, env: Environment) {
        // Delegated to PlaceholderBridge
    }

    private fun toRawYaml(value: NexoValue): Any? = when (value) {
        is NexoValue.Null -> null
        is NexoValue.Bool -> value.value
        is NexoValue.Num -> if (value.isInt()) value.asLong() else value.value
        is NexoValue.Str -> value.value
        is NexoValue.ListVal -> value.elements.map { toRawYaml(it) }
        is NexoValue.MapVal -> value.entries.mapValues { toRawYaml(it.value) }
        else -> value.toString()
    }
}

/**
 * Simple YAML-backed persistent variable store that survives /nexo reload and server restarts.
 */
class JsonPersistentStore(
    private val plugin: JavaPlugin,
    private val file: File
) : Environment.PersistentBackingStore {
    private val cache = ConcurrentHashMap<String, NexoValue>()
    private val dirty = AtomicBoolean(false)
    private var flushTaskId = -1

    fun startAutoSave(intervalTicks: Long = 600L) {
        if (flushTaskId != -1) return
        flushTaskId = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, Runnable {
            if (dirty.compareAndSet(true, false)) {
                writeToDisk()
            }
        }, intervalTicks, intervalTicks).taskId
    }


    fun stopAndFlush() {
        if (flushTaskId != -1) {
            Bukkit.getScheduler().cancelTask(flushTaskId)
            flushTaskId = -1
        }
        if (dirty.compareAndSet(true, false)) {
            writeToDisk()
        }
    }

    fun load() {
        cache.clear()
        if (!file.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(file)
        for (key in yaml.getKeys(false)) {
            cache[key] = NexoValue.of(yaml.get(key))
        }
    }

    fun save() = writeToDisk()

    private fun writeToDisk() {
        val snapshot = YamlConfiguration()
        for ((k, v) in cache) {
            snapshot.set(k, serialize(v))
        }
        runCatching {
            file.parentFile?.mkdirs()
            snapshot.save(file)
        }.onFailure {
            plugin.logger.warning("[Nexo] Failed to save persistent_vars.yml: ${it.message}")
        }
    }

    override fun get(key: String): NexoValue? = cache[key]

    override fun set(key: String, value: NexoValue) {
        cache[key] = value
        dirty.set(true) // Marks dirty instead of blocking the main thread
    }

    private fun serialize(v: NexoValue): Any? = when (v) {
        is NexoValue.Null -> null
        is NexoValue.Bool -> v.value
        is NexoValue.Num -> if (v.isInt()) v.asLong() else v.value
        is NexoValue.Str -> v.value
        is NexoValue.ListVal -> v.elements.map { serialize(it) }
        is NexoValue.MapVal -> v.entries.mapValues { serialize(it.value) }
        else -> v.toString()
    }
}
