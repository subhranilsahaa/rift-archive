package dev.rift.archive

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.PowerManager
import android.view.View
import android.view.Window
import android.view.animation.PathInterpolator

/**
 * Short, interruptible render-property animations driven by Android's frame
 * scheduler. Never animate adapter binding, scrolling, search polling, or
 * filesystem work. The framework applies the system animator duration scale.
 */
internal class RiftMotion(context:Context){
    private val app=context.applicationContext
    private val settings=app.getSharedPreferences("rift_settings",Context.MODE_PRIVATE)
    private val lowRam=app.getSystemService(ActivityManager::class.java)?.isLowRamDevice==true
    private val power=app.getSystemService(PowerManager::class.java)
    private val density=app.resources.displayMetrics.density
    private val ease=PathInterpolator(.2f,.82f,.22f,1f)

    private fun level(view:View?=null)=MotionPolicy.level(
        settings.getString("motion_mode","adaptive")?:"adaptive",
        ValueAnimator.areAnimatorsEnabled(),lowRam,power?.isPowerSaveMode==true,
        view==null||!view.isAttachedToWindow||view.isHardwareAccelerated
    )

    fun gestureLevel(view:View)=level(view)

    fun reset(view:View){
        view.animate().cancel()
        view.alpha=1f;view.translationX=0f;view.translationY=0f;view.scaleX=1f;view.scaleY=1f
    }

    /** All motion runs at the actual display frame cadence, not a fixed FPS. */
    fun enter(view:View,xDp:Float=0f,yDp:Float=0f,scale:Float=1f,duration:Long=155L,alpha:Float=.84f){
        reset(view)
        val mode=level(view)
        if(mode==MotionLevel.OFF||!view.isAttachedToWindow||view.visibility!=View.VISIBLE)return
        view.alpha=if(mode==MotionLevel.REDUCED).92f else alpha
        if(mode==MotionLevel.FULL){
            view.translationX=xDp*density
            view.translationY=yDp*density
            view.scaleX=scale;view.scaleY=scale
        }
        view.animate().alpha(1f).translationX(0f).translationY(0f)
            .scaleX(1f).scaleY(1f).setDuration(MotionPolicy.duration(mode,duration))
            .setInterpolator(ease).start()
    }

    fun folder(view:View,direction:Int){
        val rtl=if(view.layoutDirection==View.LAYOUT_DIRECTION_RTL)-1 else 1
        enter(view,xDp=12f*direction*rtl,duration=150L,alpha=.88f)
    }

    // Visibility is never deferred. A hidden control immediately stops hit
    // testing; reappearing controls animate only once per visibility change.
    fun show(view:View,visible:Boolean,kind:String="bar"){
        val desired=if(visible)View.VISIBLE else View.GONE
        if(view.visibility==desired)return
        reset(view);view.visibility=desired
        if(visible){
            if(kind=="fab")enter(view,yDp=8f,scale=.92f,duration=170L,alpha=.76f)
            else enter(view,yDp=-5f,duration=135L,alpha=.82f)
        }
    }

    fun layoutChanged(view:View)=enter(view,yDp=5f,duration=145L,alpha=.82f)

    fun drawer(window:Window){
        window.setWindowAnimations(when(level()){
            MotionLevel.FULL -> R.style.RiftDrawerMotion
            MotionLevel.REDUCED -> R.style.RiftDrawerReducedMotion
            MotionLevel.OFF -> 0
        })
    }

    /** Native press/ripple feedback. One selector per list, not per row. */
    fun feedback(tint:Int,radiusDp:Float=12f):Drawable{
        val color=Color.argb(34,Color.red(tint),Color.green(tint),Color.blue(tint))
        fun shape(c:Int)=GradientDrawable().apply{setColor(c);cornerRadius=radiusDp*density}
        return if(level()==MotionLevel.OFF)StateListDrawable().apply{
            addState(intArrayOf(android.R.attr.state_pressed),shape(color))
            addState(intArrayOf(android.R.attr.state_focused),shape(color))
            addState(intArrayOf(),shape(Color.TRANSPARENT))
        }else RippleDrawable(ColorStateList.valueOf(color),null,shape(Color.WHITE))
    }
}
