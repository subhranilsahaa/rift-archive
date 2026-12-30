package dev.rift.archive

import java.io.File
import java.nio.file.Files
import java.nio.file.FileVisitResult
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/** Only app-owned, UUID-named staging folders; never follow a symbolic link. */
internal object StageCleanup {
    const val TTL=24*60*60*1000L
    private val started=java.util.concurrent.atomic.AtomicBoolean(false)
    fun schedule(cache:File,externalStage:File?=null,retained:File?=null){
        if(started.compareAndSet(false,true))Thread({prune(cache,System.currentTimeMillis(),externalStage,retained)},"rift-stage-cleanup").apply{isDaemon=true;start()}
    }
    fun prune(cache:File,now:Long,externalStage:File?=null,retained:File?=null):Int {
        var removed=0
        for(folder in listOf("handoff","archives","text","install","archive-edits").map{File(cache,it)}+listOfNotNull(externalStage)){
            val root=folder.toPath()
            if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))continue
            runCatching{
                Files.newDirectoryStream(root).use{children->for(child in children){
                    val id=child.fileName.toString()
                    if(child.toFile()!=retained&&runCatching{UUID.fromString(id).toString()==id}.getOrDefault(false)&&
                        Files.isDirectory(child,LinkOption.NOFOLLOW_LINKS)&&
                        now-Files.getLastModifiedTime(child,LinkOption.NOFOLLOW_LINKS).toMillis()>TTL){
                        if(runCatching{deleteStage(child)}.isSuccess)removed++
                    }
                }}
            }
        }
        return removed
    }
    private fun deleteStage(root:Path){
        Files.walkFileTree(root,object:SimpleFileVisitor<Path>(){
            override fun visitFile(file:Path,attrs:BasicFileAttributes):FileVisitResult {
                Files.deleteIfExists(file);return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir:Path,exc:java.io.IOException?):FileVisitResult{
                if(exc!=null)throw exc
                Files.deleteIfExists(dir);return FileVisitResult.CONTINUE
            }
        })
    }
    // A handoff token lasts 24 hours after minting, not after staging began.
    fun touchHandoff(cache:File,canonical:File,now:Long){
        val root=File(cache,"handoff").canonicalFile.toPath()
        val p=canonical.toPath()
        if(!p.startsWith(root)||p.nameCount<=root.nameCount)return
        val folder=root.resolve(p.getName(root.nameCount))
        if(Files.isDirectory(folder,LinkOption.NOFOLLOW_LINKS))runCatching{Files.setLastModifiedTime(folder,java.nio.file.attribute.FileTime.fromMillis(now))}
    }
}
