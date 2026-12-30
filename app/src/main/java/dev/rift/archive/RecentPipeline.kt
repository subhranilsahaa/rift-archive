package dev.rift.archive

import android.content.Context
import android.os.CancellationSignal
import android.os.Process
import java.util.concurrent.CancellationException

/** Publish a small, validated OS-indexed page before any full directory walk.
 * The background snapshot includes unindexed files and provides stable paging. */
internal object RecentPipeline {
    fun load(context:Context,roots:List<String>,hidden:Boolean,signal:CancellationSignal,
             accept:(RecentListing.Row)->Boolean={true},mimeTypes:List<String> = listOf("*/*"),emit:(RecentListing.Snapshot,Boolean)->Unit){
        val cancelled={signal.isCanceled||Thread.currentThread().isInterrupted}
        val indexed=RecentListing.indexed(roots,hidden,RecentDates.preview(context,signal,mimeTypes),limit=64,cancelled=cancelled,accept=accept)
        var first:RecentListing.Snapshot?=indexed.takeIf{it.total>0}
        first?.let{emit(it,false)}
        val priority=Process.getThreadPriority(Process.myTid())
        try{
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val dates=RecentDates.readMap(context,signal)
            val full=RecentListing.scan(roots,hidden,dates,cancelled=cancelled,accept=accept,firstBatchSize=if(mimeTypes.any{it=="*/*"})32 else 1,onFirst={page->
                if(first==null){first=page;emit(page,false)}
            })
            if(cancelled())throw CancellationException("Recent listing cancelled")
            // Preserve verified indexed files outside the bounded traversal.
            emit(if(full.page(0).truncated)full.including(indexed) else full,true)
        }catch(e:Exception){
            if(cancelled())throw e
            val partial=first?:throw e
            emit(partial.incomplete(),true)
        }finally{Process.setThreadPriority(priority)}
    }
}
