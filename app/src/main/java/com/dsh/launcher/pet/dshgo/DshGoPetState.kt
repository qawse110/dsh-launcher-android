package com.dsh.launcher.pet.dshgo

/** DSH-Go 文档列出的 11 个状态名；不认识的名称允许存在但不会被选中。 */
object DshGoPetState {
    const val IDLE = "idle"
    const val THINKING = "thinking"
    const val WORKING = "working"
    const val JUGGLING = "juggling"
    const val SWEEPING = "sweeping"
    const val NOTIFICATION = "notification"
    const val ATTENTION = "attention"
    const val ERROR = "error"
    const val CARRYING = "carrying"
    const val SLEEPING = "sleeping"
    const val WAKING = "waking"

    const val TAP_LEFT = "tapLeft"
    const val TAP_RIGHT = "tapRight"
    const val TICKLE = "tickle"
    const val DRAG = "drag"

    fun priority(state: String): Int = when (state) {
        ERROR -> 8
        NOTIFICATION -> 7
        SWEEPING -> 6
        ATTENTION -> 5
        CARRYING, JUGGLING -> 4
        WORKING -> 3
        THINKING -> 2
        IDLE, WAKING -> 1
        SLEEPING -> 0
        else -> 1
    }

    val ONE_SHOT: Set<String> = setOf(ATTENTION, ERROR, WAKING)
    val PERSISTENT: Set<String> = setOf(IDLE, THINKING, WORKING, JUGGLING, SWEEPING, NOTIFICATION, CARRYING)
}
