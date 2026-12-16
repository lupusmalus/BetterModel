/**
 * This source file is part of BetterModel.
 * Copyright (c) 2024–2026 toxicity188
 * Licensed under the MIT License.
 * See LICENSE.md file for full license text.
 */
package kr.toxicity.model.bukkit.command

import kr.toxicity.model.api.BetterModel
import kr.toxicity.model.api.BetterModelPlatform.ReloadResult.Failure
import kr.toxicity.model.api.BetterModelPlatform.ReloadResult.OnReload
import kr.toxicity.model.api.BetterModelPlatform.ReloadResult.Success
import kr.toxicity.model.api.animation.AnimationIterator
import kr.toxicity.model.api.animation.AnimationModifier
import kr.toxicity.model.api.bone.BoneTags
import kr.toxicity.model.api.config.DebugConfig
import kr.toxicity.model.api.data.blueprint.BlueprintAnimation
import kr.toxicity.model.api.data.renderer.ModelRenderer
import kr.toxicity.model.api.entity.BaseEntity
import kr.toxicity.model.api.entity.BasePlayer
import kr.toxicity.model.api.profile.ModelProfile
import kr.toxicity.model.api.profile.ModelProfileInfo
import kr.toxicity.model.api.tracker.EntityHideOption
import kr.toxicity.model.api.tracker.EntityTracker
import kr.toxicity.model.api.tracker.ModelScaler
import kr.toxicity.model.api.tracker.Tracker
import kr.toxicity.model.api.tracker.TrackerModifier
import kr.toxicity.model.api.tracker.TrackerUpdateAction
import kr.toxicity.model.api.util.LogUtil
import kr.toxicity.model.api.util.TransformedItemStack
import kr.toxicity.model.api.util.function.BonePredicate
import kr.toxicity.model.bukkit.audience.AudiencePlayer
import kr.toxicity.model.bukkit.audience.AudienceSender
import kr.toxicity.model.bukkit.audience.BukkitAudience
import kr.toxicity.model.bukkit.util.PLUGIN
import kr.toxicity.model.bukkit.util.toRegistry
import kr.toxicity.model.bukkit.util.toTracker
import kr.toxicity.model.bukkit.util.wrap
import kr.toxicity.model.command.register
import kr.toxicity.model.command.limb
import kr.toxicity.model.command.model
import kr.toxicity.model.command.nullable
import kr.toxicity.model.command.nullableString
import kr.toxicity.model.command.string
import kr.toxicity.model.util.LATEST_VERSION
import kr.toxicity.model.util.PLATFORM
import kr.toxicity.model.util.componentOf
import kr.toxicity.model.util.emptyComponentOf
import kr.toxicity.model.util.handleException
import kr.toxicity.model.util.info
import kr.toxicity.model.util.infoNotNull
import kr.toxicity.model.util.toByteFormat
import kr.toxicity.model.util.toComponent
import kr.toxicity.model.util.toHoverEvent
import kr.toxicity.model.util.warn
import kr.toxicity.model.util.withComma
import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.format.NamedTextColor.GRAY
import net.kyori.adventure.text.format.NamedTextColor.GREEN
import net.kyori.adventure.text.format.NamedTextColor.YELLOW
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.command.CommandSender
import org.bukkit.entity.EntityType
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.util.Vector
import org.incendo.cloud.SenderMapper
import org.incendo.cloud.bukkit.BukkitCommandMeta
import org.incendo.cloud.bukkit.CloudBukkitCapabilities
import org.incendo.cloud.bukkit.data.MultipleEntitySelector
import org.incendo.cloud.bukkit.parser.PlayerParser.playerParser
import org.incendo.cloud.bukkit.parser.location.LocationParser.locationParser
import org.incendo.cloud.bukkit.parser.selector.MultipleEntitySelectorParser.multipleEntitySelectorParser
import org.incendo.cloud.context.CommandContext
import org.incendo.cloud.execution.ExecutionCoordinator
import org.incendo.cloud.paper.LegacyPaperCommandManager
import org.incendo.cloud.parser.standard.BooleanParser.booleanParser
import org.incendo.cloud.parser.standard.DoubleParser.doubleParser
import org.incendo.cloud.parser.standard.EnumParser.enumParser
import org.incendo.cloud.parser.standard.StringParser.stringParser
import org.incendo.cloud.parser.standard.StringParser.quotedStringParser
import org.incendo.cloud.suggestion.SuggestionProvider.blockingStrings
import java.util.Collections
import java.util.IdentityHashMap
import java.util.function.Supplier
import java.util.UUID

