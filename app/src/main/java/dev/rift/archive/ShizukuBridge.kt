package dev.rift.archive

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import rikka.shizuku.Shizuku
import java.io.IOException

class ShizukuBridge(private val context: Context, private val changed: () -> Unit) {
    @Volatile private var remote: IFileService? = null
    @Volatile private var binding = false
    private var lastError: String? = null
    val active get() = remote?.asBinder()?.isBinderAlive == true
    val available get() = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() && Shizuku.getVersion() >= 13 }.getOrDefault(false)
    val permitted get() = available && runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
    private val args = Shizuku.UserServiceArgs(ComponentName(context, PrivilegedFileService::class.java))
        .processNameSuffix("file_engine").daemon(false).debuggable(false).version(BuildConfig.VERSION_CODE)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            remote = IFileService.Stub.asInterface(service)
            binding = false; lastError = null
            changed()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            remote = null; binding = false; changed()
        }
    }
    private val received = Shizuku.OnBinderReceivedListener { lastError = null; changed() }
    private val dead = Shizuku.OnBinderDeadListener { remote = null; binding = false; lastError = null; changed() }
    private val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == 301) {
            if (result == PackageManager.PERMISSION_GRANTED) connect()
            else { lastError = "Permission denied"; changed() }
        }
    }
    fun register() {
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(permission)
    }
    fun status(): String = when {
        active -> "Connected · ${runCatching { if (Shizuku.getUid() == 0) "root" else "ADB shell" }.getOrDefault("service")}"
        binding -> "Connecting…"
        lastError != null -> lastError!!
        !available -> "Start Shizuku 13+"
        !permitted -> "Permission needed"
        else -> "Ready to connect"
    }
    fun connect() {
        if (!available) { lastError = "Start Shizuku 13+ first"; changed(); return }
        if (!permitted) {
            runCatching { Shizuku.requestPermission(301) }.onFailure { lastError = it.message; changed() }
            return
        }
        if (active || binding) return
        binding = true; lastError = null; changed()
        runCatching { Shizuku.bindUserService(args, connection) }.onFailure {
            binding = false; lastError = it.message ?: "Connection failed"; changed()
        }
    }
    fun execute(req: String): String = remote?.execute(req) ?: throw IOException("Shizuku disconnected; reconnect first")
    fun openFile(path: String): ParcelFileDescriptor = remote?.openFile(path) ?: throw IOException("Shizuku disconnected")
    fun writeText(path:String,originalSha256:String,text:ParcelFileDescriptor):String =
        remote?.writeText(path,originalSha256,text) ?: throw IOException("Shizuku disconnected")
    fun close() {
        Shizuku.removeBinderReceivedListener(received)
        Shizuku.removeBinderDeadListener(dead)
        Shizuku.removeRequestPermissionResultListener(permission)
        if (binding || active) runCatching { Shizuku.unbindUserService(args, connection, true) }
        remote = null; binding = false
    }
}
