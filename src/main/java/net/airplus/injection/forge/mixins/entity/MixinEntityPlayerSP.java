/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.injection.forge.mixins.entity;

import net.airplus.event.*;
import net.airplus.features.module.modules.combat.KillAura;
import net.airplus.features.module.modules.misc.AntiHunger;
import net.airplus.features.module.modules.misc.Disabler;
import net.airplus.features.module.modules.misc.PortalMenu;
import net.airplus.features.module.modules.player.Derp;
import net.airplus.features.module.modules.movement.InventoryMove;
import net.airplus.features.module.modules.world.ChestStealer;
import net.airplus.features.module.modules.world.scaffolds.Scaffold;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.IInventory;
import net.minecraft.world.IInteractionObject;
import net.airplus.features.module.modules.movement.NoSlow;
import net.airplus.features.module.modules.movement.Sneak;
import net.airplus.features.module.modules.movement.Sprint;
import net.airplus.features.module.modules.render.FreeCam;
import net.airplus.features.module.modules.render.NoSwing;
import net.airplus.utils.extras.StuckUtils;
import net.airplus.utils.attack.CooldownHelper;
import net.airplus.utils.movement.MovementUtils;
import net.airplus.utils.rotation.Rotation;
import net.airplus.utils.rotation.RotationSettings;
import net.airplus.utils.rotation.RotationUtils;
import net.airplus.utils.extensions.MathExtensionsKt;
import net.airplus.utils.extensions.PlayerExtensionKt;
import net.airplus.via.ViaElytraState;
import net.airplus.via.ViaHooks;
import net.airplus.via.ViaModernSwimmingState;
import net.airplus.via.ViaOffhandState;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.PositionedSoundRecord;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.entity.Entity;
import net.minecraft.init.Blocks;
import net.minecraft.item.ItemSword;
import net.minecraft.network.play.client.C03PacketPlayer;
import net.minecraft.network.play.client.C0BPacketEntityAction;
import net.minecraft.potion.Potion;
import net.minecraft.util.*;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

import static net.minecraft.network.play.client.C03PacketPlayer.*;
import static net.minecraft.network.play.client.C0BPacketEntityAction.Action.*;

@Mixin(EntityPlayerSP.class)
@SideOnly(Side.CLIENT)
public abstract class MixinEntityPlayerSP extends MixinAbstractClientPlayer {

    @Shadow
    public boolean serverSprintState;
    @Shadow
    public int sprintingTicksLeft;
    @Shadow
    public float timeInPortal;
    @Shadow
    public float prevTimeInPortal;
    @Shadow
    public MovementInput movementInput;
    @Shadow
    public float horseJumpPower;
    @Shadow
    public int horseJumpPowerCounter;
    @Shadow
    @Final
    public NetHandlerPlayClient sendQueue;
    @Shadow
    protected int sprintToggleTimer;
    @Shadow
    protected Minecraft mc;
    @Shadow
    private boolean serverSneakState;
    @Shadow
    private double lastReportedPosX;
    @Shadow
    private int positionUpdateTicks;
    @Shadow
    private double lastReportedPosY;
    @Shadow
    private double lastReportedPosZ;
    @Shadow
    private float lastReportedYaw;
    @Shadow
    private float lastReportedPitch;

    /** ViaElytraState.input 需要的跳跃键 / 创造飞行状态（updatePlayerMoveState 之前的快照）。 */
    @Unique
    private boolean airplus$previousElytraJump;
    @Unique
    private boolean airplus$previousCreativeFlight;

    @Shadow
    public abstract void playSound(String name, float volume, float pitch);

    @Shadow
    public abstract void setSprinting(boolean sprinting);

    @Shadow
    protected abstract boolean pushOutOfBlocks(double x, double y, double z);

    @Shadow
    public abstract void sendPlayerAbilities();

    @Shadow
    protected abstract void sendHorseJump();

    @Shadow
    public abstract boolean isRidingHorse();

