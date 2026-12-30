package dev.rift.archive

import android.annotation.TargetApi
import android.content.Context
import android.os.Build
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/** Register only when the focused window consumes Back. At an activity root Android
 * owns the back-to-home/cross-activity animation. Older devices keep legacy Back. */
internal class RiftBackCallback(
    private val window:Window,
    private val started:()->Unit={},
    private val progressed:(Float,Boolean)->Unit={_,_->},
    private val cancelled:()->Unit={},
    private val invoked:()->Unit
) {
    private var enabled=false
    private var inGesture=false
    private var closed=false
    private var unregister:(()->Unit)?=null

    fun setEnabled(value:Boolean){
        enabled=value
        sync()
    }

    private fun sync(){
        if(closed||inGesture||Build.VERSION.SDK_INT<33)return
        if(!enabled){
            unregister?.invoke();unregister=null
        }else if(unregister==null){
            unregister=if(Build.VERSION.SDK_INT>=34)Api34.register(window,
                {inGesture=true;started()},
                {p,left->if(inGesture)progressed(p.coerceIn(0f,1f),left)},
                {if(inGesture){inGesture=false;cancelled()};sync()},
                {inGesture=false;invoked();sync()})
            else Api33.register(window){invoked();sync()}
        }
    }

    fun close(){
        closed=true
        if(inGesture){inGesture=false;cancelled()}
        unregister?.invoke();unregister=null
    }

    @TargetApi(33)
    private object Api33 {
        fun register(window:Window,invoke:()->Unit):()->Unit {
            val dispatcher=window.onBackInvokedDispatcher
            val callback=OnBackInvokedCallback{invoke()}
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT,callback)
            return {dispatcher.unregisterOnBackInvokedCallback(callback)}
        }
    }

    @TargetApi(34)
    private object Api34 {
        fun register(window:Window,start:()->Unit,progress:(Float,Boolean)->Unit,cancel:()->Unit,invoke:()->Unit):()->Unit {
            val dispatcher=window.onBackInvokedDispatcher
            val callback=object:OnBackAnimationCallback {
                override fun onBackStarted(backEvent:BackEvent){start()}
                override fun onBackProgressed(backEvent:BackEvent){progress(backEvent.progress,backEvent.swipeEdge==BackEvent.EDGE_LEFT)}
                override fun onBackCancelled(){cancel()}
                override fun onBackInvoked(){invoke()}
            }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT,callback)
            return {dispatcher.unregisterOnBackInvokedCallback(callback)}
        }
    }
}

/** Native predictive back progress for custom in-activity navigation. It never
 * changes paths or selections until the framework commits the back gesture. */
internal class RiftActivityBack(
    window:Window,
    private val motion:RiftMotion,
    private val view:View,
    private val consumes:()->Boolean,
    private val canPreview:()->Boolean,
    onBack:()->Unit
) {
    private var preview=false
    private var previewLevel=MotionLevel.OFF
    private val density=view.resources.displayMetrics.density
    private val callback=RiftBackCallback(window,
        started={
            preview=canPreview()
            if(preview){previewLevel=motion.gestureLevel(view);motion.reset(view)}
        },
        progressed={p,left->
            if(preview)when(previewLevel){
                MotionLevel.FULL->{view.translationX=(if(left)1f else -1f)*24f*density*p;view.scaleX=1f-.035f*p;view.scaleY=view.scaleX}
                MotionLevel.REDUCED->Unit
                MotionLevel.OFF->Unit
            }
        },
        cancelled={if(preview){restore(true);preview=false}},
        invoked={
            if(preview){restore(false);preview=false}
            // A delayed callback from a dismissed dialog or changed route must
            // never fall through to Activity.finish() on a now-unhandled root.
            if(view.hasWindowFocus()&&consumes())onBack()
        })

    private fun restore(animate:Boolean){
        if(!animate||previewLevel!=MotionLevel.FULL||!view.isAttachedToWindow)motion.reset(view)
        else view.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
            .setDuration(140L).setInterpolator(DecelerateInterpolator()).start()
    }

    fun sync(){callback.setEnabled(consumes())}
    fun close(){callback.close();motion.reset(view)}
}

/** Downward drag for the contextual sheet. Child buttons receive CANCEL on
 * takeover; an already-scrolled action list keeps its ordinary scrolling. */
