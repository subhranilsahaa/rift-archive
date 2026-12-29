package dev.rift.archive

import android.os.Process
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/** Speculative index warmup and image decoding yield CPU to render/input work.
 * Listing, search requests, copy, move and archive operations keep their normal priority. */
internal fun backgroundThreadFactory(label:String):ThreadFactory{
    val serial=AtomicInteger(0)
    return ThreadFactory{job->Thread({
        runCatching{Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)}
        job.run()
    },"$label-${serial.incrementAndGet()}")}
}
