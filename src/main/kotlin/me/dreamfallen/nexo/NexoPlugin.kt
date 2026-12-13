// Main JavaPlugin entry point and /nexo command
package me.dreamfallen.nexo
import me.dreamfallen.nexo.bukkit.EventBridge
import me.dreamfallen.nexo.bukkit.ObjectBindings
import me.dreamfallen.nexo.lang.ast.Expr
import me.dreamfallen.nexo.lang.ast.Stmt
import me.dreamfallen.nexo.lang.parser.ParseException
import me.dreamfallen.nexo.modules.CoreModule
import me.dreamfallen.nexo.modules.ModuleRegistry
import me.dreamfallen.nexo.runtime.Environment
import me.dreamfallen.nexo.runtime.Interpreter
import me.dreamfallen.nexo.runtime.NexoValue
import me.dreamfallen.nexo.runtime.ScriptContext
import me.dreamfallen.nexo.runtime.ScriptManager
import org.bukkit.Bukkit
import org.bukkit.ChatColor
import org.bukkit.command.Command
import org.bukkit.command.CommandMap
import org.bukkit.command.CommandSender
import org.bukkit.command.SimpleCommandMap
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import java.io.File

class NexoPlugin : JavaPlugin() {

    lateinit var scriptsFolder: File
        private set

    lateinit var objectBindings: ObjectBindings
        private set

    lateinit var eventBridge: EventBridge
        private set

    lateinit var moduleRegistry: ModuleRegistry
        private set

    lateinit var scriptManager: ScriptManager
        private set

    override fun onEnable() {
        loadPluginConfig()

        scriptsFolder = File(dataFolder, "scripts")
        if (!scriptsFolder.exists()) {
            scriptsFolder.mkdirs()
            if (config.getBoolean("scripts.create-example", true)) {
                createExampleScript()
            }
        }

        objectBindings = ObjectBindings(this)
        eventBridge = EventBridge(this, objectBindings)
        moduleRegistry = ModuleRegistry()

        val coreModule = CoreModule(objectBindings)
        moduleRegistry.register(coreModule)

        scriptManager = ScriptManager(this, scriptsFolder) { context ->
            context.objectWrapper = { raw -> objectBindings.wrap(raw) }
            context.eventBinder = { decl, interp, env -> eventBridge.bind(decl, interp, env) }
            context.moduleLoader = { reqStmt, env -> moduleRegistry.installInto(reqStmt, context, env) }
            context.onCleanup { moduleRegistry.clearContext(context) }
            context.commandBinder = { decl, interp, env ->
                bindScriptCommand(decl, interp, env, context)
            }

            val rootEnv = Environment(
                parent = null,
                sessionStore = context.sessionStore,
                persistentStore = context.persistentStore,
                onRootMutation = { name, value ->
                    if (context.exports.containsKey(name)) {
                        context.exports[name] = value
                    }
                }
            )

            val coreExports = LinkedHashMap<String, NexoValue>()
            coreModule.populate(context, coreExports)
            for ((name, value) in coreExports) {
                rootEnv.define(name, value)
            }

            rootEnv
        }

        val loadedCount = scriptManager.loadAll()
        logger.info("Nexo v${description.version} enabled! Loaded $loadedCount script(s) from ${scriptsFolder.path}")
    }

    override fun onDisable() {
        if (::scriptManager.isInitialized) {
            scriptManager.unloadAll()
        }
        logger.info("Nexo disabled.")
    }

    private fun loadPluginConfig() {
        saveDefaultConfig()
        reloadConfig()
        ParseException.verbose = config.getBoolean("debug.verbose-exceptions", false)
        Interpreter.MAX_LOOP_ITERATIONS = config.getInt("runtime.max-loop-iterations", 100_000)
    }

    @Suppress("DEPRECATION")
    private fun msg(key: String, fallback: String): String {
        val prefix = config.getString("messages.prefix", "&b[Nexo] &r") ?: ""
        val raw = config.getString("messages.$key", fallback) ?: fallback
        return ChatColor.translateAlternateColorCodes('&', prefix + raw)
    }

