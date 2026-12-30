package dev.rift.archive

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import android.graphics.drawable.BitmapDrawable
import java.lang.ref.WeakReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** All subscriptions are UI-thread-owned. One bounded decode fans out to still-bound views. */
class PickerThumbnails {
    private val cache=object:LruCache<String,Bitmap>(12*1024*1024){
        override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount
    }
    private val main=Handler(Looper.getMainLooper())
    private val inflight=HashMap<String,MutableList<WeakReference<ImageView>>>()
    private val retries=java.util.WeakHashMap<ImageView,String>()
    private val failed=LruCache<String,Boolean>(256)
    private val executor=ThreadPoolExecutor(2,2,15,TimeUnit.SECONDS,ArrayBlockingQueue<Runnable>(32),backgroundThreadFactory("rift-thumbnail"),ThreadPoolExecutor.AbortPolicy())
    @Volatile private var closed=false
    fun clear(target:ImageView){
        retries.remove(target)
        if(target.tag!=null)target.tag=null
        if(target.drawable!=null)target.setImageDrawable(null)
    }
    fun bind(target:ImageView,path:String,modified:Long,size:Long)=bind(target,path,modified,size,0)
    private fun bind(target:ImageView,path:String,modified:Long,size:Long,attempt:Int){
        val key="$path|$modified|$size"
        if(target.tag!=key){clear(target);target.tag=key}
        cache.get(key)?.let{if((target.drawable as? BitmapDrawable)?.bitmap!==it)target.setImageBitmap(it);return}
        if(closed||failed.get(key)==true)return
        val existing=inflight[key]
        if(existing!=null){
            existing.removeAll{it.get()==null||it.get()?.tag!=key}
            if(existing.none{it.get()===target})existing.add(WeakReference(target))
            return
        }
        inflight[key]=mutableListOf(WeakReference(target))
        try{
            executor.execute{
                val bitmap=try{
                    if(closed||java.io.File(path).canonicalPath!=path)null else {
                        val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                        android.os.ParcelFileDescriptor.adoptFd(NativeCore.openReadFd(path)).use{BitmapFactory.decodeFileDescriptor(it.fileDescriptor,null,opts)}
                        if(opts.outWidth<=0||opts.outHeight<=0)null else {
                            var sample=1
                            while(maxOf(opts.outWidth,opts.outHeight)/sample>256&&sample<65536)sample*=2
                            android.os.ParcelFileDescriptor.adoptFd(NativeCore.openReadFd(path)).use{BitmapFactory.decodeFileDescriptor(it.fileDescriptor,null,BitmapFactory.Options().apply{inSampleSize=sample;inPreferredConfig=Bitmap.Config.RGB_565})}
                        }
                    }
                }catch(_:Exception){null}catch(_:OutOfMemoryError){null}
                main.post{
                    val subscribers=inflight.remove(key).orEmpty()
                    if(!closed){
                        if(bitmap!=null){cache.put(key,bitmap);subscribers.forEach{ref->ref.get()?.takeIf{it.tag==key}?.setImageBitmap(bitmap)}}
                        else failed.put(key,true)
                    }
                }
            }
        }catch(_:java.util.concurrent.RejectedExecutionException){
            inflight.remove(key)
            if(attempt<8&&retries[target]!=key){
                retries[target]=key;val ref=WeakReference(target)
                main.postDelayed({
                    val view=ref.get()
                    if(view!=null&&retries[view]==key){retries.remove(view);if(!closed&&view.tag==key&&view.isAttachedToWindow)bind(view,path,modified,size,attempt+1)}
                },100L+attempt*50L)
            }
        }
    }
    fun close(){closed=true;executor.shutdownNow();inflight.clear();retries.clear();cache.evictAll();failed.evictAll();main.removeCallbacksAndMessages(null)}
}
