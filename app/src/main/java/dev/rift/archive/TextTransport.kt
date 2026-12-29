package dev.rift.archive

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Bounded UTF-8 payloads, sent as descriptors rather than Binder JSON strings. */
internal object TextTransport {
    const val LIMIT=256*1024
    fun read(input:InputStream):String {
        val out=ByteArrayOutputStream()
        val chunk=ByteArray(8192)
        while(true){
            val n=input.read(chunk,0,minOf(chunk.size,LIMIT+1-out.size()))
            if(n<0)break
            if(n==0)continue
            out.write(chunk,0,n)
            if(out.size()>LIMIT)throw IOException("Text editor supports UTF-8 files up to 256 KiB")
        }
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(out.toByteArray())).toString()
    }
    fun bytes(text:String):ByteArray {
        val encoded=Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(text))
        if(encoded.remaining()>LIMIT)throw IOException("Text editor supports UTF-8 files up to 256 KiB")
        return ByteArray(encoded.remaining()).also{encoded.get(it)}
    }
    fun sha256(text:String):String=MessageDigest.getInstance("SHA-256").digest(bytes(text)).joinToString(""){"%02x".format(it.toInt() and 255)}
}
