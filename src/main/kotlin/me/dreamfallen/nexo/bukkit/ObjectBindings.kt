// Exposes '.name', '.sendMessage()', '.give()', etc. on Bukkit objects
package me.dreamfallen.nexo.bukkit

import me.dreamfallen.nexo.runtime.Environment
import me.dreamfallen.nexo.runtime.Interpreter
import me.dreamfallen.nexo.runtime.NexoRuntimeException
import me.dreamfallen.nexo.runtime.NexoValue
import org.bukkit.*
import org.bukkit.attribute.Attribute
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.TileState
import org.bukkit.command.CommandSender
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.*
import org.bukkit.event.Cancellable
import org.bukkit.event.Event
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.ProjectileHitEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.player.*
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemFlag
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataHolder
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.util.Vector
import org.joml.Vector3d
import java.util.UUID

class ObjectBindings(private val plugin: JavaPlugin) {

    private val soundCache = java.util.concurrent.ConcurrentHashMap<String, Sound?>()
    private val potionCache = java.util.concurrent.ConcurrentHashMap<String, PotionEffectType?>()
    private val attributeCache = java.util.concurrent.ConcurrentHashMap<String, Attribute?>()
    private val projectileClassCache = java.util.concurrent.ConcurrentHashMap<String, Class<out Projectile>>()
    private val pdcKeyCache = java.util.concurrent.ConcurrentHashMap<String, NamespacedKey>()

    private fun resolveSound(raw: String): Sound? =
        soundCache.computeIfAbsent(raw) {
            runCatching { Sound.valueOf(it.uppercase().replace('.', '_')) }.getOrNull()
        }

    private fun resolvePotion(raw: String): PotionEffectType? =
        potionCache.computeIfAbsent(raw) {
            PotionEffectType.getByName(it.uppercase())
        }

    private fun resolveAttribute(raw: String): Attribute? =
        attributeCache.computeIfAbsent(raw) {
            runCatching { Attribute.valueOf(it.uppercase()) }.getOrNull()
        }

    private fun resolveProjectileClass(raw: String): Class<out Projectile> =
        projectileClassCache.computeIfAbsent(raw) {
            val entityType = runCatching { EntityType.valueOf(it.uppercase()) }.getOrNull()
                ?: EntityType.ARROW
            entityType.entityClass?.asSubclass(Projectile::class.java) ?: Arrow::class.java
        }

    private fun resolvePdcKey(key: String): NamespacedKey =
        pdcKeyCache.computeIfAbsent(key.lowercase()) {
            NamespacedKey(plugin, it)
        }
    fun wrap(raw: Any?): NexoValue = when (raw) {
        null -> NexoValue.Null
        is NexoValue -> raw
        is Player -> PlayerWrapper(raw)
        is LivingEntity -> LivingEntityWrapper(raw)
        is Entity -> EntityWrapper(raw)
        is Block -> BlockWrapper(raw)
        is ItemStack -> ItemWrapper(raw)
        is Location -> LocationWrapper(raw)
        is World -> WorldWrapper(raw)
        is Inventory -> InventoryWrapper(raw)
        is Event -> EventWrapper(raw)
        is CommandSender -> SenderWrapper(raw)
        is Collection<*> -> NexoValue.ListVal(raw.map { wrap(it) }.toMutableList())
        is Array<*> -> NexoValue.ListVal(raw.map { wrap(it) }.toMutableList())
        else -> NexoValue.of(raw)
    }

    @Suppress("DEPRECATION")
    fun colorize(text: String): String =
        ChatColor.translateAlternateColorCodes('&', text)

    private fun fn(
        name: String,
        block: (List<NexoValue>, Map<String, NexoValue>) -> NexoValue,
    ): NexoValue.Func =
        NexoValue.Func(name) { _, args, named -> block(args, named) }

    // =========================================================================
    // EVENT WRAPPER
    // =========================================================================