private val MODEL_SUGGESTION = blockingStrings<Audience> { _, _ -> BetterModel.modelKeys() }
private val LIMB_SUGGESTION = blockingStrings<Audience> { _, _ -> BetterModel.limbKeys() }
private val playCreatedTrackers: MutableSet<Tracker> = Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))
// Every detached play and the player who started it, null when the console did.
private val playLocationTrackers: MutableMap<Tracker, UUID?> = Collections.synchronizedMap(IdentityHashMap())

private fun Tracker.registerPlay(owner: UUID?) {
    playLocationTrackers[this] = owner
    handleCloseEvent { t, _ -> playLocationTrackers.remove(t) }
}

// A player reaches only the plays they started, the console every one.
private fun Audience.reachablePlays(): List<Tracker> {
    val owner = (this as? AudiencePlayer)?.sender?.uniqueId
    return synchronized(playLocationTrackers) {
        playLocationTrackers.mapNotNull { (tracker, starter) -> tracker.takeIf { owner == null || starter == owner } }
    }
}

fun startBukkitCommand() {
    LegacyPaperCommandManager(
        PLUGIN,
        ExecutionCoordinator.simpleCoordinator(),
        SenderMapper.create<CommandSender, Audience>(
            { sender -> if (sender is Player) AudiencePlayer(sender) else AudienceSender(sender) },
            { audience -> (audience as BukkitAudience).sender }
        )
    ).apply {
        if (hasCapability(CloudBukkitCapabilities.NATIVE_BRIGADIER)) {
            registerBrigadier()
            brigadierManager().setNativeNumberSuggestions(true)
        } else if (hasCapability(CloudBukkitCapabilities.ASYNCHRONOUS_COMPLETION)) registerAsynchronousCompletions()
    }.register(
        "bettermodel",
        "All-related command.",
        { it.meta(BukkitCommandMeta.BUKKIT_DESCRIPTION, info.description.textDescription()) },
        "bm", "model"
    ) {
        create(
            "reload",
            "Reloads BetterModel.",
            "re", "rl"
        ) {
            handler(::reload)
        }
        create(
            "spawn",
            "Summons some model to given type",
            "s"
        ) {
            required("model", stringParser(), MODEL_SUGGESTION)
                .optional("type", enumParser(EntityType::class.java))
                .optional("scale", doubleParser(0.0625, 16.0))
                .optional("location", locationParser())
                .senderType(AudiencePlayer::class.java)
                .handler(::spawn)
        }
        create(
            "test",
            "Tests some model's animation to specific player",
            "t"
        ) {
            required("model", stringParser(), MODEL_SUGGESTION)
                .required(
                    "animation",
                    stringParser(),
                    blockingStrings { ctx, _ -> ctx.nullableString("model") { BetterModel.modelOrNull(it)?.animations()?.keys } ?: emptySet()  }
                )
                .optional("player", playerParser())
                .optional("location", locationParser())
                .handler(::test)
        }
        create(
            "disguise",
            "Disguises self.",
            "d"
        ) {
            required("model", stringParser(), MODEL_SUGGESTION)
                .optional("scaling", booleanParser())
                .senderType(AudiencePlayer::class.java)
                .handler(::disguise)
        }
        create(
            "undisguise",
            "Undisguises self.",
            "ud"
        ) {
            senderType(AudiencePlayer::class.java)
                .optional("model", stringParser(), blockingStrings { ctx, _ -> ctx.sender().sender.toRegistry()?.trackers()?.map(Tracker::name) ?: emptyList() })
                .handler(::undisguise)
        }
        create(
            "play",
            "Plays player animation",
            "p"
        ) {
            required("limb", stringParser(), LIMB_SUGGESTION)
                .required(
                    "animation",
                    stringParser(),
                    blockingStrings { ctx, _ -> ctx.nullableString("limb") { BetterModel.limbOrNull(it)?.animations()?.keys } ?: emptySet()  }
                )
                .optional("loop_type", enumParser(AnimationIterator.Type::class.java))
                .optional("hide", booleanParser())
                .optional("location", locationParser())
                .optional("equipment", quotedStringParser())
                .senderType(AudiencePlayer::class.java)
                .handler(::play)
        }
        create(
            "playcamera",
            "Plays a player animation on your spectator camera target.",
            "pc"
        ) {
            required("limb", stringParser(), LIMB_SUGGESTION)
                .required(
                    "animation",
                    stringParser(),
                    blockingStrings { ctx, _ -> ctx.nullableString("limb") { BetterModel.limbOrNull(it)?.animations()?.keys } ?: emptySet()  }
                )
                .optional("loop_type", enumParser(AnimationIterator.Type::class.java))
                .optional("equipment", quotedStringParser())
                .senderType(AudiencePlayer::class.java)
                .handler(::playCamera)
        }
        create(
            "playentity",
            "Plays a player animation following a selected entity.",
            "pe"
        ) {
            required("limb", stringParser(), LIMB_SUGGESTION)
                .required(
                    "animation",
                    stringParser(),
                    blockingStrings { ctx, _ -> ctx.nullableString("limb") { BetterModel.limbOrNull(it)?.animations()?.keys } ?: emptySet()  }
                )
                .required("entity", multipleEntitySelectorParser())
                .optional("loop_type", enumParser(AnimationIterator.Type::class.java))
                .optional("equipment", quotedStringParser())
                .optional("skin", quotedStringParser())
                .optional("viewers", multipleEntitySelectorParser())
                .handler(::playEntity)
        }
        create(
            "stopentity",
            "Detaches a played model from an entity.",
            "se"
        ) {
            required("entity", multipleEntitySelectorParser())
                .optional("limb", stringParser(), LIMB_SUGGESTION)
                .handler(::stopEntity)
        }
        create(
            "playstop",
            "Removes your detached play limbs (location, camera or entity), or everyone's from the console.",
            "ps"
        ) {
            optional("limb", stringParser(), blockingStrings<Audience> { ctx, _ ->
                ctx.sender().reachablePlays().map(Tracker::name).toSet()
            })
                .handler(::playStop)
        }
        create(
            "stop",
            "Stops a played animation on a model (returns to idle, keeps the model).",
            "st"
        ) {
            required("limb", stringParser(), LIMB_SUGGESTION)
                .optional(
                    "animation",
                    stringParser(),
                    blockingStrings { ctx, _ -> ctx.nullableString("limb") { BetterModel.limbOrNull(it)?.animations()?.keys } ?: emptySet()  }
                )
                .senderType(AudiencePlayer::class.java)
                .handler(::stop)
        }
        create(
            "hide",
            "Hides some entities from target player."
        ) {
            required("model", stringParser(), MODEL_SUGGESTION)
                .required("player", playerParser())
                .required("entities", multipleEntitySelectorParser())
                .handler(::hide)
        }
        create(
            "show",
            "Shows some entities to target player."
        ) {
            required("model", stringParser(), MODEL_SUGGESTION)
                .required("player", playerParser())
                .required("entities", multipleEntitySelectorParser())
                .handler(::show)
        }
        create(
            "version",
            "Checks BetterModel's version",
            "v"
        ) {
            handler(::version)
        }
    }
}

