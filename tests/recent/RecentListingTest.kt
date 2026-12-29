package dev.rift.archive

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.CancellationException

fun main(){
    val root=Files.createTempDirectory("rift-recent-test")
    var checks=0
    fun verify(condition:Boolean,label:String){check(condition){label};checks++}
    fun file(path:Path):Path{
        Files.createDirectories(path.parent)
        Files.write(path,byteArrayOf(1,2,3))
        Files.setLastModifiedTime(path,FileTime.fromMillis(1_000_000))
        return path
    }
    try{
        val primary=Files.createDirectory(root.resolve("primary"))
        val secondary=Files.createDirectory(root.resolve("secondary"))
        val first=file(primary.resolve("Download/alpha.txt"))
        val second=file(secondary.resolve("DCIM/beta.jpg"))
        val unindexed=file(primary.resolve("unindexed.bin"))
        file(primary.resolve(".hidden/inside.txt"))
        file(primary.resolve(".hidden.txt"))
        Files.createSymbolicLink(primary.resolve("link.txt"),second)
        Files.createSymbolicLink(primary.resolve("link-folder"),secondary)
        val dates=mapOf(first.toString() to 5_000_000_000L,second.toString() to 6_000_000_000L)
        val volumes=listOf(primary.toString(),secondary.toString(),primary.toString(),root.resolve("missing").toString())
        val page=RecentListing.scan(volumes,false,dates).page(0)
        verify(page.total==3,"Only ordinary files, no hidden paths, links or duplicate roots")
        verify(page.rows.map{it.name}==listOf("beta.jpg","alpha.txt","unindexed.bin"),"MediaStore dates and unindexed fallback")
        verify(page.rows.all{it.size==3L},"Metadata preserved")
        verify(page.rows.last().path==unindexed.toString(),"Unindexed file path preserved")
        verify(!page.truncated&&page.nextOffset==3,"Complete scan")
        val hidden=RecentListing.scan(volumes,true,dates).page(0)
        verify(hidden.total==5,"Hidden entries opt in")
        repeat(600){file(primary.resolve("bulk/file-${it.toString().padStart(3,'0')}.txt"))}
        val all=RecentListing.scan(volumes,false,dates)
        val p1=all.page(0);val p2=all.page(p1.nextOffset);val p3=all.page(p2.nextOffset);val p4=all.page(p3.nextOffset)
        verify(p1.rows.size==256&&p2.rows.size==256&&p3.rows.size==91&&p4.rows.isEmpty(),"256-row paging, no lost final page")
        verify((p1.rows+p2.rows+p3.rows).map{it.path}.toSet().size==603,"No duplicate or missing page rows")
        verify(p1.rows.first().name=="beta.jpg"&&p1.total==603&&p3.nextOffset==603,"Stable newest-first snapshot")
        verify(all.page(-50).rows==p1.rows&&all.page(Int.MAX_VALUE).rows.isEmpty(),"Offsets clamped")
        val limited=RecentListing.scan(volumes,false,dates,limit=20).page(0)
        verify(limited.truncated&&limited.total<=20,"Bounded enumeration and explicit truncation")
        var cancelChecks=0
        verify(runCatching{RecentListing.scan(volumes,false,dates,cancelled={++cancelChecks>3})}.exceptionOrNull() is CancellationException,"Cancellation")
        verify(runCatching{RecentListing.scan(listOf(root.resolve("absent").toString()),false,emptyMap())}.isFailure,"Missing roots report an error")
        println("Recent listing: $checks assertions passed")
    }finally{
        root.toFile().walkBottomUp().forEach{it.delete()}
    }
}