    inner class EventWrapper(val event: Event) :
        NexoValue.BoundObject(event.eventName),
        Interpreter.BukkitWrapper {

        override fun unwrap(): Any = event

        override fun getProperty(name: String): NexoValue? = when (name) {
            "name", "event_name" -> NexoValue.Str(event.eventName)
            "is_async", "isAsynchronous" -> NexoValue.Bool(event.isAsynchronous)
            "is_cancelled", "cancelled" ->
                NexoValue.Bool((event as? Cancellable)?.isCancelled ?: false)

            "cancel" -> fn("cancel") { _, _ ->
                (event as? Cancellable)?.isCancelled = true
                NexoValue.Null
            }

            "uncancel" -> fn("uncancel") { _, _ ->
                (event as? Cancellable)?.isCancelled = false
                NexoValue.Null
            }

            "player" -> when (event) {
                is PlayerEvent -> wrap(event.player)
                is BlockBreakEvent -> wrap(event.player)
                is BlockPlaceEvent -> wrap(event.player)
                is InventoryClickEvent -> wrap(event.whoClicked)
                is EntityDeathEvent -> wrap(event.entity.killer)
                else -> null
            }

            "entity" -> when (event) {
                is org.bukkit.event.entity.EntityEvent -> wrap(event.entity)
                is PlayerInteractEntityEvent -> wrap(event.rightClicked)
                else -> null
            }

            "damager" ->
                (event as? EntityDamageByEntityEvent)?.let { wrap(it.damager) }

            "block" -> when (event) {
                is org.bukkit.event.block.BlockEvent -> wrap(event.block)
                is PlayerInteractEvent -> wrap(event.clickedBlock)
                else -> null
            }

            "item" -> when (event) {
                is PlayerInteractEvent -> wrap(event.item)
                is PlayerItemConsumeEvent -> wrap(event.item)
                is InventoryClickEvent -> wrap(event.currentItem)
                else -> null
            }

            "action" ->
                (event as? PlayerInteractEvent)?.let { NexoValue.Str(it.action.name) }

            "hand" -> when (event) {
                is PlayerInteractEvent -> NexoValue.Str(event.hand?.name ?: "HAND")
                is PlayerInteractEntityEvent -> NexoValue.Str(event.hand.name)
                else -> null
            }

            "message" -> when (event) {
                is AsyncPlayerChatEvent -> NexoValue.Str(event.message)
                is PlayerCommandPreprocessEvent -> NexoValue.Str(event.message)
                else -> null
            }

            "damage" ->
                (event as? EntityDamageEvent)?.let { NexoValue.Num(it.damage) }

            "final_damage" ->
                (event as? EntityDamageEvent)?.let { NexoValue.Num(it.finalDamage) }

            "cause" ->
                (event as? EntityDamageEvent)?.let { NexoValue.Str(it.cause.name) }

            "slot" ->
                (event as? InventoryClickEvent)?.let {
                    NexoValue.Num(it.slot.toDouble())
                }

            "click_type" ->
                (event as? InventoryClickEvent)?.let {
                    NexoValue.Str(it.click.name)
                }

            "first_join" ->
                (event as? PlayerJoinEvent)?.let {
                    NexoValue.Bool(!it.player.hasPlayedBefore())
                }

            "hit_block" ->
                (event as? ProjectileHitEvent)?.let { wrap(it.hitBlock) }

            "hit_entity" ->
                (event as? ProjectileHitEvent)?.let { wrap(it.hitEntity) }

            else -> null
        }

        override fun setProperty(name: String, value: NexoValue) {
            when (name) {
                "cancelled", "is_cancelled" ->
                    (event as? Cancellable)?.isCancelled = value.isTruthy()

                "damage" ->
                    (event as? EntityDamageEvent)?.damage =
                        value.asDouble("damage")

                "message" ->
                    (event as? AsyncPlayerChatEvent)?.message =
                        value.asString()

                else -> super.setProperty(name, value)
            }
        }
    }

    // =========================================================================
    // ENTITY & LIVING ENTITY WRAPPERS
    // =========================================================================

    open inner class EntityWrapper(open val entity: Entity) :
        NexoValue.BoundObject("Entity"),
        Interpreter.BukkitWrapper {

        override fun unwrap(): Any = entity

        override fun getProperty(name: String): NexoValue? = when (name) {
            "type" -> NexoValue.Str(entity.type.name)
            "uuid" -> NexoValue.Str(entity.uniqueId.toString())
            "entity_id" -> NexoValue.Num(entity.entityId.toDouble())
            "location" -> wrap(entity.location)
            "world" -> wrap(entity.world)
            "x" -> NexoValue.Num(entity.location.x)
            "y" -> NexoValue.Num(entity.location.y)
            "z" -> NexoValue.Num(entity.location.z)
            "yaw" -> NexoValue.Num(entity.location.yaw.toDouble())
            "pitch" -> NexoValue.Num(entity.location.pitch.toDouble())
            "direction" -> entity.location.direction.let {
                NexoValue.Vec3(Vector3d(it.x, it.y, it.z))
            }
            "velocity" -> entity.velocity.let {
                NexoValue.Vec3(Vector3d(it.x, it.y, it.z))
            }
            "custom_name" ->
                entity.customName?.let { NexoValue.Str(it) } ?: NexoValue.Null
            "pose" -> NexoValue.Str(entity.pose.name)
            "ticks_lived" -> NexoValue.Num(entity.ticksLived.toDouble())
            "fall_distance" -> NexoValue.Num(entity.fallDistance.toDouble())
            "fire_ticks" -> NexoValue.Num(entity.fireTicks.toDouble())
            "freeze_ticks" -> NexoValue.Num(entity.freezeTicks.toDouble())
            "passengers" -> wrap(entity.passengers)
            "vehicle" -> wrap(entity.vehicle)
            "scoreboard_tags" -> wrap(entity.scoreboardTags)

            "is_alive" -> NexoValue.Bool(!entity.isDead)
            "is_dead" -> NexoValue.Bool(entity.isDead)
            "is_valid" -> NexoValue.Bool(entity.isValid)
            "is_on_ground" -> NexoValue.Bool(entity.isOnGround)
            "is_in_water" -> NexoValue.Bool(entity.isInWater)
            "is_in_lava" -> NexoValue.Bool(entity.isInLava)
            "is_glowing" -> NexoValue.Bool(entity.isGlowing)
            "is_invisible" -> NexoValue.Bool(entity.isInvisible)
            "is_invulnerable" -> NexoValue.Bool(entity.isInvulnerable)
            "is_silent" -> NexoValue.Bool(entity.isSilent)
            "has_gravity" -> NexoValue.Bool(entity.hasGravity())
            "is_persistent" -> NexoValue.Bool(entity.isPersistent)
            "is_on_fire" -> NexoValue.Bool(entity.fireTicks > 0)
            "is_frozen" -> NexoValue.Bool(entity.isFrozen)
            "is_passenger" -> NexoValue.Bool(entity.isInsideVehicle)
            "is_empty" -> NexoValue.Bool(entity.isEmpty)

            "teleport" -> fn("teleport") { args, _ ->
                val loc = (args.firstOrNull() as? LocationWrapper)?.loc
                    ?: throw NexoRuntimeException("teleport() requires a Location.")
                NexoValue.Bool(entity.teleport(loc))
            }

            "remove" -> fn("remove") { _, _ ->
                entity.remove()
                NexoValue.Null
            }

            "set_velocity", "setVelocity" -> fn("set_velocity") { args, _ ->
                val v = (args.firstOrNull() as? NexoValue.Vec3)?.value
                    ?: throw NexoRuntimeException("set_velocity() requires a vec3.")
                entity.velocity = Vector(v.x, v.y, v.z)
                NexoValue.Null
            }

            "push" -> fn("push") { args, _ ->
                val v = (args.firstOrNull() as? NexoValue.Vec3)?.value
                    ?: throw NexoRuntimeException("push() requires a vec3.")
                entity.velocity = entity.velocity.add(Vector(v.x, v.y, v.z))
                NexoValue.Null
            }

            "set_rotation", "setRotation" -> fn("set_rotation") { args, _ ->
                val yaw =
                    args.getOrNull(0)?.asDouble("yaw")?.toFloat()
                        ?: entity.location.yaw
                val pitch =
                    args.getOrNull(1)?.asDouble("pitch")?.toFloat()
                        ?: entity.location.pitch
                entity.setRotation(yaw, pitch)
                NexoValue.Null
            }

            "data" -> fn("data") { args, _ ->
                readPdc(
                    entity.persistentDataContainer,
                    args.firstOrNull()?.asString() ?: "",
                )
            }

            "has_data" -> fn("has_data") { args, _ ->
                NexoValue.Bool(
                    hasPdc(
                        entity.persistentDataContainer,
                        args.firstOrNull()?.asString() ?: "",
                    )
                )
            }

            "set_data" -> fn("set_data") { args, _ ->
                if (args.size >= 2) {
                    writePdc(
                        entity.persistentDataContainer,
                        args[0].asString(),
                        args[1],
                    )
                }
                NexoValue.Null
            }

            "remove_data" -> fn("remove_data") { args, _ ->
                args.firstOrNull()?.let {
                    removePdc(
                        entity.persistentDataContainer,
                        it.asString(),
                    )
                }
                NexoValue.Null
            }

            else -> null
        }

        override fun setProperty(name: String, value: NexoValue) {
            when (name) {
                "velocity" -> {
                    val v = (value as? NexoValue.Vec3)?.value
                        ?: throw NexoRuntimeException("velocity must be a vec3.")
                    entity.velocity = Vector(v.x, v.y, v.z)
                }

                "custom_name" ->
                    entity.customName =
                        if (value is NexoValue.Null) null
                        else colorize(value.asString())

                "ticks_lived" ->
                    entity.ticksLived =
                        value.asDouble().toInt().coerceAtLeast(1)

                "fall_distance" ->
                    entity.fallDistance = value.asDouble().toFloat()

                "fire_ticks" ->
                    entity.fireTicks = value.asDouble().toInt()

                "freeze_ticks" ->
                    entity.freezeTicks = value.asDouble().toInt()

                "is_glowing" -> entity.isGlowing = value.isTruthy()
                "is_invisible" -> entity.isInvisible = value.isTruthy()
                "is_invulnerable" -> entity.isInvulnerable = value.isTruthy()
                "is_silent" -> entity.isSilent = value.isTruthy()
                "has_gravity" -> entity.setGravity(value.isTruthy())
                "is_persistent" -> entity.isPersistent = value.isTruthy()
                else -> super.setProperty(name, value)
            }
        }
    }

