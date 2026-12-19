/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module

import net.airplus.event.KeyEvent
import net.airplus.event.Listenable
import net.airplus.event.handler
import net.airplus.features.command.CommandManager.registerCommand
import net.airplus.features.module.modules.client.*
import net.airplus.features.module.modules.combat.*
import net.airplus.features.module.modules.`fun`.*
import net.airplus.features.module.modules.misc.*
import net.airplus.features.module.modules.movement.*
import net.airplus.features.module.modules.music.MusicPlayer
import net.airplus.features.module.modules.music.NetEaseMusic
import net.airplus.features.module.modules.player.*
import net.airplus.features.module.modules.render.*
import net.airplus.features.module.modules.world.*
import net.airplus.features.module.modules.world.Timer
import net.airplus.features.module.modules.world.scaffolds.Scaffold
import net.airplus.features.module.modules.world.scaffolds.legitscaffold.LegitScaffold
import net.airplus.utils.client.ClientUtils.LOGGER
import java.util.*

private val MODULE_REGISTRY = TreeSet(Comparator.comparing(Module::name))

object ModuleManager : Listenable, Collection<Module> by MODULE_REGISTRY {

    /**
     * Register all modules
     */
    fun registerModules() {
        LOGGER.info("[ModuleManager] Loading modules...")

        // Register modules
        val modules = arrayOf(
            AbortBreaking,
            AiTrainer,
            Aimbot,
            Ambience,
            Animations,
            AntiAFK,
            AntiBlind,
            AntiBot,
            AnticheatDetector,
            AntiExploit,
            AntiHunger,
            AntiFireball,
            AntiVoid,
            ArmorBreak,
            ArmorBreaker2,
            AspectRatio,
            AtAllProvider,
            AttackEffect,
            AttackEffects,
            AutoAccount,
            AutoArmor,
            AutoBow,
            AutoBreak,
            AutoClicker,
            AutoDisable,
            AutoFish,
            AutoProjectile,
            AutoPlay,
            AutoLeave,
            AutoPot,
            AutoRespawn,
            AutoRod,
            AutoSoup,
            AutoLFix,
            AutoTool,
            AutoVL,
            AutoWalk,
            AutoWeapon,
            BAHalo,
            Backtrack,
            BedDefender,
            BedPlates,
            BedProtectionESP,
            BetterFPS,
            Blink,
            BlockESP,
            BlockHit,
            BlockNotify,
            BlockOverlay,
            BreakProgress,
            PointerESP,
            ProjectileAimbot,
            Breadcrumbs,
            Camera,
            Cape,
            ChestAura,
            ChestStealer,
            CivBreak,
            ClickGUI,
            Client,
            ClientFixes,
            Clip,
            Clutch,
            ColorMixer,
            ComponentOnHover,
            ConsoleSpammer,
            Criticals,
            CustomGui,
            CustomSkin,
            Damage,
            DamageParticle,
            DeltaForceStyle,
            Derp,
            ESP,
            Eagle,
            FakeLag,
            FastBow,
            FastBreak,
            FastLadder,
            FastClimb,
            FastPlace,
            FastStairs,
            FastUse,
            FlagCheck,
            FaceESP,
            Fly,
            FollowTargetHud,
            ForceUnicodeChat,
            FreeCam,
            FPSBoost,
            Freeze,
            Fucker,
            Fullbright,
            Gapple,
            GameDetector,
            Ghost,
            GhostHand,
            Glint,
            GuiImage,
            HanabiHUD,
            HUD,
            HUDEdit,
            Health,
            HeypixelVIP8,
            Island,
            HighJump,
            HitBox,
            IceSpeed,
            InventoryCleaner,
            InventoryMove,
            ItemESP,
            ItemPhysics,
            Jelly,
            LocalNPC,
            JumpCircle,
            Fuck,
            AutoDick,
            KeepAlive,
            KeepContainer,
            KeepTabList,
            KeyPearl,
            Kick,
            KillAura,
            KillEffect,
            KillEffectV2,
            Lidar,
            LiquidWalk,
            LongJump,
            MidClick,
            ModelChanger,
            MoBendsMod,
            MoreCarry,
            MotionBlur,
            MultiActions,
            NameProtect,
            NameTags,
            NoClip,
            NoFall,
            NoFluid,
            NoFriends,
            NoJumpDelay,
            NoRotateSet,
            NoSlotSet,
            NoSlow,
            NoSlowBreak,
            NoSwing,
            Notifier,
            NoWeb,
            Nuker,
            Particles,
            Parkour,
            Pet,
            Phase,
            PingSpoof,
            Plugins,
            PortalMenu,
            Projectiles,
            ProjectileFX,
            ProphuntESP,
            RainDrops,
            RawInput,
            Reach,
            Refill,
            Regen,
            ResourcePackSpoof,
            Rotations,
            RotationRecorder,
            SafeWalk,
            Scaffold,
            LegitScaffold,
            ServerCrasher,
            Sky,
            Sneak,
            Sound,
            Spammer,
            Speed,
            Sprint,
            StaffDetector,
            Step,
            StorageESP,
            Strafe,
            SuperBypass,
            SuperKnockback,
            Teleport,
            TeleportHit,
            TPAura,
            TNTBlock,
            TNTESP,
            TNTTimer,
            TargetManager,
            TargetMark,
            Teams,
            ThemeManager,
            TimerRange,
            Timer,
            Trail,
            Tracers,
            TrueSight,
            Velocity,
            WallClimb,
            WeaponModel,
            XRay,
            Zoot,
            KeepSprint,
            Disabler,
            OverrideRaycast,
            TickBase,
            FreeLook,
            SilentHotbarModule,
            MusicPlayer,
            NetEaseMusic,
            NewMusicPlayer
        )

        registerModules(modules = modules)

        LOGGER.info("[ModuleManager] Loaded ${modules.size} modules.")
    }