private fun hide(context: CommandContext<Audience>) {
    val sender = context.sender()
    val model = context.get<String>("model")
    val player = context.get<Player>("player").wrap()
    var success = false
    context.get<MultipleEntitySelector>("entities").values().forEach {
        if (it.toRegistry()?.tracker(model)?.hide(player) == true) success = true
    }
    if (!success) sender.warn("Failed to hide any of provided entities.")
}

private fun show(context: CommandContext<Audience>) {
    val sender = context.sender()
    val model = context.get<String>("model")
    val player = context.get<Player>("player").wrap()
    var success = false
    context.get<MultipleEntitySelector>("entities").values().forEach {
        if (it.toRegistry()?.tracker(model)?.show(player) == true) success = true
    }
    if (!success) sender.warn("Failed to show any of provided entities.")
}

private fun disguise(context: CommandContext<AudiencePlayer>) {
    val audience = context.sender()
    val player = audience.sender
    val scaling = if (context.getOrDefault("scaling", true)) ModelScaler.entity() else ModelScaler.defaultScaler()
    context.model("model") { return audience.warn("Unable to find this model: $it") }.getOrCreate(player.wrap(), TrackerModifier.DEFAULT) {
        it.scaler(scaling)
    }
}

private fun undisguise(context: CommandContext<AudiencePlayer>) {
    val audience = context.sender()
    val player = audience.sender
    val model = context.nullable<String>("model")
    if (model != null) {
        player.toTracker(model)?.close() ?: audience.warn("Cannot find this model to undisguise: $model")
    } else player.toRegistry()?.close() ?: audience.warn("Cannot find any model to undisguise")
}

