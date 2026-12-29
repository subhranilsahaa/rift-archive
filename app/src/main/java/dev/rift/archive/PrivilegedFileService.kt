package dev.rift.archive

import android.content.Context
import android.os.Binder
import android.os.ParcelFileDescriptor
import org.json.JSONObject
import java.io.File

/**
 * Shizuku v13 UserService. It is a Binder, not an exported Android Service.
 * The service accepts only its owning application's UID. The native core
 * independently confines privileged file paths to shared storage.
 */
class PrivilegedFileService(context: Context) : IFileService.Stub() {
    private val ownerUid = context.applicationInfo.uid
    private fun authorize() {
        if (Binder.getCallingUid() != ownerUid) throw SecurityException("Unauthorized caller")
    }
    override fun execute(request: String): String {
        authorize()
        // Never allow parsing an untrusted archive under shell/root. Use local mode
        // or stage a read-only file descriptor in the ordinary app process.
        if (JSONObject(request).optString("op").let{it.startsWith("archive_")||it.startsWith("picker_")})
            return """{"ok":false,"error":"Archive processing must run in the unprivileged app process."}"""
        if(JSONObject(request).optString("op") in setOf("read_text","write_text"))
            return """{"ok":false,"error":"Text files must use descriptor transport in Shizuku mode."}"""
        return NativeCore.execute(request, true)
    }
    override fun openFile(path: String): ParcelFileDescriptor {
        authorize()
        val data = response(NativeCore.execute(request("open", "path" to path).toString(), true))
        return ParcelFileDescriptor.adoptFd(NativeCore.openReadFd(data.getString("path")))
    }
    override fun writeText(path:String,originalSha256:String,text:ParcelFileDescriptor):String {
        // The descriptor is closed even when authorization or decoding fails.
        ParcelFileDescriptor.AutoCloseInputStream(text).use{input->
            authorize()
            val content=TextTransport.read(input)
            return NativeCore.execute(request("write_text","path" to path,"original_sha256" to originalSha256,"text" to content).toString(),true)
        }
    }
    override fun destroy() {
        val caller = Binder.getCallingUid()
        if (caller != ownerUid && caller != 0 && caller != 2000) throw SecurityException("Unauthorized caller")
        kotlin.system.exitProcess(0)
    }
}
