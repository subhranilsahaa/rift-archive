package dev.rift.archive

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import android.graphics.drawable.BitmapDrawable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap

/** Bounded decoding/caching off the UI thread. Stale recycled rows never paint. */
class PickerThumbnails {
    private val cache=object:LruCache<String,Bitmap>(12*1024*1024){
        override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount
    }
    private val main=Handler(Looper.getMainLooper())
    private val inflight=ConcurrentHashMap.newKeySet<String>()
    private val executor=ThreadPoolExecutor(2,2,15,TimeUnit.SECONDS,ArrayBlockingQueue<Runnable>(32),backgroundThreadFactory("rift-thumbnail"),ThreadPoolExecutor.AbortPolicy())
    @Volatile private var closed=false
    fun clear(target:ImageView){
        if(target.tag!=null)target.tag=null
        if(target.drawable!=null)target.setImageDrawable(null)
    }
    fun bind(target:ImageView,path:String,modified:Long,size:Long){
        val key="$path|$modified|$size"
        if(target.tag!=key){clear(target);target.tag=key}
        cache.get(key)?.let{if((target.drawable as? BitmapDrawable)?.bitmap!==it)target.setImageBitmap(it);return}
        if(closed||!inflight.add(key))return
        try{
            executor.execute{
                try{
                    if(closed)return@execute
                    if(java.io.File(path).canonicalPath!=path)return@execute
                    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                    android.os.ParcelFileDescriptor.adoptFd(NativeCore.openReadFd(path)).use{BitmapFactory.decodeFileDescriptor(it.fileDescriptor,null,opts)}
                    if(opts.outWidth<=0||opts.outHeight<=0)return@execute
                    var sample=1
                    while(maxOf(opts.outWidth,opts.outHeight)/sample>256 && sample<65536)sample*=2
                    val bitmap=android.os.ParcelFileDescriptor.adoptFd(NativeCore.openReadFd(path)).use{BitmapFactory.decodeFileDescriptor(it.fileDescriptor,null,BitmapFactory.Options().apply{inSampleSize=sample;inPreferredConfig=Bitmap.Config.RGB_565})}?:return@execute
                    if(!closed){cache.put(key,bitmap);main.post{if(!closed&&target.tag==key)target.setImageBitmap(bitmap)}}
                }catch(_:Exception){}catch(_:OutOfMemoryError){}finally{inflight.remove(key)}
            }
        }catch(_:java.util.concurrent.RejectedExecutionException){inflight.remove(key)}
    }
    fun close(){closed=true;executor.shutdownNow();inflight.clear();cache.evictAll();main.removeCallbacksAndMessages(null)}
}