    @Shadow
    public abstract boolean isSneaking();

    @Shadow
    protected abstract boolean isCurrentViewEntity();

    /**
     * @author CCBlueX
     */
    @Inject(method = "onUpdateWalkingPlayer", at = @At("HEAD"), cancellable = true)
    private void onUpdateWalkingPlayer(CallbackInfo ci) {
        MotionEvent motionEvent = new MotionEvent(
                posX,
                getEntityBoundingBox().minY,
                posZ,
                onGround,
                EventState.PRE
        );

        EventManager.INSTANCE.call(motionEvent);

        final InventoryMove inventoryMove = InventoryMove.INSTANCE;
        final Sneak sneak = Sneak.INSTANCE;
        final Derp derp = Derp.INSTANCE;

        final boolean fakeSprint = inventoryMove.handleEvents() && inventoryMove.getAacAdditionPro()
                || AntiHunger.INSTANCE.handleEvents()
                || sneak.handleEvents() && (!PlayerExtensionKt.isMoving(mc.thePlayer) || !sneak.getStopMove()) && sneak.getMode().equals("MineSecure")
                || Disabler.INSTANCE.handleEvents() && Disabler.INSTANCE.getStartSprint();

        boolean sprinting = isSprinting() && !fakeSprint;

        if (sprinting != serverSprintState) {
            if (sprinting)
                sendQueue.addToSendQueue(new C0BPacketEntityAction((EntityPlayerSP) (Object) this, START_SPRINTING));
            else sendQueue.addToSendQueue(new C0BPacketEntityAction((EntityPlayerSP) (Object) this, STOP_SPRINTING));

            serverSprintState = sprinting;
        }

        boolean sneaking = isSneaking();

        if (sneaking != serverSneakState && (!sneak.handleEvents() || sneak.getMode().equals("Legit"))) {
            if (sneaking)
                sendQueue.addToSendQueue(new C0BPacketEntityAction((EntityPlayerSP) (Object) this, START_SNEAKING));
            else sendQueue.addToSendQueue(new C0BPacketEntityAction((EntityPlayerSP) (Object) this, STOP_SNEAKING));

            serverSneakState = sneaking;
        }

        final MovementUtils movementUtils = MovementUtils.INSTANCE;

        if (motionEvent.getOnGround()) {
            movementUtils.setGroundTicks(movementUtils.getGroundTicks() + 1);
            movementUtils.setAirTicks(0);
        } else {
            movementUtils.setGroundTicks(0);
            movementUtils.setAirTicks(movementUtils.getAirTicks() + 1);
        }

        if (isCurrentViewEntity()) {
            float yaw = rotationYaw;
            float pitch = rotationPitch;

            final Rotation currentRotation = RotationUtils.INSTANCE.getCurrentRotation();

            if (derp.handleEvents()) {
                Rotation rot = derp.getRotation();
                yaw = rot.getYaw();
                pitch = rot.getPitch();
            }

            if (currentRotation != null) {
                yaw = currentRotation.getYaw();
                pitch = currentRotation.getPitch();
            }

            double xDiff = motionEvent.getX() - lastReportedPosX;
            double yDiff = motionEvent.getY() - lastReportedPosY;
            double zDiff = motionEvent.getZ() - lastReportedPosZ;
            double yawDiff = yaw - this.lastReportedYaw;
            double pitchDiff = pitch - this.lastReportedPitch;
            // 本方是回调重写，原版方法体（也就是 via MixinEntityPlayerSPVia 的 @ModifyConstant 注入点）
            // 被 ci.cancel() 掉不会执行，阈值与提醒周期必须在这里自己取，否则高版本连接（>=1.21.2）
            // 仍是 1.8 的 9.0E-4 / 20 tick —— 跳跃最高点那种几毫米的位移不会发包，服务端预测对不上而被拉回。
            boolean moved = xDiff * xDiff + yDiff * yDiff + zDiff * zDiff > ViaHooks.nativePositionThreshold(9.0E-4)
                    || positionUpdateTicks >= ViaHooks.nativeReminderTicks(20);
            boolean rotated = !FreeCam.INSTANCE.shouldDisableRotations() && (yawDiff != 0 || pitchDiff != 0);

            // Scaffold OnTick 回正包：本 tick 拆成「瞄准旋转包 → C08 放置 → 真实视角包」，
            // 每 tick 仍最多放置一个方块。1.8.9 服务端收到放置包时用最新旋转校验面，
            // 因此瞄准包必须先于 C08；真实视角包由本 tick 的飞行包承担。
            final boolean sendRotationBack = currentRotation != null
                    && !FreeCam.INSTANCE.shouldDisableRotations()
                    && Scaffold.INSTANCE.shouldSendOnTickRotationBack();

            if (sendRotationBack) {
                sendQueue.addToSendQueue(new C05PacketPlayerLook(yaw, pitch, motionEvent.getOnGround()));
            }

            // Send deferred block placements (C08) right before the flying packet below. 1.9+ anticheats such as
            // Grim only validate a placement against the rotation of the tick it arrived in when the place packet
            // is received shortly before the flying packet, otherwise they fall back to the previous tick's
            // rotation. Sending both back to back keeps the placement and the rotation consistent.
            PlayerExtensionKt.flushDeferredPlacements();

            if (sendRotationBack) {
                // 转回真实视角：本 tick 飞行包以真实角度发送（带位置时为 C06），并同步 lastReported，
                // 避免下一 tick 因视角差再补发一个重复的旋转包。
                final EntityPlayerSP player = (EntityPlayerSP) (Object) this;

                yaw = player.rotationYaw;
                pitch = player.rotationPitch;
                rotated = true;
            }

            if (ridingEntity == null) {
                if (moved && rotated) {
                    sendQueue.addToSendQueue(new C06PacketPlayerPosLook(motionEvent.getX(), motionEvent.getY(), motionEvent.getZ(), yaw, pitch, motionEvent.getOnGround()));
                } else if (moved) {
                    sendQueue.addToSendQueue(new C04PacketPlayerPosition(motionEvent.getX(), motionEvent.getY(), motionEvent.getZ(), motionEvent.getOnGround()));
                } else if (rotated) {
                    sendQueue.addToSendQueue(new C05PacketPlayerLook(yaw, pitch, motionEvent.getOnGround()));
                } else {
                    sendQueue.addToSendQueue(new C03PacketPlayer(motionEvent.getOnGround()));
                }
            } else {
                sendQueue.addToSendQueue(new C06PacketPlayerPosLook(motionX, -999, motionZ, yaw, pitch, motionEvent.getOnGround()));
                moved = false;
            }

            ++positionUpdateTicks;

            if (moved) {
                lastReportedPosX = motionEvent.getX();
                lastReportedPosY = motionEvent.getY();
                lastReportedPosZ = motionEvent.getZ();
                positionUpdateTicks = 0;
            }

            if (!FreeCam.INSTANCE.shouldDisableRotations()) {
                RotationUtils.INSTANCE.setServerRotation(new Rotation(yaw, pitch));
            }

            if (rotated) {
                this.lastReportedYaw = yaw;
                this.lastReportedPitch = pitch;
            }
        }

        EventManager.INSTANCE.call(new MotionEvent(posX, getEntityBoundingBox().minY, posZ, onGround, EventState.POST));

        EventManager.INSTANCE.call(RotationUpdateEvent.INSTANCE);

        ci.cancel();
    }

