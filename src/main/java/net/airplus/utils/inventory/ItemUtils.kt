/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.utils.inventory

import net.airplus.injection.implementations.IMixinItemStack
import net.airplus.utils.client.MinecraftInstance
import net.airplus.via.ViaModernItemModels
import net.airplus.viaversion.vialoadingbase.ViaLoadingBase
import net.airplus.viaversion.viamcp.ViaMCP
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion
import net.minecraft.enchantment.Enchantment
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.inventory.Container
import net.minecraft.inventory.Slot
import net.minecraft.item.*
import net.minecraft.nbt.JsonToNBT
import net.minecraft.util.ResourceLocation
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.contract
import kotlin.math.roundToInt

object ItemUtils : MinecraftInstance {
    /**
     * Allows you to create an item using the item json
     *
     * @param itemArguments arguments of item
     * @return created item
     */
    fun createItem(itemArguments: String): ItemStack? {
        return try {
            val args = itemArguments.replace('&', '§').split(" ")

            val amount = args.getOrNull(1)?.toIntOrNull() ?: 1
            val meta = args.getOrNull(2)?.toIntOrNull() ?: 0

            val resourceLocation = ResourceLocation(args[0])
            val item = Item.itemRegistry.getObject(resourceLocation) ?: return null

            val itemStack = ItemStack(item, amount, meta)

            if (args.size >= 4) {
                val nbt = args.drop(3).joinToString(" ")

                itemStack.tagCompound = JsonToNBT.getTagFromJson(nbt)
            }

            itemStack
        } catch (exception: Exception) {
            exception.printStackTrace()
            null
        }
    }

    fun getItems(
        startInclusive: Int = 0, endInclusive: Int = 44, itemDelay: Int? = null,
        filter: ((ItemStack, Int) -> Boolean)? = null,
    ): Map<Int, ItemStack> {
        val items = mutableMapOf<Int, ItemStack>()

        for (i in startInclusive..endInclusive) {
            val itemStack = mc.thePlayer.inventorySlot(i).stack ?: continue

            if (itemStack.isEmpty())
                continue

            if (itemDelay != null && !itemStack.hasItemAgePassed(itemDelay))
                continue

            if (filter?.invoke(itemStack, i) != false)
                items[i] = itemStack
        }

        return items
    }


    /**
     * Allows you to check if player is consuming item
     */
    fun isConsumingItem(): Boolean {
        if (!mc.thePlayer.isUsingItem)
            return false

        val usingItem = mc.thePlayer.itemInUse.item
        return usingItem is ItemFood || usingItem is ItemBucketMilk || usingItem is ItemPotion
    }
}

/**
 *
 * Item extensions
 *
 */

val ItemStack.durability
    get() = maxDamage - itemDamage

// Calculates how much estimated durability does the item have thanks to its unbreaking level
val ItemStack.totalDurability: Int
    get() {
        // See https://minecraft.fandom.com/wiki/Unbreaking?oldid=2326887
        val multiplier =
            if (item is ItemArmor) 1 / (0.6 + (0.4 / (getEnchantmentLevel(Enchantment.unbreaking) + 1)))
            else getEnchantmentLevel(Enchantment.unbreaking) + 1.0

        return (multiplier * durability).roundToInt()
    }

val ItemStack.enchantments: Map<Enchantment, Int>
    get() {
        val enchantments = mutableMapOf<Enchantment, Int>()

        if (this.enchantmentTagList == null || enchantmentTagList.hasNoTags())
            return enchantments

        repeat(enchantmentTagList.tagCount()) {
            val tagCompound = enchantmentTagList.getCompoundTagAt(it)
            if (tagCompound.hasKey("ench") || tagCompound.hasKey("id"))
                enchantments[Enchantment.getEnchantmentById(tagCompound.getInteger("id"))] = tagCompound.getInteger("lvl")
        }

        return enchantments
    }

val ItemStack.enchantmentCount
    get() = enchantments.size

// Returns sum of levels of all enchantment levels
val ItemStack.enchantmentSum
    get() = enchantments.values.sum()

fun ItemStack.getEnchantmentLevel(enchantment: Enchantment) = enchantments.getOrDefault(enchantment, 0)

// Makes Kotlin smart-cast the stack to not null ItemStack
@OptIn(ExperimentalContracts::class)
fun ItemStack?.isEmpty(): Boolean {
    contract {
        returns(false) implies (this@isEmpty != null)
    }

    return this == null || item == null
}

@Suppress("KotlinConstantConditions")
fun ItemStack?.hasItemAgePassed(delay: Int) =
    this == null || System.currentTimeMillis() - (this as IMixinItemStack).itemDelay >= delay

val ItemStack.attackDamage: Double
    get() {
        val sharpness = getEnchantmentLevel(Enchantment.sharpness)
        val via19 = ViaMCP.isReady() &&
            ViaLoadingBase.getInstance().targetVersion.isNewerThanOrEqualTo(ProtocolVersion.v1_9)
        if (via19) {
            val modernBase = ViaModernItemModels.modernBaseAttackDamage(this)
            if (modernBase >= 0f) {
                val sharpnessBonus = if (sharpness > 0) 0.5 * sharpness + 0.5 else 0.0
                return modernBase + sharpnessBonus
            }
        }
        return (attributeModifiers["generic.attackDamage"].firstOrNull()?.amount ?: 1.0) +
            1.25 * sharpness
    }

fun ItemStack.isSplashPotion() = item is ItemPotion && ItemPotion.isSplash(metadata)

// 附魔金苹果（notch apple，damage=1）：比普通金苹果稀有得多，
// InventoryCleaner 的食物价值比较与 Gapple 的优先换位共用
val ItemStack.isEnchantedGapple
    get() = item is ItemAppleGold && itemDamage == 1

operator fun Container.get(range: IntRange): List<Slot> = range.map(::getSlot)

fun EntityPlayer.inventorySlot(slot: Int) = inventoryContainer.getSlot(slot)!!
fun EntityPlayer.hotBarSlot(slot: Int) = inventorySlot(slot + 36)