    /**
     * Register [module]
     */
    fun registerModule(module: Module) {
        MODULE_REGISTRY += module
        generateCommand(module)
    }

    /**
     * Register a list of modules
     */
    @SafeVarargs
    fun registerModules(vararg modules: Module) = modules.forEach(this::registerModule)

    /**
     * Unregister module
     */
    fun unregisterModule(module: Module) {
        MODULE_REGISTRY.remove(module)
        // 同步注销 registerModule 时自动生成的 ModuleCommand，防止脚本重载时命令表泄漏
        generatedCommands.remove(module)?.let { generatedCommand ->
            net.airplus.AirPlus.commandManager.unregisterCommand(generatedCommand)
        }
        module.onUnregister()
    }

    /**
     * Generate command for [module]
     */
    internal fun generateCommand(module: Module) {
        val values = module.values

        if (values.isEmpty())
            return

        val command = ModuleCommand(module, values)
        generatedCommands[module] = command
        registerCommand(command)
    }

    /** 模块 → 自动生成命令 的映射（unregisterModule 时同步注销） */
    private val generatedCommands = HashMap<Module, ModuleCommand>()

    /**
     * Get module by [moduleClass]
     */
    operator fun get(moduleClass: Class<out Module>) = MODULE_REGISTRY.find { it.javaClass === moduleClass }

    /**
     * Get module by [moduleName]
     */
    operator fun get(moduleName: String) = MODULE_REGISTRY.find { it.name.equals(moduleName, ignoreCase = true) }

    /**
     * Get modules by [category]
     */
    operator fun get(category: Category) = MODULE_REGISTRY.filter { it.category === category }

    @Deprecated(message = "Only for outdated scripts", replaceWith = ReplaceWith("get(moduleClass)"))
    fun getModule(moduleClass: Class<out Module>) = get(moduleClass)

    @Deprecated(message = "Only for outdated scripts", replaceWith = ReplaceWith("get(moduleName)"))
    fun getModule(moduleName: String) = get(moduleName)

    /**
     * Handle incoming key presses
     */
    private val onKey = handler<KeyEvent> { event ->
        MODULE_REGISTRY.forEach { if (it.keyBind == event.key) it.toggle() }
    }

}
