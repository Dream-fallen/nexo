package com.dreamfallen.nexo

import com.dreamfallen.nexo.bridge.PaperBridge
import com.dreamfallen.nexo.bridge.PaperBridge.EventWrapper
import com.dreamfallen.nexo.bridge.PaperBridge.PlayerWrapper
import com.dreamfallen.nexo.bridge.PaperBridge.SenderWrapper
import com.dreamfallen.nexo.runtime.interpreter.Interpreter
import com.dreamfallen.nexo.runtime.interpreter.ModuleRegistry
import com.dreamfallen.nexo.runtime.loader.ScriptLoader
import io.papermc.paper.event.player.AsyncPlayerChatEvent
import net.kyori.adventure.platform.bukkit.BukkitAudiences
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.command.Command
import org.bukkit.command.CommandMap
import org.bukkit.command.CommandSender
import org.bukkit.command.defaults.BukkitCommand
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.nio.file.Files
import java.nio.file.Path

class NexoPlugin : JavaPlugin(), Listener {
    private lateinit var loader: ScriptLoader
    private lateinit var interpreter: Interpreter
    private val moduleRegistry = ModuleRegistry()
    private val scheduledTasks = mutableListOf<BukkitTask>()
    private val registeredDynamicCommands = mutableSetOf<String>()
    private val miniMessage = MiniMessage.miniMessage()
    private lateinit var adventure: BukkitAudiences

    private object Ansi {
        const val RESET = "\u001B[0m"
        const val BOLD = "\u001B[1m"
        const val GRAY = "\u001B[38;2;100;116;139m"
        const val LIGHT_GRAY = "\u001B[38;2;203;213;225m"
        const val SKY_BLUE = "\u001B[38;2;56;189;248m"
        const val CYAN_TEAL = "\u001B[38;2;45;212;191m"
        const val EMERALD = "\u001B[38;2;52;211;153m"
        const val VIOLET = "\u001B[38;2;167;139;250m"
        const val PINK = "\u001B[38;2;244;114;182m"
        const val AMBER = "\u001B[38;2;251;191;36m"
        const val CORAL_RED = "\u001B[38;2;248;113;113m"
    }

    override fun onEnable() {
        val scriptsDir = dataFolder.toPath().resolve("scripts")

        if (!Files.exists(scriptsDir)) {
            Files.createDirectories(scriptsDir)
            writeDefaultExample(scriptsDir.resolve("welcome.nx"))
        }

        registerBuiltInModules()

        loader = ScriptLoader(scriptsDir, logger)
        interpreter = Interpreter(PaperBridge.createGlobals(logger), moduleRegistry)
        adventure = BukkitAudiences.create(this)

        server.pluginManager.registerEvents(this, this)

        val scriptCount = reloadScripts()
        printStartupBanner(scriptCount)
    }

    private fun printStartupBanner(scriptCount: Int) {
        val version = description.version
        val cmdCount = interpreter.registeredCommands().size
        val evtCount = interpreter.registeredEvents().size
        val schedCount = interpreter.registeredSchedules().size

        val nexoBadge = multiGradientBadge(
            text = "  NEXO_v$version  ",
            colors = listOf(
                Triple(30, 27, 75),
                Triple(3, 105, 161),
                Triple(56, 189, 248)
            )
        )

        val enabledBadge = multiGradientBadge(
            text = " ENABLED ",
            colors = listOf(
                Triple(6, 78, 59),
                Triple(16, 185, 129),
                Triple(52, 211, 153)
            )
        )

        logger.info(
            "$nexoBadge $enabledBadge ${Ansi.GRAY}|${Ansi.RESET} " +
                "${Ansi.BOLD}${Ansi.SKY_BLUE}$scriptCount${Ansi.RESET} ${Ansi.LIGHT_GRAY}script(s)${Ansi.RESET} " +
                "${Ansi.GRAY}•${Ansi.RESET} " +
                "${Ansi.BOLD}${Ansi.CYAN_TEAL}$cmdCount${Ansi.RESET} ${Ansi.LIGHT_GRAY}cmd(s)${Ansi.RESET} " +
                "${Ansi.GRAY}•${Ansi.RESET} " +
                "${Ansi.BOLD}${Ansi.VIOLET}$evtCount${Ansi.RESET} ${Ansi.LIGHT_GRAY}event(s)${Ansi.RESET} " +
                "${Ansi.GRAY}•${Ansi.RESET} " +
                "${Ansi.BOLD}${Ansi.PINK}$schedCount${Ansi.RESET} ${Ansi.LIGHT_GRAY}task(s)${Ansi.RESET}"
        )
    }

