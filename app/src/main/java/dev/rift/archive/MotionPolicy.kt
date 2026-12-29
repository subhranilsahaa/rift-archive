package dev.rift.archive

/** Pure policy, separate from Android UI so device combinations are testable. */
internal enum class MotionLevel { FULL, REDUCED, OFF }
internal object MotionPolicy {
    fun level(setting:String, systemEnabled:Boolean, lowRam:Boolean, powerSave:Boolean, hardware:Boolean=true):MotionLevel =
        when {
            setting=="off" || !systemEnabled || !hardware -> MotionLevel.OFF
            setting=="reduced" || lowRam || powerSave -> MotionLevel.REDUCED
            else -> MotionLevel.FULL
        }
    fun duration(level:MotionLevel, normal:Long):Long = when(level){
        MotionLevel.FULL -> normal
        MotionLevel.REDUCED -> (normal*55/100).coerceIn(60L,110L)
        MotionLevel.OFF -> 0L
    }
    /** Return -1 going to an ancestor, +1 going deeper or between locations. */
    fun direction(previous:String,next:String):Int =
        if(previous!=next && previous.startsWith(next.trimEnd('/')+"/")) -1 else 1
}

internal data class MotionPlace(val key:String,val path:String)
