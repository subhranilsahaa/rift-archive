package dev.rift.archive

fun main(){
    val root=checkNotNull(SafDocumentId.parse("primary:"))
    val dir=checkNotNull(root.child("Download"))
    val file=checkNotNull(dir.child("Notes বাংলা #1.pdf"))
    check(root.value=="primary:")
    check(file.value=="primary:Download/Notes বাংলা #1.pdf")
    check(SafDocumentId.parse(file.value)==file)
    check(file.isDescendantOf(dir)&&file.isDescendantOf(root)&&!dir.isDescendantOf(dir))
    check(!file.isDescendantOf(checkNotNull(SafDocumentId.parse("primary:Down"))))
    check(!file.isDescendantOf(checkNotNull(SafDocumentId.parse("volume-1234-abcd:"))))
    check(SafDocumentId.parse("primary:Android/media/photo.jpg")!=null)
    check(SafDocumentId.parse("primary:notes/Android/data/file")!=null)
    check(SafDocumentId.parse("volume-a123-b234:Documents/name:version.txt")!=null)
    for(id in listOf("","primary","/data:","primary:/data","primary:..","primary:foo/../bar","primary:foo//bar","primary:foo/","primary:foo/./bar","primary:foo\\bar","primary:foo\u0000bar","primary:Android/data","primary:ANDROID/ObB/split.apk","primary:android/sandbox/private","primary:.android_secure/private","primary:Android/Data/a","primary:"+"x".repeat(8200))){
        check(SafDocumentId.parse(id)==null){"Allowed unsafe ID: "+id}
    }
    check(dir.child("..")==null)
    check(dir.child("nested/file")==null)
    check(SafDocumentId.parse("primary:.rift-stage-a/private.txt")==null)
    check(SafDocumentId.parse("primary:Documents/.RIFT-import-a/secret")==null)
    check(root.child("Android")?.child("data")==null)
    val a="a".repeat(64);val b="b".repeat(64)
    val bound=file.withIdentity(a)
    check(SafDocumentId.parse(bound.value)==bound)
    check(bound.matchesIdentity(a)&&!bound.matchesIdentity(b))
    check(!file.matchesIdentity(a)) // legacy non-root grants are retired
    check(root.matchesIdentity(a))
    check(dir.withIdentity(a).child("note")?.identity==null)
    check(bound.isDescendantOf(dir.withIdentity(b)))
    check(SafDocumentId.parse("primary@invalid:Download")==null)
    println("SAF path, identity, volume, restricted-directory and descendant policy: 38 assertions passed")
}
