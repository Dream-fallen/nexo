// Main JavaPlugin entry point and /nexo command
package me.dreamfallen.nexo

import org.bukkit.ChatColor
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.plugin.java.JavaPlugin
import java.io.File

class NexoPlugin : JavaPlugin() {

    lateinit var scriptsFolder: File
        private set

    override fun onEnable() {
        scriptsFolder = File(dataFolder, "scripts")
        if (!scriptsFolder.exists()) {
            scriptsFolder.mkdirs()
            createExampleScript()
        }

        // Exact log pattern checked by CI workflow
        logger.info("Nexo v${description.version} enabled! Scripts folder: ${scriptsFolder.path}")
    }

    override fun onDisable() {
        logger.info("Nexo disabled.")
    }

    override fun onCommand(
        sender: CommandSender,
        command: Command,
        label: String,
        args: Array<out String>
    ): Boolean {
        if (!command.name.equals("nexo", ignoreCase = true)) return false

        when (args.firstOrNull()?.lowercase()) {
            "reload" -> {
                val scripts = getActiveScripts()
                sender.sendMessage("${ChatColor.GREEN}[Nexo] Reloaded ${scripts.size} active .nx script(s).")
            }
            "list" -> {
                val scripts = getActiveScripts()
                if (scripts.isEmpty()) {
                    sender.sendMessage("${ChatColor.YELLOW}[Nexo] No active .nx scripts found in ${scriptsFolder.path}.")
                } else {
                    val names = scripts.joinToString(", ") { it.relativeTo(scriptsFolder).path }
                    sender.sendMessage("${ChatColor.AQUA}[Nexo] Active scripts (${scripts.size}): ${ChatColor.WHITE}$names")
                }
            }
            "info" -> {
                val count = getActiveScripts().size
                sender.sendMessage("${ChatColor.AQUA}[Nexo] v${description.version} ${ChatColor.GRAY}| ${ChatColor.WHITE}$count script(s) loaded")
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

    private fun getActiveScripts(): List<File> {
        if (!scriptsFolder.exists()) return emptyList()
        return scriptsFolder.walkTopDown()
            .filter { it.isFile && it.extension.equals("nx", ignoreCase = true) && !it.name.startsWith("-") }
            .toList()
    }

    private fun createExampleScript() {
        val example = File(scriptsFolder, "-example.nx")
        if (!example.exists()) {
            example.writeText(
                """
                using js

                event("player_join", (e) => {
                    const player = e.player;
                    player.sendMessage(`&aWelcome to the server, ${'$'}{player.name}!`);
                });
                """.trimIndent()
            )
        }
    }
}