    open inner class LivingEntityWrapper(open val living: LivingEntity) :
        EntityWrapper(living) {

        override fun getProperty(name: String): NexoValue? = when (name) {
            "health" -> NexoValue.Num(living.health)
            "max_health" -> NexoValue.Num(
                living.getAttribute(Attribute.GENERIC_MAX_HEALTH)?.value ?: 20.0
            )
            "absorption" -> NexoValue.Num(living.absorptionAmount)
            "scale" -> NexoValue.Num(
                living.getAttribute(Attribute.GENERIC_SCALE)?.value ?: 1.0
            )
            "eye_location" -> wrap(living.eyeLocation)
            "eye_height" -> NexoValue.Num(living.eyeHeight)
            "active_item" -> wrap(living.itemInUse)
            "active_item_ticks" ->
                NexoValue.Num(living.itemInUseRemainingTime.toDouble())
            "active_hand" -> NexoValue.Str(living.activeItemHand.name)
            "has_ai" -> NexoValue.Bool(living.hasAI())
            "is_collidable" -> NexoValue.Bool(living.isCollidable)
            "is_gliding" -> NexoValue.Bool(living.isGliding)
            "is_swimming" -> NexoValue.Bool(living.isSwimming)
            "is_climbing" -> NexoValue.Bool(living.isClimbing)
            "killer" -> wrap(living.killer)

            "damage" -> fn("damage") { args, _ ->
                val amt = args.firstOrNull()?.asDouble("damage") ?: 0.0
                val src = (args.getOrNull(1) as? EntityWrapper)?.entity
                if (src != null) living.damage(amt, src)
                else living.damage(amt)
                NexoValue.Null
            }

            "heal" -> fn("heal") { args, _ ->
                val max =
                    living.getAttribute(Attribute.GENERIC_MAX_HEALTH)?.value
                        ?: 20.0
                val amt = args.firstOrNull()?.asDouble("heal") ?: max
                living.health =
                    (living.health + amt).coerceAtMost(max)
                NexoValue.Null
            }

            "kill" -> fn("kill") { _, _ ->
                living.health = 0.0
                NexoValue.Null
            }

            "add_potion", "addPotion" -> fn("add_potion") { args, _ ->
                val typeName = args.getOrNull(0)?.asString() ?: return@fn NexoValue.Null
                val type = resolvePotion(typeName) ?: return@fn NexoValue.Null
                val ticks = args.getOrNull(1)?.asDouble()?.toInt() ?: 100
                val amp = args.getOrNull(2)?.asDouble()?.toInt() ?: 0
                living.addPotionEffect(PotionEffect(type, ticks, amp))
                NexoValue.Null
            }

            "remove_potion" -> fn("remove_potion") { args, _ ->
                val typeName =
                    args.getOrNull(0)?.asString()?.uppercase()
                        ?: return@fn NexoValue.Null
                PotionEffectType.getByName(typeName)?.let {
                    living.removePotionEffect(it)
                }
                NexoValue.Null
            }

            "clear_potions" -> fn("clear_potions") { _, _ ->
                living.activePotionEffects.forEach {
                    living.removePotionEffect(it.type)
                }
                NexoValue.Null
            }

            "has_potion" -> fn("has_potion") { args, _ ->
                val typeName =
                    args.getOrNull(0)?.asString()?.uppercase()
                        ?: return@fn NexoValue.Bool(false)
                val type =
                    PotionEffectType.getByName(typeName)
                        ?: return@fn NexoValue.Bool(false)
                NexoValue.Bool(living.hasPotionEffect(type))
            }

            "set_attribute" -> fn("set_attribute") { args, _ ->
                val attrName = args.getOrNull(0)?.asString() ?: return@fn NexoValue.Null
                val value = args.getOrNull(1)?.asDouble() ?: return@fn NexoValue.Null
                val attr = resolveAttribute(attrName) ?: return@fn NexoValue.Null
                living.getAttribute(attr)?.baseValue = value
                NexoValue.Null
            }

            "launch_projectile" -> fn("launch_projectile") { args, _ ->
                val typeName = args.getOrNull(0)?.asString() ?: "ARROW"
                val launched = living.launchProjectile(resolveProjectileClass(typeName))
                (args.getOrNull(1) as? NexoValue.Vec3)?.value?.let {
                    launched.velocity = Vector(it.x, it.y, it.z)
                }
                wrap(launched)
            }

                wrap(launched)
            }

            else -> super.getProperty(name)
        }

