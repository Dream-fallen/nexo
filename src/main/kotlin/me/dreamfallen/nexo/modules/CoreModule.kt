// Built-in functions (item(), broadcast(), log(), etc.)
package me.dreamfallen.nexo.modules

import me.dreamfallen.nexo.bukkit.ObjectBindings
import me.dreamfallen.nexo.runtime.NexoRuntimeException
import me.dreamfallen.nexo.runtime.NexoValue
import me.dreamfallen.nexo.runtime.ScriptContext
import org.bukkit.*
import org.bukkit.boss.BarColor
import org.bukkit.boss.BarStyle
import org.bukkit.event.inventory.InventoryType
import org.bukkit.inventory.ItemStack
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

class CoreModule(private val bindings: ObjectBindings) : BaseNexoModule("core") {

    private val isPaperRuntime: Boolean by lazy {
        runCatching { Class.forName("io.papermc.paper.configuration.Configuration") }.isSuccess ||
            runCatching { Class.forName("com.destroystokyo.paper.PaperConfig") }.isSuccess
    }

    override fun populate(context: ScriptContext, exports: MutableMap<String, NexoValue>) {
        buildExports(exports) {

            // =================================================================
            // GLOBAL LOOKUPS
            // =================================================================

            fn("online_players", "onlinePlayers") { _, _, _ ->
                bindings.wrap(Bukkit.getOnlinePlayers())
            }

            fn("offline_players", "offlinePlayers") { _, _, _ ->
                bindings.wrap(Bukkit.getOfflinePlayers())
            }

            fn("player") { _, args, _ ->
                val query = args.firstOrNull()?.asString() ?: return@fn NexoValue.Null
                val found = runCatching { UUID.fromString(query) }.getOrNull()
                    ?.let { Bukkit.getPlayer(it) }
                    ?: Bukkit.getPlayerExact(query)
                bindings.wrap(found)
            }

            fn("offline_player", "offlinePlayer") { _, args, _ ->
                val query = args.firstOrNull()?.asString() ?: return@fn NexoValue.Null
                val uuid = runCatching { UUID.fromString(query) }.getOrNull()
                @Suppress("DEPRECATION")
                val offline = if (uuid != null) Bukkit.getOfflinePlayer(uuid) else Bukkit.getOfflinePlayer(query)
                bindings.wrap(offline)
            }

            fn("worlds") { _, _, _ ->
                bindings.wrap(Bukkit.getWorlds())
            }

            fn("world") { _, args, _ ->
                val name = args.firstOrNull()?.asString() ?: return@fn NexoValue.Null
                bindings.wrap(Bukkit.getWorld(name))
            }

            fn("entity") { _, args, _ ->
                val uuidStr = args.firstOrNull()?.asString() ?: return@fn NexoValue.Null
                val uuid = runCatching { UUID.fromString(uuidStr) }.getOrNull() ?: return@fn NexoValue.Null
                bindings.wrap(Bukkit.getEntity(uuid))
            }

            fn("console") { _, _, _ ->
                bindings.wrap(Bukkit.getConsoleSender())
            }

            fn("tps") { _, _, _ ->
                val tpsArray = runCatching {
                    val method = Bukkit::class.java.getMethod("getTPS")
                    method.invoke(null) as? DoubleArray
                }.getOrNull() ?: doubleArrayOf(20.0, 20.0, 20.0)
                NexoValue.ListVal(tpsArray.map { NexoValue.Num(it) }.toMutableList())
            }

            fn("mspt") { _, _, _ ->
                val msptVal = runCatching {
                    val method = Bukkit::class.java.getMethod("getAverageTickTime")
                    method.invoke(null) as? Double
                }.getOrNull() ?: 0.0
                NexoValue.Num(msptVal)
            }

            // =================================================================
            // CONSTRUCTORS
            // =================================================================

            fn("location") { _, args, named ->
                val worldArg = args.getOrNull(0)
                val world = when (worldArg) {
                    is ObjectBindings.WorldWrapper -> worldArg.world
                    is NexoValue.Str -> Bukkit.getWorld(worldArg.value)
                    else -> null
                } ?: throw NexoRuntimeException("location() requires a valid World as its first argument.")

                val x = args.getOrNull(1)?.asDouble("x") ?: 0.0
                val y = args.getOrNull(2)?.asDouble("y") ?: 0.0
                val z = args.getOrNull(3)?.asDouble("z") ?: 0.0
                val yaw = (args.getOrNull(4) ?: named["yaw"])?.asDouble("yaw")?.toFloat() ?: 0f
                val pitch = (args.getOrNull(5) ?: named["pitch"])?.asDouble("pitch")?.toFloat() ?: 0f
                bindings.wrap(Location(world, x, y, z, yaw, pitch))
            }

            fn("item") { _, args, named ->
                val matName = args.getOrNull(0)?.asString()?.uppercase()?.removePrefix("MINECRAFT:")
                    ?: throw NexoRuntimeException("item() requires a material name.")
                val material = Material.matchMaterial(matName)
                    ?: throw NexoRuntimeException("Unknown material '$matName'.")

                val amount = (args.getOrNull(1) ?: named["amount"])?.asDouble("amount")?.toInt() ?: 1
                val stack = ItemStack(material, amount.coerceAtLeast(1))
                val meta = stack.itemMeta

                val customName = (args.getOrNull(2) ?: named["name"])?.asString()
                if (customName != null && meta != null) {
                    meta.setDisplayName(bindings.colorize(customName))
                }

                val loreVal = args.getOrNull(3) ?: named["lore"]
                if (loreVal is NexoValue.ListVal && meta != null) {
                    meta.lore = loreVal.elements.map { bindings.colorize(it.asString()) }
                }

                named["custom_model_data"]?.let {
                    meta?.setCustomModelData(it.asDouble("custom_model_data").toInt())
                }

                stack.itemMeta = meta
                bindings.wrap(stack)
            }

            fn("potion_effect", "potionEffect") { _, args, named ->
                val typeName = args.getOrNull(0)?.asString()?.uppercase()
                    ?: throw NexoRuntimeException("potion_effect() requires an effect type.")
                val type = PotionEffectType.getByName(typeName)
                    ?: throw NexoRuntimeException("Unknown potion effect '$typeName'.")
                val duration = (args.getOrNull(1) ?: named["duration_ticks"])?.asDouble()?.toInt() ?: 100
                val amplifier = (args.getOrNull(2) ?: named["amplifier"])?.asDouble()?.toInt() ?: 0
                NexoValue.of(PotionEffect(type, duration, amplifier).toString())
            }

            fn("bossbar") { _, args, named ->
                val title = bindings.colorize(args.getOrNull(0)?.asString() ?: "")
                val colorName = (args.getOrNull(1) ?: named["color"])?.asString()?.uppercase() ?: "PURPLE"
                val styleName = (args.getOrNull(2) ?: named["style"])?.asString()?.uppercase() ?: "SOLID"
                val progress = (args.getOrNull(3) ?: named["progress"])?.asDouble() ?: 1.0

                val color = runCatching { BarColor.valueOf(colorName) }.getOrDefault(BarColor.PURPLE)
                val style = runCatching { BarStyle.valueOf(styleName) }.getOrDefault(BarStyle.SOLID)
                val bar = Bukkit.createBossBar(title, color, style)
                bar.progress = progress.coerceIn(0.0, 1.0)

                object : NexoValue.BoundObject("BossBar") {
                    override fun getProperty(name: String): NexoValue? = when (name) {
                        "title" -> NexoValue.Str(bar.title)
                        "progress" -> NexoValue.Num(bar.progress)
                        "add_player" -> NexoValue.Func("add_player") { _, a, _ ->
                            (a.firstOrNull() as? ObjectBindings.PlayerWrapper)?.player?.let { bar.addPlayer(it) }
                            NexoValue.Null
                        }
                        "remove_player" -> NexoValue.Func("remove_player") { _, a, _ ->
                            (a.firstOrNull() as? ObjectBindings.PlayerWrapper)?.player?.let { bar.removePlayer(it) }
                            NexoValue.Null
                        }
                        "remove_all" -> NexoValue.Func("remove_all") { _, _, _ ->
                            bar.removeAll()
                            NexoValue.Null
                        }
                        else -> null
                    }

                    override fun setProperty(name: String, value: NexoValue) {
                        when (name) {
                            "title" -> bar.setTitle(bindings.colorize(value.asString()))
                            "progress" -> bar.progress = value.asDouble().coerceIn(0.0, 1.0)
                            else -> super.setProperty(name, value)
                        }
                    }
                }
            }

            fn("inventory") { _, args, named ->
                val rowsOrType = args.getOrNull(0)
                val title = bindings.colorize((args.getOrNull(1) ?: named["title"])?.asString() ?: "")
                val inv = if (rowsOrType is NexoValue.Num) {
                    val slots = rowsOrType.asInt().coerceIn(1, 6) * 9
                    Bukkit.createInventory(null, slots, title)
                } else {
                    val typeName = rowsOrType?.asString()?.uppercase() ?: "CHEST"
                    val type = runCatching { InventoryType.valueOf(typeName) }.getOrDefault(InventoryType.CHEST)
                    Bukkit.createInventory(null, type, title)
                }
                bindings.wrap(inv)
            }

            // =================================================================
            // MESSAGING, COMMANDS & SERVER UTILITIES
            // =================================================================

            fn("send") { _, args, _ ->
                val target = args.getOrNull(0)
                val msg = bindings.colorize(args.getOrNull(1)?.asString() ?: "")
                when (target) {
                    is ObjectBindings.PlayerWrapper -> target.player.sendMessage(msg)
                    is ObjectBindings.SenderWrapper -> target.sender.sendMessage(msg)
                    is ObjectBindings.WorldWrapper -> target.world.players.forEach { it.sendMessage(msg) }
                    is NexoValue.ListVal -> target.elements.forEach { elem ->
                        (elem as? ObjectBindings.PlayerWrapper)?.player?.sendMessage(msg)
                    }
                    else -> Unit
                }
                NexoValue.Null
            }

            fn("broadcast") { _, args, named ->
                val msg = bindings.colorize(args.getOrNull(0)?.asString() ?: "")
                val perm = (args.getOrNull(1) ?: named["permission"])?.asString()
                if (perm != null) Bukkit.broadcast(msg, perm) else Bukkit.broadcastMessage(msg)
                NexoValue.Null
            }

            fn("execute") { _, args, named ->
                val cmd = args.getOrNull(0)?.asString()?.removePrefix("/")
                    ?: throw NexoRuntimeException("execute() requires a command string.")
                val senderArg = args.getOrNull(1) ?: named["sender"]
                val sender = when (senderArg) {
                    is ObjectBindings.PlayerWrapper -> senderArg.player
                    is ObjectBindings.SenderWrapper -> senderArg.sender
                    else -> Bukkit.getConsoleSender()
                }
                NexoValue.Bool(Bukkit.dispatchCommand(sender, cmd))
            }

            fn("log", "print") { _, args, named ->
                val msg = args.joinToString(" ") { it.asString() }
                val level = named["level"]?.asString()?.uppercase() ?: "INFO"
                when (level) {
                    "WARN", "WARNING" -> context.plugin.logger.warning("[${context.scriptName}] $msg")
                    "ERROR", "SEVERE" -> context.plugin.logger.severe("[${context.scriptName}] $msg")
                    else -> context.plugin.logger.info("[${context.scriptName}] $msg")
                }
                NexoValue.Null
            }

            // =================================================================
            // CONDITIONS & PYTHON/JS BUILT-IN HELPERS
            // =================================================================

            fn("plugin_exists", "pluginExists") { _, args, _ ->
                val name = args.firstOrNull()?.asString() ?: return@fn NexoValue.Bool(false)
                NexoValue.Bool(Bukkit.getPluginManager().isPluginEnabled(name))
            }

            fn("is_paper", "isPaper") { _, _, _ ->
                NexoValue.Bool(isPaperRuntime)
            }

            fn("chance") { _, args, _ ->
                val raw = args.firstOrNull()?.asDouble("chance") ?: 0.0
                val prob = if (raw > 1.0) raw / 100.0 else raw
                NexoValue.Bool(ThreadLocalRandom.current().nextDouble() < prob)
            }

            fn("range") { _, args, _ ->
                val start: Int
                val end: Int
                val step: Int
                when (args.size) {
                    1 -> {
                        start = 0
                        end = args[0].asDouble().toInt()
                        step = 1
                    }
                    2 -> {
                        start = args[0].asDouble().toInt()
                        end = args[1].asDouble().toInt()
                        step = 1
                    }
                    3 -> {
                        start = args[0].asDouble().toInt()
                        end = args[1].asDouble().toInt()
                        step = args[2].asDouble().toInt()
                    }
                    else -> throw NexoRuntimeException("range() expects 1 to 3 arguments.")
                }
                if (step == 0) throw NexoRuntimeException("range() step cannot be zero.")

                val result = mutableListOf<NexoValue>()
                var i = start
                while ((step > 0 && i < end) || (step < 0 && i > end)) {
                    result.add(NexoValue.Num(i.toDouble()))
                    i += step
                }
                NexoValue.ListVal(result)
            }
        }
    }
}