private fun spawn(context: CommandContext<AudiencePlayer>) {
    val audience = context.sender()
    val player = audience.sender
    val model = context.model("model") { return audience.warn("Unable to find this model: $it") }
    val type = context.nullable("type", EntityType.HUSK)
    val scale = context.nullable("scale", 1.0)
    val loc = context.nullable("location") { player.location }
    loc.run {
        (world ?: player.world).spawnEntity(
            this,
            type
        )
    }.takeIf {
        it.isValid
    }?.let { entity ->
        model.create(entity.wrap(), TrackerModifier.DEFAULT) { tracker -> tracker.scaler(ModelScaler.entity().multiply(scale.toFloat())) }
    } ?: audience.warn("Entity spawning has been blocked.")
}

private fun version(context: CommandContext<Audience>) {
    val sender = context.sender()
    sender.info("Searching version, please wait...")
    PLATFORM.scheduler().asyncTask {
        val version = LATEST_VERSION
        sender.infoNotNull(
            emptyComponentOf(),
            "Current: ${PLATFORM.semver()}".toComponent(),
            version.release?.let { version -> componentOf("Latest release: ") { append(version.toURLComponent()) } },
            version.snapshot?.let { version -> componentOf("Latest snapshot: ") { append(version.toURLComponent()) } }
        )
    }
}

private fun reload(context: CommandContext<Audience>) {
    val audience = context.sender()
    PLATFORM.scheduler().asyncTask {
        audience.info("Start reloading. please wait...")
        when (val result = PLATFORM.reload(audience)) {
            is OnReload -> audience.warn("BetterModel is still on reload!")
            is Success -> {
                audience.info(
                    emptyComponentOf(),
                    "Reload completed. (${result.totalTime().withComma()}ms)".toComponent(GREEN),
                    "Assets reload time - ${result.assetsTime().withComma()}ms".toComponent {
                        color(GRAY)
                        hoverEvent("Reading all config and model.".toComponent().toHoverEvent())
                    },
                    "Packing time - ${result.packingTime().withComma()}ms".toComponent {
                        color(GRAY)
                        hoverEvent("Packing all model to resource pack.".toComponent().toHoverEvent())
                    },
                    "${BetterModel.models().size.withComma()} of models are loaded successfully. (${result.length().toByteFormat()})".toComponent(YELLOW),
                    (if (result.packResult.changed()) "${result.packResult.size().withComma()} of files are zipped." else "Zipping is skipped due to the same result.").toComponent(YELLOW),
                    emptyComponentOf()
                )
            }
            is Failure -> {
                audience.warn(
                    emptyComponentOf(),
                    "Reload failed.".toComponent(),
                    "Please read the log to find the problem.".toComponent(),
                    emptyComponentOf()
                )
                audience.warn()
                result.throwable.handleException("Reload failed.")
            }
        }
    }
}

// What a played body wears on one item bone: the source entity's item, nothing, or an explicit item.
private sealed interface SlotSource {
    data object Mirror : SlotSource
    data object None : SlotSource
    class Item(val stack: ItemStack) : SlotSource
}

