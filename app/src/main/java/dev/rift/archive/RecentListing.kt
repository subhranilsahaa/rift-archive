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
        private val ranks=rows.withIndex().associate{it.value.path to it.index}
        val total:Int get()=rows.size
        fun prefix(count:Int)=rows.take(count.coerceAtLeast(0))
        fun indexOf(path:String)=ranks[path]?:-1
        fun sorted(sort:String,descending:Boolean):Snapshot{
            val comparator=when(sort){"name"->compareBy<Row>{it.sortName};"date"->compareBy<Row>{it.modified};"size"->compareBy<Row>{it.size};else->return this}
            return Snapshot(rows.sortedWith((if(descending)comparator.reversed() else comparator).thenBy{it.path}),truncated)
        }
        fun filtered(accept:(Row)->Boolean)=Snapshot(rows.filter(accept),truncated)
        fun including(other:Snapshot)=Snapshot((rows+other.rows).distinctBy{it.path}.sortedWith(order),truncated)
        fun incomplete()=Snapshot(rows,true)
        fun page(offset:Int):Page{
            val start=offset.coerceIn(0,rows.size)
            val end=(start+PAGE_SIZE).coerceAtMost(rows.size)
            return Page(rows.subList(start,end),end,rows.size,truncated)
        }
    }
    private val order=compareByDescending<Row>{it.added}.thenBy{it.sortName}.thenBy{it.path}
    private fun allowed(root:Path,path:Path,hidden:Boolean):Boolean{
        if(path==root||!path.startsWith(root))return false
        val parts=root.relativize(path).map{it.toString()}
        if(parts.any{it.startsWith(".rift-")||(!hidden&&it.startsWith("."))})return false
        return !(parts.size>=2&&parts[0]=="Android"&&parts[1] in setOf("data","obb","sandbox"))
    }
    /** Bounded, validated subset of the OS's date index. Never trust stale paths. */
    fun indexed(roots:List<String>,hidden:Boolean,dates:Map<String,Long>,limit:Int=192,
                cancelled:()->Boolean={false},accept:(Row)->Boolean={true}):Snapshot{
        val scopes=roots.mapNotNull{runCatching{Paths.get(it).toRealPath()}.getOrNull()}.distinct()
        val rows=ArrayList<Row>()
        val seen=HashSet<Path>()
        for((raw,added) in dates){
            if(cancelled())throw CancellationException("Recent listing cancelled")
            if(rows.size>=limit)break
            val path=runCatching{Paths.get(raw)}.getOrNull()?:continue
            if(!path.isAbsolute||path.normalize()!=path||!scopes.any{allowed(it,path,hidden)}||!seen.add(path))continue
            try{
                if(path.toRealPath()!=path)continue
                val meta=Files.readAttributes(path,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)
                if(!meta.isRegularFile)continue
                val modified=(meta.lastModifiedTime().toMillis()/1000).coerceAtLeast(0)
                val created=(meta.creationTime().toMillis()/1000).takeIf{it>0}?:modified
                val row=Row(path.fileName.toString(),path.toString(),meta.size(),modified,maxOf(created,added))
                if(accept(row))rows.add(row)
            }catch(_:IOException){}catch(_:SecurityException){}
        }
        return Snapshot(rows.sortedWith(order),false)
    }
    fun scan(roots:List<String>,hidden:Boolean,addedDates:Map<String,Long>,
             limit:Int=MAX_ENTRIES,cancelled:()->Boolean={false},accept:(Row)->Boolean={true},firstBatchSize:Int=32,onFirst:(Snapshot)->Unit={}):Snapshot{
        require(limit in 1..MAX_ENTRIES)
        data class Folder(val path:Path,val depth:Int,val root:Path)
        val queue=ArrayDeque<Folder>()
        val unique=HashSet<Path>()
        for(raw in roots){
            val path=try{Paths.get(raw).toRealPath()}catch(_:IOException){continue}catch(_:SecurityException){continue}
            if(Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)&&unique.add(path))queue.addLast(Folder(path,0,path))
        }
        if(queue.isEmpty())throw IOException("No accessible storage volumes")
        val rows=ArrayList<Row>()
        var visited=0
        var truncated=false
        var readableRoots=0
        var sentFirst=false
        scan@while(queue.isNotEmpty()){
            if(cancelled())throw CancellationException("Recent listing cancelled")
            val (dir,depth,root)=queue.removeFirst()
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
                        if(!allowed(root,path,hidden))continue
                        val metadata=try{Files.readAttributes(path,BasicFileAttributes::class.java,LinkOption.NOFOLLOW_LINKS)}
                            catch(_:IOException){continue}catch(_:SecurityException){continue}
                        if(metadata.isSymbolicLink)continue
                        if(metadata.isDirectory){queue.addLast(Folder(path,depth+1,root));continue}
                        if(!metadata.isRegularFile)continue
                        val modified=(metadata.lastModifiedTime().toMillis()/1000).coerceAtLeast(0)
                        val created=(metadata.creationTime().toMillis()/1000).takeIf{it>0}?:modified
                        val fullPath=path.toString()
                        val row=Row(name,fullPath,metadata.size(),modified,maxOf(created,addedDates[fullPath]?:0))
                        if(accept(row))rows.add(row)
                        if(!sentFirst&&rows.size>=firstBatchSize){sentFirst=true;onFirst(Snapshot(rows.sortedWith(order),false))}
                    }
                }
            }catch(_:DirectoryIteratorException){truncated=true}catch(_:IOException){truncated=true}catch(_:SecurityException){truncated=true}
            if(visited>=limit&&truncated)break@scan
        }
        if(readableRoots==0)throw IOException("No readable storage volumes")
        // Precompute case-folded names once instead of allocating inside the comparator.
        rows.sortWith(order)
        return Snapshot(rows,truncated)
    }
}
