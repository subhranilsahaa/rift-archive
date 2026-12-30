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
    @Volatile private var cached:Pair<Long,Map<String,Long>>?=null
    fun invalidate(){cached=null}
    fun read(context:Context,cancel:CancellationSignal?=null):JSONObject=JSONObject(readMap(context,cancel))
    fun readMap(context:Context,cancel:CancellationSignal?=null):Map<String,Long>{
        val now=SystemClock.elapsedRealtime()
        cancel?.throwIfCanceled()
        cached?.takeIf{now-it.first<10_000}?.let{return it.second}
        val result=query(context,cancel,10_000)
        return java.util.Collections.unmodifiableMap(result).also{cached=now to it}
    }
    internal fun preview(context:Context,cancel:CancellationSignal,mimeTypes:List<String> = listOf("*/*")):Map<String,Long> = query(context,cancel,512,mimeTypes)
    private fun query(context:Context,cancel:CancellationSignal?,limit:Int,mimeTypes:List<String> = listOf("*/*")):Map<String,Long>{
        val result=LinkedHashMap<String,Long>()
        try{
            val uri=MediaStore.Files.getContentUri("external")
            val projection=arrayOf(MediaStore.MediaColumns.DATA,MediaStore.MediaColumns.DATE_ADDED)
            val cursor=if(Build.VERSION.SDK_INT>=26){
                val args=Bundle().apply{
                    putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS,arrayOf(MediaStore.MediaColumns.DATE_ADDED))
                    putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION,ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
                    putInt(ContentResolver.QUERY_ARG_LIMIT,limit)
                    if(mimeTypes.isNotEmpty()&&mimeTypes.none{it=="*/*"}){
                        putString(ContentResolver.QUERY_ARG_SQL_SELECTION,mimeTypes.joinToString(" OR "){if(it.endsWith("/*"))"mime_type LIKE ?" else "mime_type = ?"})
                        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,mimeTypes.map{if(it.endsWith("/*"))it.removeSuffix("*")+"%" else it}.toTypedArray())
                    }
                }
                context.contentResolver.query(uri,projection,args,cancel)
            }else context.contentResolver.query(uri,projection,null,null,"date_added DESC",cancel)
            cursor?.use{c->
                var count=0
                while(c.moveToNext()&&count++<limit){
                    cancel?.throwIfCanceled()
                    val path=c.getString(0)?:continue;val added=c.getLong(1)
                    if(path.startsWith("/storage/")&&added>0)result[path]=added
                }
            }
        }catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){/* Providers may restrict indexed file visibility. */}
        return result
    }
}
