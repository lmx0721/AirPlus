/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.combat

import net.airplus.event.EventState
import net.airplus.event.PacketEvent
import net.airplus.event.UpdateEvent
import net.airplus.event.handler
import net.airplus.features.module.Category
import net.airplus.features.module.Module
import net.airplus.features.module.modules.misc.AntiBot
import net.airplus.utils.client.chat
import net.airplus.via.ViaModernItemModels
import net.airplus.viaversion.vialoadingbase.ViaLoadingBase
import net.airplus.viaversion.viamcp.ViaMCP
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion
import net.minecraft.entity.SharedMonsterAttributes
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.entity.projectile.EntityArrow
import net.minecraft.enchantment.Enchantment
import net.minecraft.enchantment.EnchantmentHelper
import net.minecraft.enchantment.EnchantmentProtection
import net.minecraft.network.play.server.S06PacketUpdateHealth
import net.minecraft.potion.Potion
import net.minecraft.util.EnumParticleTypes
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * 格挡结果提示（BlockNotify）
 *
 * 受伤时判定自己是否格挡成功并提示。检查范围：其他玩家的近战攻击与箭矢。
 *
 * 检测采用计算模式：公式全部通过 javap 反汇编 1.8.9（minecraft-mapped.jar）确认，
 * 1.8.9 vanilla 没有「格挡成功包」，因此不提供 packet 模式。
 *
 * 服务端减伤链（EntityPlayer.damageEntity 字节码顺序）：
 *   1. 格挡：damage = (1 + damage) * 0.5（isBlocking && !unblockable && damage > 0）
 *   2. 护甲：damage = damage * (25 - armorValue) / 25（1.8.9 无韧性/伤害衰减项）
 *   3. 附魔：EPF 求和（上限 20），damage = damage * (25 - EPF) / 25；
 *      注意服务器实际 EPF 在 [EPF/2, EPF] 随机（EnchantmentHelper.getEnchantmentModifierDamage
 *      尾部 return EPF/2 + rand(EPF/2 + 1)），计算时按均值 75% 折算
 *   4. 抗性药水：damage = damage * (25 - 5 * (amplifier + 1)) / 25
 *   5. 吸收量先于血量扣除
 */
object BlockNotify : Module("BlockNotify", Category.COMBAT) {

    // ===== 提示设置 =====
    private val chatOutput by boolean("Chat", true)
    private val successSound by choices("Success-Sound", arrayOf("None", "Anvil", "LevelUp", "Pling", "Orb", "BlazeHit", "NoteHarp", "NoteBass"), "Pling")
    private val successEffect by choices("Success-Effect", arrayOf("None", "Redstone", "Smoke", "Heart", "EnchantmentTable", "FireworksSpark", "VillagerHappy", "MagicCrit"), "MagicCrit")
    private val failSound by choices("Fail-Sound", arrayOf("None", "Anvil", "LevelUp", "Pling", "Orb", "BlazeHit", "NoteHarp", "NoteBass"), "NoteBass")
    private val failEffect by choices("Fail-Effect", arrayOf("None", "Redstone", "Smoke", "Heart", "EnchantmentTable", "FireworksSpark", "VillagerHappy", "MagicCrit"), "Smoke")
    private val particleIntensity by int("Particle-Intensity", 10, 1..50)

    // ===== 检测状态 =====
    private var prevHealth = 0F
    private var lastDamageAt = 0L

    /** 在飞箭矢记录：entityId → 快照（用于命中时估算伤害） */
    private class ArrowTrack(
        val arrow: EntityArrow,
        val speed: Float,
        val damage: Double,
        val critical: Boolean,
        val time: Long,
    )

    private val arrows = HashMap<Int, ArrowTrack>()

    val onPacket = handler<PacketEvent> { event ->
        if (event.eventType != EventState.RECEIVE) return@handler
        val packet = event.packet as? S06PacketUpdateHealth ?: return@handler
        val player = mc.thePlayer ?: return@handler

        val oldHealth = prevHealth
        val newHealth = packet.health
        prevHealth = newHealth

        // 服务器掉血 = 受伤（S06 是服务器精确血量，跳过客户端回显误差）
        if (oldHealth > 0F && newHealth < oldHealth - 1E-4F) {
            onDamaged(player, oldHealth - newHealth)
        }
    }