internal class RiftActionSheetLayout(
    context:Context,
    private val motion:RiftMotion,
    private val swipeDismiss:Boolean,
    private val dismissSheet:()->Unit
):LinearLayout(context) {
    var scrollingContent:ScrollView?=null
    var dragHeader:View?=null
    private val density=resources.displayMetrics.density
    private val slop=ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val maxVelocity=ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    private var candidate=false
    private var dragging=false
    private var ignoreUntilUp=false
    private var closing=false
    private var predictive=false
    private var predictiveLevel=MotionLevel.OFF
    private var downX=0f
    private var downY=0f
    private var distance=0f
    private var tracker:VelocityTracker?=null

    init { orientation=VERTICAL }

    // Constrain the popup during its FIRST measure instead of relaying it out
    // after the window has already drawn. ScrollView consumes remaining space.
    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
        val mode=View.MeasureSpec.getMode(heightMeasureSpec)
        val cap=(resources.displayMetrics.heightPixels*.8f).toInt().coerceAtLeast(1)
        val available=View.MeasureSpec.getSize(heightMeasureSpec)
        val capped=if(mode==View.MeasureSpec.EXACTLY)heightMeasureSpec else View.MeasureSpec.makeMeasureSpec(if(mode==View.MeasureSpec.AT_MOST)minOf(cap,available)else cap,View.MeasureSpec.AT_MOST)
        super.onMeasure(widthMeasureSpec,capped)
    }

    private fun mayDrag(e:MotionEvent):Boolean {
        val scroll=scrollingContent?:return true
        if(!scroll.canScrollVertically(-1))return true
        val loc=IntArray(2);scroll.getLocationOnScreen(loc)
        return e.rawX<loc[0]||e.rawX>=loc[0]+scroll.width||e.rawY<loc[1]||e.rawY>=loc[1]+scroll.height
    }
    private fun track(e:MotionEvent){
        // The sheet itself translates, so measure fling velocity in screen coordinates.
        val raw=MotionEvent.obtain(e)
        raw.offsetLocation(e.rawX-e.x,e.rawY-e.y)
        tracker?.addMovement(raw);raw.recycle()
    }
    private fun clearTouch(){
        candidate=false;dragging=false;distance=0f
        tracker?.recycle();tracker=null
    }
    private fun slide(dy:Float){
        distance=dy.coerceIn(0f,height.toFloat().coerceAtLeast(0f))
        translationY=distance
    }
    private fun settle(){
        if(closing)return
        animate().cancel()
        if(motion.gestureLevel(this)!=MotionLevel.FULL||!isAttachedToWindow){translationY=0f;alpha=1f}
        else animate().translationY(0f).alpha(1f).setDuration(150L)
            .setInterpolator(DecelerateInterpolator()).start()
    }
    private fun commit(){
        if(closing)return
        closing=true;clearTouch();animate().cancel()
        if(motion.gestureLevel(this)!=MotionLevel.FULL||!isAttachedToWindow){dismissSheet();return}
        animate().translationY(height.toFloat()+24f*density).setDuration(160L)
            .setInterpolator(DecelerateInterpolator()).withEndAction{dismissSheet()}.start()
    }
    fun enterWhenReady(){
        if(!candidate&&!dragging&&!predictive&&!closing)motion.enter(this,yDp=26f,duration=175L,complex=true)
    }

    override fun dispatchTouchEvent(e:MotionEvent):Boolean {
        if(closing||predictive)return true
        // Default is ordinary child touch/scroll dispatch. Only the explicitly
        // opted-in single-file action popup may intercept a vertical drag.
        if(!swipeDismiss)return super.dispatchTouchEvent(e)
        when(e.actionMasked){
            MotionEvent.ACTION_DOWN->{
                clearTouch();ignoreUntilUp=false;motion.reset(this)
                downX=e.rawX;downY=e.rawY
                candidate=e.y<=(dragHeader?.bottom?:0).toFloat()
                if(candidate){tracker=VelocityTracker.obtain();track(e)}
                super.dispatchTouchEvent(e)
                return true // also drag from the handle or blank panel space.
            }
            MotionEvent.ACTION_MOVE->{
                if(ignoreUntilUp)return true
                if(dragging){
                    track(e);slide(e.rawY-downY);return true
                }
                if(candidate){
                    track(e)
                    val dx=e.rawX-downX;val dy=e.rawY-downY
                    if(SheetDragPolicy.starts(dx,dy,slop)){
                        val cancel=MotionEvent.obtain(e);cancel.action=MotionEvent.ACTION_CANCEL
                        super.dispatchTouchEvent(cancel);cancel.recycle()
                        dragging=true;slide(dy);return true
                    }
                    if(SheetDragPolicy.rejects(dx,dy,slop))clearTouch()
                }
            }
            MotionEvent.ACTION_POINTER_DOWN->{
                if(dragging){clearTouch();settle();ignoreUntilUp=true;return true}
                clearTouch()
            }
            MotionEvent.ACTION_UP->{
                if(ignoreUntilUp){ignoreUntilUp=false;clearTouch();return true}
                if(dragging){
                    track(e);slide(e.rawY-downY)
                    tracker?.computeCurrentVelocity(1000,maxVelocity)
                    val shouldClose=SheetDragPolicy.commits(distance,tracker?.yVelocity?:0f,height.toFloat(),density)
                    clearTouch()
                    if(shouldClose)commit() else settle()
                    return true
                }
                clearTouch()
            }
            MotionEvent.ACTION_CANCEL->{
                if(dragging||ignoreUntilUp){ignoreUntilUp=false;clearTouch();settle();return true}
                clearTouch()
            }
        }
        super.dispatchTouchEvent(e)
        return true
    }

    fun predictiveStarted(){
        if(closing)return
        clearTouch();ignoreUntilUp=false;predictive=true;predictiveLevel=motion.gestureLevel(this);motion.reset(this)
    }
    fun predictiveProgress(progress:Float){
        if(!predictive||closing)return
        when(predictiveLevel){
            MotionLevel.FULL->translationY=height*progress*.9f
            MotionLevel.REDUCED->Unit
            MotionLevel.OFF->Unit
        }
    }
    fun predictiveCancelled(){predictive=false;settle()}
    fun predictiveInvoked(){predictive=false;commit()}
    override fun onDetachedFromWindow(){
        clearTouch();motion.reset(this);super.onDetachedFromWindow()
    }
}
