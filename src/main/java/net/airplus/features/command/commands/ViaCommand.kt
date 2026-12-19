/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.command.commands

import net.airplus.features.command.Command
import net.airplus.via.ViaDiagCommand
import net.airplus.via.ViaHooks
import net.airplus.via.ViaSettings
import net.airplus.via.ViaUi

/**
 * .via                          全局版本设置与当前连接版本
 * .via auto|native              自动选择 / 始终以 1.8 原生连接
 * .via <版本>                   所有未单独设置的服务器都以该版本连接（如 .via 1.21.4）
 * .via list                     列出可选版本
 * .via override <地址> <版本>   为指定服务器单独指定版本（auto / native / off）
 * .via clear <地址>             移除指定服务器的单独设置
 * .via diag [地址] [端口]       跨版本状态诊断（可选对地址做状态 ping）
 * .via debug on|off             打开/关闭下一次连接的日志追踪
 */
object ViaCommand : Command("via", "version", "protocol") {

    override fun execute(args: Array<String>) {
        if (args.size < 2) {
            val status = ViaUi.status()
            chat("§b跨版本：全局 §f${ViaUi.globalLabel()}" + if (status != null) " §7($status)" else "")
            val line = ViaHooks.debugLine()
            chat("当前连接：" + if (line == null) "§71.8 原生" else "§a${line.replace("AirPlus Via: ", "")}")
            chat("§7用法：.via auto | native | <版本> | list | override <地址> <版本|off> | clear <地址> | diag [地址] [端口] | debug on|off")
            return
        }

        val arg = args[1].trim()
        if (arg.equals("diag", ignoreCase = true)) {
            var port: Int? = null
            if (args.size > 3) {
                port = args[3].trim().toIntOrNull()
                if (port == null) {
                    chat("§c端口不是数字：${args[3]}")
                    return
                }
            }
            ViaDiagCommand.run(if (args.size > 2) args[2].trim() else null, port)
            return
        }
        if (arg.equals("debug", ignoreCase = true)) {
            val value = if (args.size > 2) args[2].trim() else ""
            if (!value.equals("on", ignoreCase = true) && !value.equals("off", ignoreCase = true)) {
                chat("§7用法：.via debug on | off")
                return
            }
            ViaDiagCommand.debug(value.equals("on", ignoreCase = true))
            return
        }
        if (arg.equals("list", ignoreCase = true)) {
            val total = ViaUi.versionCount()
            if (total == 0) {
                val status = ViaUi.status()
                chat("§e${status ?: "暂无可选版本"}")
                return
            }
            for ((group, choices) in ViaUi.versionGroups()) {
                val names = choices.joinToString("§8, §7") { it.label }
                chat("§b$group §7$names")
            }
            return
        }
        if (arg.equals("override", ignoreCase = true)) {
            if (args.size < 4) {
                chatSyntax("via override <地址> <版本|auto|native|off>")
                return
            }
            val address = args[2].trim()
            val typed = args[3].trim()
            if (typed.equals("off", ignoreCase = true) || typed.equals("clear", ignoreCase = true)) {
                ViaUi.setOverride(address, null)
                chat("§b$address §7已恢复跟随全局：§f${ViaUi.globalLabel()}")
                return
            }
            val choice = resolveChoice(typed)
            if (choice == null) {
                chat("§c没有这个版本：$typed §7（.via list 查看全部）")
                return
            }
            ViaUi.setOverride(address, choice)
            chat("§b$address §7改为 §f${ViaUi.label(choice)}§7，下次连接生效")
            return
        }
        if (arg.equals("clear", ignoreCase = true) || arg.equals("unset", ignoreCase = true)) {
            if (args.size < 3) {
                chatSyntax("via clear <地址>")
                return
            }
            val address = args[2].trim()
            ViaUi.setOverride(address, null)
            chat("§b$address §7已恢复跟随全局：§f${ViaUi.globalLabel()}")
            return
        }

        val choice = resolveChoice(arg)
        if (choice == null) {
            chat("§c没有这个版本：$arg §7（.via list 查看全部）")
            return
        }
        ViaUi.setGlobal(choice)
        chat("§b跨版本：全局改为 §f${ViaUi.label(choice)}§7，下次连接生效")
    }

    private fun resolveChoice(typed: String): String? {
        return when {
            typed.equals(ViaSettings.AUTO, ignoreCase = true) -> ViaSettings.AUTO
            typed.equals(ViaSettings.NATIVE, ignoreCase = true)
                || typed.equals("1.8", ignoreCase = true)
                || typed.equals("1.8.9", ignoreCase = true) -> ViaSettings.NATIVE

            else -> ViaUi.resolve(typed)
        }
    }
}
