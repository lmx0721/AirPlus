/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.injection.forge.mixins.item;

import net.airplus.features.module.modules.combat.KillAura;
import net.airplus.features.module.modules.movement.NoSlow;
import net.airplus.injection.implementations.IMixinItemStack;
import net.airplus.utils.client.ClassUtils;
import net.airplus.via.ViaModernItemModels;
import net.airplus.viaversion.vialoadingbase.ViaLoadingBase;
import net.airplus.viaversion.viamcp.ViaMCP;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.EnumAction;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ItemSword;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.StatCollector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.List;
import java.util.Locale;

import static net.airplus.utils.client.MinecraftInstance.mc;

@Mixin(ItemStack.class)
public class MixinMixinItemStack implements IMixinItemStack {

    @Shadow private Item item;
    private long itemDelay;

    @Inject(method = "<init>(Lnet/minecraft/item/Item;IILnet/minecraft/nbt/NBTTagCompound;)V", at = @At("RETURN"))
    private void init(final CallbackInfo callbackInfo) {
        itemDelay = System.currentTimeMillis();
    }

    @Override
    public long getItemDelay() {
        return itemDelay;
    }

    @Inject(method = "getTooltip", at = @At("RETURN"))
    private void airplus$fixModernTooltip(EntityPlayer playerIn, boolean advanced, CallbackInfoReturnable<List<String>> cir) {
        if (!ViaMCP.isReady() || !ViaLoadingBase.getInstance().getTargetVersion().isNewerThanOrEqualTo(ProtocolVersion.v1_9))
            return;
        ItemStack self = (ItemStack) (Object) this;
        float modernDamage = ViaModernItemModels.modernAttackDamage(self);
        if (modernDamage < 0F) return;

        List<String> lines = cir.getReturnValue();
        if (lines == null) return;
        String attrName = StatCollector.translateToLocal("attribute.name.generic.attackDamage");
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line == null || !line.contains(attrName)) continue;
            String value = new DecimalFormat("#.##", new DecimalFormatSymbols(Locale.ROOT)).format(modernDamage);
            lines.set(i, EnumChatFormatting.BLUE + StatCollector.translateToLocalFormatted("attribute.modifier.plus.0", value, attrName));
            break;
        }
    }

    @Inject(method = "getItemUseAction", at = @At("RETURN"), cancellable = true)
    private void getItemUseAction(CallbackInfoReturnable<EnumAction> cir) {
        final KillAura killAura = KillAura.INSTANCE;
        final NoSlow noSlow = NoSlow.INSTANCE;

        if ((Object) this == mc.getItemRenderer().itemToRender) {
            boolean isForceBlocking = (item instanceof ItemSword && !killAura.getAutoBlock().equals("Off") &&
                    (killAura.getRenderBlocking() || killAura.getTarget() != null && (killAura.getBlinkAutoBlock() || killAura.getForceBlockRender()))
                    || noSlow.isUNCPBlocking()) && ClassUtils.INSTANCE.hasClass("com.orangemarshall.animations.BlockhitAnimation");

            if (isForceBlocking) {
                cir.setReturnValue(EnumAction.BLOCK);
            }
        }
    }
}