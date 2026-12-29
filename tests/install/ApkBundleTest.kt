package dev.rift.archive

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

fun main(){
    val temp=java.nio.file.Files.createTempDirectory("rift-install-test").toFile()
    var checks=0
    fun verify(ok:Boolean,message:String){check(ok){message};checks++}
    fun archive(vararg names:String):File{
        val out=File.createTempFile("set-",".apks",temp)
        ZipOutputStream(out.outputStream()).use{zip->
            names.forEach{name->zip.putNextEntry(ZipEntry(name));zip.write(byteArrayOf(1,2,3));zip.closeEntry()}
        }
        return out
    }
    fun parts(vararg names:String)=ZipFile(archive(*names)).use{ApkBundle.inspect(it)}
    try{
        val p=parts("base.apk","split_config.arm64_v8a.apk","split_config.x86_64.apk","split_config.en.apk","split_config.xxhdpi.apk","toc.pb")
        verify(p.size==5,"Only APK components")
        val arm=ApkBundle.defaultSelection(p,listOf("arm64-v8a","armeabi-v7a"))
        verify(arm==setOf("base.apk","split_config.arm64_v8a.apk","split_config.en.apk","split_config.xxhdpi.apk"),"Compatible ARM split recommendation")
        val x86=ApkBundle.defaultSelection(p,listOf("x86_64","x86"))
        verify("split_config.x86_64.apk" in x86&&"split_config.arm64_v8a.apk" !in x86,"Compatible x86 split")
        verify(ApkBundle.selectionError(p.filter{it.name in arm})==null,"Valid split selection")
        val universal=parts("universal.apk","splits/base-master.apk","splits/base-arm64_v8a.apk")
        verify(ApkBundle.defaultSelection(universal,listOf("arm64-v8a"))==setOf("universal.apk"),"Universal recommended by itself")
        verify(ApkBundle.selectionError(universal)!=null,"Do not mix universal and splits")
        val sets=parts("v1/base.apk","v2/base.apk","v1/lang.apk")
        verify(ApkBundle.defaultSelection(sets,emptyList()).isEmpty(),"Ambiguous multiple base sets require explicit choice")
        verify(ApkBundle.selectionError(sets)!=null,"Reject two known bases")
        val nested=parts("splits/base-master.apk","splits/base-arm64_v8a.apk","splits/base-en.apk","standalones/standalone-x86.apk")
        verify(ApkBundle.defaultSelection(nested,listOf("arm64-v8a"))==setOf("splits/base-master.apk","splits/base-arm64_v8a.apk","splits/base-en.apk"),"Bundletool sibling split set")
        verify(ApkBundle.defaultSelection(parts("app.apk"),emptyList())==setOf("app.apk"),"Single APK in APKS")
        verify(ApkBundle.selectionError(emptyList())!=null,"Empty selection rejected")
        verify(runCatching{parts("../evil.apk")}.isFailure,"Traversal entry rejected")
        verify(runCatching{parts("/absolute.apk")}.isFailure,"Absolute entry rejected")
        verify(runCatching{parts("readme.txt")}.isFailure,"No APK rejected")
        verify(runCatching{parts(*Array(129){"part-$it.apk"})}.isFailure,"APK component limit enforced")
        val bytes=ByteArray(300_000){(it%251).toByte()};val out=ByteArrayOutputStream()
        verify(ApkBundle.copyExact(ByteArrayInputStream(bytes),out,bytes.size.toLong())==bytes.size.toLong()&&out.toByteArray().contentEquals(bytes),"Exact bounded streaming copy")
        verify(runCatching{ApkBundle.copyExact(ByteArrayInputStream(bytes),ByteArrayOutputStream(),bytes.size.toLong()-1)}.isFailure,"Reject larger than advertised")
        verify(runCatching{ApkBundle.copyExact(ByteArrayInputStream(bytes),ByteArrayOutputStream(),bytes.size.toLong()+1)}.isFailure,"Reject incomplete APK")
        println("APK/APKS package inspection: $checks assertions passed")
    }finally{temp.deleteRecursively()}
}
