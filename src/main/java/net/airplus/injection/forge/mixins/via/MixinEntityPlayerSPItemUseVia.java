package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaCosmeticSwordController;
import net.airplus.via.ViaHooks;
import net.airplus.via.ViaModernItemUsePhysics;
import net.airplus.via.ViaModernSwimmingState;
import net.airplus.via.ViaOffhandState;
import net.airplus.via.ViaOffhandBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Real modern item use retains its modern movement cut after native input listeners: the priority
 * puts these hooks after the client's own at the same points. Whether using an item stops a
 * sprint is decided in MixinEntityPlayerSP, which already redirects those checks (ViaHooks.usingPreventsSprint).
 */
@Mixin(value = EntityPlayerSP.class, priority = 1500)
public abstract class MixinEntityPlayerSPItemUseVia {
    @Shadow protected int sprintToggleTimer;
    @Unique private ItemStack airplus$realUseStack;
    @Unique private Object airplus$realUseSession;
    @Unique private boolean airplus$realUseOffhand;
    @Unique private float airplus$realUseStrafe;
    @Unique private float airplus$realUseForward;
    @Unique private int airplus$realUseSprintToggle;

    @Inject(method = "onLivingUpdate", at = @At("HEAD"), require = 1, expect = 1, allow = 1)
    private void airplus$resetRealUse(CallbackInfo callback) {
        airplus$realUseStack = null;
        airplus$realUseSession = null;
        airplus$realUseOffhand = false;
    }

    @Inject(method = "onLivingUpdate", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/entity/EntityPlayerSP;isUsingItem()Z", ordinal = 0),
            require = 1, expect = 1, allow = 1)
    private void airplus$captureRealUse(CallbackInfo callback) {
        EntityPlayerSP player = (EntityPlayerSP) (Object) this;
        Object session = ViaHooks.nativeInteractionSessionIdentity(player);
        airplus$realUseOffhand = session == null && ViaOffhandState.using(player);
        if (airplus$realUseOffhand) session = ViaOffhandBridge.sessionIdentity();
        if (session == null || player.isRiding()) return;
        // Capture before the conditional legacy .2 cut, including a currently idle hand.
        // Input listeners can start/release use or replace the stack before travel.
        airplus$realUseStack = player.isUsingItem() && !airplus$cosmeticUse(player) ? player.getItemInUse() : null;
        airplus$realUseSession = session;
        airplus$realUseStrafe = player.movementInput.moveStrafe;
        airplus$realUseForward = player.movementInput.moveForward;
        airplus$realUseSprintToggle = sprintToggleTimer;
    }

    @Inject(method = "onLivingUpdate", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/entity/EntityPlayerSP;getFoodStats()Lnet/minecraft/util/FoodStats;"),
            require = 1, expect = 1, allow = 1)
    private void airplus$realUseBeforeSprint(CallbackInfo callback) {
        EntityPlayerSP player = (EntityPlayerSP) (Object) this;
        if (airplus$realUseSession == null || !player.isUsingItem() || airplus$cosmeticUse(player)
                || (airplus$realUseOffhand ? ViaOffhandBridge.sessionIdentity()
                    : ViaHooks.nativeInteractionSessionIdentity(player)) != airplus$realUseSession) return;
        // Sprint eligibility reads scaled input, so correct the carrier's .2 cut here too,
        // before native forward-threshold checks can stop an otherwise valid spear sprint.
        ItemStack current = player.getItemInUse();
        // A sprint that is already running goes on while an item is used (26.3 only keeps one
        // from starting), so the check that follows reads the input unscaled then; the movement
        // itself is scaled before travel, below.
        float modern = player.isSprinting() ? 1.0F : ViaModernItemUsePhysics.speedMultiplier(current);
        player.movementInput.moveStrafe = airplus$realUseStrafe * airplus$slowFactor(ViaHooks.slowDownStrafe(), modern);
        player.movementInput.moveForward = airplus$realUseForward * airplus$slowFactor(ViaHooks.slowDownForward(), modern);
        if (ViaModernItemUsePhysics.canSprint(current)) sprintToggleTimer = airplus$realUseSprintToggle;
    }

    @Inject(method = "onLivingUpdate", at = @At(value = "INVOKE",
            target = "Lnet/airplus/via/ViaHooks;localLivingUpdatePreTravel(Lnet/minecraft/client/entity/EntityPlayerSP;)V", remap = false),
            require = 1, expect = 1, allow = 1)
    private void airplus$realUseBeforeTravel(CallbackInfo callback) {
        EntityPlayerSP player = (EntityPlayerSP) (Object) this;
        if (airplus$realUseSession == null
                || (airplus$realUseOffhand ? ViaOffhandBridge.sessionIdentity()
                    : ViaHooks.nativeInteractionSessionIdentity(player)) != airplus$realUseSession
                || player.isRiding() || airplus$cosmeticUse(player)) return;
        if (!player.isUsingItem()) {
            if (airplus$realUseStack != null) {
                // Release/completion can run after native's earlier .2 multiplication.
                // Modern modifyInput checks current use, for consumables and weapons alike.
                player.movementInput.moveStrafe = airplus$realUseStrafe;
                player.movementInput.moveForward = airplus$realUseForward;
            }
            return;
        }
        ItemStack current = player.getItemInUse();
        float modern = ViaModernItemUsePhysics.speedMultiplier(current);
        player.movementInput.moveStrafe = airplus$realUseStrafe * airplus$slowFactor(ViaHooks.slowDownStrafe(), modern);
        player.movementInput.moveForward = airplus$realUseForward * airplus$slowFactor(ViaHooks.slowDownForward(), modern);
        // Using an item keeps a sprint from starting (ViaHooks.usingPreventsSprint); it does not end one.
    }

    /**
     * SlowDownEvent 处理器的结果（NoSlow 等）以 0.2 为起点设置绝对倍率；被模块改写时以模块为准，
     * 否则使用现代版本按物品决定的默认减速倍率。
     */
    @Unique
    private static float airplus$slowFactor(float eventFactor, float modernFactor) {
        return Math.abs(eventFactor - 0.2F) > 1.0E-4F ? eventFactor : modernFactor;
    }

    @Unique
    private static boolean airplus$cosmeticUse(EntityPlayerSP player) {
        return ViaCosmeticSwordController.isCosmeticSwordUse(player);
    }
}
