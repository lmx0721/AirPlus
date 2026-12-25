package net.airplus.utils.ssng

import net.airplus.event.GameTickEvent
import net.airplus.event.Listenable
import net.airplus.event.MoveEvent
import net.airplus.event.PacketEvent
import net.airplus.event.PlayerTickEvent
import net.airplus.event.TickEndEvent
import net.airplus.event.WorldEvent
import net.airplus.event.EventState
import net.airplus.event.EventManager
import net.airplus.event.handler
import net.airplus.utils.client.MinecraftInstance
import net.airplus.utils.extensions.eyes
import net.airplus.utils.extensions.isMoving
import net.airplus.utils.extensions.rotation
import net.airplus.utils.movement.MovementUtils
import net.airplus.utils.rotation.Rotation
import net.airplus.utils.rotation.RotationUtils
import net.minecraft.block.*
import net.minecraft.block.state.IBlockState
import net.minecraft.init.Blocks
import net.minecraft.client.entity.EntityPlayerSP
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.item.Item
import net.minecraft.item.ItemBlock
import net.minecraft.item.ItemStack
import net.minecraft.network.play.server.S12PacketEntityVelocity
import net.minecraft.potion.Potion
import net.minecraft.util.AxisAlignedBB
import net.minecraft.util.BlockPos
import net.minecraft.util.EnumFacing
import net.minecraft.util.MathHelper
import net.minecraft.util.Vec3
import net.minecraft.world.World
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

data class SSNGBlockData(val pos: BlockPos, val facing: EnumFacing)

data class SSNGFacedBlock(val blockPos: BlockPos, val side: EnumFacing, val hitVec: Vec3)

object SSNGItemUtils {
    val invalidBlocks: Set<Block> = setOf(
        Blocks.enchanting_table,
        Blocks.standing_sign,
        Blocks.wall_sign,
        Blocks.chest,
        Blocks.ender_chest,
        Blocks.trapped_chest,
        Blocks.anvil,
        Blocks.sand,
        Blocks.web,
        Blocks.torch,
        Blocks.crafting_table,
        Blocks.furnace,
        Blocks.cauldron,
        Blocks.dispenser,
        Blocks.stone_pressure_plate,
        Blocks.noteblock,
        Blocks.dropper,
        Blocks.tnt,
        Blocks.redstone_torch,
        Blocks.daylight_detector
    )

    fun isFullBlock(stack: ItemStack?): Boolean =
        stack != null && stack.stackSize > 0 && stack.item is ItemBlock

    fun isGoodForBridging(item: Item?): Boolean {
        val block = (item as? ItemBlock)?.block ?: return false

        if (block is BlockFalling || block == Blocks.air || block is BlockLiquid
            || block is BlockTorch || block is BlockCarpet || block is BlockDoor
            || block is BlockTrapDoor || block is BlockFence || block is BlockWall
            || block is BlockPane || block is BlockSlab || block is BlockStairs
            || block is BlockBush || block is BlockCrops || block is BlockStem
            || block is BlockNetherWart || block is BlockReed || block is BlockTNT
            || block is BlockCactus
        ) return false

        return block.isFullBlock || block is BlockGlass || block is BlockStainedGlass
    }

    fun isValid(item: Item?): Boolean {
        val block = (item as? ItemBlock)?.block ?: return false
        return block !in invalidBlocks && isGoodForBridging(item)
    }

    fun offHandStack(player: EntityPlayer?): ItemStack? {
        if (player == null) return null
        return try {
            net.airplus.via.ViaOffhandState.get(player)
        } catch (_: Throwable) {
            null
        }
    }

    fun mainHandStack(player: EntityPlayer?): ItemStack? = player?.heldItem

    fun getStack(player: EntityPlayer?, slot: Int): ItemStack? =
        player?.inventory?.getStackInSlot(slot)
}

