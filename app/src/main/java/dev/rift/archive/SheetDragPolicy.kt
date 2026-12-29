package dev.rift.archive

import kotlin.math.abs

/** Distances and velocities are in physical pixels; density converts the policy's dp units. */
internal object SheetDragPolicy {
    fun starts(dx:Float,dy:Float,slop:Float)=dy>slop&&dy>abs(dx)*1.15f
    fun rejects(dx:Float,dy:Float,slop:Float)=dy < -slop || abs(dx)>slop&&abs(dx)>abs(dy)
    fun commits(distance:Float,velocity:Float,height:Float,density:Float):Boolean {
        val threshold=(height*.23f).coerceIn(72f*density,140f*density)
        return distance>=threshold || (distance>=24f*density && velocity>=900f*density)
    }
}
