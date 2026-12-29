package dev.rift.archive

import android.content.ContentResolver
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.MediaStore
import org.json.JSONObject

/**
 * Supplement filesystem birthtimes with Android's indexed DATE_ADDED when
 * available. Unindexed files remain visible through the native filesystem
 * scan. This is deliberately bounded and cached; do not query it on UI thread.
 */
object RecentDates{
    @Volatile private var cached:Pair<Long,JSONObject>?=null
    fun read(context:Context,cancel:CancellationSignal?=null):JSONObject{
        val now=SystemClock.elapsedRealtime()
        cached?.takeIf{now-it.first<10_000}?.let{return JSONObject(it.second.toString())}
        val result=JSONObject()
        try{
            val uri=MediaStore.Files.getContentUri("external")
            val projection=arrayOf(MediaStore.MediaColumns.DATA,MediaStore.MediaColumns.DATE_ADDED)
            val cursor=if(Build.VERSION.SDK_INT>=26){
                val args=Bundle().apply{
                    putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS,arrayOf(MediaStore.MediaColumns.DATE_ADDED))
                    putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION,ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
                    putInt(ContentResolver.QUERY_ARG_LIMIT,10_000)
                }
                context.contentResolver.query(uri,projection,args,cancel)
            }else context.contentResolver.query(uri,projection,null,null,"date_added DESC",cancel)
            cursor?.use{c->
                var count=0
                while(c.moveToNext()&&count++<10_000){
                    cancel?.throwIfCanceled()
                    val path=c.getString(0)?:continue;val added=c.getLong(1)
                    if(path.startsWith("/storage/")&&added>0)result.put(path,added)
                }
            }
        }catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){/* Providers may restrict indexed file visibility. */}
        cached=now to result
        return JSONObject(result.toString())
    }
}