    private fun multiGradientBadge(
        text: String,
        colors: List<Triple<Int, Int, Int>>
    ): String {
        val sb = StringBuilder("\u001B[1;97m")
        val len = (text.length - 1).coerceAtLeast(1)
        val segments = (colors.size - 1).coerceAtLeast(1)

        for (i in text.indices) {
            val globalRatio = i.toDouble() / len
            val scaled = globalRatio * segments
            val idx = scaled.toInt().coerceAtMost(segments - 1)
            val localRatio = scaled - idx

            val startRgb = colors[idx]
            val endRgb = colors[(idx + 1).coerceAtMost(colors.lastIndex)]

            val r = (startRgb.first + (endRgb.first - startRgb.first) * localRatio).toInt()
            val g = (startRgb.second + (endRgb.second - startRgb.second) * localRatio).toInt()
            val b = (startRgb.third + (endRgb.third - startRgb.third) * localRatio).toInt()

            sb.append("\u001B[48;2;")
                .append(r).append(';')
                .append(g).append(';')
                .append(b).append('m')
            sb.append(text[i])
        }

        sb.append(Ansi.RESET)
        return sb.toString()
    }

    override fun onDisable() {
        scheduledTasks.forEach(BukkitTask::cancel)
        scheduledTasks.clear()

        val nexoBadge = multiGradientBadge(
            text = "  NEXO v${description.version}  ",
            colors = listOf(
                Triple(30, 27, 75),
                Triple(3, 105, 161),
                Triple(56, 189, 248)
            )
        )

        val disabledBadge = multiGradientBadge(
            text = " DISABLED ",
            colors = listOf(
                Triple(127, 29, 29),
                Triple(225, 29, 72),
                Triple(251, 146, 60)
            )
        )

        logger.info(
            "$nexoBadge $disabledBadge ${Ansi.GRAY}|${Ansi.RESET} " +
                "${Ansi.AMBER}All tasks cancelled and scripts unloaded.${Ansi.RESET}"
        )

        if (::adventure.isInitialized) {
            adventure.close()
        }
    }

    fun reloadScripts(): Int {
        scheduledTasks.forEach(BukkitTask::cancel)
        scheduledTasks.clear()

        interpreter.clearRegistrations()
        loader.invalidate()

        val programs = loader.loadAll()

        for (program in programs) {
            try {
                interpreter.execute(program)
            } catch (e: Exception) {
                logger.severe(
                    "${Ansi.CORAL_RED}Runtime error in '${Ansi.AMBER}" +
                        "${program.sourceName}${Ansi.CORAL_RED}': " +
                        "${e.message}${Ansi.RESET}"
                )
            }
        }

        syncDynamicCommands()
        syncSchedules()

        return programs.size
    }

    private fun registerBuiltInModules() {
        listOf("skbee", "skquery", "skellett", "skrayfall", "tuske").forEach { moduleName ->
            moduleRegistry.register(
                ModuleRegistry.NexoModule(moduleName, emptyMap())
            )
        }
    }

    private fun syncDynamicCommands() {
        val commandMap = getCommandMap()

        for ((name, cmdData) in interpreter.registeredCommands()) {
            if (!registeredDynamicCommands.add(name.lowercase())) {
                continue
            }

            val bukkitCommand = object : BukkitCommand(name) {
                init {
                    description = cmdData.options["description"]?.toString()
                        ?: "Nexo script command"
                    usageMessage = cmdData.options["usage"]?.toString() ?: "/$name"
                    permission = cmdData.options["permission"]?.toString()
                }

                override fun execute(
                    sender: CommandSender,
                    commandLabel: String,
                    args: Array<String>
                ): Boolean {
                    val wrappedSender = if (sender is Player) {
                        PlayerWrapper(sender)
                    } else {
                        SenderWrapper(sender)
                    }

                    try {
                        interpreter.dispatchCommand(
                            name,
                            wrappedSender,
                            args.toList()
                        )
                    } catch (e: Exception) {
                        sender.sendMessage(
                            PaperBridge.colorize("&cScript error: ${e.message}")
                        )
                        logger.severe(
                            "${Ansi.CORAL_RED}Error executing /$name: " +
                                "${e.message}${Ansi.RESET}"
                        )
                    }

                    return true
                }
            }

            commandMap.register("nexo", bukkitCommand)
        }
    }

    private fun getCommandMap(): CommandMap {
        try {
            return server.commandMap
        } catch (e: LinkageError) {
            val bukkitServer = Bukkit.getServer()
            var serverClass: Class<*>? = bukkitServer.javaClass

            while (serverClass != null) {
                try {
                    val field = serverClass.getDeclaredField("commandMap")
                    field.isAccessible = true
                    return field.get(bukkitServer) as CommandMap
                } catch (_: NoSuchFieldException) {
                    serverClass = serverClass.superclass
                }
            }

            throw IllegalStateException(
                "Could not find the server command map through reflection.",
                e
            )
        }
    }

    private fun syncSchedules() {
        for (schedule in interpreter.registeredSchedules()) {
            val ticks = parseIntervalTicks(schedule.interval)

            if (ticks <= 0L) {
                logger.warning(
                    "${Ansi.AMBER}Invalid @every interval: " +
                        "${Ansi.PINK}${schedule.interval}${Ansi.RESET}"
                )
                continue
            }

            val scheduleName = "_schedule${schedule.hashCode()}"

            val task = Bukkit.getScheduler().runTaskTimer(
                this,
                Runnable {
                    try {
                        interpreter.dispatch(scheduleName, null)
                    } catch (e: Exception) {
                        logger.severe(
                            "${Ansi.CORAL_RED}Schedule execution error: " +
                                "${e.message}${Ansi.RESET}"
                        )
                    }
                },
                ticks,
                ticks
            )

            scheduledTasks += task
        }
    }