    val onUpdate = handler<UpdateEvent> {
        val world = mc.theWorld ?: return@handler
        val now = System.currentTimeMillis()

        // 清理过期箭矢记录
        arrows.entries.removeAll { now - it.value.time > 2000L }

        for (entity in world.loadedEntityList) {
            // 只记录在飞的箭（inGround 为 private，用速度过滤；命中后速度归零即停止更新）
            if (entity is EntityArrow && !entity.isDead) {
                val speed = sqrt(
                    (entity.motionX * entity.motionX + entity.motionY * entity.motionY + entity.motionZ * entity.motionZ).toFloat()
                )
                if (speed > 0.5F) {
                    arrows[entity.entityId] = ArrowTrack(entity, speed, entity.getDamage(), entity.getIsCritical(), now)
                }
            }
        }
    }

    override fun onDisable() {
        prevHealth = 0F
        lastDamageAt = 0L
        arrows.clear()
    }

    /**
     * 受伤判定：格挡命中瞬间对比「预期格挡减伤伤害」与「预期未格挡伤害」，
     * 实际扣血更接近哪边即判定哪边（Rise 式比例判定，附魔/护甲误差由两侧同消）。
     */
    private fun onDamaged(player: EntityPlayer, actual: Float) {
        val now = System.currentTimeMillis()

        // 只有在格挡尝试存在时才有「成功/失败」可言
        val wasBlocking = player.isBlocking || KillAura.blockStatus || TPAura.isBlocking
        if (!wasBlocking) return

        // 0.5s 无敌帧窗口内的连续命中，实际扣血取 max(raw, prev)，无法可靠判定
        if (now - lastDamageAt < 500L) {
            lastDamageAt = now
            return
        }
        lastDamageAt = now

        // 吸收（金苹果）先扣吸收量，掉血量无法精确还原，直接按成功提示
        if (player.absorptionAmount > 0F) {
            notify(true, actual)
            return
        }

        // 来源判定：箭矢优先（300ms 内在飞、距离最近），否则取 8 格内最近玩家
        val arrowTrack = nearestArrow(player, now)
        val expectedRaw = if (arrowTrack != null) {
            calcArrowDamage(arrowTrack)
        } else {
            val attacker = nearestAttacker(player) ?: return // 摔落等环境伤害不在检查范围
            calcMeleeDamage(attacker)
        }
        if (expectedRaw <= 0F) return

        val reduced = applyDefenderReduction(player, expectedRaw, arrowTrack != null)
        val blockedExpected = (1F + reduced) / 2F
        val unblockedExpected = reduced

        val dBlocked = abs(actual - blockedExpected)
        val dUnblocked = abs(actual - unblockedExpected)
        val success = dBlocked <= dUnblocked || actual < unblockedExpected * 0.75F

        notify(success, actual)
    }

    /** 近战预期伤害：攻击力属性（含力量药水修饰符）+ 锋利加成，暴击 ×1.5 */
    private fun calcMeleeDamage(attacker: EntityPlayer): Float {
        var raw = attacker.getEntityAttribute(SharedMonsterAttributes.attackDamage).getAttributeValue().toFloat()

        val held = attacker.heldItem
        if (held?.item != null) {
            // 1.8.9 锋利 = level × 1.25；Via 到 1.9+ 时改用 1.9+ 武器基础伤害与锋利公式
            val via19 = ViaMCP.isReady() &&
                ViaLoadingBase.getInstance().targetVersion.isNewerThanOrEqualTo(ProtocolVersion.v1_9)
            val modernBase = if (via19) ViaModernItemModels.modernBaseAttackDamage(held) else -1F
            if (modernBase >= 0F) {
                val legacyItem = held.attributeModifiers["generic.attackDamage"].sumOf { it.amount }.toFloat()
                val sharpness = EnchantmentHelper.getEnchantmentLevel(Enchantment.sharpness.effectId, held)
                val modernSharp = if (sharpness > 0) 0.5F * sharpness + 0.5F else 0F
                val legacySharp = 1.25F * sharpness
                raw += (modernBase - legacyItem) + (modernSharp - legacySharp)
            } else {
                raw += EnchantmentHelper.getModifierForCreature(held, attacker.getCreatureAttribute())
            }
        }

        // 暴击条件（vanilla attackTargetEntityWithCurrentItem）
        val crit = !attacker.onGround && attacker.motionY < 0 && !attacker.isOnLadder && !attacker.isInWater &&
            !attacker.isPotionActive(Potion.blindness) && attacker.ridingEntity == null && attacker.fallDistance > 0F
        if (crit) raw *= 1.5F

        return raw
    }

    /** 箭矢预期伤害：ceil(速度 × damage 字段)，暴击附加 rand(dmg/2 + 2)，取均值 */
    private fun calcArrowDamage(track: ArrowTrack): Float {
        val base = ceil(track.speed * track.damage)
        val critBonus = if (track.critical) (track.damage / 2.0 + 2.0) / 2.0 else 0.0
        return (base + critBonus).toFloat()
    }

