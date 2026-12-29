package dev.rift.archive

/** Only expose options the Rust engine actually implements. */
internal enum class ArchiveFormat(val label:String,val suffix:String,val encrypted:Boolean=false,val singleFile:Boolean=false) {
    ZIP("ZIP",".zip",true), SEVEN_Z("7z",".7z",true), TAR("TAR",".tar"),
    TAR_GZ("TAR.GZ",".tar.gz"), TAR_BZ2("TAR.BZ2",".tar.bz2"), TAR_XZ("TAR.XZ",".tar.xz"),
    GZ("GZIP",".gz",singleFile=true), BZ2("BZIP2",".bz2",singleFile=true), XZ("XZ",".xz",singleFile=true);
    val levels:List<Pair<String,Int>> get()=when(this){
        ZIP->listOf("Store (no compression)" to 0,"Fast" to 1,"Balanced" to 6,"High" to 9)
        TAR->listOf("Store (no compression)" to 0)
        SEVEN_Z->listOf("Fast" to 1,"Balanced" to 6,"High" to 9)
        XZ,TAR_XZ->listOf("Fast" to 1,"Balanced" to 3,"High" to 6)
        else->listOf("Fast" to 1,"Balanced" to 6,"High" to 9)
    }
    val description:String get()=when(this){
        ZIP->"Compatible with most archive apps."
        SEVEN_Z->"LZMA2 compression · higher levels use more memory."
        TAR->"Bundles files without compression."
        GZ,BZ2,XZ->"Compresses a single file, not a folder."
        else->"Compressed TAR archive for folders and multiple files."
    }
    fun outputName(name:String):String {
        val clean=name.trim()
        return if(clean.endsWith(suffix,true))clean else clean+suffix
    }
    companion object {
        fun choices(singleRegularFile:Boolean)=entries.filter{!it.singleFile||singleRegularFile}
        fun defaultName(source:String?,directory:Boolean,format:ArchiveFormat):String {
            if(source==null)return "Archive"+format.suffix
            val base=if(directory||format.singleFile)source else source.substringBeforeLast('.',source).ifBlank{source}
            return base+format.suffix
        }
        fun changeName(name:String,previous:ArchiveFormat,next:ArchiveFormat):String =
            next.outputName(if(name.endsWith(previous.suffix,true))name.dropLast(previous.suffix.length) else name)
    }
}
