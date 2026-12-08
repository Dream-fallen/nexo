// Main JavaPlugin entry point and /nexo reload command
package me.dreamfallen.nexo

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
}