object SSNGRotationHelper {
    fun normalizeYaw(yaw: Double): Double {
        return ((yaw + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
    }

    fun yawDiffDirectly(yaw: Float, yaw2: Float): Double = normalizeYaw((yaw - yaw2).toDouble())

    fun normalizeYawDiff(yaw: Float, yaw2: Float): Double = abs(yawDiffDirectly(yaw, yaw2))

    fun smooth(diff: Float, value: Float): Float {
        if (abs(diff) < value) return diff
        if (diff > 0f) return value
        if (diff < 0f) return -value
        return 0f
    }

    fun getServerRotation(): Rotation = RotationUtils.serverRotation

    fun calculate(eye: Vec3, point: Vec3): Rotation {
        val diffX = point.xCoord - eye.xCoord
        val diffY = point.yCoord - eye.yCoord
        val diffZ = point.zCoord - eye.zCoord
        return Rotation(
            MathHelper.wrapAngleTo180_float(Math.toDegrees(atan2(diffZ, diffX)).toFloat() - 90f),
            MathHelper.wrapAngleTo180_float((-Math.toDegrees(atan2(diffY, sqrt(diffX * diffX + diffZ * diffZ)))).toFloat())
        )
    }

    fun fixedSensitivity(rot: Rotation): Rotation {
        val sensitivity = mcSettings().mouseSensitivity
        val f = sensitivity * 0.6f + 0.2f
        val gcd = f * f * f * 1.2f
        rot.yaw -= rot.yaw % gcd
        rot.pitch -= rot.pitch % gcd
        return rot
    }

    private fun mcSettings() = net.minecraft.client.Minecraft.getMinecraft().gameSettings

    fun getClosestToBlockFace(pos: BlockPos, face: EnumFacing, lastYaw: Float, lastPitch: Float): Rotation {
        val player = net.minecraft.client.Minecraft.getMinecraft().thePlayer
            ?: return Rotation(lastYaw, 80.5f)
        val currentRot = Rotation(lastYaw, lastPitch)
        if (SSNGClientRayTrace.didHitBlockFace(currentRot, pos, face, true)) {
            return currentRot
        }

        val world = player.worldObj
        val state = world.getBlockState(pos)
        val box = outlineBox(world, pos, state)
        val eyePos = player.eyes

        var bestRot: Rotation? = null
        var closeRot: Rotation? = null
        var minDiff = Double.MAX_VALUE

        val optimalPoints = getOptimalPointOnFace(box, face, eyePos, lastYaw)
        var optimalPoint: Vec3? = null
        val hitPoints = ArrayList<Vec3>()
        var minYawDiff = Double.MAX_VALUE

        for (point in optimalPoints) {
            val rot = calculate(eyePos, point)
            if (abs(rot.pitch) > 89.9f) {
                rot.yaw = lastYaw
            }
            val diff = normalizeYawDiff(rot.yaw, lastYaw)
            if (SSNGClientRayTrace.didHitBlockFace(rot, pos, face, true) && diff < minYawDiff) {
                minYawDiff = diff
                bestRot = rot
                optimalPoint = point
            }
        }

        if (optimalPoint != null) {
            hitPoints.add(optimalPoint)
        }

        val projectedPoint = getProjectedPointOnFace(box, face, eyePos, lastYaw, randomDouble(0.05, 0.1))
        closeRot = calculate(eyePos, projectedPoint)
        if (SSNGClientRayTrace.didHitBlockFace(closeRot, pos, face, true)) {
            hitPoints.add(projectedPoint)
        }

        if (hitPoints.isNotEmpty()) {
            for (hitPoint in hitPoints) {
                val rot = calculate(eyePos, hitPoint)
                if (abs(rot.pitch) > 89.9f) {
                    rot.yaw = lastYaw
                }
                val yawDiff = normalizeYawDiff(rot.yaw, lastYaw)
                if (yawDiff < minDiff) {
                    minDiff = yawDiff
                    bestRot = rot
                }
            }
        }

        return bestRot ?: closeRot ?: currentRot
    }

    private fun outlineBox(world: World, pos: BlockPos, state: IBlockState): AxisAlignedBB {
        return try {
            val block = state.block
            block.setBlockBoundsBasedOnState(world, pos)
            block.getSelectedBoundingBox(world, pos) ?: fullCube(pos)
        } catch (_: Throwable) {
            fullCube(pos)
        }
    }

    private fun getOptimalPointOnFace(box: AxisAlignedBB, face: EnumFacing, eyePos: Vec3, lastYaw: Float): List<Vec3> {
        val points = ArrayList<Vec3>()
        val edgeInset = randomFloat(0.1f, 0.15f)
        if (face.axis == EnumFacing.Axis.Y) {
            val planeY = if (face == EnumFacing.UP) box.maxY else box.minY
            val clampedX = clamp(eyePos.xCoord, box.minX + edgeInset, box.maxX - edgeInset)
            val clampedZ = clamp(eyePos.zCoord, box.minZ + edgeInset, box.maxZ - edgeInset)
            points.add(Vec3(clampedX, planeY, clampedZ))
            val centerX = (box.minX + box.maxX) * 0.5
            val centerZ = (box.minZ + box.maxZ) * 0.5
            points.add(Vec3(centerX, planeY, centerZ))
        } else {
            val centerX = if (face.axis == EnumFacing.Axis.X) (if (face == EnumFacing.EAST) box.maxX else box.minX) else (box.minX + box.maxX) * 0.5
            val centerY = (box.minY + box.maxY) * 0.5
            val centerZ = if (face.axis == EnumFacing.Axis.Z) (if (face == EnumFacing.SOUTH) box.maxZ else box.minZ) else (box.minZ + box.maxZ) * 0.5
            points.add(Vec3(centerX, centerY, centerZ))

            val yawRad = Math.toRadians(lastYaw.toDouble())
            val dirX = -sin(yawRad)
            val dirZ = cos(yawRad)
            var bestX = centerX
            var bestZ = centerZ

            if (face.axis == EnumFacing.Axis.Z) {
                val planeZ = if (face == EnumFacing.SOUTH) box.maxZ else box.minZ
                if (abs(dirZ) > 1.0E-4) {
                    val t = (planeZ - eyePos.zCoord) / dirZ
                    if (t > 0) {
                        val intersectX = eyePos.xCoord + t * dirX
                        bestX = clamp(intersectX, box.minX + edgeInset, box.maxX - edgeInset)
                        bestZ = planeZ
                    }
                }
            } else if (face.axis == EnumFacing.Axis.X) {
                val planeX = if (face == EnumFacing.EAST) box.maxX else box.minX
                if (abs(dirX) > 1.0E-4) {
                    val t = (planeX - eyePos.xCoord) / dirX
                    if (t > 0) {
                        val intersectZ = eyePos.zCoord + t * dirZ
                        bestZ = clamp(intersectZ, box.minZ + edgeInset, box.maxZ - edgeInset)
                        bestX = planeX
                    }
                }
            }

            var y = box.minY + 0.1
            while (y < box.maxY) {
                points.add(Vec3(bestX, y, bestZ))
                y += 0.4
            }
            points.add(Vec3(bestX, box.maxY - 0.1, bestZ))
            points.add(Vec3(bestX, box.minY + 0.1, bestZ))
        }
        return points
    }

    private fun getProjectedPointOnFace(box: AxisAlignedBB, face: EnumFacing, eye: Vec3, lastYaw: Float, epsilon: Double): Vec3 {
        val cx = if (face.axis == EnumFacing.Axis.X) (if (face == EnumFacing.EAST) box.maxX else box.minX) else (box.minX + box.maxX) * 0.5
        val cy = if (face.axis == EnumFacing.Axis.Y) (if (face == EnumFacing.UP) box.maxY else box.minY) else (box.minY + box.maxY) * 0.5
        val cz = if (face.axis == EnumFacing.Axis.Z) (if (face == EnumFacing.SOUTH) box.maxZ else box.minZ) else (box.minZ + box.maxZ) * 0.5
        val center = Vec3(cx, cy, cz)

        val u: Vec3
        val v: Vec3
        when (face.axis) {
            EnumFacing.Axis.X -> {
                u = Vec3(0.0, 1.0, 0.0)
                v = Vec3(0.0, 0.0, 1.0)
            }
            EnumFacing.Axis.Y -> {
                u = Vec3(1.0, 0.0, 0.0)
                v = Vec3(0.0, 0.0, 1.0)
            }
            else -> {
                u = Vec3(1.0, 0.0, 0.0)
                v = Vec3(0.0, 1.0, 0.0)
            }
        }

        val halfU = (if (u.xCoord != 0.0) box.maxX - box.minX else if (u.yCoord != 0.0) box.maxY - box.minY else box.maxZ - box.minZ) * 0.5
        val halfV = (if (v.xCoord != 0.0) box.maxX - box.minX else if (v.yCoord != 0.0) box.maxY - box.minY else box.maxZ - box.minZ) * 0.5
        val rad = Math.toRadians(lastYaw + 90.0)
        val dir = Vec3(cos(rad), 0.0, sin(rad))
        val normal = Vec3(face.frontOffsetX.toDouble(), face.frontOffsetY.toDouble(), face.frontOffsetZ.toDouble())
        val denom = normal.dotProduct(dir)
        if (abs(denom) > 1.0E-6) {
            val t = normal.dotProduct(center.subtract(eye)) / denom
            if (t > 0.0) {
                val hit = eye.addVector(dir.xCoord * t, dir.yCoord * t, dir.zCoord * t)
                val du = hit.subtract(center).dotProduct(u)
                val dv = hit.subtract(center).dotProduct(v)
                if (abs(du) <= halfU && abs(dv) <= halfV) {
                    return adjustInsideFace(center, u, v, du, dv, halfU, halfV, epsilon)
                }
            }
        }
        return projectToFaceBoundary(eye, dir, center, u, v, halfU, halfV, epsilon)
    }

    private fun projectToFaceBoundary(eye: Vec3, dir: Vec3, center: Vec3, u: Vec3, v: Vec3, halfU: Double, halfV: Double, epsilon: Double): Vec3 {
        val proj = eye.addVector(dir.xCoord * 100.0, dir.yCoord * 100.0, dir.zCoord * 100.0)
        var du = proj.subtract(center).dotProduct(u)
        var dv = proj.subtract(center).dotProduct(v)
        du = maxOf(-halfU, minOf(halfU, du))
        dv = maxOf(-halfV, minOf(halfV, dv))
        return adjustInsideFace(center, u, v, du, dv, halfU, halfV, epsilon)
    }

    private fun adjustInsideFace(center: Vec3, u: Vec3, v: Vec3, duIn: Double, dvIn: Double, halfU: Double, halfV: Double, epsilon: Double): Vec3 {
        var du = duIn
        var dv = dvIn
        if (abs(du) >= halfU - 1.0E-4) {
            du = Math.copySign(halfU - epsilon, du)
        }
        if (abs(dv) >= halfV - 1.0E-4) {
            dv = Math.copySign(halfV - epsilon, dv)
        }
        return center.add(u.multiplyVec(du)).add(v.multiplyVec(dv))
    }

    private fun clamp(v: Double, min: Double, max: Double): Double = maxOf(min, minOf(max, v))

    fun randomFloat(min: Float, max: Float): Float =
        min + (max - min) * java.util.concurrent.ThreadLocalRandom.current().nextFloat()

    fun randomDouble(min: Double, max: Double): Double =
        min + (max - min) * java.util.concurrent.ThreadLocalRandom.current().nextDouble()

    fun fullCube(pos: BlockPos): AxisAlignedBB =
        AxisAlignedBB(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble(), pos.x + 1.0, pos.y + 1.0, pos.z + 1.0)
}

private fun Vec3.multiplyVec(mult: Double): Vec3 = Vec3(xCoord * mult, yCoord * mult, zCoord * mult)

object SSNGClientRayTrace : MinecraftInstance {
    private const val EPS = 1.0E-7

    var eyePos: Vec3? = null

    fun updateEyePos() {
        eyePos = mc.thePlayer?.getPositionEyes(1f)
    }

    private fun currentEye(): Vec3? = mc.thePlayer?.getPositionEyes(1f)

    fun isIgnoredBlock(state: IBlockState?): Boolean {
        val block = state?.block ?: return true
        return block is BlockBush || block is BlockSnow || block == Blocks.air || block is BlockLiquid
                || block is BlockCrops || block is BlockStem || block is BlockNetherWart
    }

    fun getFacedBlock(yaw: Float, pitch: Float): SSNGFacedBlock? {
        val player = mc.thePlayer ?: return null
        val start = player.getPositionEyes(1f)
        val reach = mc.playerController?.blockReachDistance?.toDouble() ?: 4.5
        val dir = RotationUtils.getVectorForRotation(yaw, pitch)
        return trace(start, dir, reach)
    }

    fun getFacedBlock(yaw: Float, pitch: Float, ignorePredicate: (IBlockState) -> Boolean): SSNGFacedBlock? {
        val player = mc.thePlayer ?: return null
        val start = player.getPositionEyes(1f)
        val reach = mc.playerController?.blockReachDistance?.toDouble() ?: 4.5
        val dir = RotationUtils.getVectorForRotation(yaw, pitch)
        return trace(start, dir, reach, ignorePredicate)
    }

    fun raycastBlocks(start: Vec3, end: Vec3): SSNGFacedBlock? {
        val diff = end.subtract(start)
        val dist = sqrt(diff.xCoord * diff.xCoord + diff.yCoord * diff.yCoord + diff.zCoord * diff.zCoord)
        if (dist < 1.0E-7) return null
        val dir = Vec3(diff.xCoord / dist, diff.yCoord / dist, diff.zCoord / dist)
        return trace(start, dir, dist)
    }

    private fun trace(
        originIn: Vec3, directionIn: Vec3, reachDistance: Double,
        ignorePredicate: (IBlockState) -> Boolean = { isIgnoredBlock(it) }
    ): SSNGFacedBlock? {
        val world = mc.theWorld ?: return null
        var origin = originIn
        var direction = directionIn
        if (direction.xCoord == 0.0) direction = Vec3(1.0E-7, direction.yCoord, direction.zCoord)
        if (direction.yCoord == 0.0) direction = Vec3(direction.xCoord, 1.0E-7, direction.zCoord)
        if (direction.zCoord == 0.0) direction = Vec3(direction.xCoord, direction.yCoord, 1.0E-7)

        val endPos = origin.addVector(direction.xCoord * reachDistance, direction.yCoord * reachDistance, direction.zCoord * reachDistance)

        var currentPos = BlockPos(floor(origin.xCoord).toInt(), floor(origin.yCoord).toInt(), floor(origin.zCoord).toInt())
        val stepX = sign(direction.xCoord).toInt()
        val stepY = sign(direction.yCoord).toInt()
        val stepZ = sign(direction.zCoord).toInt()
        val nextBoundaryX = if (stepX > 0) currentPos.x + 1 else currentPos.x
        val nextBoundaryY = if (stepY > 0) currentPos.y + 1 else currentPos.y
        val nextBoundaryZ = if (stepZ > 0) currentPos.z + 1 else currentPos.z
        var tMaxX = (nextBoundaryX - origin.xCoord) / direction.xCoord
        var tMaxY = (nextBoundaryY - origin.yCoord) / direction.yCoord
        var tMaxZ = (nextBoundaryZ - origin.zCoord) / direction.zCoord
        val tDeltaX = if (stepX != 0) stepX / direction.xCoord else Double.POSITIVE_INFINITY
        val tDeltaY = if (stepY != 0) stepY / direction.yCoord else Double.POSITIVE_INFINITY
        val tDeltaZ = if (stepZ != 0) stepZ / direction.zCoord else Double.POSITIVE_INFINITY

        var guard = 0
        while (origin.distanceTo(Vec3(currentPos.x + 0.5, currentPos.y + 0.5, currentPos.z + 0.5)) <= reachDistance + 1.0 && guard++ < 512) {
            val state = world.getBlockState(currentPos)
            if (state.block != Blocks.air && !ignorePredicate(state)) {
                val box = collisionBox(world, currentPos, state)
                if (box != null) {
                    val t = intersectRayAabb(origin, direction, box)
                    if (t.isFinite() && t >= 0.0 && t <= reachDistance) {
                        val hitVec = origin.addVector(direction.xCoord * t, direction.yCoord * t, direction.zCoord * t)
                        val side = getHitFaceFromBox(hitVec, box)
                        return SSNGFacedBlock(currentPos, side, hitVec)
                    }
                }
            }

            if (tMaxX < tMaxY) {
                if (tMaxX < tMaxZ) {
                    currentPos = currentPos.add(stepX, 0, 0)
                    tMaxX += tDeltaX
                } else {
                    currentPos = currentPos.add(0, 0, stepZ)
                    tMaxZ += tDeltaZ
                }
            } else if (tMaxY < tMaxZ) {
                currentPos = currentPos.add(0, stepY, 0)
                tMaxY += tDeltaY
            } else {
                currentPos = currentPos.add(0, 0, stepZ)
                tMaxZ += tDeltaZ
            }
        }

        return null
    }

    private fun collisionBox(world: World, pos: BlockPos, state: IBlockState): AxisAlignedBB? {
        val block = state.block
        if (block is BlockLiquid) return SSNGRotationHelper.fullCube(pos)
        return try {
            block.getCollisionBoundingBox(world, pos, state)
        } catch (_: Throwable) {
            null
        } ?: if (block.isFullBlock) SSNGRotationHelper.fullCube(pos) else null
    }

    private fun outlineBox(world: World, pos: BlockPos, state: IBlockState): AxisAlignedBB {
        val block = state.block
        return try {
            block.setBlockBoundsBasedOnState(world, pos)
            block.getSelectedBoundingBox(world, pos)
        } catch (_: Throwable) {
            null
        } ?: SSNGRotationHelper.fullCube(pos)
    }

    fun didHitBlockFace(rotation: Rotation, targetPos: BlockPos, expectedFace: EnumFacing, strict: Boolean): Boolean =
        didHitBlockFace(mc.thePlayer, rotation.yaw, rotation.pitch, targetPos, expectedFace, strict)

    fun didHitBlockFace(
        player: EntityPlayer?, yaw: Float, pitch: Float, targetPos: BlockPos,
        expectedFace: EnumFacing?, strict: Boolean
    ): Boolean {
        if (player == null || expectedFace == null) return false
        val result = getFacedBlock(yaw, pitch) ?: return false
        return targetPos.x == result.blockPos.x && targetPos.y == result.blockPos.y && targetPos.z == result.blockPos.z
                && (expectedFace == result.side || !strict)
    }

    private fun getHitFaceFromBox(hit: Vec3, box: AxisAlignedBB): EnumFacing {
        val hx = hit.xCoord
        val hy = hit.yCoord
        val hz = hit.zCoord
        if (abs(hx - box.minX) <= EPS) return EnumFacing.WEST
        if (abs(hx - box.maxX) <= EPS) return EnumFacing.EAST
        if (abs(hy - box.minY) <= EPS) return EnumFacing.DOWN
        if (abs(hy - box.maxY) <= EPS) return EnumFacing.UP
        if (abs(hz - box.minZ) <= EPS) return EnumFacing.NORTH
        if (abs(hz - box.maxZ) <= EPS) return EnumFacing.SOUTH

        val dxMin = abs(hx - box.minX)
        val dxMax = abs(hx - box.maxX)
        val dyMin = abs(hy - box.minY)
        val dyMax = abs(hy - box.maxY)
        val dzMin = abs(hz - box.minZ)
        val dzMax = abs(hz - box.maxZ)
        var m = dxMin
        var d = EnumFacing.WEST
        if (dxMax < dxMin) {
            m = dxMax
            d = EnumFacing.EAST
        }
        if (dyMin < m) {
            m = dyMin
            d = EnumFacing.DOWN
        }
        if (dyMax < m) {
            m = dyMax
            d = EnumFacing.UP
        }
        if (dzMin < m) {
            m = dzMin
            d = EnumFacing.NORTH
        }
        if (dzMax < m) {
            d = EnumFacing.SOUTH
        }
        return d
    }

    fun didHitEntity(yaw: Float, pitch: Float, range: Double, target: net.minecraft.entity.Entity): Boolean =
        overBox(yaw, pitch, range, target.entityBoundingBox)

    fun overBox(yawDeg: Float, pitchDeg: Float, range: Double, box: AxisAlignedBB?): Boolean {
        if (box == null) return false
        val start = currentEye() ?: return false
        val world = mc.theWorld ?: return false
        val dir = RotationUtils.getVectorForRotation(yawDeg, pitchDeg)
        val dirLen = sqrt(dir.xCoord * dir.xCoord + dir.yCoord * dir.yCoord + dir.zCoord * dir.zCoord)
        if (dirLen < 1.0E-12) return false
        val normalized = Vec3(dir.xCoord / dirLen, dir.yCoord / dirLen, dir.zCoord / dirLen)
        val tBox = intersectRayAabb(start, normalized, box)
        if (!tBox.isFinite() || tBox < 0.0 || tBox > range) return false
        return !isOccludedBefore(world, start, normalized, tBox, range, mc.thePlayer)
    }

    private fun isOccludedBefore(
        world: World, origin: Vec3, dir: Vec3, tStop: Double, range: Double,
        viewer: EntityPlayer?
    ): Boolean {
        var x = floor(origin.xCoord).toInt()
        var y = floor(origin.yCoord).toInt()
        var z = floor(origin.zCoord).toInt()
        val stepX = if (dir.xCoord > 0) 1 else if (dir.xCoord < 0) -1 else 0
        val stepY = if (dir.yCoord > 0) 1 else if (dir.yCoord < 0) -1 else 0
        val stepZ = if (dir.zCoord > 0) 1 else if (dir.zCoord < 0) -1 else 0
        var tMaxX = nextBoundaryT(origin.xCoord, dir.xCoord, x, stepX)
        var tMaxY = nextBoundaryT(origin.yCoord, dir.yCoord, y, stepY)
        var tMaxZ = nextBoundaryT(origin.zCoord, dir.zCoord, z, stepZ)
        val tDeltaX = if (stepX != 0) 1.0 / abs(dir.xCoord) else Double.POSITIVE_INFINITY
        val tDeltaY = if (stepY != 0) 1.0 / abs(dir.yCoord) else Double.POSITIVE_INFINITY
        val tDeltaZ = if (stepZ != 0) 1.0 / abs(dir.zCoord) else Double.POSITIVE_INFINITY
        val tLimit = minOf(tStop, range)

        if (blockOccludesHere(world, origin, dir, BlockPos(x, y, z), tStop)) {
            return true
        }

        var guard = 0
        while (guard++ < 512) {
            if (tMaxX < tMaxY) {
                if (tMaxX < tMaxZ) {
                    if (tMaxX > tLimit) break
                    x += stepX
                    if (blockOccludesHere(world, origin, dir, BlockPos(x, y, z), tStop)) return true
                    tMaxX += tDeltaX
                } else {
                    if (tMaxZ > tLimit) break
                    z += stepZ
                    if (blockOccludesHere(world, origin, dir, BlockPos(x, y, z), tStop)) return true
                    tMaxZ += tDeltaZ
                }
            } else if (tMaxY < tMaxZ) {
                if (tMaxY > tLimit) break
                y += stepY
                if (blockOccludesHere(world, origin, dir, BlockPos(x, y, z), tStop)) return true
                tMaxY += tDeltaY
            } else {
                if (tMaxZ > tLimit) break
                z += stepZ
                if (blockOccludesHere(world, origin, dir, BlockPos(x, y, z), tStop)) return true
                tMaxZ += tDeltaZ
            }
        }

        return false
    }

    private fun nextBoundaryT(o: Double, d: Double, cell: Int, step: Int): Double {
        if (step == 0) return Double.POSITIVE_INFINITY
        val boundary = if (step > 0) cell + 1.0 else cell.toDouble()
        return (boundary - o) / d
    }

    private fun blockOccludesHere(world: World, origin: Vec3, dir: Vec3, pos: BlockPos, tEntity: Double): Boolean {
        val state = world.getBlockState(pos)
        if (state.block == Blocks.air || isIgnoredBlock(state)) return false
        val box = outlineBox(world, pos, state)
        val tBox = intersectRayAabb(origin, dir, box)
        return tBox.isFinite() && tBox >= 0.0 && tBox < tEntity
    }

    fun intersectRayAabb(o: Vec3, d: Vec3, b: AxisAlignedBB): Double {
        var tMin = 0.0
        var tMax = Double.POSITIVE_INFINITY

        slab(o.xCoord, d.xCoord, b.minX, b.maxX)?.let {
            tMin = maxOf(tMin, it.first)
            tMax = minOf(tMax, it.second)
            if (tMax < tMin) return Double.POSITIVE_INFINITY
        } ?: return Double.POSITIVE_INFINITY

        slab(o.yCoord, d.yCoord, b.minY, b.maxY)?.let {
            tMin = maxOf(tMin, it.first)
            tMax = minOf(tMax, it.second)
            if (tMax < tMin) return Double.POSITIVE_INFINITY
        } ?: return Double.POSITIVE_INFINITY

        slab(o.zCoord, d.zCoord, b.minZ, b.maxZ)?.let {
            tMin = maxOf(tMin, it.first)
            tMax = minOf(tMax, it.second)
            if (tMax < tMin) return Double.POSITIVE_INFINITY
        } ?: return Double.POSITIVE_INFINITY

        return tMin
    }

    private fun slab(o: Double, d: Double, min: Double, max: Double): Pair<Double, Double>? {
        if (abs(d) < 1.0E-12) {
            return if (o in min..max) Double.NEGATIVE_INFINITY to Double.POSITIVE_INFINITY else null
        }
        val inv = 1.0 / d
        var t1 = (min - o) * inv
        var t2 = (max - o) * inv
        if (t1 > t2) {
            val tmp = t1
            t1 = t2
            t2 = tmp
        }
        return t1 to t2
    }
}

/**
 * Ported from SouthsideNextGen player utilities.
 */
object SSNGMovementUtils : MinecraftInstance, Listenable {
    @Volatile
    private var moveCancelled = false
    private var motionX = 0.0
    private var motionY = 0.0
    private var motionZ = 0.0
    private var fallDistance = 0f
    private var holdingInput = false

    val isMoveCancelled: Boolean
        get() = moveCancelled

    private val onTick = handler<GameTickEvent> {
        shouldRelease = false
        // Clutch 冻结期间保持 cancelMove，不能每 tick 开头清掉，否则客户端侧不会 stuck
        if (!holdingInput) resetMove()
    }

    private val onWorld = handler<WorldEvent> {
        clearHoldingInput()
        resetMove()
    }

    private val onPlayerUpdate = handler<PlayerTickEvent> { event ->
        if (event.state == EventState.PRE && moveCancelled) {
            mc.thePlayer?.let {
                it.motionX = motionX
                it.motionY = motionY
                it.motionZ = motionZ
                it.fallDistance = fallDistance
            }
        }
    }

    private val onMove = handler<MoveEvent> { event ->
        if (moveCancelled) {
            event.cancelEvent()
        }
        if (shouldRelease) {
            resetMove()
        }
    }

    private val onTickEnd = handler<TickEndEvent> {
        if (moveCancelled) {
            mc.thePlayer?.let {
                it.motionX = motionX
                it.motionY = motionY
                it.motionZ = motionZ
                it.fallDistance = fallDistance
            }
        }
    }

    private val onPacket = handler<PacketEvent> { event ->
        if (event.eventType == EventState.RECEIVE) {
            onPacketRec(event.packet)
        }
    }

    private var shouldRelease = false

    fun cancelMove() {
        val player = mc.thePlayer ?: return
        if (!moveCancelled) {
            moveCancelled = true
            motionX = player.motionX
            motionY = player.motionY
            motionZ = player.motionZ
            fallDistance = player.fallDistance
        }
    }

    fun resetMove() {
        if (moveCancelled) {
            moveCancelled = false
            mc.thePlayer?.let {
                it.motionX = motionX
                it.motionY = motionY
                it.motionZ = motionZ
                it.fallDistance = fallDistance
            }
        }
    }

    fun requestInputHold() {
        holdingInput = true
    }

    fun isHoldingInput(): Boolean = holdingInput

    fun onPacketRec(packet: net.minecraft.network.Packet<*>) {
        val player = mc.thePlayer ?: return
        if (!moveCancelled) return
        if (packet is S12PacketEntityVelocity && packet.entityID == player.entityId) {
            motionX = packet.motionX / 8000.0
            motionY = packet.motionY / 8000.0
            motionZ = packet.motionZ / 8000.0
        }
    }

    fun isMoving(): Boolean = mc.thePlayer?.isMoving == true

    fun blockRelativeToPlayer(x: Double, y: Double, z: Double): IBlockState? {
        val player = mc.thePlayer ?: return null
        val world = mc.theWorld ?: return null
        return world.getBlockState(
            BlockPos(
                floor(player.posX + x).toInt(),
                floor(player.posY + y).toInt(),
                floor(player.posZ + z).toInt()
            )
        )
    }

    fun getMoveSpeedEffectAmplifier(): Int {
        val player = mc.thePlayer ?: return 0
        val effect = player.getActivePotionEffect(Potion.moveSpeed) ?: return 0
        return effect.amplifier + 1
    }

    val cancelMoveState: Boolean
        get() = moveCancelled

    fun clearHoldingInput() {
        holdingInput = false
    }
}

/**
 * Ported from SouthsideNextGen FallingPlayer.
 */
class SSNGFallingPlayer(player: EntityPlayerSP) {
    private var x = player.posX
    private var y = player.posY
    private var z = player.posZ
    private var motion = Vec3(player.motionX, player.motionY, player.motionZ)
    private var eyePos = player.getPositionEyes(1f)
    private val yaw: Float = (RotationUtils.currentRotation ?: player.rotation).yaw
    private val strafe: Float = player.movementInput.moveStrafe
    private val forward: Float = player.movementInput.moveForward
    private val jumpMovementFactor: Float = if (player.isSprinting) 0.026f else 0.02f
    private var onGround: Boolean = player.onGround
    private val eyeHeight: Float = player.eyeHeight

    private fun calculateForTick() {
        val dragX = 0.91
        val dragY = 0.98
        updateVelocity(jumpMovementFactor, Vec3(strafe.toDouble(), 0.0, forward.toDouble()))
        x += motion.xCoord
        y += motion.yCoord
        z += motion.zCoord
        updateGroundState()
        val gravity = 0.08
        motion = motion.addVector(0.0, -gravity, 0.0)
        eyePos = Vec3(x, y + eyeHeight, z)
        motion = Vec3(motion.xCoord * dragX, motion.yCoord * dragY, motion.zCoord * dragX)
    }

    private fun updateGroundState() {
        val center = Vec3(x, y, z)
        val down = center.addVector(0.0, -0.2, 0.0)
        val result = SSNGClientRayTrace.raycastBlocks(center, down)
        onGround = result != null && result.side == EnumFacing.UP
    }

    private fun updateVelocity(speed: Float, input: Vec3) {
        val lengthSquared = input.xCoord * input.xCoord + input.zCoord * input.zCoord
        if (lengthSquared < 1.0E-7) return
        val normalizedInput = if (lengthSquared > 1.0) {
            val inv = 1.0 / sqrt(lengthSquared)
            Vec3(input.xCoord * inv, 0.0, input.zCoord * inv)
        } else input
        val scaledX = normalizedInput.xCoord * speed
        val scaledZ = normalizedInput.zCoord * speed
        val f = MathHelper.sin(yaw * (Math.PI.toFloat() / 180f))
        val g = MathHelper.cos(yaw * (Math.PI.toFloat() / 180f))
        val inputX = scaledX * g - scaledZ * f
        val inputZ = scaledZ * g + scaledX * f
        motion = motion.addVector(inputX, 0.0, inputZ)
    }

    fun calculate(ticks: Int) {
        repeat(ticks) { calculateForTick() }
    }

    fun getEyePos(): Vec3 = Vec3(eyePos.xCoord, eyePos.yCoord, eyePos.zCoord)

    fun getY(): Double = y
}
