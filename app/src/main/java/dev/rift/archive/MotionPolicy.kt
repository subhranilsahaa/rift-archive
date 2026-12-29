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
    // Complex surfaces never cross-fade: alpha on overlapping descendants can
    // require compositing an additional full-size offscreen buffer.
    fun effects(level:MotionLevel,complex:Boolean):MotionEffects=when(level){
        MotionLevel.OFF->MotionEffects(false,false,false)
        MotionLevel.REDUCED->MotionEffects(false,!complex,false)
        MotionLevel.FULL->MotionEffects(true,!complex,!complex)
    }
    /** Return -1 going to an ancestor, +1 going deeper or between locations. */
    fun direction(previous:String,next:String):Int =
        if(previous!=next && previous.startsWith(next.trimEnd('/')+"/")) -1 else 1
}

internal data class MotionPlace(val key:String,val path:String)

internal data class MotionEffects(val translate:Boolean,val fade:Boolean,val scale:Boolean){val active:Boolean get()=translate||fade||scale}