    private fun parseIntervalTicks(raw: Any?): Long {
        if (raw is Number) {
            return raw.toLong()
        }

        val str = raw?.toString()?.trim()?.lowercase() ?: return -1L
        val parts = str.split(" ", limit = 2)
        val num = parts[0].toLongOrNull() ?: return -1L
        val unit = parts.getOrNull(1) ?: "ticks"

        return when {
            unit.startsWith("tick") -> num
            unit.startsWith("sec") -> num * 20L
            unit.startsWith("min") -> num * 20L * 60L
            unit.startsWith("hour") -> num * 20L * 3600L
            else -> -1L
        }
    }

    override fun onCommand(
        sender: CommandSender,
        command: Command,
        label: String,
        args: Array<String>
    ): Boolean {
        if (!command.name.equals("nexo", ignoreCase = true)) {
            return false
        }

        val prefix = "<gradient:#38BDF8:#A78BFA>NEXO</gradient> <dark_gray>»</dark_gray>"
        val subcommand = args.firstOrNull()?.lowercase()

        when (subcommand) {
            "reload" -> {
                val count = reloadScripts()
                adventure.sender(sender).sendMessage(
                    miniMessage.deserialize(
                        "$prefix <color:#34D399>Reloaded " +
                            "<color:#38BDF8>$count script(s).</color>"
                    )
                )
            }

            "list" -> {
                val commands = interpreter.registeredCommands()
                    .keys
                    .joinToString(", ") { "<color:#2DD4BF>/$it</color>" }
                    .ifEmpty { "<dark_gray>none</dark_gray>" }

                val events = interpreter.registeredEvents()
                    .joinToString(", ") { "<color:#A78BFA>$it</color>" }
                    .ifEmpty { "<dark_gray>none</dark_gray>" }

                adventure.sender(sender).sendMessage(
                    miniMessage.deserialize(
                        "$prefix <color:#38BDF8>Events:</color> $events " +
                            "<dark_gray>|</dark_gray> " +
                            "<color:#2DD4BF>Commands:</color> $commands"
                    )
                )
            }

            else -> {
                adventure.sender(sender).sendMessage(
                    miniMessage.deserialize(
                        "$prefix <color:#FBBF24>Usage:</color> " +
                            "<color:#38BDF8>/nexo " +
                            "<color:#34D399>reload</color>|" +
                            "<color:#A78BFA>list</color>"
                    )
                )
            }
        }

        return true
    }

    private fun safeDispatch(eventName: String, wrapper: EventWrapper) {
        try {
            interpreter.dispatch(eventName, wrapper)
        } catch (e: Exception) {
            logger.severe(
                "${Ansi.CORAL_RED}Error handling event '${Ansi.VIOLET}" +
                    "$eventName${Ansi.CORAL_RED}': " +
                    "${e.message}${Ansi.RESET}"
            )
        }
    }

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) =
        safeDispatch("player_join", EventWrapper(e))

    @EventHandler
    fun onQuit(e: PlayerQuitEvent) =
        safeDispatch("player_quit", EventWrapper(e))

    @EventHandler
    fun onChat(e: AsyncPlayerChatEvent) {
        val message = PlainTextComponentSerializer
            .plainText()
            .serialize(e.message())

        safeDispatch(
            "player_chat",
            EventWrapper(
                e,
                mapOf(
                    "player" to PlayerWrapper(e.player),
                    "message" to e.message
                )
            )
        )
    }

    @EventHandler
    fun onBreak(e: BlockBreakEvent) {
        safeDispatch(
            "block_break",
            EventWrapper(
                e,
                mapOf("player" to PlayerWrapper(e.player))
            )
        )
    }

    @EventHandler
    fun onPlace(e: BlockPlaceEvent) {
        safeDispatch(
            "block_place",
            EventWrapper(
                e,
                mapOf("player" to PlayerWrapper(e.player))
            )
        )
    }

    @EventHandler
    fun onInteract(e: PlayerInteractEvent) =
        safeDispatch("player_interact", EventWrapper(e))

    @EventHandler
    fun onDeath(e: PlayerDeathEvent) {
        safeDispatch(
            "player_death",
            EventWrapper(
                e,
                mapOf("player" to PlayerWrapper(e.entity))
            )
        )
    }

    private fun writeDefaultExample(path: Path) {
        Files.writeString(
            path,
            """
            using py
            require(skbee)
            @event("player_join")
            def on_join(event):
                player = event.player
                player.send_message(f"&aWelcome to the server, {player.name}!")
                player.give(item("diamond_sword", amount=1))
            """.trimIndent()
        )
    }
}