// The `equipment` argument: true mirrors every slot, false/absent leaves the bones alone,
// otherwise "main:<v>|off:<v>|head:<v>" with <v> = mirror | none | <item id with components>.
// Unlisted slots mirror. The per-slot form has colons, so it must be a quoted argument
// (Brigadier words allow only [0-9A-Za-z_.+-]); use single quotes inside the item components.
private class EquipmentSpec(val main: SlotSource, val off: SlotSource, val head: SlotSource) {
    companion object {
        private val MIRROR = EquipmentSpec(SlotSource.Mirror, SlotSource.Mirror, SlotSource.Mirror)

        fun parse(raw: String?): Result<EquipmentSpec?> = runCatching {
            when (raw?.lowercase()) {
                null, "false" -> null
                "true" -> MIRROR
                else -> {
                    var main: SlotSource = SlotSource.Mirror
                    var off: SlotSource = SlotSource.Mirror
                    var head: SlotSource = SlotSource.Mirror
                    raw.split('|').forEach { part ->
                        val idx = part.indexOf(':')
                        require(idx > 0) { "Equipment slot '$part' is not <slot>:<value>." }
                        val value = part.substring(idx + 1)
                        val source = when (value.lowercase()) {
                            "mirror" -> SlotSource.Mirror
                            "none" -> SlotSource.None
                            else -> SlotSource.Item(Bukkit.getItemFactory().createItemStack(value))
                        }
                        when (val slot = part.substring(0, idx).lowercase()) {
                            "main" -> main = source
                            "off" -> off = source
                            "head" -> head = source
                            else -> error("Unknown equipment slot '$slot' (main, off, head).")
                        }
                    }
                    EquipmentSpec(main, off, head)
                }
            }
        }
    }
}

private fun Tracker.applyEquipment(spec: EquipmentSpec, source: BaseEntity?) {
    PLATFORM.scheduler().asyncTaskLater(2L) {
        if (isClosed) return@asyncTaskLater
        fun resolve(slot: SlotSource, scale: Float, mirror: (BaseEntity) -> TransformedItemStack): TransformedItemStack = when (slot) {
            SlotSource.Mirror -> source?.let(mirror) ?: TransformedItemStack.empty()
            SlotSource.None -> TransformedItemStack.empty()
            is SlotSource.Item -> TransformedItemStack.of(slot.stack.wrap()).withScale(scale)
        }
        update(TrackerUpdateAction.itemStack(resolve(spec.main, 1F) { it.mainHand() }), BonePredicate.from { it.name().tagged(BoneTags.RIGHT_ITEM) })
        update(TrackerUpdateAction.itemStack(resolve(spec.off, 1F) { it.offHand() }), BonePredicate.from { it.name().tagged(BoneTags.LEFT_ITEM) })
        val headScale = BetterModel.config().headItemScale()
        update(TrackerUpdateAction.itemStack(resolve(spec.head, headScale) { it.helmet().withScale(headScale) }), BonePredicate.from { it.name().tagged(BoneTags.HEAD_ITEM) })
    }
}

private inline fun CommandContext<*>.equipmentSpec(onError: (String) -> Nothing): EquipmentSpec? =
    EquipmentSpec.parse(nullable<String>("equipment")).getOrElse { onError(it.message ?: "Bad equipment argument.") }

private fun play(context: CommandContext<AudiencePlayer>) {
    val audience = context.sender()
    val player = audience.sender
    val limb = context.limb("limb") { return audience.warn("Unable to find this limb: $it") }
    val animation = context.string("animation") { limb.animation(it).orElse(null) ?: return audience.warn("Unable to find this animation: $it") }
    val loopType = context.nullable("loop_type", AnimationIterator.Type.PLAY_ONCE)
    val location = context.nullable<Location>("location")
    val equipment = context.equipmentSpec { return audience.warn(it) }
    if (location != null) {
        val base = BaseEntity.of(player.wrap())
        val profile = (base as BasePlayer).profile()
        limb.create(location.wrap(), profile).run {
            registerPlay(player.uniqueId)
            player.server.onlinePlayers.forEach { spawn(it.wrap()) }
            equipment?.let { applyEquipment(it, base) }
            if (!animate(animation, AnimationModifier(0, 0, loopType), ::close)) close()
        }
        return
    }
    val hide = context.nullable<Boolean>("hide") != false
    val existingTracker = player.toRegistry()?.tracker(limb.name())
    val isDisguiseTracker = existingTracker != null && existingTracker !in playCreatedTrackers
    limb.getOrCreate(player.wrap(), TrackerModifier.DEFAULT) {
        it.hideOption(if (hide) EntityHideOption.DEFAULT else EntityHideOption.FALSE)
    }.run {
        if (existingTracker == null) {
            playCreatedTrackers.add(this)
            handleCloseEvent { t, _ -> playCreatedTrackers.remove(t) }
        }
        if (!isDisguiseTracker) {
            if (!animate(animation, AnimationModifier(0, 0, loopType), ::close)) close()
        } else {
            animate(animation, AnimationModifier(0, 0, loopType))
        }
    }
}

