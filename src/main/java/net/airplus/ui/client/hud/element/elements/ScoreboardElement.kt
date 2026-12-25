/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.ui.client.hud.element.elements

import net.airplus.AirPlus.CLIENT_NAME
import net.airplus.AirPlus.CLIENT_WEBSITE
import net.airplus.ui.client.hud.element.Border
import net.airplus.ui.client.hud.element.Element
import net.airplus.ui.client.hud.element.ElementInfo
import net.airplus.ui.client.hud.element.Side
import net.airplus.ui.font.AWTFontRenderer.Companion.assumeNonVolatile
import net.airplus.ui.font.Fonts
import net.airplus.ui.font.GameFontRenderer
import net.airplus.utils.client.ClientUtils.LOGGER
import net.airplus.utils.extensions.lerpWith
import net.airplus.utils.kotlin.removeEach
import net.airplus.utils.render.ColorUtils
import net.airplus.utils.render.ColorUtils.withAlpha
import net.airplus.utils.render.HudBlur
import net.airplus.utils.render.RenderUtils
import net.airplus.utils.render.RenderUtils.drawRect
import net.airplus.utils.render.RenderUtils.drawRoundedRect
import net.airplus.utils.render.RenderUtils.drawRoundedRectInt
import net.airplus.utils.render.RenderUtils.withClipping
import net.minecraft.scoreboard.ScoreObjective
import net.minecraft.scoreboard.ScorePlayerTeam
import net.minecraft.util.EnumChatFormatting
import org.lwjgl.opengl.GL11.glColor4f
import java.awt.Color
import kotlin.math.abs

/**
 * CustomHUD scoreboard
 *
 * Allows to move and customize minecraft scoreboard
 */
