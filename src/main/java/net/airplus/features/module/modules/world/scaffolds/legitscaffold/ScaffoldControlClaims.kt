/*
 * AirPlus Hacked Client
 * A free open source mixin-based injection hacked client for Minecraft using Minecraft Forge.
 * https://github.com/lmx0721/AirPlus
 */
package net.airplus.features.module.modules.world.scaffolds.legitscaffold

/**
 * Vape ModuleControlClaim / RotationControlClaim / SharedModuleControlClaims 的移植。
 * 保留 acquire / release / isOwnedBy 的调用语义，并补上 Vape 的优先级抢占：
 * 高优先级模块（如 Clutch=60）请求时可直接顶替低优先级持有者（LegitScaffold=6），
 * 避免救援被搭路模块长期占用旋转控制权而完全无法自救。
 */
class ScaffoldControlClaim {
    private var claimed = false
    private var owner: Any? = null
    private val priorities = HashMap<Any, Int>()

    fun setPriority(module: Any, priority: Int) {
        priorities[module] = priority
    }

    private fun priorityOf(module: Any?): Int =
        if (module == null) Int.MIN_VALUE else priorities[module] ?: 0

    fun acquire(owner: Any): Boolean {
        if (claimed && owner !== this.owner) {
            // 只有更高优先级才能抢占（Vape rotationClaim 优先级语义）
            if (priorityOf(owner) <= priorityOf(this.owner)) {
                return false
            }
        }
        this.owner = owner
        claimed = true
        return true
    }

    /** 当前是否被除 [module] 之外的持有者占用（用于高优先级模块接管时让低优先级模块暂停而非重置）。 */
    fun isClaimedByOther(module: Any): Boolean = claimed && module !== owner

    fun release(owner: Any): Boolean {
        if (owner !== this.owner) {
            return false
        }
        this.owner = null
        claimed = false
        return true
    }

    fun isOwnedBy(owner: Any): Boolean {
        return claimed && owner === this.owner
    }

    fun lock() {
        claimed = true
    }

    fun unlock() {
        claimed = false
    }

    fun blockUse() {
        claimed = true
    }

    fun clearClaimed() {
        claimed = false
    }
}

object ScaffoldControlClaims {
    val rotation = ScaffoldControlClaim()
    val movementInput = ScaffoldControlClaim()
    val rightClickUse = ScaffoldControlClaim()
}