    /**
     * ChestStealer SilentGUI：静默模式下箱子容器不创建任何 GuiScreen，
     * 仅挂载 ContainerChest 到 openContainer，玩家保持正常视角转动 / 移动 / 攻击。
     * handleOpenWindow 会在 displayGUIChest 之后继续把 windowId 写入新容器。
     */
    @Inject(method = "displayGUIChest", at = @At("HEAD"), cancellable = true)
    private void airplus$silentChestGui(IInventory chestInventory, CallbackInfo ci) {
        final ChestStealer chestStealer = ChestStealer.INSTANCE;

        if (!chestStealer.handleEvents() || !chestStealer.getSilentGUI())
            return;

        // Mirror the vanilla branch logic: GuiChest is used for "minecraft:chest"
        // and for any container type that is not explicitly routed to another GUI
        final String guiId = chestInventory instanceof IInteractionObject
                ? ((IInteractionObject) chestInventory).getGuiID() : "minecraft:container";

        final boolean wouldOpenGuiChest = "minecraft:chest".equals(guiId)
                || !("minecraft:hopper".equals(guiId)
                || "minecraft:furnace".equals(guiId)
                || "minecraft:brewing_stand".equals(guiId)
                || "minecraft:beacon".equals(guiId)
                || "minecraft:dispenser".equals(guiId)
                || "minecraft:dropper".equals(guiId));

        if (!wouldOpenGuiChest)
            return;

        final EntityPlayerSP player = (EntityPlayerSP) (Object) this;

        // Same container setup as GuiChest's constructor, just without opening a screen
        player.openContainer = new ContainerChest(player.inventory, chestInventory, player);
        ci.cancel();
    }