@ElementInfo(name = "Scoreboard")
class ScoreboardElement(
    x: Double = 11.0, y: Double = 100.0, scale: Float = 1F, side: Side = Side(Side.Horizontal.LEFT, Side.Vertical.MIDDLE)
) : Element("Scoreboard", x, y, scale, side) {
    private val textColor by color("TextColor", Color.WHITE)
    private val backgroundColor by color("BackgroundColor", Color.BLACK.withAlpha(128))
    private val roundedRectRadius by float("Rounded-Radius", 3F, 0F..5F)

    private val backgroundBlur by boolean("Background-Blur", false)
    // 模糊类型/强度由 Client 模块的全局 Blur 设置统一控制（HudBlur）

    private val rect by boolean("Rect", true)
    private val rectColor = color("RectangleColor", Color(0, 111, 255)) { rect }

    private val drawRectOnTitle by boolean("DrawRectOnTitle", true)
    private val titleRectColor by color("TitleRectColor", Color.BLACK.withAlpha(128)) { drawRectOnTitle }
    private val titleRectExtraHeight by int("TitleRectExtraHeight", 5, 0..20) { drawRectOnTitle }
    private val rectHeightPadding by int("TitleRectHeightPadding", 0, 0..10) { drawRectOnTitle }

    private val serverIp by choices("ServerIP", arrayOf("Normal", "None", "Client", "Website", "布吉岛", "花雨庭", "Hypixel"), "Normal")
    private val number by boolean("Number", false)
    private val shadow by boolean("Shadow", false)
    private val font by font("Font", Fonts.fontSemibold35)

    /**
     * Draw element
     */
    override fun drawElement(): Border? {
        assumeNonVolatile {
            val (fontRenderer, fontHeight) = font to ((font as? GameFontRenderer)?.height ?: font.FONT_HEIGHT)
            val textColor = textColor.rgb
            val backColor = backgroundColor.rgb

            val worldScoreboard = mc.theWorld.scoreboard ?: return null
            var currObjective: ScoreObjective? = null
            val playerTeam = worldScoreboard.getPlayersTeam(mc.thePlayer.name)

            if (playerTeam != null) {
                val colorIndex = playerTeam.chatFormat.colorIndex

                if (colorIndex >= 0) currObjective = worldScoreboard.getObjectiveInDisplaySlot(3 + colorIndex)
            }

            val objective = currObjective ?: worldScoreboard.getObjectiveInDisplaySlot(1) ?: return null

            val scoreboard = objective.scoreboard ?: return null
            var scoreCollection = scoreboard.getSortedScores(objective) ?: return null
            val scores = scoreCollection.filter { it.playerName?.startsWith("#") == false }

            scoreCollection = if (scores.size > 15) {
                scores.drop(scoreCollection.size - 15)
            } else scores

            var maxWidth = fontRenderer.getStringWidth(objective.displayName)

            for (score in scoreCollection) {
                val scorePlayerTeam = scoreboard.getPlayersTeam(score.playerName)
                val width = if (number) {
                    "${
                        ScorePlayerTeam.formatPlayerName(
                            scorePlayerTeam, score.playerName
                        )
                    }: ${EnumChatFormatting.RED}${score.scorePoints}"
                } else {
                    ScorePlayerTeam.formatPlayerName(scorePlayerTeam, score.playerName)
                }
                maxWidth = maxWidth.coerceAtLeast(fontRenderer.getStringWidth(width))
            }

            val maxHeight = scoreCollection.size * fontHeight
            val l1 = -maxWidth  - 3

            val inc = if (drawRectOnTitle) titleRectExtraHeight else 0

            val (minX, maxX) = if (side.horizontal != Side.Horizontal.LEFT) {
                l1 - 4 to 7
            } else {
                -7 to (abs(l1 - 4))
            }

            val numberX = maxX - 7

            val indexRects = mutableListOf<() -> Unit>()

            val bgCorners = if (rect) {
                if (side.horizontal != Side.Horizontal.LEFT) {
                    RenderUtils.RoundedCorners.LEFT_ONLY
                } else {
                    RenderUtils.RoundedCorners.RIGHT_ONLY
                }
            } else {
                RenderUtils.RoundedCorners.ALL
            }

            if (backgroundBlur) {
                // 模糊 AABB 换算为屏幕绝对坐标：abs = scale * (local + render)
                val absX1 = (scale * (minX + renderX)).toFloat()
                val absY1 = (scale * (-(4 + inc) + renderY)).toFloat()
                val absX2 = (scale * (maxX + renderX)).toFloat()
                val absY2 = (scale * (maxHeight + fontHeight + 2 + renderY)).toFloat()

                HudBlur.blur(absX1, absY1, absX2, absY2) {
                    // 遮罩在当前矩阵下按局部坐标绘制，自动跟随 scale 与位置
                    drawRoundedRectInt(minX, -(4 + inc), maxX, maxHeight + fontHeight + 2, -1, roundedRectRadius, bgCorners)
                }
            }

            withClipping(main = {
                drawRoundedRectInt(
                    minX,
                    -(4 + inc),
                    maxX,
                    maxHeight + fontHeight + 2,
                    backColor,
                    roundedRectRadius,
                    bgCorners
                )
            }, toClip = {
                scoreCollection.filterNotNull().forEachIndexed { index, score ->
                    val team = scoreboard.getPlayersTeam(score.playerName)

                    var name = ScorePlayerTeam.formatPlayerName(team, score.playerName)
                    val scorePoints = if (number) "${EnumChatFormatting.RED}${score.scorePoints}" else ""

                    val height = maxHeight - index * fontHeight.toFloat()

                    glColor4f(1f, 1f, 1f, 1f)

                    if (serverIp != "Normal") {
                        try {
                            val nameWithoutFormatting = name?.replace(EnumChatFormatting.RESET.toString(), "")
                                ?.replace(Regex("[\u00a7&][0-9a-fk-or]"), "")?.trim()
                            val trimmedServerIP = mc.currentServerData?.serverIP?.trim()?.lowercase() ?: ""

                            val domainRegex =
                                Regex("\\b(?:[a-zA-Z0-9](?:[a-zA-Z0-9\\-]{0,61}[a-zA-Z0-9])?\\.)+[a-zA-Z]{2,63}\\b")
                            val containsDomain = nameWithoutFormatting?.let { domainRegex.containsMatchIn(it) } == true

                            runCatching {
                                if (nameWithoutFormatting?.lowercase() == trimmedServerIP || containsDomain) {
                                    val colorCode = name?.substring(0, 2) ?: "§9"
                                    name = when (serverIp.lowercase()) {
                                        "none" -> ""
                                        "client" -> "$colorCode$CLIENT_NAME"
                                        "website" -> "$colorCode$CLIENT_WEBSITE"
                                        "布吉岛" -> "§5§l布 吉 岛"
                                        "花雨庭" -> "§e✿花雨庭✿"
                                        "hypixel" -> "§ewww.hypixel.net"
                                        else -> return null
                                    }
                                }
                            }.onFailure {
                                LOGGER.error("Error while changing Scoreboard Server IP: ${it.message}")
                            }
                        } catch (e: Exception) {
                            LOGGER.error("Error while drawing ScoreboardElement", e)
                        }
                    }

                    val textX = if (side.horizontal != Side.Horizontal.LEFT) {
                        l1
                    } else {
                        minX + 4
                    }.toFloat()

                    fontRenderer.drawString(name, textX, height, textColor, shadow)
                    if (number) {
                        fontRenderer.drawString(
                            scorePoints,
                            (numberX - font.getStringWidth(scorePoints)).toFloat(),
                            height,
                            textColor,
                            shadow
                        )
                    }

                    if (index == scoreCollection.size - 1) {
                        val title = objective.displayName ?: ""
                        val displayName = if (serverIp != "Normal") {
                            try {
                                val nameWithoutFormatting = title.replace(EnumChatFormatting.RESET.toString(), "")
                                    .replace(Regex("[\u00a7&][0-9a-fk-or]"), "").trim()
                                val trimmedServerIP = mc.currentServerData?.serverIP?.trim()?.lowercase() ?: ""

                                val domainRegex =
                                    Regex("\\b(?:[a-zA-Z0-9](?:[a-zA-Z0-9\\-]{0,61}[a-zA-Z0-9])?\\.)+[a-zA-Z]{2,63}\\b")
                                val containsDomain =
                                    nameWithoutFormatting.let { domainRegex.containsMatchIn(it) } == true

                                if (nameWithoutFormatting.lowercase() == trimmedServerIP || containsDomain) {
                                    val colorCode = title.substring(0, 2)
                                    when (serverIp.lowercase()) {
                                        "none" -> ""
                                        "client" -> "$colorCode$CLIENT_NAME"
                                        "website" -> "$colorCode$CLIENT_WEBSITE"
                                        "布吉岛" -> "§5§l布 吉 岛"
                                        "花雨庭" -> "§e✿花雨庭✿"
                                        "hypixel" -> "§ewww.hypixel.net"
                                        else -> return null
                                    }
                                } else title
                            } catch (e: Exception) {
                                LOGGER.error("Error while drawing ScoreboardElement", e)
                                title
                            }
                        } else title

                        if (drawRectOnTitle) {
                            drawRect(minX, -(4 + inc), maxX, fontHeight - inc + rectHeightPadding, titleRectColor.rgb)
                        }

                        glColor4f(1f, 1f, 1f, 1f)

                        fontRenderer.drawString(
                            displayName,
                            (minX..maxX).lerpWith(0.5F) - fontRenderer.getStringWidth(displayName) / 2,
                            height - fontHeight - inc,
                            textColor,
                            shadow
                        )
                    }

                    indexRects += {
                        if (rect) {
                            val rectColor = when {
                                this.rectColor.rainbow -> ColorUtils.rainbow(400000000L * index).rgb
                                else -> this.rectColor.selectedColor().rgb
                            }

                            drawRoundedRect(
                                (if (side.horizontal != Side.Horizontal.LEFT) maxX + 4 else minX - 4).toFloat(),
                                (if (index == scoreCollection.size - 1) -2F else height) - inc - 2F,
                                (if (side.horizontal != Side.Horizontal.LEFT) maxX else minX).toFloat(),
                                (if (index == 0) fontHeight.toFloat() else height + fontHeight * 2F) + 2F,
                                rectColor,
                                roundedRectRadius,
                                if (side.horizontal != Side.Horizontal.LEFT) {
                                    RenderUtils.RoundedCorners.RIGHT_ONLY
                                } else {
                                    RenderUtils.RoundedCorners.LEFT_ONLY
                                }
                            )
                        }
                    }
                }
            })

            indexRects.removeEach { it(); true }

            return Border(minX.toFloat() - if (rect && side.horizontal == Side.Horizontal.LEFT) 5 else 0, -4F - inc, maxX.toFloat() + if (rect && side.horizontal != Side.Horizontal.LEFT) 5 else 0, maxHeight + fontHeight + 2F)
        }

        return null
    }

}
