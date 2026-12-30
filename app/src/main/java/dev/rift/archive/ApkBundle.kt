package dev.rift.archive

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipFile

/** Read-only APK-set inspection. No ZIP member names are ever used as output paths. */
internal object ApkBundle {
    const val MAX_APKS=128
    const val MAX_BYTES=8L*1024*1024*1024
    private const val MAX_ENTRIES=50_000
    data class Part(val name:String,val size:Long)
    private fun lower(s:String)=s.lowercase(Locale.ROOT)
    private fun leaf(p:Part)=lower(p.name.substringAfterLast('/'))
    private fun parent(p:Part)=p.name.substringBeforeLast('/',"")
    private fun base(p:Part)=leaf(p)=="base.apk"||leaf(p)=="base-master.apk"
    private fun standalone(p:Part)=leaf(p)=="universal.apk"||leaf(p).startsWith("standalone-")
    private val knownAbis=listOf("arm64_v8a","armeabi_v7a","x86_64","riscv64","armeabi","x86")
    private val abiPatterns=knownAbis.associateWith{Regex("(?<![a-z0-9])"+it+"(?![a-z0-9])")}
    private fun abi(p:Part):String?{
        val name=leaf(p).replace('-','_')
        return knownAbis.firstOrNull{abiPatterns.getValue(it).containsMatchIn(name)}
    }

    fun inspect(zip:ZipFile):List<Part>{
        val parts=ArrayList<Part>();val names=HashSet<String>()
        var examined=0;var total=0L
        val entries=zip.entries()
        while(entries.hasMoreElements()){
            if(++examined>MAX_ENTRIES)throw IOException("Too many bundle entries")
            val entry=entries.nextElement()
            if(entry.isDirectory||!lower(entry.name).endsWith(".apk"))continue
            val name=entry.name
            if(name.length>1024||name.startsWith("/")||name.contains('\\')||name.any{it.isISOControl()}||
                name.split('/').any{it.isEmpty()||it=="."||it==".."}||!names.add(name))throw IOException("Invalid or duplicate APK member")
            val bytes=entry.size
            if(bytes<=0||bytes>MAX_BYTES-total||parts.size>=MAX_APKS)throw IOException("APK bundle exceeds size or component limit")
            total+=bytes;parts.add(Part(name,bytes))
        }
        if(parts.isEmpty())throw IOException("Bundle contains no APK files")
        return parts.sortedBy{it.name}
    }

    /** Universal APKs are self-contained. Otherwise recommend one recognizable
     * base and its sibling splits, selecting the best available device ABI.
     * Ambiguous multi-variant bundles require explicit component selection. */
    private val densityRegex=Regex("(?<![a-z0-9])(ldpi|mdpi|tvdpi|hdpi|xhdpi|xxhdpi|xxxhdpi)(?![a-z0-9])")
    private fun density(p:Part)=densityRegex.find(leaf(p))?.value
    private fun knownSplit(p:Part)=!base(p)&&!standalone(p)&&(leaf(p).startsWith("split_")||leaf(p).startsWith("config.")||leaf(p).startsWith("base-"))
    private fun supported(abis:List<String>)=abis.map{lower(it).replace('-','_')}.toSet()
    fun defaultSelection(parts:List<Part>,supportedAbis:List<String>):Set<String>{
        if(parts.size==1)return if(knownSplit(parts.single()))emptySet() else setOf(parts.single().name)
        val universal=parts.filter{leaf(it)=="universal.apk"}
        if(universal.size==1)return setOf(universal.single().name)
        val bases=parts.filter(::base)
        if(bases.size!=1)return emptySet()
        val root=bases.single()
        val group=parts.filter{parent(it)==parent(root)&&!standalone(it)}
        val present=group.mapNotNull(::abi).toSet()
        val best=supportedAbis.map{lower(it).replace('-','_')}.firstOrNull{it in present}
        if(present.isNotEmpty()&&best==null)return emptySet()
        if(group.mapNotNull(::density).distinct().size>1)return emptySet()
        val chosen=group.filter{abi(it)==null||abi(it)==best}
        return if(selectionError(chosen,supportedAbis)==null)chosen.mapTo(LinkedHashSet()){it.name} else emptySet()
    }

    fun selectionError(parts:List<Part>,supportedAbis:List<String>?=null):String?{
        if(parts.isEmpty())return "Select at least one APK"
        if(parts.size>MAX_APKS)return "Too many APK components"
        if(parts.count(::base)>1)return "Choose only one base APK"
        if(parts.size==1&&knownSplit(parts.first()))return "A configuration split requires its base APK"
        if(parts.size>1&&parts.count(::base)==0&&parts.all(::knownSplit))return "Select the base APK with its splits"
        val abis=parts.mapNotNull(::abi).distinct();if(abis.size>1)return "Choose one ABI variant"
        if(supportedAbis!=null&&abis.any{it !in supported(supportedAbis)})return "Selected ABI is incompatible with this device"
        if(parts.mapNotNull(::density).distinct().size>1)return "Choose one screen-density variant"
        if(parts.any(::standalone)&&parts.size>1)return "Install a universal or standalone APK by itself"
        if(parts.map{it.name}.toSet().size!=parts.size)return "Duplicate APK components"
        var total=0L
        for(part in parts){if(part.size<=0||part.size>MAX_BYTES-total)return "APK size exceeds the limit";total+=part.size}
        return null
    }

    fun copyExact(input:InputStream,output:OutputStream,expected:Long):Long{
        if(expected<=0||expected>MAX_BYTES)throw IOException("Invalid APK size")
        val buffer=ByteArray(128*1024);var total=0L
        while(true){
            val n=input.read(buffer)
            if(n<0)break
            if(n==0)continue
            if(n.toLong()>expected-total)throw IOException("APK size changed or bundle is corrupt")
            output.write(buffer,0,n);total+=n
        }
        if(total!=expected)throw IOException("Incomplete APK content")
        return total
    }
}
