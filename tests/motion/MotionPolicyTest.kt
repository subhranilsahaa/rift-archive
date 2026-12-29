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
    println("Passed $checks motion policy combinations + 10 duration/navigation assertions.")
}