private fun playCamera(context: CommandContext<AudiencePlayer>) {
    val audience = context.sender()
    val player = audience.sender
    val limb = context.limb("limb") { return audience.warn("Unable to find this limb: $it") }
    val animation = context.string("animation") { limb.animation(it).orElse(null) ?: return audience.warn("Unable to find this animation: $it") }
    val loopType = context.nullable("loop_type", AnimationIterator.Type.PLAY_ONCE)
    val target = player.spectatorTarget ?: return audience.warn("You must be spectating an entity to use this.")
    val equipment = context.equipmentSpec { return audience.warn(it) }
    val base = BaseEntity.of(player.wrap())
    val profile = (base as BasePlayer).profile()
    limb.getOrCreate(target.wrap(), profile, TrackerModifier.DEFAULT).run {
        registerPlay(player.uniqueId)
        equipment?.let { applyEquipment(it, base) }
        if (!animate(animation, AnimationModifier(0, 0, loopType), ::close)) close()
    }
}

private fun playEntity(context: CommandContext<Audience>) {
    val audience = context.sender()
    val player = (audience as? AudiencePlayer)?.sender
    val limb = context.limb("limb") { return audience.warn("Unable to find this limb: $it") }
    val animation = context.string("animation") { limb.animation(it).orElse(null) ?: return audience.warn("Unable to find this animation: $it") }
    val target = context.get<MultipleEntitySelector>("entity").values().firstOrNull() ?: return audience.warn("No entity matched.")
    val loopType = context.nullable<AnimationIterator.Type>("loop_type") // null = use the animation's authored loop type
    val equipment = context.equipmentSpec { return audience.warn(it) }
    val skin = context.nullable<String>("skin")
    val viewers = context.nullable<MultipleEntitySelector>("viewers")?.values()?.filterIsInstance<Player>()?.takeIf { it.isNotEmpty() }

    if (viewers != null) {
        // Per-viewer: one keyed copy per viewer, visible only to them, wearing their own skin/equipment.
        viewers.forEach { viewer ->
            val viewerBase = BaseEntity.of(viewer.wrap())
            val key = "${limb.name()}#${viewer.uniqueId}"
            val platformViewer = viewer.wrap()
            val tracker = limb.getOrCreate(target.wrap(), key, (viewerBase as BasePlayer).profile().asUncompleted(), TrackerModifier.DEFAULT) { t ->
                t.markPlayerForSpawn(platformViewer)
                t.registerPlay(player?.uniqueId)
            }
            // The registry only pushes copies to viewers it already registered (refreshSpawn) or to
            // clients that newly receive the base entity (the AddEntity interceptor). A viewer of a
            // stand whose add packet already went out before the registry existed is on neither
            // path, so deliver explicitly; spawnIfNotSpawned is idempotent.
            val delivered = tracker.registry().spawnIfNotSpawned(platformViewer)
            LogUtil.debug(DebugConfig.DebugOption.TRACKER, Supplier {
                "playentity $key for ${viewer.name}: canBeSpawnedAt=${tracker.canBeSpawnedAt(platformViewer)} delivered=$delivered"
            })
            applyBody(tracker, limb, animation, loopType, equipment, viewerBase)
        }
    } else {
        // Single body visible to everyone, wearing the caster's skin (or an explicit skin).
        // A non-player sender has no skin of its own.
        val casterBase = player?.let { BaseEntity.of(it.wrap()) }
        val appearance = skin?.let(::resolveAppearance)
            ?: casterBase?.let { it to (it as BasePlayer).profile().asUncompleted() }
            ?: return audience.warn("A non-player sender must give a skin or viewers.")
        val tracker = limb.getOrCreate(target.wrap(), limb.name(), appearance.second, TrackerModifier.DEFAULT) { t ->
            t.registerPlay(player?.uniqueId)
        }
        applyBody(tracker, limb, animation, loopType, equipment, appearance.first)
    }
}