    @ModifyVariable(method = "sendChatMessage", at = @At("HEAD"), ordinal = 0, argsOnly = true)
    private String handleSendMessage(String content) {
        if (Disabler.INSTANCE.handleEvents() && Disabler.INSTANCE.getSpigotSpam()) {
            return Disabler.INSTANCE.getMessage() + " " + content;
        }
        return content;
    }

    @Inject(method = "swingItem", at = @At("HEAD"), cancellable = true)
    private void swingItem(CallbackInfo callbackInfo) {
        final NoSwing noSwing = NoSwing.INSTANCE;

        if (noSwing.handleEvents()) {
            // NoSwing：取消客户端挥手动画，但正常发送挥手包
            callbackInfo.cancel();

            noSwing.swingWithoutAnimation();
        } else {
            CooldownHelper.INSTANCE.resetLastAttackedTicks();
        }
    }

    @Inject(method = "pushOutOfBlocks", at = @At("HEAD"), cancellable = true)
    private void onPushOutOfBlocks(CallbackInfoReturnable<Boolean> callbackInfoReturnable) {
        BlockPushEvent event = new BlockPushEvent();
        if (noClip) {
            event.cancelEvent();
        }
        EventManager.INSTANCE.call(event);

        if (event.isCancelled()) {
            callbackInfoReturnable.setReturnValue(false);
        }
    }

