    /*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus

import kotlinx.coroutines.launch
import net.airplus.api.ClientUpdate
import net.airplus.api.ClientUpdate.gitInfo
import net.airplus.api.loadSettings
import net.airplus.cape.CapeService
import net.airplus.event.ClientShutdownEvent
import net.airplus.event.EventManager
import net.airplus.event.StartupEvent
import net.airplus.features.command.CommandManager
import net.airplus.features.command.CommandManager.registerCommands
import net.airplus.features.module.ModuleManager
import net.airplus.features.module.ModuleManager.registerModules
import net.airplus.features.special.BungeeCordSpoof
import net.airplus.features.special.ClientFixes
import net.airplus.features.special.ClientRichPresence
import net.airplus.features.special.ClientRichPresence.showRPCValue
import net.airplus.utils.inputfix.InputFixInit
import net.airplus.file.FileManager
import net.airplus.file.FileManager.loadAllConfigs
import net.airplus.file.FileManager.saveAllConfigs
import net.airplus.file.configs.models.ClientConfiguration.updateClientWindow
import net.airplus.lang.LanguageManager.loadLanguages
import net.airplus.script.ScriptManager
import net.airplus.script.ScriptManager.enableScripts
import net.airplus.script.ScriptManager.loadScripts
import net.airplus.script.remapper.Remapper
import net.airplus.tabs.BlocksTab
import net.airplus.tabs.ExploitsTab
import net.airplus.tabs.HeadsTab
import net.airplus.ui.client.altmanager.GuiAltManager.Companion.loadActiveGenerators
import net.airplus.ui.client.clickgui.ClickGui
import net.airplus.ui.client.hud.HUD
import net.airplus.ui.font.Fonts
import net.airplus.utils.client.BlinkUtils
import net.airplus.utils.client.ClassUtils.hasForge
import net.airplus.utils.client.ClientUtils.LOGGER
import net.airplus.utils.client.ClientUtils.disableFastRender
import net.airplus.utils.client.PacketUtils
import net.airplus.utils.inventory.InventoryManager
import net.airplus.utils.inventory.InventoryUtils
import net.airplus.utils.inventory.SilentHotbar
import net.airplus.utils.io.MiscUtils
import net.airplus.utils.io.MiscUtils.showErrorPopup
import net.airplus.utils.kotlin.SharedScopes
import net.airplus.utils.movement.BPSUtils
import net.airplus.utils.movement.MovementUtils
import net.airplus.utils.movement.TimerBalanceUtils
import net.airplus.utils.render.MiniMapRegister
import net.airplus.utils.render.shader.Background
import net.airplus.utils.render.wallpaper.WallpaperEngine
import net.airplus.utils.rotation.RotationUtils
import net.airplus.utils.timing.TickedActions
import net.airplus.utils.timing.WaitTickUtils
import net.airplus.viaversion.viamcp.ViaMCP
import java.util.Properties
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import kotlin.system.measureTimeMillis

object AirPlus {

    /**
     * Client Information
     *
     * This has all the basic information.
     */
    const val CLIENT_NAME = "AirPlus"
    const val CLIENT_AUTHOR = "CCBlueX"
    const val CLIENT_CLOUD = "https://cloud.liquidbounce.net/LiquidBounce"
    const val CLIENT_WEBSITE = "liquidbounce.net"
    const val CLIENT_GITHUB = "https://github.com/CCBlueX/LiquidBounce"

    const val MINECRAFT_VERSION = "1.8.9"

    // 版本号来自 gradle 的 mod_version（构建时注入到 client.properties），不依赖 git
    private val clientProps = Properties().also {
        AirPlus::class.java.classLoader.getResourceAsStream("client.properties")?.use(it::load)
    }
    val clientVersionText = clientProps.getProperty("clientVersion")
        ?: gitInfo["git.build.version"]?.toString() ?: "unknown"
    val clientCommit = gitInfo["git.commit.id.abbrev"]?.let { "git-$it" } ?: "release"
    val clientBranch = gitInfo["git.branch"]?.toString() ?: "release"

    /**
     * Defines if the client is in development mode.
     * This will enable update checking on commit time instead of regular legacy versioning.
     */
    const val IN_DEV = false

    val clientTitle = CLIENT_NAME + " " + clientVersionText + " " + clientCommit + " | " + MINECRAFT_VERSION + if (IN_DEV) " | DEVELOPMENT BUILD" else ""

    var isStarting = true

    // 客户端是否已崩溃（由 displayCrashReport mixin 置位），用于区分正常关闭与异常关闭
    @Volatile
    var crashed = false

    // Managers
    val moduleManager = ModuleManager
    val commandManager = CommandManager
    val eventManager = EventManager
    val fileManager = FileManager
    val scriptManager = ScriptManager

    // HUD & ClickGUI
    val hud = HUD

    val clickGui = ClickGui

    // Menu Background
    var background: Background? = null

    // Discord RPC
    val clientRichPresence = ClientRichPresence

    /**
     * Start IO tasks
     *
     * 只有本地快速任务（语言文件）在 [future] 中阻塞等待；
     * 网络任务（更新检查 / alt 生成器）完全异步，不阻塞 MC 启动主线程。
     */
    fun preload(): Future<*> {

        net.airplus.utils.client.javaVersion

        val future = CompletableFuture<Unit>()

        SharedScopes.IO.launch {
            try {
                LOGGER.info("Starting preload tasks of $CLIENT_NAME")

                // Load languages（本地资源，启动早期 UI 可能需要）
                loadLanguages()

                LOGGER.info("Preload tasks of $CLIENT_NAME are completed!")

                future.complete(Unit)
            } catch (e: Exception) {
                future.completeExceptionally(e)
            }
        }

        // 更新检查：纯网络任务，失败不影响启动（ClientUpdate 内部已兜底）
        SharedScopes.IO.launch {
            ClientUpdate.reloadNewestVersion()
        }

        // Alt 生成器列表：纯网络任务，alt 管理器打开时才真正需要
        SharedScopes.IO.launch {
            runCatching {
                loadActiveGenerators()
            }.onFailure {
                LOGGER.error("Failed to load enabled generators.", it)
            }
        }

        return future
    }

    /**
     * Execute if client will be started
     */
    fun startClient() {
        isStarting = true

        LOGGER.info("Starting $CLIENT_NAME $clientVersionText $clientCommit, by $CLIENT_AUTHOR")


        try {
            // Initialize the bundled Via stack (protocol translation).
            // The heavy protocol/mapping loading happens on its own background thread inside
            // ViaClient.start(); this call itself is cheap but touches renderers, so it stays on
            // the client thread. Until ready, mixins fall back to native 1.8 behaviour.
            runCatching {
                ViaMCP.create(clientVersionText)
            }.onFailure {
                LOGGER.error("Failed to initialize ViaMCP.", it)
            }

            // Initialize the Chinese input fix (port of AirClient's InputFix)
            InputFixInit.init()

            // Load client fonts
            Fonts.loadFonts()

            // Register listeners
            RotationUtils
            ClientFixes
            BungeeCordSpoof
            CapeService
            InventoryUtils
            InventoryManager
            MiniMapRegister
            TickedActions
            MovementUtils
            PacketUtils
            TimerBalanceUtils
            BPSUtils
            WaitTickUtils
            SilentHotbar
            BlinkUtils

            // Load settings
            loadSettings(false) {
                LOGGER.info("Successfully loaded ${it.size} settings.")
            }

            // Register commands
            registerCommands()

            // Setup module manager and register modules
            val moduleTime = measureTimeMillis { registerModules() }
            LOGGER.info("Registered modules in ${moduleTime}ms")

            // Scripts（含 SRG 映射）：仅在存在脚本时按需加载，无脚本则完全不下载/解析映射
            if (ScriptManager.availableScriptFiles.isNotEmpty()) {
                runCatching {
                    Remapper.loadSrg()

                    if (!Remapper.mappingsLoaded) {
                        error("Failed to load SRG mappings.")
                    }

                    // ScriptManager
                    loadScripts()
                    enableScripts()
                }.onFailure {
                    LOGGER.error("Failed to load scripts.", it)
                }
            }

            // Load configs
            loadAllConfigs()

            // Update client window
            updateClientWindow()

            // Tabs (Only for Forge!)
            if (hasForge()) {
                BlocksTab()
                ExploitsTab()
                HeadsTab()
            }

            // Disable Optifine FastRender
            disableFastRender()

            // Setup Discord RPC
            if (showRPCValue) {
                SharedScopes.IO.launch {
                    try {
                        clientRichPresence.setup()
                    } catch (throwable: Throwable) {
                        LOGGER.error("Failed to setup Discord RPC.", throwable)
                    }
                }
            }

            // Login into known token if not empty
            if (CapeService.knownToken.isNotBlank()) {
                SharedScopes.IO.launch {
                    runCatching {
                        CapeService.login(CapeService.knownToken)
                    }.onFailure {
                        LOGGER.error("Failed to login into known cape token.", it)
                    }.onSuccess {
                        LOGGER.info("Successfully logged in into known cape token.")
                    }
                }
            }

            // Refresh cape service
            CapeService.refreshCapeCarriers {
                LOGGER.info("Successfully loaded ${it.size} cape carriers.")
            }
        } catch (e: Exception) {
            LOGGER.error("Failed to start client: ${e.message}")
            e.showErrorPopup()
        } finally {
            // Set is starting status
            isStarting = false

            if (!FileManager.firstStart && FileManager.backedup) {
                SharedScopes.IO.launch {
                    MiscUtils.showMessageDialog("Warning: backup triggered", "Client update detected! Please check the config folder.")
                }
            }

            EventManager.call(StartupEvent)

            // 系统通知：客户端启动完成
            SharedScopes.IO.launch {
                MiscUtils.showWindowsNotification(CLIENT_NAME, "Welcome to $CLIENT_NAME")
            }

            LOGGER.info("Successfully started client")
        }
    }

    /**
     * Execute if client will be stopped
     */
    fun stopClient() {
        // 关闭 Wallpaper Engine 壁纸窗口并停止抓帧线程
        WallpaperEngine.shutdown()

        // 系统通知：正常关闭提示；异常关闭（崩溃）已在 displayCrashReport 中提示，不再重复
        if (!crashed) {
            MiscUtils.showWindowsNotification(CLIENT_NAME, "See you!")
        }

        // Call client shutdown
        EventManager.call(ClientShutdownEvent)

        // Stop all CoroutineScopes
        SharedScopes.stop()

        // Save all available configs
        saveAllConfigs()
    }

}
