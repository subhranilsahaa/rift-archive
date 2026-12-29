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
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import java.util.WeakHashMap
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

    // Permission/settings checks can perform Binder IPC. Refresh this small
    // snapshot outside animation-frame callbacks and reuse it while binding rows.
    private var cachedAt=Long.MIN_VALUE
    private var cachedLevel=MotionLevel.FULL
    private val pending=WeakHashMap<View,PendingEnter>()
    private fun level(view:View?=null):MotionLevel{
        val now=SystemClock.uptimeMillis()
        if(cachedAt==Long.MIN_VALUE||now-cachedAt>=500L){
            cachedAt=now
            cachedLevel=MotionPolicy.level(settings.getString("motion_mode","adaptive")?:"adaptive",
                ValueAnimator.areAnimatorsEnabled(),lowRam,power?.isPowerSaveMode==true)
        }
        return if(view!=null&&view.isAttachedToWindow&&!view.isHardwareAccelerated)MotionLevel.OFF else cachedLevel
    }

    /** Run once just before the first frame after layout, and cancel on detach/reset. */
    private inner class PendingEnter(val view:View,val start:()->Unit):ViewTreeObserver.OnPreDrawListener,View.OnAttachStateChangeListener{
        private val observer=view.viewTreeObserver
        fun attach(){observer.addOnPreDrawListener(this);view.addOnAttachStateChangeListener(this);view.invalidate()}
        fun remove(){if(observer.isAlive)observer.removeOnPreDrawListener(this) else if(view.viewTreeObserver.isAlive)view.viewTreeObserver.removeOnPreDrawListener(this);view.removeOnAttachStateChangeListener(this)}
        override fun onPreDraw():Boolean{
            remove()
            if(pending[view]===this){pending.remove(view);start()}
            return true
        }
        override fun onViewAttachedToWindow(v:View){}
        override fun onViewDetachedFromWindow(v:View){if(pending[view]===this)pending.remove(view);remove()}
    }

    fun gestureLevel(view:View)=level(view)

    fun reset(view:View){
        pending.remove(view)?.remove();view.animate().cancel()
        if(view.alpha!=1f)view.alpha=1f
        if(view.translationX!=0f)view.translationX=0f
        if(view.translationY!=0f)view.translationY=0f
        if(view.scaleX!=1f)view.scaleX=1f
        if(view.scaleY!=1f)view.scaleY=1f
    }

    /** All motion runs at the actual display frame cadence, not a fixed FPS. */
    fun enter(view:View,xDp:Float=0f,yDp:Float=0f,scale:Float=1f,duration:Long=155L,alpha:Float=.84f,complex:Boolean=false){
        reset(view)
        val mode=level(view)
        val effects=MotionPolicy.effects(mode,complex)
        if(!effects.active||!view.isAttachedToWindow||view.visibility!=View.VISIBLE)return
        val start:()->Unit={
            if(view.isAttachedToWindow&&view.visibility==View.VISIBLE){
                val x=if(effects.translate)xDp*density else 0f
                val y=if(effects.translate)yDp*density else 0f
                val a=if(effects.fade)if(mode==MotionLevel.REDUCED).92f else alpha else 1f
                val z=if(effects.scale)scale else 1f
                // Only animate properties that actually change. Leave the
                // framework free to run render properties on RenderThread.
                if(x!=0f||y!=0f||a!=1f||z!=1f){
                    val anim=view.animate().setDuration(MotionPolicy.duration(mode,duration)).setInterpolator(ease)
                    if(x!=0f){view.translationX=x;anim.translationX(0f)}
                    if(y!=0f){view.translationY=y;anim.translationY(0f)}
                    if(a!=1f){view.alpha=a;anim.alpha(1f)}
                    if(z!=1f){view.scaleX=z;view.scaleY=z;anim.scaleX(1f).scaleY(1f)}
                    anim.start()
                }
            }
        }
        if(complex||view.isLayoutRequested||view.width==0){
            PendingEnter(view,start).also{pending[view]=it;it.attach()}
        }else start()
    }

    fun folder(view:View,direction:Int){
        val rtl=if(view.layoutDirection==View.LAYOUT_DIRECTION_RTL)-1 else 1
        enter(view,xDp=12f*direction*rtl,duration=155L,complex=true)
    }

    // Visibility is never deferred. A hidden control immediately stops hit
    // testing; reappearing controls animate only once per visibility change.
    fun show(view:View,visible:Boolean,kind:String="bar"){
        val desired=if(visible)View.VISIBLE else View.GONE
        if(view.visibility==desired)return
        reset(view);view.visibility=desired
        if(visible){
            if(kind=="fab")enter(view,yDp=8f,scale=.92f,duration=170L,alpha=.76f)
            else enter(view,yDp=-5f,duration=135L,complex=true)
        }
    }

    fun layoutChanged(view:View)=enter(view,yDp=5f,duration=145L,complex=true)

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