    /**
     * @author CCBlueX
     */
    @Overwrite
    public void onLivingUpdate() {
        ViaHooks.recordSlowDown(0.2F, 0.2F);
        EventManager.INSTANCE.call(UpdateEvent.INSTANCE);

        if (sprintingTicksLeft > 0) {
            --sprintingTicksLeft;

            if (sprintingTicksLeft == 0) {
                setSprinting(false);
            }
        }

        if (sprintToggleTimer > 0) {
            --sprintToggleTimer;
        }

        prevTimeInPortal = timeInPortal;

        if (inPortal) {
            if (mc.currentScreen != null && !mc.currentScreen.doesGuiPauseGame() && !PortalMenu.INSTANCE.handleEvents()) {
                mc.displayGuiScreen(null);
            }

            if (timeInPortal == 0f) {
                mc.getSoundHandler().playSound(PositionedSoundRecord.create(new ResourceLocation("portal.trigger"), rand.nextFloat() * 0.4F + 0.8F));
            }

            timeInPortal += 0.0125F;

            if (timeInPortal >= 1f) {
                timeInPortal = 1f;
            }

            inPortal = false;
        } else if (isPotionActive(Potion.confusion) && getActivePotionEffect(Potion.confusion).getDuration() > 60) {
            timeInPortal += 0.006666667F;

            if (timeInPortal > 1f) {
                timeInPortal = 1f;
            }
        } else {
            if (timeInPortal > 0f) {
                timeInPortal -= 0.05F;
            }

            if (timeInPortal < 0f) {
                timeInPortal = 0f;
            }
        }

        if (timeUntilPortal > 0) {
            --timeUntilPortal;
        }

        boolean flag = movementInput.jump;
        boolean flag1 = movementInput.sneak;
        float f = 0.8F;
        boolean flag2 = movementInput.moveForward >= f;
        airplus$previousElytraJump = movementInput.jump;
        airplus$previousCreativeFlight = capabilities.isFlying;
        movementInput.updatePlayerMoveState();

        RotationUtils utils = RotationUtils.INSTANCE;

        final Rotation currentRotation = utils.getCurrentRotation();

        // A separate movement input for currentRotation
        MovementInput modifiedInput = new MovementInput();

        // Recreate inputs
        modifiedInput.moveForward = movementInput.moveForward;
        modifiedInput.moveStrafe = movementInput.moveStrafe;

        // Reverse the effects of sneak and apply them after the input variable calculates the input
        if (movementInput.sneak) {
            modifiedInput.moveStrafe /= 0.3f;
            modifiedInput.moveForward /= 0.3f;
        }

        // Calculate and apply the movement input based on rotation
        float moveForward = currentRotation != null ? Math.round(modifiedInput.moveForward * MathHelper.cos(MathExtensionsKt.toRadians(rotationYaw - currentRotation.getYaw())) + modifiedInput.moveStrafe * MathHelper.sin(MathExtensionsKt.toRadians(rotationYaw - currentRotation.getYaw()))) : modifiedInput.moveForward;
        float moveStrafe = currentRotation != null ? Math.round(modifiedInput.moveStrafe * MathHelper.cos(MathExtensionsKt.toRadians(rotationYaw - currentRotation.getYaw())) - modifiedInput.moveForward * MathHelper.sin(MathExtensionsKt.toRadians(rotationYaw - currentRotation.getYaw()))) : modifiedInput.moveStrafe;

        modifiedInput.moveForward = moveForward;
        modifiedInput.moveStrafe = moveStrafe;

        if (movementInput.sneak) {
            final SneakSlowDownEvent sneakSlowDownEvent = new SneakSlowDownEvent(movementInput.moveStrafe, movementInput.moveForward);
            EventManager.INSTANCE.call(sneakSlowDownEvent);
            movementInput.moveStrafe = sneakSlowDownEvent.getStrafe();
            movementInput.moveForward = sneakSlowDownEvent.getForward();
            // Add the sneak effect back
            modifiedInput.moveForward *= 0.3f;
            modifiedInput.moveStrafe *= 0.3f;
            // Call again the event but this time have the modifiedInput
            final SneakSlowDownEvent secondSneakSlowDownEvent = new SneakSlowDownEvent(modifiedInput.moveStrafe, modifiedInput.moveForward);
            EventManager.INSTANCE.call(secondSneakSlowDownEvent);
            modifiedInput.moveStrafe = secondSneakSlowDownEvent.getStrafe();
            modifiedInput.moveForward = secondSneakSlowDownEvent.getForward();
        }

        final NoSlow noSlow = NoSlow.INSTANCE;
        final KillAura killAura = KillAura.INSTANCE;

        boolean isUsingItem = (getHeldItem() != null || ViaOffhandState.using((EntityPlayerSP) (Object) this)) && (isUsingItem() || (getHeldItem() != null && getHeldItem().getItem() instanceof ItemSword && killAura.getBlockStatus()) || NoSlow.INSTANCE.isUNCPBlocking());

        if (isUsingItem && !isRiding()) {
            final SlowDownEvent slowDownEvent = new SlowDownEvent(0.2F, 0.2F);
            EventManager.INSTANCE.call(slowDownEvent);
            ViaHooks.recordSlowDown(slowDownEvent.getStrafe(), slowDownEvent.getForward());
            movementInput.moveStrafe *= slowDownEvent.getStrafe();
            movementInput.moveForward *= slowDownEvent.getForward();
            sprintToggleTimer = 0;
            modifiedInput.moveStrafe *= slowDownEvent.getStrafe();
            modifiedInput.moveForward *= slowDownEvent.getForward();
        }

        RotationSettings settings = utils.getActiveSettings();

        utils.setModifiedInput(settings != null && !settings.getStrict() && !utils.getForceStrict() ? modifiedInput : movementInput);

        pushOutOfBlocks(posX - width * 0.35, getEntityBoundingBox().minY + 0.5, posZ + width * 0.35);
        pushOutOfBlocks(posX - width * 0.35, getEntityBoundingBox().minY + 0.5, posZ - width * 0.35);
        pushOutOfBlocks(posX + width * 0.35, getEntityBoundingBox().minY + 0.5, posZ - width * 0.35);
        pushOutOfBlocks(posX + width * 0.35, getEntityBoundingBox().minY + 0.5, posZ + width * 0.35);

        final Sprint sprint = Sprint.INSTANCE;

        boolean flag3 = (float) getFoodStats().getFoodLevel() > 6F || capabilities.allowFlying;
        // 跨版本：使用物品是否会阻止起跑由 Via 决定（高版本的长矛等物品可以边用边跑）。
        final boolean usingPreventsSprint = ViaHooks.usingPreventsSprint((EntityPlayerSP) (Object) this);
        if (onGround && !flag1 && !flag2 && movementInput.moveForward >= f && !isSprinting() && flag3 && !usingPreventsSprint && !isPotionActive(Potion.blindness)) {
            if (sprintToggleTimer <= 0 && !mc.gameSettings.keyBindSprint.isKeyDown()) {
                sprintToggleTimer = 7;
            } else {
                setSprinting(true);
            }
        }

        if (!isSprinting() && movementInput.moveForward >= f && flag3 && (noSlow.handleEvents() || !usingPreventsSprint) && !isPotionActive(Potion.blindness) && mc.gameSettings.keyBindSprint.isKeyDown()) {
            setSprinting(true);
        }

        if (isSprinting() && (movementInput.moveForward < f || isCollidedHorizontally || !flag3)) {
            setSprinting(false);
        }

        EventManager.INSTANCE.call(PostSprintUpdateEvent.INSTANCE);

        sprint.correctSprintState(modifiedInput, isUsingItem);

        if (capabilities.allowFlying) {
            if (mc.playerController.isSpectatorMode()) {
                if (!capabilities.isFlying) {
                    capabilities.isFlying = true;
                    sendPlayerAbilities();
                }
            } else if (!flag && movementInput.jump) {
                if (flyToggleTimer == 0) {
                    flyToggleTimer = 7;
                } else {
                    capabilities.isFlying = !capabilities.isFlying;
                    sendPlayerAbilities();
                    flyToggleTimer = 0;
                }
            }
        }

        if (capabilities.isFlying && isCurrentViewEntity()) {
            if (movementInput.sneak) {
                motionY -= capabilities.getFlySpeed() * 3f;
            }

            if (movementInput.jump) {
                motionY += capabilities.getFlySpeed() * 3f;
            }
        }

        if (isRidingHorse()) {
            if (horseJumpPowerCounter < 0) {
                ++horseJumpPowerCounter;

                if (horseJumpPowerCounter == 0) {
                    horseJumpPower = 0f;
                }
            }

            if (flag && !movementInput.jump) {
                horseJumpPowerCounter = -10;
                sendHorseJump();
            } else if (!flag && movementInput.jump) {
                horseJumpPowerCounter = 0;
                horseJumpPower = 0f;
            } else if (flag) {
                ++horseJumpPowerCounter;

                if (horseJumpPowerCounter < 10) {
                    horseJumpPower = (float) horseJumpPowerCounter * 0.1F;
                } else {
                    horseJumpPower = 0.8F + 2f / (float) (horseJumpPowerCounter - 9) * 0.1F;
                }
            }
        } else {
            horseJumpPower = 0f;
        }

        // Via mixin 注入锚点：本方法被 @Overwrite，无法再向下面的 super 调用点注入。
        ViaHooks.localLivingUpdatePreTravel((EntityPlayerSP) (Object) this);
        // 1.20+ 服务端的空中加速度当 tick 读取疾跑状态；1.8 的 jumpMovementFactor 慢一 tick。
        ViaHooks.prepareLiveAirSprintFactor((EntityPlayerSP) (Object) this);

        super.onLivingUpdate();

        // LocalPlayer excludes the same jump edge which toggled creative flight, even off.
        if (airplus$previousCreativeFlight == capabilities.isFlying) {
            ViaElytraState.input((EntityPlayerSP) (Object) this, airplus$previousElytraJump);
        }

        // Via: modern swimming / water sprint adjustments (formerly injected at the super call).
        final EntityPlayerSP self = (EntityPlayerSP) (Object) this;
        if (ViaModernSwimmingState.swimming(self) && ViaModernSwimmingState.shouldStopSwimSprinting(self)) {
            setSprinting(false);
        }
        // A running sprint ends in shallow water (in water, eyes above it): LocalPlayer.shouldStopRunSprinting.
        if (ViaHooks.nativeModernTerrainPhysics(self) && isSprinting() && !ViaModernSwimmingState.swimming(self)
                && !ViaModernSwimmingState.allowSprintStart(self)) {
            setSprinting(false);
        }
        if (ViaHooks.nativeModernTerrainPhysics(self) && isInWater() && movementInput.sneak) {
            motionY += -0.03999999910593033D;
        }

        if (onGround && capabilities.isFlying && !mc.playerController.isSpectatorMode()) {
            capabilities.isFlying = false;
            sendPlayerAbilities();
        }
    }