    /** 我方减伤链（不含格挡），返回格挡判定前的伤害值 */
    private fun applyDefenderReduction(player: EntityPlayer, raw: Float, projectile: Boolean): Float {
        var dmg = raw

        // 护甲：damage × (25 - armorValue) / 25
        val armor = player.totalArmorValue.coerceIn(0, 25)
        dmg *= (25 - armor) / 25F

        // 附魔 EPF（确定性求和）：保护 floor((6 + l²) / 3 × 0.75)；投射物保护 × 1.5
        var epf = 0F
        for (stack in player.inventory.armorInventory) {
            if (stack == null || !stack.isItemEnchanted) continue
            for ((id, level) in EnchantmentHelper.getEnchantments(stack)) {
                val ench = Enchantment.getEnchantmentById(id) as? EnchantmentProtection ?: continue
                val base = (6F + level * level) / 3F
                epf += when {
                    ench.protectionType == 0 -> base * 0.75F
                    projectile && ench.protectionType == 4 -> base * 1.5F
                    else -> 0F
                }
            }
        }
        val eff = (epf * 0.75F).toInt().coerceIn(0, 20)
        dmg *= (25 - eff) / 25F

        // 抗性药水：damage × (25 - 5 × (amplifier + 1)) / 25
        player.getActivePotionEffect(Potion.resistance)?.let {
            dmg *= (25 - 5 * (it.amplifier + 1)).coerceAtLeast(0) / 25F
        }

        return dmg
    }

    /** 300ms 内仍在飞且距离最近的箭矢记录 */
    private fun nearestArrow(player: EntityPlayer, now: Long): ArrowTrack? {
        var best: ArrowTrack? = null
        var bestDist = 7.0F
        for (track in arrows.values) {
            if (now - track.time > 300L) continue
            val dist = track.arrow.getDistanceToEntity(player)
            if (dist < bestDist) {
                bestDist = dist
                best = track
            }
        }
        return best
    }

    /** 8 格内最近的其他玩家（近战来源） */
    private fun nearestAttacker(player: EntityPlayer): EntityPlayer? {
        val world = mc.theWorld ?: return null
        var best: EntityPlayer? = null
        var bestDist = 8.0F
        for (entity in world.playerEntities) {
            val candidate = entity as? EntityPlayer ?: continue
            if (candidate === player || candidate.isDead || AntiBot.isBot(candidate)) continue
            val dist = candidate.getDistanceToEntity(player)
            if (dist <= bestDist) {
                bestDist = dist
                best = candidate
            }
        }
        return best
    }

    // ===== 反馈 =====

    private fun notify(success: Boolean, actual: Float) {
        if (chatOutput) {
            val damageText = if (actual >= 0.05F) " §7(§f-${"%.2f".format(actual)}§7)" else ""
            chat(if (success) "§a§l格挡成功§7$damageText" else "§c§l格挡失败§7$damageText")
        }

        playSound(if (success) successSound else failSound)
        spawnParticles(if (success) successEffect else failEffect)
    }

    private fun playSound(mode: String) {
        val player = mc.thePlayer ?: return
        val soundName = when (mode) {
            "Anvil" -> "random.anvil_land"
            "LevelUp" -> "random.levelup"
            "Pling" -> "note.pling"
            "Orb" -> "random.orb"
            "BlazeHit" -> "mob.blaze.hit"
            "NoteHarp" -> "note.harp"
            "NoteBass" -> "note.bass"
            else -> return
        }
        player.playSound(soundName, 1.0F, 1.0F)
    }

    private fun spawnParticles(mode: String) {
        val world = mc.theWorld ?: return
        val player = mc.thePlayer ?: return

        val type = when (mode) {
            "Redstone" -> EnumParticleTypes.REDSTONE
            "Smoke" -> EnumParticleTypes.SMOKE_LARGE
            "Heart" -> EnumParticleTypes.HEART
            "EnchantmentTable" -> EnumParticleTypes.ENCHANTMENT_TABLE
            "FireworksSpark" -> EnumParticleTypes.FIREWORKS_SPARK
            "VillagerHappy" -> EnumParticleTypes.VILLAGER_HAPPY
            "MagicCrit" -> EnumParticleTypes.CRIT_MAGIC
            else -> return
        }

        for (i in 0 until particleIntensity) {
            world.spawnParticle(
                type,
                player.posX + (Math.random() - 0.5) * 0.6,
                player.posY + 1.0 + (Math.random() - 0.5) * 0.6,
                player.posZ + (Math.random() - 0.5) * 0.6,
                0.0, 0.1, 0.0
            )
        }
    }
}
