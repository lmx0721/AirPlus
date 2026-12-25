/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.ui.client.hud.element.elements.targets2

import net.airplus.event.AttackEvent
import net.airplus.event.EventState
import net.airplus.event.Listenable
import net.airplus.event.PacketEvent
import net.airplus.event.UpdateEvent
import net.airplus.event.WorldEvent
import net.airplus.event.handler
import net.airplus.features.module.modules.misc.AntiBot
import net.airplus.utils.client.MinecraftInstance
import net.airplus.via.ViaModernItemModels
import net.airplus.viaversion.vialoadingbase.ViaLoadingBase
import net.airplus.viaversion.viamcp.ViaMCP
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion
import net.airplus.ui.client.hud.element.elements.Target2
import net.minecraft.enchantment.Enchantment
import net.minecraft.enchantment.EnchantmentHelper
import net.minecraft.enchantment.EnchantmentProtection
import net.minecraft.entity.EntityLivingBase
import net.minecraft.entity.SharedMonsterAttributes
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.item.ItemSword
import net.minecraft.network.play.server.S1CPacketEntityMetadata
import net.minecraft.potion.Potion
import java.util.UUID
import kotlin.math.abs

/**
 * 目标血量 Health Bypass（由 Target2 的 Health-Bypass / Bypass-Mode 设置控制）
 *
 * 1.8.9 的血量就是 DataWatcher 6 本身（getHealth/setHealth 直接读写 watcher），
 * 服务器通过 S1C 元数据包下发血量，部分服务器会伪造/随机化对手血量。
 *
 * 原理：
 *  - 攻击瞬间（AttackEvent）按我方武器（攻击力属性，含力量药水）+ 锋利（1.8.9 = level × 1.25，
 *    Via 到 1.9+ 时翻译层可能改动，尽力估算）+ 暴击（×1.5）算原始伤害，
 *    再按目标可见护甲 / 附魔 EPF / 抗性 / 对方格挡折算预期伤害；
 *  - 目标受伤瞬间（hurtTime 0→>0 且 600ms 内有我方攻击记录）从「初始满血」扣减预期伤害。
 *    结果按 UUID 持久化，不因 Target2 消失而重算；目标死亡 / 换世界时清空；
 *  - Smart 模式：通过 S1C 包内容读取服务器原始血量（唯一可信来源），连续 3 次在命中后
 *    与计算值偏差 > 0.6 判定该目标血量异常（恒定数值 / 随机跳动）才启用覆盖；
 *    Always 模式始终覆盖；
 *  - 覆盖 = 客户端侧 setHealth 写 DataWatcher 6，只影响本地显示，服务器下次同步后
 *    本 tick 重新覆盖。
 */
object HealthBypass : Listenable, MinecraftInstance {

    override fun handleEvents() = Target2.bypassEnabled

    private class PendingHit(val time: Long, val damage: Float)

    /** 计算血量（UUID → 血量），全局持久化 */
    private val computed = HashMap<UUID, Float>()
    /** 我方攻击挂起的预期伤害（等待落地） */
    private val pending = HashMap<UUID, PendingHit>()
    private val lastHurtTime = HashMap<UUID, Int>()
    /** S1C 下发的服务器原始血量 */
    private val serverHealth = HashMap<UUID, Float>()
    private val mismatchStreak = HashMap<UUID, Int>()
    private val abnormal = HashSet<UUID>()
    private val lastHitAt = HashMap<UUID, Long>()

    val onAttack = handler<AttackEvent> { event ->
        val me = mc.thePlayer ?: return@handler
        val target = event.targetEntity as? EntityPlayer ?: return@handler
        if (target === me || target.isDead || AntiBot.isBot(target)) return@handler

        val now = System.currentTimeMillis()
        // 0.5s 内重复攻击不重复挂起（无敌帧窗口）
        if (now - (pending[target.uniqueID]?.time ?: 0L) < 500L) return@handler

        // ===== 我方原始伤害 =====
        var raw = me.getEntityAttribute(SharedMonsterAttributes.attackDamage).getAttributeValue().toFloat()
        val held = me.heldItem
        if (held?.item != null) {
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
                raw += EnchantmentHelper.getModifierForCreature(held, target.getCreatureAttribute())
            }
        }
        val crit = !me.onGround && me.motionY < 0 && !me.isOnLadder && !me.isInWater &&
            !me.isPotionActive(Potion.blindness) && me.ridingEntity == null && me.fallDistance > 0F
        if (crit) raw *= 1.5F

        // ===== 目标减伤 =====
        var dmg = raw
        val armor = target.totalArmorValue.coerceIn(0, 25)
        dmg *= (25 - armor) / 25F

        var epf = 0F
        for (stack in target.inventory.armorInventory) {
            if (stack == null || !stack.isItemEnchanted) continue
            for ((id, level) in EnchantmentHelper.getEnchantments(stack)) {
                val ench = Enchantment.getEnchantmentById(id) as? EnchantmentProtection ?: continue
                if (ench.protectionType == 0) epf += (6F + level * level) / 3F * 0.75F
            }
        }
        val eff = (epf * 0.75F).toInt().coerceIn(0, 20)
        dmg *= (25 - eff) / 25F