    @Override
    public void moveEntity(double x, double y, double z) {
        MoveMathEvent moveMathEvent = new MoveMathEvent();
        EventManager.INSTANCE.call(moveMathEvent);

        if (moveMathEvent.isCancelled()) return;

        MoveEvent moveEvent = new MoveEvent(x, y, z);
        EventManager.INSTANCE.call(moveEvent);

        if (moveEvent.isCancelled()) return;

        StepEvent stepEvent = new StepEvent(stepHeight);
        EventManager.INSTANCE.call(stepEvent);

        final double moveY = moveEvent.getY();
        final double startY = getEntityBoundingBox().minY;
        final boolean startedOnGround = onGround;
        final float nativeStepHeight = stepHeight;
        stepHeight = stepEvent.getStepHeight();

        double moveX = moveEvent.getX();
        double moveZ = moveEvent.getZ();
        final Entity self = (Entity) (Object) this;

        if (moveEvent.isSafeWalk()) {
            // SafeWalk 仍在这里完成「原地收缩」：收缩到仍踩在支撑方块上的最大位移。收缩后原生贴边
            // 判定不会再动它（支撑已存在时原版的收缩循环会立即退出），因此不会重复收缩。
            double d6 = 0.05D;

            //noinspection ConstantConditions
            for (; moveX != 0.0D && worldObj.getCollidingBoundingBoxes(self, getEntityBoundingBox().offset(moveX, -1, 0)).isEmpty(); ) {
                if (moveX < d6 && moveX >= -d6) {
                    moveX = 0.0D;
                } else if (moveX > 0.0D) {
                    moveX -= d6;
                } else {
                    moveX += d6;
                }
            }

            //noinspection ConstantConditions
            for (; moveZ != 0.0D && worldObj.getCollidingBoundingBoxes(self, getEntityBoundingBox().offset(0, -1, moveZ)).isEmpty(); ) {
                if (moveZ < d6 && moveZ >= -d6) {
                    moveZ = 0.0D;
                } else if (moveZ > 0.0D) {
                    moveZ -= d6;
                } else {
                    moveZ += d6;
                }
            }

            //noinspection ConstantConditions
            for (; moveX != 0.0D && moveZ != 0.0D
                    && worldObj.getCollidingBoundingBoxes(self, getEntityBoundingBox().offset(moveX, -1, moveZ)).isEmpty(); ) {
                if (moveX < d6 && moveX >= -d6) {
                    moveX = 0.0D;
                } else if (moveX > 0.0D) {
                    moveX -= d6;
                } else {
                    moveX += d6;
                }
                if (moveZ < d6 && moveZ >= -d6) {
                    moveZ = 0.0D;
                } else if (moveZ > 0.0D) {
                    moveZ -= d6;
                } else {
                    moveZ += d6;
                }
            }
        }

        final double viaStartX = posX;
        final double viaStartZ = posZ;
        try {
            // 跨版本：碰撞解算必须交回原生 Entity.moveEntity。via 的现代碰撞/贴边/地形钩子
            // （via.MixinEntityCollisionVia / MixinEntityMovementVia / MixinEntityTerrainVia）全部注入在那里，
            // 本地玩家若在这里再复制一份就会整段绕过它们，落点与残速和服务端预测不一致
            // （高版本连接下落时被服务端拉回）。事件、SafeWalk 与 noClip 仍由本类与原生方法共同保证。
            super.moveEntity(moveX, moveY, moveZ);
            // 1.20+ 擦墙疾跑规则：按本 tick 解算后的实际水平位移记录轻微碰撞。
            ViaHooks.recordMinorHorizontalCollision((EntityPlayerSP) (Object) this, viaStartX, viaStartZ);
        } finally {
            stepHeight = nativeStepHeight;
        }

        if (startedOnGround && moveY <= 0.0D && getEntityBoundingBox().minY - startY > 1.0E-3D) {
            EventManager.INSTANCE.call(StepConfirmEvent.INSTANCE);
        }
    }

