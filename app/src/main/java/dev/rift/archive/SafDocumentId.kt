package dev.rift.archive

import java.util.Locale

/**
 * Stable, volume-relative SAF IDs. Never interpret a caller's ID as an
 * absolute filesystem path. Restricted app-specific locations are blocked
 * before any filesystem access, including case variants on FAT volumes.
 */
internal data class SafDocumentId(val root:String,val parts:List<String>){
    val value:String get()="$root:${parts.joinToString("/")}"
    fun child(name:String):SafDocumentId?=if(name.isEmpty()||name.contains('/'))null else parse(value+(if(parts.isEmpty())"" else "/")+name)
    fun isDescendantOf(parent:SafDocumentId):Boolean=
        root==parent.root&&parts.size>parent.parts.size&&parts.take(parent.parts.size)==parent.parts

    companion object{
        fun parse(value:String):SafDocumentId?{
            if(value.length>8192)return null
            val split=value.indexOf(':')
            if(split<1)return null
            val root=value.substring(0,split)
            if(root.length>64||!root.matches(Regex("[A-Za-z0-9_-]+")))return null
            val tail=value.substring(split+1)
            val parts=if(tail.isEmpty())emptyList()else tail.split('/')
            if(parts.any{it.isEmpty()||it=="."||it==".."||it.contains('\u0000')||it.contains('\\')})return null
            // Rift uses this prefix for temporary copies, imports and archive staging.
            if(parts.any{it.lowercase(Locale.ROOT).startsWith(".rift-")})return null
            val first=parts.firstOrNull()?.lowercase(Locale.ROOT)
            if(first==".android_secure")return null
            if(first=="android"&&parts.getOrNull(1)?.lowercase(Locale.ROOT) in setOf("data","obb","sandbox"))return null
            return SafDocumentId(root,parts)
        }
    }
}
