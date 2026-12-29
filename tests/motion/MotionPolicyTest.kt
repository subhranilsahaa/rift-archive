package dev.rift.archive

fun main(){
    // Every setting, system animator state, memory tier, power mode and
    // renderer combination must resolve to the expected motion profile.
    var checks=0
    for(setting in listOf("adaptive","reduced","off"))
    for(system in listOf(false,true))
    for(lowRam in listOf(false,true))
    for(powerSave in listOf(false,true))
    for(hardware in listOf(false,true)){
        val expected=when{
            setting=="off"||!system||!hardware->MotionLevel.OFF
            setting=="reduced"||lowRam||powerSave->MotionLevel.REDUCED
            else->MotionLevel.FULL
        }
        check(MotionPolicy.level(setting,system,lowRam,powerSave,hardware)==expected)
        checks++
    }
    check(MotionPolicy.duration(MotionLevel.FULL,150)==150L)
    check(MotionPolicy.duration(MotionLevel.REDUCED,150)==82L)
    check(MotionPolicy.duration(MotionLevel.OFF,150)==0L)
    check(MotionPolicy.duration(MotionLevel.REDUCED,300)==110L)
    check(MotionPolicy.direction("/storage/emulated/0","/storage/emulated/0/Download")==1)
    check(MotionPolicy.direction("/storage/emulated/0/Download","/storage/emulated/0")==-1)
    check(MotionPolicy.direction("/storage/one/a","/storage/one")==-1)
    check(MotionPolicy.direction("/storage/one2","/storage/one")==1)
    check(MotionPolicy.direction("/folder","/folder")==1)
    check(MotionPolicy.direction("/folder","/")==-1)
    // Swipe policy: taps, horizontal/upward drags and weak short flicks must
    // not close a sheet. A deliberate downward drag or fling does.
    check(!SheetDragPolicy.starts(0f,7f,8f))
    check(!SheetDragPolicy.starts(20f,10f,8f))
    check(!SheetDragPolicy.starts(0f,-20f,8f))
    check(SheetDragPolicy.starts(4f,18f,8f))
    check(SheetDragPolicy.rejects(20f,3f,8f))
    check(SheetDragPolicy.rejects(0f,-12f,8f))
    check(!SheetDragPolicy.rejects(4f,18f,8f))
    check(!SheetDragPolicy.commits(20f,0f,500f,1f))
    check(!SheetDragPolicy.commits(23f,1200f,500f,1f))
    check(!SheetDragPolicy.commits(40f,800f,500f,1f))
    check(!SheetDragPolicy.commits(40f,-1200f,500f,1f))
    check(SheetDragPolicy.commits(40f,1000f,500f,1f))
    check(SheetDragPolicy.commits(120f,0f,500f,1f))
    check(SheetDragPolicy.commits(240f,0f,1000f,2f))
    check(MotionPolicy.effects(MotionLevel.FULL,true)==MotionEffects(true,false,false))
    check(MotionPolicy.effects(MotionLevel.FULL,false)==MotionEffects(true,true,true))
    check(!MotionPolicy.effects(MotionLevel.REDUCED,true).active)
    check(MotionPolicy.effects(MotionLevel.REDUCED,false)==MotionEffects(false,true,false))
    check(!MotionPolicy.effects(MotionLevel.OFF,true).active)
    check(!MotionPolicy.effects(MotionLevel.OFF,false).active)
    println("Passed $checks motion policy combinations + 10 duration/navigation + 14 gesture assertions + 6 compositing policy assertions.")
}