    @Inject(method = "onUpdate", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/entity/AbstractClientPlayer;onUpdate()V", shift = At.Shift.BEFORE, ordinal = 0), cancellable = true)
    private void preTickEvent(CallbackInfo ci) {
        if (StuckUtils.INSTANCE.getStuck()) {
            if (StuckUtils.INSTANCE.getMoveTicks() > 0) {
                StuckUtils.INSTANCE.setMoveTicks(StuckUtils.INSTANCE.getMoveTicks() - 1);
            } else {
                final PlayerTickEvent tickEvent = new PlayerTickEvent(EventState.PRE);
                EventManager.INSTANCE.call(tickEvent);
                final PlayerTickEvent postTickEvent = new PlayerTickEvent(EventState.POST);
                EventManager.INSTANCE.call(postTickEvent);
                if (this.worldObj.isBlockLoaded(new BlockPos(this.posX, 0.0D, this.posZ))) {
                    if (this.isRiding()) {
                        this.sendQueue.addToSendQueue(new C05PacketPlayerLook(this.rotationYaw, this.rotationPitch, this.onGround));
                    }
                }
                ci.cancel();
            }
            return;
        }

        final PlayerTickEvent tickEvent = new PlayerTickEvent(EventState.PRE);
        EventManager.INSTANCE.call(tickEvent);

        if (tickEvent.isCancelled()) {
            EventManager.INSTANCE.call(RotationUpdateEvent.INSTANCE);
            ci.cancel();
        }
    }

    @Inject(method = "onUpdate", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/entity/AbstractClientPlayer;onUpdate()V", shift = At.Shift.AFTER, ordinal = 0))
    private void postTickEvent(CallbackInfo ci) {
        final PlayerTickEvent tickEvent = new PlayerTickEvent(EventState.POST);
        EventManager.INSTANCE.call(tickEvent);
    }
}
