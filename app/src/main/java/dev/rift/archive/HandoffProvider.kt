package dev.rift.archive

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/**
 * Read-only, non-exported provider. Only freshly minted opaque URI tokens
 * can be used and Android still requires an explicit URI permission grant.
 */
class HandoffProvider : ContentProvider() {
    companion object {
        fun uriFor(context: Context, file: File): Uri {
            val token = UUID.randomUUID().toString()
            val prefs = context.getSharedPreferences("rift_handoffs", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val editor = prefs.edit()
            prefs.all.forEach { (key, value) ->
                val stamp = (value as? String)?.substringBefore('|')?.toLongOrNull() ?: 0
                if (now - stamp > 24 * 60 * 60 * 1000L) editor.remove(key)
            }
            editor.putString(token, "$now|${file.absolutePath}").apply()
            return Uri.Builder().scheme("content").authority("${context.packageName}.files").appendPath(token).build()
        }
    }
    override fun onCreate() = true
    private fun file(uri: Uri): File {
        val token = uri.pathSegments.singleOrNull() ?: throw FileNotFoundException("Invalid file token")
        val value = context!!.getSharedPreferences("rift_handoffs", Context.MODE_PRIVATE)
            .getString(token, null) ?: throw FileNotFoundException("Expired or unknown file token")
        val timestamp = value.substringBefore('|').toLongOrNull() ?: 0
        if (System.currentTimeMillis() - timestamp > 24 * 60 * 60 * 1000L) throw FileNotFoundException("Expired file token")
        val path = value.substringAfter('|')
        return File(response(NativeCore.execute(request("open", "path" to path).toString(), false)).getString("path"))
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri): String {
        val ext = file(uri).extension.lowercase(java.util.Locale.ROOT)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor {
        val f = file(uri)
        val cols = projection?.map{it}?.toTypedArray() ?: arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(cols).apply { addRow(cols.map { when(it){OpenableColumns.DISPLAY_NAME->f.name;OpenableColumns.SIZE->f.length();else->null} }.toTypedArray()) }
    }
    override fun insert(uri:Uri, values:ContentValues?):Uri? = throw SecurityException("Read-only")
    override fun update(uri:Uri, values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int = throw SecurityException("Read-only")
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int = throw SecurityException("Read-only")
}
