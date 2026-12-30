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
        val indexed=RecentListing.indexed(volumes,false,linkedMapOf(
            second.toString() to 6_000_000_000L,first.toString() to 5_000_000_000L,
            primary.resolve("link.txt").toString() to 7_000_000_000L,
            primary.resolve(".hidden/inside.txt").toString() to 8_000_000_000L,
            primary.resolve("missing.txt").toString() to 9_000_000_000L,
            root.resolve("outside.txt").toString() to 10_000_000_000L))
        verify(indexed.page(0).rows.map{it.name}==listOf("beta.jpg","alpha.txt"),"Index preview validates scope, hidden, symlink and missing files")
        verify(indexed.filtered{it.name.endsWith(".jpg")}.total==1,"Filtered preview")
        verify(indexed.prefix(1).size==1&&indexed.indexOf(first.toString())==1,"Preview paging and anchor")
        verify(indexed.including(RecentListing.scan(volumes,false,dates)).total==3,"Index plus unindexed files deduplicates")
        file(primary.resolve("Android/data/private.txt"))
        file(primary.resolve(".rift-stage-test/work.txt"))
        verify(RecentListing.scan(volumes,true,dates).total==5,"Restricted and staging paths never surface")
        repeat(600){file(primary.resolve("bulk/file-${it.toString().padStart(3,'0')}.txt"))}
        var firstPage:RecentListing.Snapshot?=null
        val all=RecentListing.scan(volumes,false,dates,onFirst={firstPage=it})
        verify(firstPage?.total==32&&all.total==603,"Fallback publishes before complete walk")
        verify(RecentListing.scan(volumes,false,dates,accept={it.name.endsWith(".jpg")}).total==1,"MIME-filtered scan")
        var sparseFirst=0
        RecentListing.scan(volumes,false,dates,accept={it.name.endsWith(".jpg")},firstBatchSize=1,onFirst={sparseFirst=it.total})
        verify(sparseFirst==1,"Sparse filter publishes its first match")
        verify(page.rows.all{all.indexOf(it.path)>=0},"Snapshot uses stable path lookup")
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
        // Same filesystem fixture, warmed JVM; compare the old first-result work
        // (complete walk) with the new validated indexed first page. Excludes
        // Android's provider query, UI rendering and phone storage latency.
        repeat(5400){file(primary.resolve("benchmark/file-${it.toString().padStart(5,'0')}.txt"))}
        repeat(2){RecentListing.scan(volumes,false,dates);RecentListing.indexed(volumes,false,dates)}
        val fullTimes=ArrayList<Long>();val firstTimes=ArrayList<Long>()
        repeat(7){
            var t=System.nanoTime();check(RecentListing.scan(volumes,false,dates).total==6003);fullTimes.add(System.nanoTime()-t)
            t=System.nanoTime();check(RecentListing.indexed(volumes,false,dates).total==2);firstTimes.add(System.nanoTime()-t)
        }
        println("Recents fixture (6003 files; 2 indexed): full walk median ${fullTimes.sorted()[3]/1e6} ms; verified preview median ${firstTimes.sorted()[3]/1e6} ms (JVM only)")
    }finally{
        root.toFile().walkBottomUp().forEach{it.delete()}
    }
}