// Applies (or switches) the animation on an already-attached body without ever closing it.
// stopAnimation clears the previous animation without firing its remove-task; no remove-task is
// passed to animate, so the model persists until bm stopentity/playstop removes it.
private fun applyBody(tracker: EntityTracker, limb: ModelRenderer, animation: BlueprintAnimation, loopType: AnimationIterator.Type?, equipment: EquipmentSpec?, equipmentSource: BaseEntity?) {
    limb.animations().keys.forEach { tracker.stopAnimation(it) }
    equipment?.let { tracker.applyEquipment(it, equipmentSource) }
    tracker.animate(animation, AnimationModifier(0, 0, loopType))
}

// Resolves an explicit skin (online name, offline name, or base64 texture blob) to a profile,
// plus a live entity to mirror equipment from when the skin is an online player.
private fun resolveAppearance(skin: String): Pair<BaseEntity?, ModelProfile.Uncompleted> {
    if (skin.length > 16) return null to ModelProfile.of(ModelProfileInfo(UUID.nameUUIDFromBytes(skin.toByteArray()), null), BetterModel.platform().profileManager().skin(skin)).asUncompleted()
    Bukkit.getPlayerExact(skin)?.let {
        val base = BaseEntity.of(it.wrap())
        return base to (base as BasePlayer).profile().asUncompleted()
    }
    return null to ModelProfile.of(Bukkit.getOfflinePlayer(skin).wrap())
}

private fun stopEntity(context: CommandContext<Audience>) {
    val audience = context.sender()
    val target = context.get<MultipleEntitySelector>("entity").values().firstOrNull() ?: return audience.warn("No entity matched.")
    val limbName = context.nullable<String>("limb")
    val registry = target.toRegistry() ?: return audience.warn("No model on that entity.")
    val toClose = registry.trackers().filter { limbName == null || it.name() == limbName }
    if (toClose.isEmpty()) return audience.warn("No matching model on that entity.")
    toClose.forEach(EntityTracker::close)
    audience.info("Detached ${toClose.size} model(s).")
}

private fun stop(context: CommandContext<AudiencePlayer>) {
    val audience = context.sender()
    val player = audience.sender
    val limb = context.limb("limb") { return audience.warn("Unable to find this limb: $it") }
    val animation = context.nullable<String>("animation")
    val targets = buildList<Tracker> {
        player.toTracker(limb.name())?.let { add(it) }
        audience.reachablePlays().filterTo(this) { it.name() == limb.name() }
    }
    if (targets.isEmpty()) return audience.warn("No active '${limb.name()}' model to stop.")
    val animations = animation?.let { listOf(it) } ?: limb.animations().keys.toList()
    val stopped = targets.count { tracker -> animations.any { tracker.stopAnimation(it) } }
    audience.info("Stopped animation on $stopped '${limb.name()}' model(s).")
}

private fun playStop(context: CommandContext<Audience>) {
    val audience = context.sender()
    val filter = context.nullable<String>("limb")
    val targets = audience.reachablePlays().filter { filter == null || it.name() == filter }
    if (targets.isEmpty()) return audience.warn("No detached play limb to remove.")
    targets.forEach(Tracker::close)
    audience.info("Removed ${targets.size} detached play limb(s).")
}

private fun test(context: CommandContext<Audience>) {
    val audience = context.sender()
    val model = context.model("model") { return audience.warn("Unable to find this model: $it") }
    val animation = context.string("animation") { str -> model.animation(str).orElse(null) ?: return audience.warn("Unable to find this animation: $str") }
    val player = context.nullable("player") { (audience as? AudiencePlayer)?.sender ?: return audience.warn("Unable to find target player.") }
    val location = context.nullable("location") {
        player.location.apply {
            add(Vector(0, 0, 10).rotateAroundY(-Math.toRadians(yaw.toDouble())))
            yaw += 180
        }
    }
    model.create(location.wrap()).run {
        spawn(player.wrap())
        animate(animation, AnimationModifier(0, 0, AnimationIterator.Type.PLAY_ONCE), ::close)
    }
}
