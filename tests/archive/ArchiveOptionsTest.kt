package dev.rift.archive

fun main(){
    var n=0
    fun test(ok:Boolean){check(ok){"Assertion ${n+1} failed"};n++}
    val all=ArchiveFormat.choices(true)
    val multiple=ArchiveFormat.choices(false)
    test(all.size==9);test(multiple.size==6)
    test(multiple.none{it.singleFile})
    test(all.filter{it.encrypted}==listOf(ArchiveFormat.ZIP,ArchiveFormat.SEVEN_Z))
    test(ArchiveFormat.TAR.levels.single().second==0)
    test(ArchiveFormat.SEVEN_Z.levels.map{it.second}==listOf(1,6,9))
    test(ArchiveFormat.XZ.levels.maxOf{it.second}==6)
    test(ArchiveFormat.TAR_XZ.levels.maxOf{it.second}==6)
    test(ArchiveFormat.defaultName("sample.txt",false,ArchiveFormat.ZIP)=="sample.zip")
    test(ArchiveFormat.defaultName("sample.txt",false,ArchiveFormat.GZ)=="sample.txt.gz")
    test(ArchiveFormat.defaultName("folder.name",true,ArchiveFormat.ZIP)=="folder.name.zip")
    test(ArchiveFormat.defaultName(".hidden",false,ArchiveFormat.ZIP)==".hidden.zip")
    test(ArchiveFormat.defaultName(null,false,ArchiveFormat.TAR)=="Archive.tar")
    test(ArchiveFormat.changeName("project.tar.gz",ArchiveFormat.TAR_GZ,ArchiveFormat.ZIP)=="project.zip")
    test(ArchiveFormat.changeName("project.TAR.GZ",ArchiveFormat.TAR_GZ,ArchiveFormat.ZIP)=="project.zip")
    test(ArchiveFormat.ZIP.outputName("project.ZIP")=="project.ZIP")
    test(ArchiveFormat.BZ2.outputName("data.txt")=="data.txt.bz2")
    test(ArchiveFormat.ZIP.outputName("  project  ")=="project.zip")
    println("Archive options: $n assertions passed")
}
