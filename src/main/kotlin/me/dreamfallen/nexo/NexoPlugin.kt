// Main JavaPlugin entry point and /nexo command
package me.dreamfallen.nexo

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
        }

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
        if (command.name != "nexo") return false

        when (args.firstOrNull()?.lowercase()) {
            "reload" -> {
                // Placeholder until the scripting engine can reload scripts
                val count = scriptsFolder.listFiles()?.count { it.isFile } ?: 0
                sender.sendMessage("Nexo reloaded. Found $count file(s) in the scripts folder.")
            }
            "list" -> {
                val files = scriptsFolder.listFiles()?.filter { it.isFile }?.map { it.name } ?: emptyList()
                if (files.isEmpty()) {
                    sender.sendMessage("No scripts found in ${scriptsFolder.path}.")
                } else {
                    sender.sendMessage("Scripts: ${files.joinToString(", ")}")
                }
            }
            "info" -> {
                sender.sendMessage("Nexo v${description.version} | Scripts folder: ${scriptsFolder.path}")
            }
            else -> return false // Bukkit shows the usage line from plugin.yml
        }
        return true
    }
}