        override fun setProperty(name: String, value: NexoValue) {
            when (name) {
                "health" ->
                    living.health =
                        value.asDouble("health").coerceAtLeast(0.0)

                "max_health" ->
                    living
                        .getAttribute(Attribute.GENERIC_MAX_HEALTH)
                        ?.baseValue = value.asDouble("max_health")

                "absorption" ->
                    living.absorptionAmount =
                        value.asDouble("absorption")

                "scale" ->
                    living
                        .getAttribute(Attribute.GENERIC_SCALE)
                        ?.baseValue = value.asDouble("scale")

                "has_ai" -> living.setAI(value.isTruthy())
                else -> super.setProperty(name, value)
            }
        }
    }

    // =========================================================================
    // PLAYER WRAPPER
    // =========================================================================

    inner class PlayerWrapper(val player: Player) :
        LivingEntityWrapper(player) {

        override fun getProperty(name: String): NexoValue? = when (name) {
            "name" -> NexoValue.Str(player.name)
            "display_name" -> NexoValue.Str(player.displayName)
            "tab_name" -> NexoValue.Str(player.playerListName)
            "ip" -> NexoValue.Str(
                player.address?.address?.hostAddress ?: "unknown"
            )
            "ping" -> NexoValue.Num(player.ping.toDouble())
            "locale" -> NexoValue.Str(player.locale)
            "gamemode" -> NexoValue.Str(player.gameMode.name)
            "food_level" -> NexoValue.Num(player.foodLevel.toDouble())
            "saturation" -> NexoValue.Num(player.saturation.toDouble())
            "exhaustion" -> NexoValue.Num(player.exhaustion.toDouble())
            "exp" -> NexoValue.Num(player.exp.toDouble())
            "level" -> NexoValue.Num(player.level.toDouble())
            "total_exp" ->
                NexoValue.Num(player.totalExperience.toDouble())
            "walk_speed" -> NexoValue.Num(player.walkSpeed.toDouble())
            "fly_speed" -> NexoValue.Num(player.flySpeed.toDouble())
            "inventory" -> wrap(player.inventory)
            "ender_chest" -> wrap(player.enderChest)
            "open_inventory" ->
                wrap(player.openInventory.topInventory)
            "held_slot" ->
                NexoValue.Num(player.inventory.heldItemSlot.toDouble())
            "main_hand" -> wrap(player.inventory.itemInMainHand)
            "off_hand" -> wrap(player.inventory.itemInOffHand)
            "helmet" -> wrap(player.inventory.helmet)
            "chestplate" -> wrap(player.inventory.chestplate)
            "leggings" -> wrap(player.inventory.leggings)
            "boots" -> wrap(player.inventory.boots)
            "compass_target" -> wrap(player.compassTarget)
            "bed_spawn" -> wrap(player.respawnLocation)

            "is_online" -> NexoValue.Bool(player.isOnline)
            "has_played_before" -> NexoValue.Bool(player.hasPlayedBefore())
            "is_op" -> NexoValue.Bool(player.isOp)
            "is_sneaking" -> NexoValue.Bool(player.isSneaking)
            "is_sprinting" -> NexoValue.Bool(player.isSprinting)
            "is_flying" -> NexoValue.Bool(player.isFlying)
            "allow_flight" -> NexoValue.Bool(player.allowFlight)
            "is_sleeping" -> NexoValue.Bool(player.isSleeping)
            "is_blocking" -> NexoValue.Bool(player.isBlocking)
            "is_hand_raised" -> NexoValue.Bool(player.isHandRaised)

            "send", "send_message", "sendMessage" -> fn(name) { args, _ ->
                args.firstOrNull()?.let {
                    player.sendMessage(colorize(it.asString()))
                }
                NexoValue.Null
            }

            "send_actionbar", "sendActionbar" ->
                fn(name) { args, _ ->
                    val msg =
                        colorize(args.firstOrNull()?.asString() ?: "")
                    player.spigot().sendMessage(
                        net.md_5.bungee.api.ChatMessageType.ACTION_BAR,
                        net.md_5.bungee.api.chat.TextComponent(msg),
                    )
                    NexoValue.Null
                }

            "send_title", "sendTitle" -> fn(name) { args, named ->
                val title =
                    colorize(args.getOrNull(0)?.asString() ?: "")
                val sub = colorize(
                    args.getOrNull(1)?.asString()
                        ?: named["subtitle"]?.asString()
                        ?: ""
                )
                val fadeIn =
                    (args.getOrNull(2) ?: named["fade_in"])
                        ?.asDouble()?.toInt()
                        ?: 10
                val stay =
                    (args.getOrNull(3) ?: named["stay"])
                        ?.asDouble()?.toInt()
                        ?: 70
                val fadeOut =
                    (args.getOrNull(4) ?: named["fade_out"])
                        ?.asDouble()?.toInt()
                        ?: 20
                player.sendTitle(title, sub, fadeIn, stay, fadeOut)
                NexoValue.Null
            }

            "clear_title", "reset_title" -> fn(name) { _, _ ->
                player.resetTitle()
                NexoValue.Null
            }

            "play_sound", "playSound" -> fn(name) { args, named ->
                val soundRaw = args.getOrNull(0)?.asString() ?: return@fn NexoValue.Null
                val vol = (args.getOrNull(1) ?: named["volume"])?.asDouble()?.toFloat() ?: 1.0f
                val pitch = (args.getOrNull(2) ?: named["pitch"])?.asDouble()?.toFloat() ?: 1.0f
                val sound = resolveSound(soundRaw)

                if (sound != null) {
                    player.playSound(player.location, sound, vol, pitch)
                } else {
                    player.playSound(player.location, soundRaw.lowercase(), vol, pitch)
                }
                NexoValue.Null
            }

            "give", "give_or_drop" -> fn(name) { args, _ ->
                for (arg in args) {
                    val stack =
                        (arg as? ItemWrapper)?.item
                            ?: continue
                    val leftover =
                        player.inventory.addItem(stack.clone())
                    leftover.values.forEach {
                        player.world.dropItemNaturally(player.location, it)
                    }
                }
                NexoValue.Null
            }

            "has_permission", "hasPermission" ->
                fn(name) { args, _ ->
                    val perm =
                        args.firstOrNull()?.asString()
                            ?: return@fn NexoValue.Bool(false)
                    NexoValue.Bool(player.hasPermission(perm))
                }

            "kick" -> fn("kick") { args, _ ->
                player.kickPlayer(
                    colorize(
                        args.firstOrNull()?.asString() ?: "Kicked"
                    )
                )
                NexoValue.Null
            }

            "set_gamemode" -> fn("set_gamemode") { args, _ ->
                val gm =
                    args.firstOrNull()?.asString()?.uppercase()?.let {
                        runCatching { GameMode.valueOf(it) }.getOrNull()
                    }
                if (gm != null) player.gameMode = gm
                NexoValue.Null
            }

            "perform_command" -> fn("perform_command") { args, _ ->
                val cmd =
                    args.firstOrNull()?.asString()?.removePrefix("/")
                        ?: return@fn NexoValue.Bool(false)
                NexoValue.Bool(player.performCommand(cmd))
            }

            "open_inventory" -> fn("open_inventory") { args, _ ->
                (args.firstOrNull() as? InventoryWrapper)
                    ?.inv
                    ?.let { player.openInventory(it) }
                NexoValue.Null
            }

            "close_inventory" -> fn("close_inventory") { _, _ ->
                player.closeInventory()
                NexoValue.Null
            }

            "update_inventory" -> fn("update_inventory") { _, _ ->
                player.updateInventory()
                NexoValue.Null
            }

            "target_block" -> fn("target_block") { args, _ ->
                val dist =
                    args.firstOrNull()?.asDouble()?.toInt() ?: 5
                wrap(player.getTargetBlockExact(dist))
            }

            else -> super.getProperty(name)
        }

        override fun setProperty(name: String, value: NexoValue) {
            when (name) {
                "display_name" ->
                    player.setDisplayName(
                        colorize(value.asString())
                    )

                "tab_name" ->
                    player.setPlayerListName(
                        colorize(value.asString())
                    )

                "gamemode" ->
                    runCatching {
                        GameMode.valueOf(value.asString().uppercase())
                    }.getOrNull()?.let { player.gameMode = it }

                "food_level" ->
                    player.foodLevel =
                        value.asDouble().toInt().coerceIn(0, 20)

                "saturation" ->
                    player.saturation = value.asDouble().toFloat()

                "exhaustion" ->
                    player.exhaustion = value.asDouble().toFloat()

                "exp" ->
                    player.exp =
                        value.asDouble().toFloat().coerceIn(0f, 1f)

                "level" ->
                    player.level =
                        value.asDouble().toInt().coerceAtLeast(0)

                "walk_speed" ->
                    player.walkSpeed =
                        value.asDouble().toFloat().coerceIn(-1f, 1f)

                "fly_speed" ->
                    player.flySpeed =
                        value.asDouble().toFloat().coerceIn(-1f, 1f)

                "held_slot" ->
                    player.inventory.heldItemSlot =
                        value.asDouble().toInt().coerceIn(0, 8)

                "main_hand" ->
                    player.inventory.setItemInMainHand(
                        (value as? ItemWrapper)?.item
                    )

                "off_hand" ->
                    player.inventory.setItemInOffHand(
                        (value as? ItemWrapper)?.item
                    )

                "helmet" ->
                    player.inventory.helmet =
                        (value as? ItemWrapper)?.item

                "chestplate" ->
                    player.inventory.chestplate =
                        (value as? ItemWrapper)?.item

                "leggings" ->
                    player.inventory.leggings =
                        (value as? ItemWrapper)?.item

                "boots" ->
                    player.inventory.boots =
                        (value as? ItemWrapper)?.item

                "is_flying" ->
                    player.isFlying = value.isTruthy()

                "allow_flight" ->
                    player.allowFlight = value.isTruthy()

                else -> super.setProperty(name, value)
            }
        }
    }

    // =========================================================================
    // BLOCK, ITEM, LOCATION, WORLD, INVENTORY WRAPPERS
    // =========================================================================

    inner class BlockWrapper(val block: Block) :
        NexoValue.BoundObject("Block"),
        Interpreter.BukkitWrapper {

        override fun unwrap(): Any = block

        override fun getProperty(name: String): NexoValue? = when (name) {
            "type" -> NexoValue.Str(block.type.name)
            "location" -> wrap(block.location)
            "world" -> wrap(block.world)
            "x" -> NexoValue.Num(block.x.toDouble())
            "y" -> NexoValue.Num(block.y.toDouble())
            "z" -> NexoValue.Num(block.z.toDouble())
            "biome" -> NexoValue.Str(block.biome.name)
            "light_level" -> NexoValue.Num(block.lightLevel.toDouble())
            "sky_light" -> NexoValue.Num(block.lightFromSky.toDouble())
            "block_light" -> NexoValue.Num(block.lightFromBlocks.toDouble())
            "redstone_power" -> NexoValue.Num(block.blockPower.toDouble())
            "is_air", "is_empty" -> NexoValue.Bool(block.type.isAir)
            "is_solid" -> NexoValue.Bool(block.type.isSolid)
            "is_liquid" -> NexoValue.Bool(block.isLiquid)
            "is_passable" -> NexoValue.Bool(block.isPassable)
            "is_powered" -> NexoValue.Bool(block.isBlockPowered)
            "data_string" -> NexoValue.Str(block.blockData.asString)

            "set_type" -> fn("set_type") { args, _ ->
                val mat =
                    args.firstOrNull()?.asString()?.uppercase()?.let {
                        Material.matchMaterial(it)
                    }
                if (mat != null) block.type = mat
                NexoValue.Null
            }

            "break_naturally" -> fn("break_naturally") { _, _ ->
                NexoValue.Bool(block.breakNaturally())
            }

            "relative" -> fn("relative") { args, _ ->
                val face =
                    args.firstOrNull()?.asString()?.uppercase()?.let {
                        runCatching { BlockFace.valueOf(it) }.getOrNull()
                    } ?: BlockFace.UP
                val dist =
                    args.getOrNull(1)?.asDouble()?.toInt() ?: 1
                wrap(block.getRelative(face, dist))
            }

            "data" -> fn("data") { args, _ ->
                val pdc =
                    (block.state as? TileState)?.persistentDataContainer
                        ?: return@fn NexoValue.Null
                readPdc(
                    pdc,
                    args.firstOrNull()?.asString() ?: "",
                )
            }

            "set_data" -> fn("set_data") { args, _ ->
                val state =
                    block.state as? TileState
                        ?: return@fn NexoValue.Null
                if (args.size >= 2) {
                    writePdc(
                        state.persistentDataContainer,
                        args[0].asString(),
                        args[1],
                    )
                    state.update()
                }
                NexoValue.Null
            }

            else -> null
        }

        override fun setProperty(name: String, value: NexoValue) {
            when (name) {
                "type" ->
                    Material.matchMaterial(
                        value.asString().uppercase()
                    )?.let { block.type = it }

                "data_string" ->
                    block.blockData =
                        Bukkit.createBlockData(value.asString())

                else -> super.setProperty(name, value)
            }
        }
    }

    inner class ItemWrapper(val item: ItemStack) :
        NexoValue.BoundObject("ItemStack"),
        Interpreter.BukkitWrapper {

        override fun unwrap(): Any = item

        override fun getProperty(name: String): NexoValue? = when (name) {
            "type" -> NexoValue.Str(item.type.name)
            "amount" -> NexoValue.Num(item.amount.toDouble())
            "max_stack_size" ->
                NexoValue.Num(item.maxStackSize.toDouble())
            "name" -> NexoValue.Str(item.itemMeta?.displayName ?: "")
            "lore" -> NexoValue.ListVal(
                (item.itemMeta?.lore ?: emptyList())
                    .map { NexoValue.Str(it) }
                    .toMutableList()
            )
            "is_empty", "is_air" ->
                NexoValue.Bool(item.type.isAir || item.amount <= 0)

            "is_unbreakable" ->
                NexoValue.Bool(item.itemMeta?.isUnbreakable ?: false)

            "custom_model_data" -> item.itemMeta?.let {
                if (it.hasCustomModelData()) {
                    NexoValue.Num(it.customModelData.toDouble())
                } else {
                    NexoValue.Null
                }
            } ?: NexoValue.Null

            "set_name" -> fn("set_name") { args, _ ->
                val meta =
                    item.itemMeta
                        ?: return@fn NexoValue.Null
                meta.setDisplayName(
                    colorize(args.firstOrNull()?.asString() ?: "")
                )
                item.itemMeta = meta
                NexoValue.Null
            }

            "set_lore" -> fn("set_lore") { args, _ ->
                val meta =
                    item.itemMeta
                        ?: return@fn NexoValue.Null
                val lines =
                    if (args.size == 1 && args[0] is NexoValue.ListVal) {
                        (args[0] as NexoValue.ListVal).elements.map {
                            colorize(it.asString())
                        }
                    } else {
                        args.map { colorize(it.asString()) }
                    }
                meta.lore = lines
                item.itemMeta = meta
                NexoValue.Null
            }

            "add_enchant" -> fn("add_enchant") { args, _ ->
                val enchName =
                    args.getOrNull(0)?.asString()?.lowercase()
                        ?.removePrefix("minecraft:")
                        ?: return@fn NexoValue.Null
                val ench =
                    Enchantment.getByKey(
                        NamespacedKey.minecraft(enchName)
                    ) ?: return@fn NexoValue.Null
                val lvl =
                    args.getOrNull(1)?.asDouble()?.toInt() ?: 1
                item.addUnsafeEnchantment(ench, lvl)
                NexoValue.Null
            }

            "add_item_flags" -> fn("add_item_flags") { args, _ ->
                val meta =
                    item.itemMeta
                        ?: return@fn NexoValue.Null
                for (a in args) {
                    runCatching {
                        ItemFlag.valueOf(a.asString().uppercase())
                    }.getOrNull()?.let { meta.addItemFlags(it) }
                }
                item.itemMeta = meta
                NexoValue.Null
            }

            "clone" -> fn("clone") { _, _ ->
                wrap(item.clone())
            }

            else -> null
        }

        override fun setProperty(name: String, value: NexoValue) {
            when (name) {
                "type" ->
                    Material.matchMaterial(
                        value.asString().uppercase()
                    )?.let { item.type = it }

                "amount" ->
                    item.amount = value.asDouble().toInt()

                "name" ->
                    item.itemMeta =
                        item.itemMeta?.apply {
                            setDisplayName(
                                colorize(value.asString())
                            )
                        }

                "lore" ->
                    if (value is NexoValue.ListVal) {
                        item.itemMeta =
                            item.itemMeta?.apply {
                                lore = value.elements.map {
                                    colorize(it.asString())
                                }
                            }
                    }

                "is_unbreakable" ->
                    item.itemMeta =
                        item.itemMeta?.apply {
                            isUnbreakable = value.isTruthy()
                        }

                "custom_model_data" ->
                    item.itemMeta =
                        item.itemMeta?.apply {
                            setCustomModelData(
                                value.asDouble().toInt()
                            )
                        }

                else -> super.setProperty(name, value)
            }
        }
    }

    inner class LocationWrapper(val loc: Location) :
        NexoValue.BoundObject("Location"),
        Interpreter.BukkitWrapper {

        override fun unwrap(): Any = loc

        override fun getProperty(name: String): NexoValue? = when (name) {
            "world" -> wrap(loc.world)
            "x" -> NexoValue.Num(loc.x)
            "y" -> NexoValue.Num(loc.y)
            "z" -> NexoValue.Num(loc.z)
            "yaw" -> NexoValue.Num(loc.yaw.toDouble())
            "pitch" -> NexoValue.Num(loc.pitch.toDouble())
            "block_x" -> NexoValue.Num(loc.blockX.toDouble())
            "block_y" -> NexoValue.Num(loc.blockY.toDouble())
            "block_z" -> NexoValue.Num(loc.blockZ.toDouble())
            "block" -> wrap(loc.block)
            "vector" ->
                NexoValue.Vec3(
                    Vector3d(loc.x, loc.y, loc.z)
                )

            "add" -> fn("add") { args, _ ->
                val cloned = loc.clone()
                if (args.size == 1 && args[0] is NexoValue.Vec3) {
                    val v =
                        (args[0] as NexoValue.Vec3).value
                    cloned.add(v.x, v.y, v.z)
                } else {
                    cloned.add(
                        args.getOrNull(0)?.asDouble() ?: 0.0,
                        args.getOrNull(1)?.asDouble() ?: 0.0,
                        args.getOrNull(2)?.asDouble() ?: 0.0,
                    )
                }
                wrap(cloned)
            }

            "distance" -> fn("distance") { args, _ ->
                val other =
                    (args.firstOrNull() as? LocationWrapper)?.loc
                        ?: throw NexoRuntimeException(
                            "distance() requires a Location."
                        )
                NexoValue.Num(loc.distance(other))
            }

            "nearby_entities" -> fn("nearby_entities") { args, _ ->
                val r =
                    args.firstOrNull()?.asDouble() ?: 5.0
                val w =
                    loc.world
                        ?: return@fn NexoValue.ListVal(mutableListOf())
                wrap(w.getNearbyEntities(loc, r, r, r))
            }

            else -> null
        }

        override fun setProperty(name: String, value: NexoValue) {
            when (name) {
                "x" -> loc.x = value.asDouble()
                "y" -> loc.y = value.asDouble()
                "z" -> loc.z = value.asDouble()
                "yaw" -> loc.yaw = value.asDouble().toFloat()
                "pitch" -> loc.pitch = value.asDouble().toFloat()
                else -> super.setProperty(name, value)
            }
        }
    }

    inner class WorldWrapper(val world: World) :
        NexoValue.BoundObject("World"),
        Interpreter.BukkitWrapper {

        override fun unwrap(): Any = world

        override fun getProperty(name: String): NexoValue? = when (name) {
            "name" -> NexoValue.Str(world.name)
            "uuid" -> NexoValue.Str(world.uid.toString())
            "environment" -> NexoValue.Str(world.environment.name)
            "seed" -> NexoValue.Num(world.seed.toDouble())
            "time" -> NexoValue.Num(world.time.toDouble())
            "full_time" -> NexoValue.Num(world.fullTime.toDouble())
            "players" -> wrap(world.players)
            "entities" -> wrap(world.entities)
            "is_day" -> NexoValue.Bool(world.time in 0..12300)
            "is_night" -> NexoValue.Bool(world.time !in 0..12300)
            "is_raining", "has_storm" ->
                NexoValue.Bool(world.hasStorm())
            "is_thundering" ->
                NexoValue.Bool(world.isThundering)

            "block_at" -> fn("block_at") { args, _ ->
                if (args.size == 1 && args[0] is LocationWrapper) {
                    wrap(
                        world.getBlockAt(
                            (args[0] as LocationWrapper).loc
                        )
                    )
                } else {
                    wrap(
                        world.getBlockAt(
                            args.getOrNull(0)?.asDouble()?.toInt() ?: 0,
                            args.getOrNull(1)?.asDouble()?.toInt() ?: 0,
                            args.getOrNull(2)?.asDouble()?.toInt() ?: 0,
                        )
                    )
                }
            }

            "set_block" -> fn("set_block") { args, _ ->
                val l =
                    (args.getOrNull(0) as? LocationWrapper)?.loc
                        ?: return@fn NexoValue.Null
                val mat =
                    args.getOrNull(1)?.asString()?.uppercase()?.let {
                        Material.matchMaterial(it)
                    } ?: return@fn NexoValue.Null
                world.getBlockAt(l).type = mat
                NexoValue.Null
            }

            "spawn" -> fn("spawn") { args, _ ->
                val l =
                    (args.getOrNull(0) as? LocationWrapper)?.loc
                        ?: return@fn NexoValue.Null
                val et =
                    args.getOrNull(1)?.asString()?.uppercase()?.let {
                        runCatching { EntityType.valueOf(it) }.getOrNull()
                    } ?: return@fn NexoValue.Null
                wrap(world.spawnEntity(l, et))
            }

            "strike_lightning" ->
                fn("strike_lightning") { args, _ ->
                    val l =
                        (args.getOrNull(0) as? LocationWrapper)?.loc
                            ?: return@fn NexoValue.Null
                    val effectOnly =
                        args.getOrNull(1)?.isTruthy() ?: false
                    wrap(
                        if (effectOnly) {
                            world.strikeLightningEffect(l)
                        } else {
                            world.strikeLightning(l)
                        }
                    )
                }

            else -> null
        }

        override fun setProperty(name: String, value: NexoValue) {
            when (name) {
                "time" ->
                    world.time = value.asDouble().toLong()

                "full_time" ->
                    world.fullTime = value.asDouble().toLong()

                else -> super.setProperty(name, value)
            }
        }
    }

    inner class InventoryWrapper(val inv: Inventory) :
        NexoValue.BoundObject("Inventory"),
        Interpreter.BukkitWrapper {

        override fun unwrap(): Any = inv

        override fun getProperty(name: String): NexoValue? = when (name) {
            "size" -> NexoValue.Num(inv.size.toDouble())
            "type" -> NexoValue.Str(inv.type.name)
            "is_empty" -> NexoValue.Bool(inv.isEmpty)
            "is_full" -> NexoValue.Bool(inv.firstEmpty() == -1)
            "viewers" -> wrap(inv.viewers)

            "get_item" -> fn("get_item") { args, _ ->
                val slot =
                    args.firstOrNull()?.asDouble()?.toInt() ?: 0
                wrap(inv.getItem(slot))
            }

            "set_item" -> fn("set_item") { args, _ ->
                val slot =
                    args.getOrNull(0)?.asDouble()?.toInt() ?: 0
                val stack =
                    (args.getOrNull(1) as? ItemWrapper)?.item
                inv.setItem(slot, stack)
                NexoValue.Null
            }

            "give", "add_item" -> fn(name) { args, _ ->
                for (a in args) {
                    (a as? ItemWrapper)?.item?.let {
                        inv.addItem(it.clone())
                    }
                }
                NexoValue.Null
            }

            "clear" -> fn("clear") { args, _ ->
                val slot =
                    args.firstOrNull()?.asDouble()?.toInt()
                if (slot != null) inv.clear(slot)
                else inv.clear()
                NexoValue.Null
            }

            else -> null
        }
    }

    inner class SenderWrapper(val sender: CommandSender) :
        NexoValue.BoundObject("CommandSender"),
        Interpreter.BukkitWrapper {

        override fun unwrap(): Any = sender

        override fun getProperty(name: String): NexoValue? = when (name) {
            "name" -> NexoValue.Str(sender.name)
            "is_op" -> NexoValue.Bool(sender.isOp)

            "send", "send_message" -> fn(name) { args, _ ->
                args.firstOrNull()?.let {
                    sender.sendMessage(
                        colorize(it.asString())
                    )
                }
                NexoValue.Null
            }

            "has_permission" -> fn("has_permission") { args, _ ->
                NexoValue.Bool(
                    sender.hasPermission(
                        args.firstOrNull()?.asString() ?: ""
                    )
                )
            }

            else -> null
        }
    }

    // =========================================================================
    // PERSISTENT DATA CONTAINER (PDC) HELPERS
    // =========================================================================

    private fun readPdc(pdc: PersistentDataContainer, key: String): NexoValue {
        val nsKey = resolvePdcKey(key)
        pdc.get(nsKey, PersistentDataType.STRING)?.let { return NexoValue.Str(it) }
        pdc.get(nsKey, PersistentDataType.DOUBLE)?.let { return NexoValue.Num(it) }
        pdc.get(nsKey, PersistentDataType.INTEGER)?.let { return NexoValue.Num(it.toDouble()) }
        pdc.get(nsKey, PersistentDataType.BOOLEAN)?.let { return NexoValue.Bool(it) }
        return NexoValue.Null
    }

    private fun hasPdc(pdc: PersistentDataContainer, key: String): Boolean =
        pdc.has(resolvePdcKey(key))

    private fun writePdc(
        pdc: PersistentDataContainer,
        key: String,
        value: NexoValue,
    ) {
        val nsKey = NamespacedKey(plugin, key.lowercase())

        when (value) {
            is NexoValue.Bool ->
                pdc.set(
                    nsKey,
                    PersistentDataType.BOOLEAN,
                    value.value,
                )

            is NexoValue.Num ->
                if (value.isInt()) {
                    pdc.set(
                        nsKey,
                        PersistentDataType.INTEGER,
                        value.asInt(),
                    )
                } else {
                    pdc.set(
                        nsKey,
                        PersistentDataType.DOUBLE,
                        value.value,
                    )
                }

            else ->
                pdc.set(
                    nsKey,
                    PersistentDataType.STRING,
                    value.asString(),
                )
        }
    }

    private fun removePdc(
        pdc: PersistentDataContainer,
        key: String,
    ) {
        pdc.remove(NamespacedKey(plugin, key.lowercase()))
    }
}