    @Suppress("DEPRECATION")
    override fun onCommand(
        sender: CommandSender,
        command: Command,
        label: String,
        args: Array<out String>
    ): Boolean {
        if (!command.name.equals("nexo", ignoreCase = true)) return false

        when (args.firstOrNull()?.lowercase()) {
            "reload" -> {
                val start = System.currentTimeMillis()
                loadPluginConfig()
                val count = scriptManager.loadAll()
                val elapsed = System.currentTimeMillis() - start
                val formatted = msg("reload-success", "&aReloaded {count} active script(s) in {time}ms.")
                    .replace("{count}", count.toString())
                    .replace("{time}", elapsed.toString())
                sender.sendMessage(formatted)
            }
            "list" -> {
                val loaded = scriptManager.getLoadedScripts()
                if (loaded.isEmpty()) {
                    sender.sendMessage("${ChatColor.YELLOW}[Nexo] No active .nx scripts loaded.")
                } else {
                    val summary = loaded.joinToString(", ") { "${it.name} (${it.mode.name.lowercase()})" }
                    sender.sendMessage("${ChatColor.AQUA}[Nexo] Loaded scripts (${loaded.size}): ${ChatColor.WHITE}$summary")
                }
            }
            "info" -> {
                val loadedCount = scriptManager.getLoadedScripts().size
                sender.sendMessage(
                    "${ChatColor.AQUA}[Nexo] v${description.version} ${ChatColor.GRAY}| " +
                        "${ChatColor.WHITE}$loadedCount active script(s) ${ChatColor.GRAY}| " +
                        "${ChatColor.WHITE}${scriptsFolder.path}"
                )
            }
            else -> return false
        }
        return true
    }

    override fun onTabComplete(
        sender: CommandSender,
        command: Command,
        alias: String,
        args: Array<out String>
    ): List<String> {
        if (!command.name.equals("nexo", ignoreCase = true)) return emptyList()

        if (args.size == 1) {
            return listOf("reload", "list", "info")
                .filter { it.startsWith(args[0], ignoreCase = true) }
        }
        return emptyList()
    }

    private fun createExampleScript() {
        val example = File(scriptsFolder, "-example.nx")
        if (!example.exists()) {
            example.writeText(
                """
                using js

                on("player_join", (e) => {
                    const player = e.player;
                    player.sendMessage(`&aWelcome to the server, ${'$'}{player.name}!`);
                });
                """.trimIndent()
            )
        }
    }
}

private fun bindScriptCommand(
        decl: Stmt.CommandDecl,
        interpreter: Interpreter,
        parentEnv: Environment,
        context: ScriptContext
    ): () -> Unit {
        val cmdMapField = Bukkit.getServer().javaClass.getDeclaredField("commandMap").apply {
            isAccessible = true
        }
        val commandMap = cmdMapField.get(Bukkit.getServer()) as org.bukkit.command.CommandMap

        val permission = (decl.options["permission"] as? me.dreamfallen.nexo.lang.ast.Expr.Literal)
            ?.value?.asString()
        val description = (decl.options["description"] as? me.dreamfallen.nexo.lang.ast.Expr.Literal)
            ?.value?.asString() ?: "Nexo scripted command"
        val usage = (decl.options["usage"] as? me.dreamfallen.nexo.lang.ast.Expr.Literal)
            ?.value?.asString() ?: "/${decl.name}"

        val bukkitCmd = object : org.bukkit.command.Command(decl.name, description, usage, emptyList()) {
            override fun execute(sender: CommandSender, commandLabel: String, args: Array<out String>): Boolean {
                if (permission != null && !sender.hasPermission(permission)) {
                    sender.sendMessage(msg("no-permission", "&cYou don't have permission to use this command."))
                    return true
                }
                val cmdEnv = Environment(parentEnv)
                val ctxMap = NexoValue.MapVal(
                    linkedMapOf(
                        "sender" to objectBindings.wrap(sender),
                        "player" to (sender as? org.bukkit.entity.Player)?.let { objectBindings.wrap(it) } ?: NexoValue.Null,
                        "args" to NexoValue.ListVal(args.map { NexoValue.Str(it) }.toMutableList()),
                        "label" to NexoValue.Str(commandLabel)
                    )
                )
                val paramName = decl.ctxParam?.lexeme ?: "ctx"
                cmdEnv.define(paramName, ctxMap)

                return try {
                    interpreter.executeBlock(decl.body, cmdEnv)
                    true
                } catch (ex: Exception) {
                    sender.sendMessage("${ChatColor.RED}[Nexo] Command error: ${ex.message}")
                    logger.warning("[Nexo:${context.scriptName}] Error in command '/${decl.name}': ${ex.message}")
                    true
                }
            }
        }

        commandMap.register(name.lowercase(), bukkitCmd)

        return {
            bukkitCmd.unregister(commandMap)
            val knownCommandsField = org.bukkit.command.SimpleCommandMap::class.java
                .getDeclaredField("knownCommands").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val known = knownCommandsField.get(commandMap) as MutableMap<String, org.bukkit.command.Command>
            known.entries.removeIf { it.value === bukkitCmd }
        }
    }