        target.getActivePotionEffect(Potion.resistance)?.let {
            dmg *= (25 - 5 * (it.amplifier + 1)).coerceAtLeast(0) / 25F
        }
        // 对方正在格挡
        if (target.isUsingItem && target.heldItem?.item is ItemSword) dmg = (1F + dmg) / 2F

        // 默认对方初始满血
        computed.putIfAbsent(target.uniqueID, target.maxHealth)
        pending[target.uniqueID] = PendingHit(now, dmg)
        lastHitAt[target.uniqueID] = now
    }

    val onPacket = handler<PacketEvent> { event ->
        if (event.eventType != EventState.RECEIVE) return@handler
        val packet = event.packet as? S1CPacketEntityMetadata ?: return@handler
        val world = mc.theWorld ?: return@handler
        val entity = world.getEntityByID(packet.entityId) as? EntityPlayer ?: return@handler
        if (entity === mc.thePlayer) return@handler

        for (watchable in packet.func_149376_c()) {
            if (watchable.dataValueId == 6) {
                val value = watchable.getObject() as? Float ?: continue
                onServerHealth(entity, value)
            }
        }
    }

    val onUpdate = handler<UpdateEvent> {
        val world = mc.theWorld ?: return@handler
        val now = System.currentTimeMillis()

        // 收集有计算血量的存活目标
        val tracked = HashMap<UUID, EntityPlayer>()
        for (entity in world.playerEntities) {
            val p = entity as? EntityPlayer ?: continue
            if (p === mc.thePlayer || p.isDead) continue
            val uuid = p.uniqueID
            if (uuid in computed) tracked[uuid] = p
        }

        // 清理离线 / 死亡目标
        computed.keys.removeAll { it !in tracked }
        pending.entries.removeAll { now - it.value.time > 1000L }
        lastHurtTime.keys.removeAll { it !in tracked }
        serverHealth.keys.removeAll { it !in tracked }
        mismatchStreak.keys.removeAll { it !in tracked }
        abnormal.removeAll { it !in tracked }
        lastHitAt.keys.removeAll { it !in tracked }

        for ((uuid, p) in tracked) {
            // 落伤判定：目标 hurtTime 0→>0 且 600ms 内有我方攻击记录
            val prevHurt = lastHurtTime[uuid] ?: 0
            if (p.hurtTime > 0 && prevHurt == 0) {
                val hit = pending[uuid]
                if (hit != null && now - hit.time <= 600L) {
                    computed[uuid] = (computed[uuid] ?: p.maxHealth) - hit.damage
                }
            }
            lastHurtTime[uuid] = p.hurtTime

            // 客户端侧覆盖显示（1.8.9 血量即 DataWatcher 6）
            if (shouldOverride(uuid)) {
                val h = computed[uuid] ?: continue
                if (h > 0F && p.isEntityAlive) {
                    p.setHealth(h.coerceIn(0F, p.maxHealth))
                }
            }
        }
    }

    val onWorld = handler<WorldEvent> {
        computed.clear()
        pending.clear()
        lastHurtTime.clear()
        serverHealth.clear()
        mismatchStreak.clear()
        abnormal.clear()
        lastHitAt.clear()
    }

    /** Smart 模式仅在判定血量异常后覆盖；Always 模式只要有计算值就覆盖 */
    private fun shouldOverride(uuid: UUID): Boolean {
        if (computed[uuid] == null) return false
        return if (Target2.bypassSmart) uuid in abnormal else true
    }

    private fun onServerHealth(entity: EntityPlayer, value: Float) {
        val uuid = entity.uniqueID
        val now = System.currentTimeMillis()

        if (value <= 0F) {
            // 服务器判定死亡：清空跟踪，让服务器值生效
            computed.remove(uuid)
            abnormal.remove(uuid)
            mismatchStreak.remove(uuid)
            serverHealth[uuid] = 0F
            return
        }
        serverHealth[uuid] = value

        val computedH = computed[uuid] ?: return
        val diff = value - computedH

        if (abs(diff) <= 0.6F) {
            mismatchStreak[uuid] = 0
            return
        }

        if (diff < 0F) {
            // 服务器比计算值更低：存在我方未知伤害源（队友/环境），采纳服务器值
            computed[uuid] = value
            mismatchStreak[uuid] = 0
            return
        }

        // 服务器比计算值更高：可能是治疗回血，也可能是伪造（恒定数值/随机跳动）
        val lastHit = lastHitAt[uuid] ?: 0L
        if (now - lastHit > 3000L) {
            // 长时间未命中却变高 → 视为治疗，采纳服务器值并解除异常
            computed[uuid] = value
            mismatchStreak[uuid] = 0
            abnormal.remove(uuid)
        } else {
            val streak = (mismatchStreak[uuid] ?: 0) + 1
            mismatchStreak[uuid] = streak
            if (streak >= 3) abnormal.add(uuid)
        }
    }
}
