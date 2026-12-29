package dev.rift.archive

import org.json.JSONObject

object NativeCore {
    init { System.loadLibrary("rift_core") }
    @JvmStatic external fun execute(request: String, elevated: Boolean): String
    @JvmStatic external fun stageFile(fd: Int, destination: String): String
    @JvmStatic external fun copyFd(source: Int, destination: Int): String
    @JvmStatic external fun openReadFd(path:String): Int
    @JvmStatic external fun openDirectoryFd(path:String):Int
}
fun request(op: String, vararg pairs: Pair<String, Any?>): JSONObject =
    JSONObject().put("op", op).apply { pairs.forEach { put(it.first, it.second) } }
fun response(raw: String): JSONObject {
    val obj = JSONObject(raw)
    if (!obj.optBoolean("ok")) throw java.io.IOException(obj.optString("error", "File operation failed"))
    return obj.getJSONObject("data")
}
