package dev.rift.archive

import java.io.File
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.UUID

fun main(){
    var n=0
    fun checkIt(ok:Boolean){check(ok){"Assertion ${n+1}"};n++}
    fun fails(block:()->Unit){checkIt(runCatching(block).isFailure)}
    val max="a".repeat(TextTransport.LIMIT)
    checkIt(TextTransport.read(ByteArrayInputStream(max.toByteArray()))==max)
    checkIt(TextTransport.bytes(max).size==TextTransport.LIMIT)
    fails{TextTransport.read(ByteArrayInputStream((max+"b").toByteArray()))}
    fails{TextTransport.read(ByteArrayInputStream(byteArrayOf(0xC3.toByte(),0x28)))}
    fails{TextTransport.bytes(max+"β")}
    checkIt(TextTransport.sha256("abc")=="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    checkIt(TextTransport.read(ByteArrayInputStream("β\u0001\n".toByteArray()))=="β\u0001\n")
    val sandbox=Files.createTempDirectory("rift-prune-test").toFile()
    try{
        val cache=File(sandbox,"cache").apply{mkdirs()}
        val outside=File(sandbox,"outside").apply{mkdirs()}
        val keep=File(outside,"keep").apply{writeText("safe")}
        val now=System.currentTimeMillis()
        val base=File(cache,"handoff").apply{mkdirs()}
        val old=File(base,UUID.randomUUID().toString()).apply{mkdirs()}
        Files.createSymbolicLink(File(old,"escape").toPath(),outside.toPath())
        old.setLastModified(now-StageCleanup.TTL-1000)
        val fresh=File(base,UUID.randomUUID().toString()).apply{mkdirs()}
        val preserved=File(base,"not-a-stage").apply{mkdirs();setLastModified(now-StageCleanup.TTL-1000)}
        val touched=File(base,UUID.randomUUID().toString()).apply{mkdirs()}
        val file=File(touched,"test").apply{writeText("handoff")}
        touched.setLastModified(now-StageCleanup.TTL-1000)
        StageCleanup.touchHandoff(cache,file.canonicalFile,now)
        val archived=File(cache,"archives/"+UUID.randomUUID()).apply{mkdirs();setLastModified(now-StageCleanup.TTL-1000)}
        checkIt(StageCleanup.prune(cache,now)==2)
        checkIt(!old.exists());checkIt(!archived.exists());checkIt(fresh.exists());checkIt(preserved.exists())
        checkIt(file.exists());checkIt(keep.readText()=="safe")
    }finally{sandbox.deleteRecursively()}
    println("Audit policy: $n assertions passed")
}
