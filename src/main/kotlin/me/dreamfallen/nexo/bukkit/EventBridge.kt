// Maps '@event(...)' to Bukkit EventExecutor listeners
package me.dreamfallen.nexo.bukkit

import me.dreamfallen.nexo.lang.ast.Stmt
import me.dreamfallen.nexo.runtime.Environment
import me.dreamfallen.nexo.runtime.Interpreter
import me.dreamfallen.nexo.runtime.NexoRuntimeException
import me.dreamfallen.nexo.runtime.NexoValue
import org.bukkit.Bukkit
import org.bukkit.event.*
import org.bukkit.event.block.*
import org.bukkit.event.entity.*
import org.bukkit.event.inventory.*
import org.bukkit.event.player.*
import org.bukkit.event.server.*
import org.bukkit.event.vehicle.*
import org.bukkit.event.weather.*
import org.bukkit.event.world.*
import org.bukkit.event.enchantment.*
import org.spigotmc.event.player.PlayerSpawnLocationEvent
import org.bukkit.plugin.EventExecutor
import org.bukkit.plugin.java.JavaPlugin
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom

class EventBridge(
    private val plugin: JavaPlugin,
    private val bindings: ObjectBindings
) {
    private val cooldowns = ConcurrentHashMap<String, Long>()

    private data class CompiledFilters(
        val chanceProb: Double?,
        val allowedWorlds: Set<String>?,
        val cooldownMs: Long?,
        val expectedBlock: String?,
        val expectedItem: String?,
        val expectedAction: String?,
        val expectedEntityType: String?,
        val expectedCause: String?
    )

    private fun compileFilters(
        decl: Stmt.EventDecl,
        interpreter: Interpreter,
        env: Environment
    ): CompiledFilters {
        val opts = decl.options
        val chanceProb = opts["chance"]?.let {
            val raw = interpreter.evaluate(it, env).asDouble("chance")
            if (raw > 1.0) raw / 100.0 else raw
        }
        val allowedWorlds = opts["worlds"]?.let {
            when (val v = interpreter.evaluate(it, env)) {
                is NexoValue.Str -> setOf(v.value.lowercase())
                is NexoValue.ListVal -> v.elements.map { e -> e.asString().lowercase() }.toSet()
                else -> emptySet()
            }
        }
        val cooldownMs = opts["cooldown"]?.let {
            interpreter.parseTicks(interpreter.evaluate(it, env), decl.line) * 50L
        }

        return CompiledFilters(
            chanceProb = chanceProb,
            allowedWorlds = allowedWorlds,
            cooldownMs = cooldownMs,
            expectedBlock = opts["block"]?.let { interpreter.evaluate(it, env).asString().uppercase() },
            expectedItem = opts["item"]?.let { interpreter.evaluate(it, env).asString().uppercase() },
            expectedAction = opts["action"]?.let { interpreter.evaluate(it, env).asString().uppercase() },
            expectedEntityType = opts["entity_type"]?.let { interpreter.evaluate(it, env).asString().uppercase() },
            expectedCause = opts["cause"]?.let { interpreter.evaluate(it, env).asString().uppercase() }
        )
    }

    fun bind(decl: Stmt.EventDecl, interpreter: Interpreter, parentEnv: Environment): Listener {
        val eventClasses = resolveEventClasses(decl.eventName, decl.line)
        val priority = parsePriority(decl.options["priority"], interpreter, parentEnv)
        val ignoreCancelled = decl.options["ignore_cancelled"]?.let {
            interpreter.evaluate(it, parentEnv).isTruthy()
        } ?: false

        // Pre-compile all filters once at bind time
        val filters = compileFilters(decl, interpreter, parentEnv)
        val paramName = decl.paramName?.lexeme ?: "event"
        val listener = object : Listener {}

        val executor = EventExecutor { _, event ->
            if (!passesCompiledFilters(decl, filters, event)) return@EventExecutor

            val eventEnv = Environment(parentEnv)
            eventEnv.define(paramName, bindings.wrap(event))

            try {
                interpreter.executeBlock(decl.body, eventEnv)
            } catch (ex: Exception) {
                plugin.logger.warning("[Nexo] Error handling event '${decl.eventName}': ${ex.message}")
            }
        }

        for (clazz in eventClasses) {
            Bukkit.getPluginManager().registerEvent(
                clazz, listener, priority, executor, plugin, ignoreCancelled
            )
        }
        return listener
    }

    private fun passesCompiledFilters(
        decl: Stmt.EventDecl,
        f: CompiledFilters,
        event: Event
    ): Boolean {
        f.chanceProb?.let { prob ->
            if (ThreadLocalRandom.current().nextDouble() >= prob) return false
        }

        f.allowedWorlds?.let { worlds ->
            val worldName = extractWorldName(event)?.lowercase() ?: return false
            if (worldName !in worlds) return false
        }

        f.expectedAction?.let { expected ->
            if ((event as? PlayerInteractEvent)?.action?.name != expected) return false
        }

        f.expectedBlock?.let { expected ->
            val actual = when (event) {
                is BlockEvent -> event.block.type.name
                is PlayerInteractEvent -> event.clickedBlock?.type?.name
                else -> null
            }
            if (actual != expected) return false
        }

        f.expectedItem?.let { expected ->
            val actual = when (event) {
                is PlayerInteractEvent -> event.item?.type?.name
                is PlayerItemConsumeEvent -> event.item.type.name
                else -> null
            }
            if (actual != expected) return false
        }

        f.expectedEntityType?.let { expected ->
            val actual = when (event) {
                is EntityEvent -> event.entityType.name
                is PlayerInteractEntityEvent -> event.rightClicked.type.name
                else -> null
            }
            if (actual != expected) return false
        }

        f.expectedCause?.let { expected ->
            val actual = when (event) {
                is EntityDamageEvent -> event.cause.name
                is PlayerTeleportEvent -> event.cause.name
                else -> null
            }
            if (actual != expected) return false
        }

        // Check cooldown last so failed cheap filters don't trigger cooldowns
        f.cooldownMs?.let { ms ->
            val now = System.currentTimeMillis()
            if (cooldowns.size > 10_000) {
                cooldowns.entries.removeIf { it.value <= now }
            }
            val actorKey = extractActorId(event) ?: "global"
            val bucketKey = "${decl.eventName}:${decl.line}:$actorKey"
            val expiresAt = cooldowns[bucketKey] ?: 0L
            if (now < expiresAt) return false
            cooldowns[bucketKey] = now + ms
        }

        return true
    }

private fun extractWorldName(event: Event): String? = when (event) {
    is PlayerEvent -> event.player.world.name
    is EntityEvent -> event.entity.world.name
    is BlockEvent -> event.block.world.name
    is WorldEvent -> event.world.name
    else -> null
}

private fun extractActorId(event: Event): String? = when (event) {
    is PlayerEvent -> event.player.uniqueId.toString()
    is BlockBreakEvent -> event.player.uniqueId.toString()
    is BlockPlaceEvent -> event.player.uniqueId.toString()
    is InventoryClickEvent -> event.whoClicked.uniqueId.toString()
    is EntityEvent -> event.entity.uniqueId.toString()
    else -> null
}

private fun parsePriority(
    expr: me.dreamfallen.nexo.lang.ast.Expr?,
    interpreter: Interpreter,
    env: Environment
): EventPriority {
    val evaluated = expr?.let { interpreter.evaluate(it, env) } ?: return EventPriority.NORMAL

    if (evaluated is NexoValue.Num) {
        return when (evaluated.asInt()) {
            1 -> EventPriority.HIGHEST
            2 -> EventPriority.HIGH
            3 -> EventPriority.NORMAL
            4 -> EventPriority.LOW
            5 -> EventPriority.LOWEST
            else -> if (evaluated.value < 1.0) EventPriority.HIGHEST else EventPriority.LOWEST
        }
    }

    val raw = evaluated.asString().trim().uppercase()
    if (raw.isEmpty()) return EventPriority.NORMAL

    raw.toIntOrNull()?.let { num ->
        return when (num) {
            1 -> EventPriority.HIGHEST
            2 -> EventPriority.HIGH
            3 -> EventPriority.NORMAL
            4 -> EventPriority.LOW
            5 -> EventPriority.LOWEST
            else -> if (num < 1) EventPriority.HIGHEST else EventPriority.LOWEST
        }
    }

    return runCatching {
        EventPriority.valueOf(raw)
    }.getOrDefault(EventPriority.NORMAL)
}

private fun resolveEventClasses(name: String, line: Int): List<Class<out Event>> {
    val key = name.trim().lowercase()
    EVENT_MAP[key]?.let { return it }

    // Optional Paper-only events resolved safely via reflection so Spigot never crashes
    PAPER_EVENT_NAMES[key]?.let { className ->
        val loaded = runCatching {
            Class.forName(className).asSubclass(Event::class.java)
        }.getOrNull()

        if (loaded != null) return listOf(loaded)
    }

    // Allow fully qualified custom Bukkit event class names
    runCatching {
        Class.forName(name).asSubclass(Event::class.java)
    }.getOrNull()?.let {
        return listOf(it)
    }

    throw NexoRuntimeException("Unknown or unsupported event '$name'.", line)
}

companion object {
    private val PAPER_EVENT_NAMES: Map<String, String> = mapOf(
    "player_jump" to "com.destroystokyo.paper.event.player.PlayerJumpEvent",
    "player_stop_using_item" to "io.papermc.paper.event.player.PlayerStopUsingItemEvent",
    "player_item_cooldown" to "io.papermc.paper.event.player.PlayerItemCooldownEvent",
    "player_recipe_book_click" to "com.destroystokyo.paper.event.player.PlayerRecipeBookClickEvent",
    "witch_consume_potion" to "com.destroystokyo.paper.event.entity.WitchConsumePotionEvent",
    "witch_throw_potion" to "com.destroystokyo.paper.event.entity.WitchThrowPotionEvent",
    "warden_anger_change" to "io.papermc.paper.event.entity.WardenAngerChangeEvent",
    "structure_locate" to "io.papermc.paper.event.world.AsyncStructureLocateEvent",
    "player_open_sign" to "io.papermc.paper.event.player.PlayerOpenSignEvent",
    "entity_despawn" to "org.bukkit.event.entity.EntityRemoveEvent"
    )

    @Suppress("DEPRECATION")
    private val EVENT_MAP: Map<String, List<Class<out Event>>> = mapOf<String, List<Class<out Event>>>(
        // Server & Commands
        "server_load" to listOf(ServerLoadEvent::class.java),
        "command" to listOf(
            PlayerCommandPreprocessEvent::class.java,
            ServerCommandEvent::class.java
        ),
        "command_send" to listOf(PlayerCommandSendEvent::class.java),
        "tab_complete" to listOf(TabCompleteEvent::class.java),
        "server_list_ping" to listOf(ServerListPingEvent::class.java),
        "plugin_enable" to listOf(PluginEnableEvent::class.java),
        "plugin_disable" to listOf(PluginDisableEvent::class.java),
        "broadcast_message" to listOf(BroadcastMessageEvent::class.java),

        // Player Connection & Session
        "player_pre_login" to listOf(AsyncPlayerPreLoginEvent::class.java),
        "player_login" to listOf(PlayerLoginEvent::class.java),
        "player_join" to listOf(PlayerJoinEvent::class.java),
        "player_quit" to listOf(PlayerQuitEvent::class.java),
        "player_kick" to listOf(PlayerKickEvent::class.java),
        "player_spawn_location" to listOf(PlayerSpawnLocationEvent::class.java),
        "player_respawn" to listOf(PlayerRespawnEvent::class.java),
        "player_death" to listOf(PlayerDeathEvent::class.java),
        "player_chat" to listOf(AsyncPlayerChatEvent::class.java),
        "player_gamemode_change" to listOf(PlayerGameModeChangeEvent::class.java),
        "player_changed_world" to listOf(PlayerChangedWorldEvent::class.java),
        "player_locale_change" to listOf(PlayerLocaleChangeEvent::class.java),

        // Movement & Input
        "player_move" to listOf(PlayerMoveEvent::class.java),
        "player_teleport" to listOf(PlayerTeleportEvent::class.java),
        "player_velocity" to listOf(PlayerVelocityEvent::class.java),
        "player_sneak" to listOf(PlayerToggleSneakEvent::class.java),
        "player_sprint" to listOf(PlayerToggleSprintEvent::class.java),
        "player_flight" to listOf(PlayerToggleFlightEvent::class.java),
        "entity_glide" to listOf(EntityToggleGlideEvent::class.java),
        "entity_swim" to listOf(EntityToggleSwimEvent::class.java),
        "entity_pose_change" to listOf(EntityPoseChangeEvent::class.java),
        "player_riptide" to listOf(PlayerRiptideEvent::class.java),

        // Interaction & Items
        "player_interact" to listOf(PlayerInteractEvent::class.java),
        "player_interact_entity" to listOf(PlayerInteractEntityEvent::class.java),
        "player_interact_at_entity" to listOf(PlayerInteractAtEntityEvent::class.java),
        "player_arm_swing" to listOf(PlayerAnimationEvent::class.java),
        "player_swap_hands" to listOf(PlayerSwapHandItemsEvent::class.java),
        "player_hotbar_change" to listOf(PlayerItemHeldEvent::class.java),
        "player_drop_item" to listOf(PlayerDropItemEvent::class.java),
        "entity_pickup_item" to listOf(EntityPickupItemEvent::class.java),
        "player_pickup_arrow" to listOf(PlayerPickupArrowEvent::class.java),
        "player_consume" to listOf(PlayerItemConsumeEvent::class.java),
        "player_item_damage" to listOf(PlayerItemDamageEvent::class.java),
        "player_item_break" to listOf(PlayerItemBreakEvent::class.java),
        "player_item_mend" to listOf(PlayerItemMendEvent::class.java),
        "player_bucket_fill" to listOf(PlayerBucketFillEvent::class.java),
        "player_bucket_empty" to listOf(PlayerBucketEmptyEvent::class.java),
        "player_fish" to listOf(PlayerFishEvent::class.java),
        "player_egg_throw" to listOf(PlayerEggThrowEvent::class.java),
        "player_exp_change" to listOf(PlayerExpChangeEvent::class.java),
        "player_level_change" to listOf(PlayerLevelChangeEvent::class.java),
        "player_advancement" to listOf(PlayerAdvancementDoneEvent::class.java),
        "player_book_edit" to listOf(PlayerEditBookEvent::class.java),
        "sign_change" to listOf(SignChangeEvent::class.java),
        "player_bed_enter" to listOf(PlayerBedEnterEvent::class.java),
        "player_bed_leave" to listOf(PlayerBedLeaveEvent::class.java),
        "player_portal" to listOf(PlayerPortalEvent::class.java),
        "player_shear_entity" to listOf(PlayerShearEntityEvent::class.java),

        // Inventory & Crafting
        "inventory_click" to listOf(InventoryClickEvent::class.java),
        "inventory_drag" to listOf(InventoryDragEvent::class.java),
        "inventory_open" to listOf(InventoryOpenEvent::class.java),
        "inventory_close" to listOf(InventoryCloseEvent::class.java),
        "inventory_move_item" to listOf(InventoryMoveItemEvent::class.java),
        "inventory_pickup_item" to listOf(InventoryPickupItemEvent::class.java),
        "craft_item" to listOf(CraftItemEvent::class.java),
        "prepare_craft" to listOf(PrepareItemCraftEvent::class.java),
        "smith_item" to listOf(SmithItemEvent::class.java),
        "enchant_item" to listOf(EnchantItemEvent::class.java),
        "furnace_smelt" to listOf(FurnaceSmeltEvent::class.java),
        "furnace_burn" to listOf(FurnaceBurnEvent::class.java),
        "furnace_extract" to listOf(FurnaceExtractEvent::class.java),
        "brew" to listOf(BrewEvent::class.java),

        // Combat & Projectiles
        "entity_damage" to listOf(EntityDamageEvent::class.java),
        "entity_damage_by_entity" to listOf(EntityDamageByEntityEvent::class.java),
        "entity_damage_by_block" to listOf(EntityDamageByBlockEvent::class.java),
        "entity_death" to listOf(EntityDeathEvent::class.java),
        "entity_heal" to listOf(EntityRegainHealthEvent::class.java),
        "entity_combust" to listOf(EntityCombustEvent::class.java),
        "entity_resurrect" to listOf(EntityResurrectEvent::class.java),
        "food_level_change" to listOf(FoodLevelChangeEvent::class.java),
        "potion_effect" to listOf(EntityPotionEffectEvent::class.java),
        "potion_splash" to listOf(PotionSplashEvent::class.java),
        "entity_shoot_bow" to listOf(EntityShootBowEvent::class.java),
        "projectile_launch" to listOf(ProjectileLaunchEvent::class.java),
        "projectile_hit" to listOf(ProjectileHitEvent::class.java),
        "firework_explode" to listOf(FireworkExplodeEvent::class.java),

        // Entities & Vehicles
        "entity_spawn" to listOf(EntitySpawnEvent::class.java),
        "spawner_spawn" to listOf(SpawnerSpawnEvent::class.java),
        "entity_target" to listOf(EntityTargetEvent::class.java),
        "entity_tame" to listOf(EntityTameEvent::class.java),
        "entity_breed" to listOf(EntityBreedEvent::class.java),
        "entity_transform" to listOf(EntityTransformEvent::class.java),
        "entity_change_block" to listOf(EntityChangeBlockEvent::class.java),
        "entity_mount" to listOf(EntityMountEvent::class.java),
        "entity_dismount" to listOf(EntityDismountEvent::class.java),
        "creeper_power" to listOf(CreeperPowerEvent::class.java),
        "slime_split" to listOf(SlimeSplitEvent::class.java),
        "piglin_barter" to listOf(PiglinBarterEvent::class.java),
        "vehicle_create" to listOf(VehicleCreateEvent::class.java),
        "vehicle_destroy" to listOf(VehicleDestroyEvent::class.java),
        "vehicle_enter" to listOf(VehicleEnterEvent::class.java),
        "vehicle_exit" to listOf(VehicleExitEvent::class.java),
        "vehicle_move" to listOf(VehicleMoveEvent::class.java),

        // Blocks & Redstone
        "block_break" to listOf(BlockBreakEvent::class.java),
        "block_place" to listOf(BlockPlaceEvent::class.java),
        "block_multi_place" to listOf(BlockMultiPlaceEvent::class.java),
        "block_can_build" to listOf(BlockCanBuildEvent::class.java),
        "block_damage" to listOf(BlockDamageEvent::class.java),
        "block_drop_item" to listOf(BlockDropItemEvent::class.java),
        "block_exp" to listOf(BlockExpEvent::class.java),
        "block_burn" to listOf(BlockBurnEvent::class.java),
        "block_ignite" to listOf(BlockIgniteEvent::class.java),
        "block_fade" to listOf(BlockFadeEvent::class.java),
        "block_form" to listOf(BlockFormEvent::class.java),
        "block_spread" to listOf(BlockSpreadEvent::class.java),
        "block_grow" to listOf(BlockGrowEvent::class.java),
        "structure_grow" to listOf(StructureGrowEvent::class.java),
        "block_fertilize" to listOf(BlockFertilizeEvent::class.java),
        "block_physics" to listOf(BlockPhysicsEvent::class.java),
        "block_from_to" to listOf(BlockFromToEvent::class.java),
        "redstone_change" to listOf(BlockRedstoneEvent::class.java),
        "piston_extend" to listOf(BlockPistonExtendEvent::class.java),
        "piston_retract" to listOf(BlockPistonRetractEvent::class.java),
        "note_play" to listOf(NotePlayEvent::class.java),
        "leaves_decay" to listOf(LeavesDecayEvent::class.java),
        "tnt_prime" to listOf(TNTPrimeEvent::class.java),

        // World, Weather, Explosions & Raids
        "entity_explode" to listOf(EntityExplodeEvent::class.java),
        "block_explode" to listOf(BlockExplodeEvent::class.java),
        "explosion_prime" to listOf(ExplosionPrimeEvent::class.java),
        "weather_change" to listOf(WeatherChangeEvent::class.java),
        "thunder_change" to listOf(ThunderChangeEvent::class.java),
        "lightning_strike" to listOf(LightningStrikeEvent::class.java),
        "chunk_load" to listOf(ChunkLoadEvent::class.java),
        "chunk_unload" to listOf(ChunkUnloadEvent::class.java),
        "world_init" to listOf(WorldInitEvent::class.java),
        "world_load" to listOf(WorldLoadEvent::class.java),
        "world_unload" to listOf(WorldUnloadEvent::class.java),
        "world_save" to listOf(WorldSaveEvent::class.java),
        "portal_create" to listOf(PortalCreateEvent::class.java),
        "time_skip" to listOf(TimeSkipEvent::class.java),
        "loot_generate" to listOf(LootGenerateEvent::class.java)
    )
}
}
