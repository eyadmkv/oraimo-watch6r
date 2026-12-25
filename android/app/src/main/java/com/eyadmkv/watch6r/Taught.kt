package com.eyadmkv.watch6r

/** A control the user taught the app: the exact frame the watch sends, a name, and what to do. */
data class Taught(val hex: String, val name: String, val mapping: Mapping) {
    companion object {
        private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

        fun encode(list: List<Taught>) = list.joinToString("\n") { "${it.hex}\t${clean(it.name)}\t${it.mapping.encode()}" }

        fun decode(s: String): List<Taught> = s.split('\n').mapNotNull { line ->
            val p = line.split('\t', limit = 3)
            if (p.size < 3) null else Taught(p[0], p[1], Mapping.decode(p[2], Mapping(PhoneAction.NOTHING)))
        }

        /** The taught control that is exactly this frame, if any. Exact bytes, never a prefix. */
        fun match(list: List<Taught>, hex: String): Taught? = list.firstOrNull { it.hex == hex }

        /**
         * True when a frame could be a control the user can teach. Every control this band sends is a bare
         * 5- or 6-byte frame (FE EA, length, command, at most one argument byte). A reply to one of the app's
         * own queries carries values that change - a battery percentage, a step count - and learning one would
         * bind an action to a number that never comes back.
         */
        fun canLearn(hex: String): Boolean {
            val b = bytes(hex) ?: return false
            if (b.size !in 5..6) return false
            if (b[0] != 0xFE.toByte() || b[1] != 0xEA.toByte()) return false
            return (b[4].toInt() and 0xFF) !in Protocol.DATA_COMMANDS
        }

        private fun bytes(hex: String): ByteArray? {
            val parts = hex.trim().split(' ').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            return try {
                ByteArray(parts.size) { parts[it].toInt(16).toByte() }
            } catch (e: NumberFormatException) {
                null
            }
        }
    }
}

/**
 * Picks out the frame a control sends. Frames that arrive in the first [quietMs] are background chatter and are
 * ignored; after that, the first frame seen twice wins, so one stray reply is never learned.
 */
class Learner(private val startMs: Long, val quietMs: Long = 5_000) {
    private val background = HashSet<String>()
    private val seen = HashSet<String>()

    fun feed(hex: String, nowMs: Long): String? {
        if (!Taught.canLearn(hex)) return null
        if (nowMs - startMs < quietMs) { background.add(hex); return null }
        if (hex in background) return null
        return if (seen.add(hex)) null else hex
    }
}

/** Shared between the service (which hears the watch) and the Buttons screen (which is learning). */
object Teach {
    private var learner: Learner? = null
    private var found: ((String) -> Unit)? = null
    private var cancelled: (() -> Unit)? = null

    @Synchronized fun start(nowMs: Long, onFound: (String) -> Unit, onCancelled: (() -> Unit)? = null) {
        learner = Learner(nowMs); found = onFound; cancelled = onCancelled
    }

    @Synchronized fun stop() { learner = null; found = null; cancelled = null }

    @Synchronized fun isArmed(): Boolean = learner != null

    /** The link dropped mid-teach: disarm, and tell the screen, so its dialog cannot sit there waiting. */
    @Synchronized fun abort() {
        val c = cancelled
        learner = null; found = null; cancelled = null
        c?.invoke()
    }

    /** True while learning: the frame is used for learning and must not trigger an action. */
    @Synchronized fun feed(hex: String, nowMs: Long): Boolean {
        val l = learner ?: return false
        l.feed(hex, nowMs)?.let {
            val f = found
            learner = null; found = null; cancelled = null
            f?.invoke(it)
        }
        return true
    }
}
