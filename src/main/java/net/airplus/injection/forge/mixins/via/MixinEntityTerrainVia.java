package net.airplus.injection.forge.mixins.via;

import net.airplus.via.ViaHooks;
import net.airplus.via.ViaModernTerrainPhysics;
import net.airplus.via.ViaModernCollisionPhysics;
import net.airplus.via.ViaModernWorldCollision;
import net.airplus.via.ViaModernWorldProtocol;
import net.airplus.via.ViaTerrainSupport;
import net.airplus.via.ViaTerrainSupportAccess;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Leaves native movement bookkeeping intact, adapting only the local translated terrain response. */
@Mixin(Entity.class)
public abstract class MixinEntityTerrainVia {
    @Unique private boolean airplus$modernTerrainMove;
    @Unique private double airplus$preCollisionVelocityY;
    @Unique private double airplus$resolvedTerrainY;

    @Inject(method = "moveEntity", at = @At("HEAD"), require = 1)
    private void airplus$beginTerrainMove(double x, double y, double z, CallbackInfo callback) {
        Entity entity = (Entity) (Object) this;
        airplus$modernTerrainMove = entity instanceof EntityLivingBase
                && ViaHooks.nativeModernTerrainPhysics((EntityLivingBase) entity) && !entity.noClip;
        if (airplus$modernTerrainMove) airplus$preCollisionVelocityY = entity.motionY;
        else {
            ViaTerrainSupportAccess.State support = ViaTerrainSupportAccess.of(entity);
            if (support != null) {
                support.initialized = false;
                support.hasSupport = false;
                support.onGroundNoBlocks = false;
                support.minorHorizontalCollision = false;
                support.world = null;
            }
        }
    }

    @Inject(method = "moveEntity", at = @At(value = "FIELD", target = "Lnet/minecraft/entity/Entity;onGround:Z",
            opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER), require = 1, expect = 1, allow = 1)
    private void airplus$trackSupportingBlock(double x, double y, double z, CallbackInfo callback) {
        if (!airplus$modernTerrainMove) return;
        airplus$resolvedTerrainY = y;
        ViaTerrainSupport.update((Entity) (Object) this, x, z);
        EntityLivingBase player = (EntityLivingBase) (Object) this;
        ViaTerrainSupportAccess.State support = ViaTerrainSupportAccess.of(player);
        if (support != null) support.minorHorizontalCollision = player.isCollidedHorizontally
                && ViaModernCollisionPhysics.minorHorizontalCollision(player.rotationYaw,
                        player.moveStrafing, player.moveForward, x, z);
    }

    @Redirect(method = "moveEntity", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/block/Block;onLanded(Lnet/minecraft/world/World;Lnet/minecraft/entity/Entity;)V"), require = 1)
    private void airplus$modernLanding(Block nativeBlock, World world, Entity entity) {
        if (!airplus$modernTerrainMove) {
            nativeBlock.onLanded(world, entity);
            return;
        }
        net.minecraft.util.BlockPos sourcePos=ViaTerrainSupport.onPos(entity,0.2F);
        if(ViaModernWorldCollision.active(world)){
            int source=ViaModernWorldProtocol.state(sourcePos);
            if(ViaModernWorldCollision.stateName(source)!=null){
                entity.motionY=ViaModernWorldCollision.landingVelocity(source,airplus$preCollisionVelocityY,airplus$resolvedTerrainY,entity.onGround,entity.isSneaking());
                return;
            }
        }
        Block actualBlock = world.getBlockState(sourcePos).getBlock();
        if (actualBlock == Blocks.slime_block) {
            // Ceiling hits have no block restitution; the old slime handler leaves upward Y intact.
            entity.motionY = entity.onGround && !entity.isSneaking()
                    ? ViaModernTerrainPhysics.slimeBounce(airplus$preCollisionVelocityY, airplus$resolvedTerrainY) : 0.0D;
        } else {
            actualBlock.onLanded(world, entity);
        }
    }

    @Inject(method = "moveEntity", at = @At("RETURN"), require = 1)
    private void airplus$modernTerrainSpeedFactor(double x, double y, double z, CallbackInfo callback) {
        if (!airplus$modernTerrainMove) return;
        Entity entity = (Entity) (Object) this;
        float factor = ViaTerrainSupport.speedFactor(entity);
        entity.motionX *= (double) factor;
        entity.motionZ *= (double) factor;
    }
}
