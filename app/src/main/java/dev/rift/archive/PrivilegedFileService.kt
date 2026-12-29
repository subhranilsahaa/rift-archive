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
        // or copy the archive to an accessible shared folder first.
        if (JSONObject(request).optString("op").startsWith("archive_"))
            return """{"ok":false,"error":"Archive processing uses local mode. Copy this archive to an accessible folder and switch to Local."}"""
        return NativeCore.execute(request, true)
    }
    override fun openFile(path: String): ParcelFileDescriptor {
        authorize()
        val data = response(NativeCore.execute(request("open", "path" to path).toString(), true))
        return ParcelFileDescriptor.open(File(data.getString("path")), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun destroy() {
        val caller = Binder.getCallingUid()
        if (caller != ownerUid && caller != 0 && caller != 2000) throw SecurityException("Unauthorized caller")
        kotlin.system.exitProcess(0)
    }
}
