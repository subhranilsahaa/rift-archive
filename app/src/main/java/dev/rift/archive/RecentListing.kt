package dev.rift.archive

import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * Ordinary browser Recent files: a bounded platform filesystem listing.
 * No JNI-sized date-map serialization or simultaneous native recursive
 * snapshot; the native engine still owns file operations and indexed search.
 * Unindexed files are included. One immutable result supplies all pages.
 */
internal object RecentListing {
    const val MAX_ENTRIES=50_000
    const val PAGE_SIZE=256
    data class Row(val name:String,val path:String,val size:Long,val modified:Long,val added:Long){
        internal val sortName=name.lowercase(Locale.ROOT)
    }
    data class Page(val rows:List<Row>,val nextOffset:Int,val total:Int,val truncated:Boolean)
    class Snapshot internal constructor(private val rows:List<Row>,private val truncated:Boolean){
        fun page(offset:Int):Page{
            val start=offset.coerceIn(0,rows.size)
            val end=(start+PAGE_SIZE).coerceAtMost(rows.size)
            return Page(rows.subList(start,end),end,rows.size,truncated)
        }
    }
    fun scan(roots:List<String>,hidden:Boolean,addedDates:Map<String,Long>,
             limit:Int=MAX_ENTRIES,cancelled:()->Boolean={false}):Snapshot{
        require(limit in 1..MAX_ENTRIES)
        val queue=ArrayDeque<Pair<Path,Int>>()
        val unique=HashSet<Path>()
        for(raw in roots){
            val path=try{Paths.get(raw).toRealPath()}catch(_:IOException){continue}catch(_:SecurityException){continue}
            if(Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)&&unique.add(path))queue.addLast(path to 0)
        }
        if(queue.isEmpty())throw IOException("No accessible storage volumes")
        val rows=ArrayList<Row>()
        var visited=0
        var truncated=false
        var readableRoots=0
        scan@while(queue.isNotEmpty()){
            if(cancelled())throw CancellationException("Recent listing cancelled")
            val (dir,depth)=queue.removeFirst()
            if(depth>=100){truncated=true;continue}
            if(!Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS))continue
            try{
                Files.newDirectoryStream(dir).use{entries->
                    if(depth==0)readableRoots++
                    for(path in entries){
                        if(cancelled())throw CancellationException("Recent listing cancelled")
                        if(visited>=limit){truncated=true;break}
                        visited++
                        val name=path.fileName?.toString()?:continue
                        if(!hidden&&name.startsWith("."))continue
                        val metadata=try{Files.readAttributes(path,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)}
                            catch(_:IOException){continue}catch(_:SecurityException){continue}
                        if(metadata.isSymbolicLink)continue
                        if(metadata.isDirectory){queue.addLast(path to depth+1);continue}
                        if(!metadata.isRegularFile)continue
                        val modified=(metadata.lastModifiedTime().toMillis()/1000).coerceAtLeast(0)
                        val created=(metadata.creationTime().toMillis()/1000).takeIf{it>0}?:modified
                        val fullPath=path.toString()
                        rows.add(Row(name,fullPath,metadata.size(),modified,maxOf(created,addedDates[fullPath]?:0)))
                    }
                }
            }catch(_:DirectoryIteratorException){truncated=true}catch(_:IOException){truncated=true}catch(_:SecurityException){truncated=true}
            if(visited>=limit&&truncated)break@scan
        }
        if(readableRoots==0)throw IOException("No readable storage volumes")
        // Precompute case-folded names once instead of allocating inside the comparator.
        rows.sortWith(compareByDescending<Row>{it.added}.thenBy{it.sortName}.thenBy{it.path})
        return Snapshot(rows,truncated)
    }
}
