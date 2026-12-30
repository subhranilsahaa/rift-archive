package dev.rift.archive

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/** Bounded Android binary-XML manifest reader. No code execution or hidden APIs.
 * The Android package installer remains authoritative for signatures and targeting. */
internal object ApkManifest{
    data class Identity(val pkg:String,val version:Long,val split:String?,val configFor:String?,val depends:Set<String>,val abis:Set<String>)
    private const val LIMIT=2*1024*1024
    private fun bad():Nothing=throw IOException("Invalid APK manifest")
    fun read(file:File):Identity=ZipFile(file).use{zip->
        val entry=zip.getEntry("AndroidManifest.xml")?:bad()
        if(entry.size !in 8..LIMIT.toLong())bad()
        val bytes=zip.getInputStream(entry).use{input->
            val data=ByteArray(entry.size.toInt());var pos=0
            while(pos<data.size){val n=input.read(data,pos,data.size-pos);if(n<0)bad();pos+=n}
            if(input.read()!=-1)bad();data
        }
        val abis=LinkedHashSet<String>();val es=zip.entries();var count=0
        while(es.hasMoreElements()){
            if(++count>100_000)throw IOException("APK contains too many entries")
            val name=es.nextElement().name
            if(name.startsWith("lib/")&&name.endsWith(".so"))name.split('/').getOrNull(1)?.takeIf{it.isNotEmpty()}?.let{abis.add(it)}
        }
        parse(bytes,abis)
    }
    fun parse(bytes:ByteArray,abis:Set<String> = emptySet()):Identity{
        val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun u16(o:Int):Int{if(o<0||o>bytes.size-2)bad();return b.getShort(o).toInt() and 65535}
        fun i32(o:Int):Int{if(o<0||o>bytes.size-4)bad();return b.getInt(o)}
        fun uint(o:Int)=i32(o).toLong() and 0xffffffffL
        if(bytes.size<8||u16(0)!=3||u16(2)<8||uint(4)!=bytes.size.toLong())bad()
        var strings:List<String>?=null
        fun str(index:Int):String?=if(index==-1)null else strings?.getOrNull(index)?:bad()
        fun pool(o:Int,end:Int,h:Int):List<String>{
            if(h<28)bad()
            val count=i32(o+8);val flags=i32(o+16);val start=i32(o+20)
            if(count !in 0..100_000||start< h||start>end-o||h.toLong()+count.toLong()*4>start)bad()
            val utf8=(flags and 0x100)!=0
            fun read8(pos:Int):Pair<Int,Int>{
                if(pos>=end)bad();val n=bytes[pos].toInt() and 255
                if((n and 128)==0)return n to pos+1
                if(pos+1>=end)bad();return (((n and 127) shl 8) or (bytes[pos+1].toInt() and 255)) to pos+2
            }
            fun read16(pos:Int):Pair<Int,Int>{
                if(pos>end-2)bad();val n=u16(pos)
                return if((n and 32768)==0)n to pos+2 else {if(pos>end-4)bad();(((n and 32767) shl 16) or u16(pos+2)) to pos+4}
            }
            return (0 until count).map{i->
                val rel=i32(o+h+i*4);if(rel<0||rel>=end-o-start)bad()
                var pos=o+start+rel
                if(utf8){
                    pos=read8(pos).second;val n=read8(pos);pos=n.second
                    if(n.first<0||n.first>end-pos-1)bad()
                    String(bytes,pos,n.first,Charsets.UTF_8)
                }else{
                    val n=read16(pos);pos=n.second
                    if(n.first<0||n.first.toLong()*2>end-pos-2L)bad()
                    String(bytes,pos,n.first*2,Charsets.UTF_16LE)
                }
            }
        }
        var offset=u16(2);var pkg:String?=null;var split:String?=null;var config:String?=null;var version=0L;var major=0L;val depends=LinkedHashSet<String>()
        while(offset<bytes.size){
            if(offset>bytes.size-8)bad()
            val type=u16(offset);val header=u16(offset+2);val size=i32(offset+4)
            if(header<8||size<header||size>bytes.size-offset)bad()
            val end=offset+size
            if(type==1){strings=pool(offset,end,header)}
            if(type==0x0102){
                if(header<16||size<36)bad()
                val ext=offset+header
                if(ext>end-20)bad()
                val tag=str(i32(ext+4))?:bad()
                val attrSize=u16(ext+10);val count=u16(ext+12);val attrStart=u16(ext+8)
                if(attrSize<20||attrStart<20||ext.toLong()+attrStart+count.toLong()*attrSize>end)bad()
                if(tag=="manifest"||tag=="uses-split"){
                    for(n in 0 until count){
                        val a=ext+attrStart+n*attrSize;val ns=str(i32(a));val name=str(i32(a+4))?:bad()
                        val raw=str(i32(a+8));val t=bytes[a+15].toInt() and 0xff;val data=i32(a+16)
                        val value=raw?:if(t==3)str(data) else null
                        val androidNs=ns=="http://schemas.android.com/apk/res/android"
                        if(tag=="manifest"){
                            when{
                                ns==null&&name=="package"->pkg=value
                                ns==null&&name=="split"->split=value?.takeIf{it.isNotBlank()}
                                (ns==null||androidNs)&&name=="configForSplit"->config=value?.takeIf{it.isNotBlank()}
                                androidNs&&name=="versionCode"->version=if(t==0x10||t==0x11)data.toLong() and 0xffffffffL else value?.toLongOrNull()?:bad()
                                androidNs&&name=="versionCodeMajor"->major=if(t==0x10||t==0x11)data.toLong() and 0xffffffffL else value?.toLongOrNull()?:bad()
                            }
                        }else if(androidNs&&name=="name")value?.takeIf{it.isNotBlank()}?.let{depends.add(it)}
                    }
                }
            }
            offset=end
        }
        val packageName=pkg?.takeIf{it.length in 1..255&&it.matches(Regex("[A-Za-z0-9_.]+"))}?:bad()
        return Identity(packageName,(major shl 32) or version,split,config,depends,abis)
    }
    fun selectionError(parts:List<Identity>,supported:List<String>):String?{
        if(parts.isEmpty())return "No APKs selected"
        if(parts.map{it.pkg to it.version}.distinct().size!=1)return "APKs must have the same package and version"
        if(parts.count{it.split==null}!=1)return "Select exactly one base APK"
        val splits=parts.mapNotNull{it.split}
        if(splits.distinct().size!=splits.size)return "Duplicate split identities"
        if(parts.any{part->(part.configFor!=null&&part.configFor !in splits)||part.depends.any{it !in splits}})return "Required feature split missing"
        if(parts.any{it.abis.isNotEmpty()&&it.abis.none{a->a in supported}})return "APK contains only incompatible native libraries"
        return null
    }
}
