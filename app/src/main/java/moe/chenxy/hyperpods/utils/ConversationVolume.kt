package moe.chenxy.hyperpods.utils

/** Only restores volume that we changed and that the user has not subsequently adjusted.
 * The fade in both directions mirrors the smooth media-volume lowering of Apple's Conversation Awareness.
 */
class ConversationVolume(
    private val getVolume: () -> Int,
    private val setVolume: (Int) -> Unit,
    private val isPlaying: () -> Boolean,
) {
    private enum class Phase { IDLE, DUCKING, DUCKED, RESTORING }

    private var original: Int? = null
    private var applied: Int? = null
    private var phase = Phase.IDLE
    private var userOverride = false

    val hasOwnership: Boolean get() = original != null

    /** Start a conversation; returns true while a follow-up fade step should keep running. */
    fun duck(): Boolean {
        if (userOverride) return false
        if (original != null) {
            if (getVolume() != applied) {
                // The user took over the volume for this conversation.
                clear()
                userOverride = true
                return false
            }
            if (phase == Phase.DUCKING || phase == Phase.DUCKED) return false
            phase = Phase.DUCKING
            step()
            return phase == Phase.DUCKING
        }
        if (!isPlaying()) return false
        val volume = getVolume()
        val target = volume / 5
        if (target == volume) return false
        original = volume
        applied = volume
        phase = Phase.DUCKING
        step()
        return phase == Phase.DUCKING
    }

    /** Restore the original volume smoothly, or immediately when [smooth] is false. */
    fun restore(smooth: Boolean = true): Boolean {
        userOverride = false
        val target = original ?: return false
        if (getVolume() != applied) {
            clear()
            return false
        }
        if (!smooth) {
            setVolume(target)
            clear()
            return false
        }
        if (phase == Phase.RESTORING) return true
        phase = Phase.RESTORING
        step()
        return phase == Phase.RESTORING
    }

    /** Called at 50 ms intervals. Stop if the user adjusts volume or Android rejects a step. */
    fun step(): Boolean {
        val originalVolume = original ?: return false
        val previous = applied ?: return false
        if (phase != Phase.DUCKING && phase != Phase.RESTORING) return false
        if (getVolume() != previous) {
            val ducking = phase == Phase.DUCKING
            clear()
            userOverride = ducking
            return false
        }
        val target = if (phase == Phase.DUCKING) originalVolume / 5 else originalVolume
        if (previous == target) {
            if (phase == Phase.DUCKING) phase = Phase.DUCKED else clear()
            return false
        }
        val stride = maxOf(1, (originalVolume + 9) / 10)
        val next = if (previous < target) minOf(target, previous + stride) else maxOf(target, previous - stride)
        setVolume(next)
        val actual = getVolume()
        applied = actual
        val progressed = if (phase == Phase.DUCKING) actual < previous else actual > previous
        if (!progressed) {
            clear()
            return false
        }
        if (actual == target) {
            if (phase == Phase.DUCKING) phase = Phase.DUCKED else clear()
            return false
        }
        return true
    }

    fun reset(restore: Boolean = true) {
        val target = original
        val previous = applied
        userOverride = false
        clear()
        if (restore && target != null && getVolume() == previous) setVolume(target)
    }

    private fun clear() {
        original = null
        applied = null
        phase = Phase.IDLE
    }
}
