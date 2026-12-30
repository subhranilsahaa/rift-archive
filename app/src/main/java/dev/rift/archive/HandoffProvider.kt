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
        fun uriFor(context: Context, file: File): Uri=urisFor(context,listOf(file)).first()
        @Synchronized private fun prune(context:Context){
            val prefs=context.getSharedPreferences("rift_handoffs",Context.MODE_PRIVATE)
            val now=System.currentTimeMillis();val editor=prefs.edit()
            prefs.all.forEach{(k,v)->if(now-((v as? String)?.substringBefore('|')?.toLongOrNull()?:0)>StageCleanup.TTL)editor.remove(k)}
            editor.apply()
        }
        @Synchronized
        fun urisFor(context:Context,files:List<File>,mimeHints:List<String> = emptyList()):List<Uri>{
            require(files.isNotEmpty()&&files.size<=PickerContract.MAX_SELECTION)
            val now=System.currentTimeMillis()
            val prefs=context.getSharedPreferences("rift_handoffs",Context.MODE_PRIVATE)
            val editor=prefs.edit()
            prefs.all.forEach { (key,value)->
                val stamp=(value as? String)?.substringBefore('|')?.toLongOrNull()?:0
                if(now-stamp>StageCleanup.TTL)editor.remove(key)
            }
            val result=files.mapIndexed{index,file->
                val canonical=response(NativeCore.execute(request("open","path" to file.absolutePath).toString(),false)).getString("path")
                // New records encode names losslessly, including pipe characters.
                StageCleanup.touchHandoff(context.cacheDir,File(canonical),now)
                val token=UUID.randomUUID().toString()
                val mime=mimeHints.getOrNull(index)?:PickerContract.localMime(file.name)
                val stat=android.system.Os.stat(canonical)
                val record=org.json.JSONObject().put("path",canonical).put("mime",mime).put("size",File(canonical).length()).put("modified",File(canonical).lastModified()).put("device",stat.st_dev).put("inode",stat.st_ino)
                editor.putString(token,"$now|"+record.toString())
                Uri.Builder().scheme("content").authority("${context.packageName}.files").appendPath(token).build()
            }
            if(!editor.commit())throw java.io.IOException("Unable to prepare file access")
            return result
        }

    }
    override fun onCreate():Boolean {context?.let{c->
        val retained=runCatching{File(org.json.JSONObject(c.getSharedPreferences("rift_settings",Context.MODE_PRIVATE).getString("import_recovery",null)?:return@runCatching null).getString("path"))}.getOrNull()
        StageCleanup.schedule(c.cacheDir,if(android.os.Build.VERSION.SDK_INT>=30)c.getExternalFilesDir("archive-stage") else null,retained)
        Thread({prune(c)},"rift-token-cleanup").apply{isDaemon=true;start()}
    };return true}
    private data class Record(val file:File,val mime:String,val device:Long?,val inode:Long?)
    private fun record(uri:Uri):Record{
        val token=uri.pathSegments.singleOrNull()?:throw FileNotFoundException("Invalid file token")
        val value=context!!.getSharedPreferences("rift_handoffs",Context.MODE_PRIVATE)
            .getString(token,null)?:throw FileNotFoundException("Expired or unknown file token")
        val timestamp=value.substringBefore('|').toLongOrNull()?:0
        if(System.currentTimeMillis()-timestamp>StageCleanup.TTL)throw FileNotFoundException("Expired file token")
        val payload=value.substringAfter('|')
        val json=runCatching{org.json.JSONObject(payload)}.getOrNull()
        if(json==null||!json.has("device")||!json.has("inode"))throw FileNotFoundException("Old file token; select it again")
        val path=json.getString("path")
        val actual=response(NativeCore.execute(request("open","path" to path).toString(),false)).getString("path")
        if(actual!=path)throw FileNotFoundException("File location changed")
        val file=File(actual)
        if(json!=null&&(file.length()!=json.optLong("size")||file.lastModified()!=json.optLong("modified")))throw FileNotFoundException("File changed; select it again")
        return Record(file,json?.optString("mime")?.takeIf{it.isNotBlank()}?:PickerContract.localMime(file.name),json?.takeIf{it.has("device")}?.getLong("device"),json?.takeIf{it.has("inode")}?.getLong("inode"))
    }
    private fun file(uri:Uri)=record(uri).file
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor{
        if(mode!="r")throw FileNotFoundException("Read-only")
        val r=record(uri)
        val fd=ParcelFileDescriptor.adoptFd(NativeCore.openReadFd(r.file.absolutePath))
        try{
            val stat=android.system.Os.fstat(fd.fileDescriptor)
            if(r.device!=null&&(stat.st_dev!=r.device||stat.st_ino!=r.inode))throw FileNotFoundException("File identity changed; select it again")
            return fd
        }catch(e:Exception){fd.close();throw e}
    }
    override fun getType(uri:Uri)=record(uri).mime
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor {
        val f = file(uri)
        val cols = projection?.map{it}?.toTypedArray() ?: arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(cols).apply { addRow(cols.map { when(it){OpenableColumns.DISPLAY_NAME->f.name;OpenableColumns.SIZE->f.length();else->null} }.toTypedArray()) }
    }
    override fun insert(uri:Uri, values:ContentValues?):Uri? = throw SecurityException("Read-only")
    override fun update(uri:Uri, values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int = throw SecurityException("Read-only")
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int = throw SecurityException("Read-only")
}
