package dev.rift.archive

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipFile

/** Use the system PackageInstaller for both APKs and split APK sets. All
 * input is read through Rift's existing read-only, identity-checked URI provider. */
internal object PackageInstalls {
    private const val ACTION_RESULT="dev.rift.archive.INSTALL_RESULT"
    private const val EXTRA_OWN_SESSION="dev.rift.archive.INSTALL_SESSION"
    data class PreparedBundle(val file:File,val entries:List<ApkBundle.Part>)
    private data class Source(val bytes:Long,val open:()->InputStream)

    private fun guardUri(context:Context,uri:Uri){
        if(uri.scheme!="content"||uri.authority!="${context.packageName}.files")throw IOException("Invalid package source")
    }
    private fun source(context:Context,uri:Uri):Source{
        guardUri(context,uri)
        val bytes=context.contentResolver.query(uri,arrayOf(OpenableColumns.SIZE),null,null,null)?.use{
            if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else -1L
        }?:-1L
        if(bytes<=0||bytes>ApkBundle.MAX_BYTES)throw IOException("Invalid or oversized package")
        return Source(bytes){context.contentResolver.openInputStream(uri)?:throw IOException("Cannot read package")}
    }

    fun prepareBundle(context:Context,uri:Uri):PreparedBundle{
        val source=source(context,uri)
        val folder=File(context.cacheDir,"install/"+UUID.randomUUID())
        if(!folder.mkdirs())throw IOException("Cannot prepare APK bundle")
        val file=File(folder,"bundle.apks")
        try{
            source.open().use{input->file.outputStream().use{ApkBundle.copyExact(input,it,source.bytes)}}
            val entries=ZipFile(file).use{ApkBundle.inspect(it)}
            return PreparedBundle(file,entries)
        }catch(e:Exception){folder.deleteRecursively();throw e}
    }

    fun installUris(context:Context,uris:List<Uri>){
        if(uris.isEmpty()||uris.size>ApkBundle.MAX_APKS||uris.distinct().size!=uris.size)throw IOException("Invalid APK selection")
        submit(context,uris.map{source(context,it)})
    }

    fun installBundle(context:Context,bundle:PreparedBundle,chosen:List<ApkBundle.Part>){
        try{
            ApkBundle.selectionError(chosen)?.let{throw IOException(it)}
            if(chosen.any{it !in bundle.entries})throw IOException("APK component changed")
            ZipFile(bundle.file).use{zip->
                val actual=ApkBundle.inspect(zip)
                if(chosen.any{it !in actual})throw IOException("APK bundle changed")
                val sources=chosen.map{part->
                    val entry=zip.getEntry(part.name)?:throw IOException("Missing APK component")
                    Source(part.size){zip.getInputStream(entry)}
                }
                submit(context,sources)
            }
        }finally{bundle.file.parentFile?.deleteRecursively()}
    }

    private fun resultIntent(context:Context,id:Int)=Intent(context,InstallResultReceiver::class.java).setAction(ACTION_RESULT).putExtra(EXTRA_OWN_SESSION,id)

    private fun submit(context:Context,sources:List<Source>){
        if(!context.packageManager.canRequestPackageInstalls())throw IOException("Allow app installs from Rift first")
        var total=0L
        for(source in sources){
            if(source.bytes<=0||source.bytes>ApkBundle.MAX_BYTES-total)throw IOException("APK set exceeds the size limit")
            total+=source.bytes
        }
        val installer=context.packageManager.packageInstaller
        val params=PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply{
            setSize(total)
            if(Build.VERSION.SDK_INT>=31)setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val id=installer.createSession(params)
        var committed=false
        try{
            installer.openSession(id).use{session->
                sources.forEachIndexed{index,source->
                    // The manifest determines base/split identity, not the archive filename.
                    session.openWrite("part-$index.apk",0,source.bytes).use{output->
                        source.open().use{input->ApkBundle.copyExact(input,output,source.bytes)}
                        session.fsync(output)
                    }
                }
                val flags=PendingIntent.FLAG_UPDATE_CURRENT or (if(Build.VERSION.SDK_INT>=31)PendingIntent.FLAG_MUTABLE else 0)
                val callback=PendingIntent.getBroadcast(context,id,resultIntent(context,id),flags)
                session.commit(callback.intentSender)
                committed=true
            }
        }finally{if(!committed)runCatching{installer.abandonSession(id)}}
    }

    fun handleResult(context:Context,intent:Intent){
        if(intent.action!=ACTION_RESULT)return
        val id=intent.getIntExtra(EXTRA_OWN_SESSION,-1)
        if(id<0||intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,id)!=id)return
        val status=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE)
        if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
            @Suppress("DEPRECATION")
            val confirmation=if(Build.VERSION.SDK_INT>=33)intent.getParcelableExtra(Intent.EXTRA_INTENT,Intent::class.java) else intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if(confirmation!=null){
                // MainActivity remains foreground while Android requests confirmation.
                runCatching{context.startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))}.onSuccess{return}
            }
            runCatching{context.packageManager.packageInstaller.abandonSession(id)}
            Toast.makeText(context,"Could not open Android installer. Try again with Rift open.",Toast.LENGTH_LONG).show()
            return
        }
        val message=when(status){
            PackageInstaller.STATUS_SUCCESS->"App installed"
            PackageInstaller.STATUS_FAILURE_ABORTED->"Installation cancelled"
            else->"Installation failed: "+intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty().take(180).ifBlank{"Android rejected the package"}
        }
        Toast.makeText(context,message,Toast.LENGTH_LONG).show()
        val flags=PendingIntent.FLAG_NO_CREATE or (if(Build.VERSION.SDK_INT>=31)PendingIntent.FLAG_MUTABLE else 0)
        PendingIntent.getBroadcast(context,id,resultIntent(context,id),flags)?.cancel()
    }
}

/** Explicit, non-exported callback: only this app's session PendingIntent can invoke it. */
class InstallResultReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent)=PackageInstalls.handleResult(context,intent)
}
