package dev.rift.archive

import android.app.PendingIntent
import android.app.Activity
import android.app.AlertDialog
import java.lang.ref.WeakReference
import org.json.JSONObject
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
    private val processToken=UUID.randomUUID().toString()
    private var active=WeakReference<Activity>(null)
    private val confirmations=HashMap<Int,Intent>()
    private val prompted=HashSet<Int>()
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    private var promptDialog:AlertDialog?=null
    private var promptId:Int?=null
    private fun dismissPrompt(id:Int?=null){if(id==null||promptId==id){val d=promptDialog;promptDialog=null;promptId=null;d?.dismiss()}}
    private fun records(c:Context)=c.getSharedPreferences("rift_install_sessions",Context.MODE_PRIVATE)
    private fun record(c:Context,id:Int,status:String,message:String="",confirmation:Intent?=null){
        val data=JSONObject().put("state",status).put("message",message).put("time",System.currentTimeMillis()).put("owner",processToken)
        if(confirmation!=null)data.put("confirmation",confirmation.toUri(Intent.URI_INTENT_SCHEME))
        if(!records(c).edit().putString(id.toString(),data.toString()).commit())throw IOException("Cannot record installation state")
    }
    private fun launch(activity:Activity,id:Int,intent:Intent):Boolean=runCatching{
        record(activity,id,"confirming",confirmation=intent);activity.startActivity(intent);true
    }.getOrElse{runCatching{record(activity,id,"pending","Open Android installer to continue",intent)};false}
    fun detach(activity:Activity){if(active.get()===activity){active.clear();dismissPrompt();prompted.clear()}}
    fun resume(activity:Activity){
        active=WeakReference(activity)
        // Android may foreground Rift before delivering the final status broadcast.
        // Let the callback settle before offering continuation; never cover an active installer.
        main.postDelayed({if(active.get()===activity&&!activity.isFinishing&&!activity.isDestroyed)offerPending(activity)},1800)
    }
    private fun offerPending(activity:Activity){
        if(promptDialog?.isShowing==true)return
        val installer=activity.packageManager.packageInstaller
        val sessions=runCatching{installer.mySessions.map{it.sessionId}.toSet()}.getOrDefault(emptySet())
        for((key,value) in records(activity).all){
            val id=key.toIntOrNull()?:continue;val r=runCatching{JSONObject(value as String)}.getOrNull()?:continue
            val state=r.optString("state");val age=System.currentTimeMillis()-r.optLong("time")
            if(state=="preparing"&&r.optString("owner")!=processToken){runCatching{installer.abandonSession(id)};runCatching{record(activity,id,"finished","Interrupted preparation cancelled; retry installation")};continue}
            if(state=="finished"){val msg=r.optString("message");if(msg.isNotBlank())Toast.makeText(activity,msg,Toast.LENGTH_LONG).show();records(activity).edit().remove(key).apply();continue}
            if(age>StageCleanup.TTL){runCatching{installer.abandonSession(id)};records(activity).edit().remove(key).apply();continue}
            if(id !in sessions&&state!="preparing"&&age>3000){records(activity).edit().remove(key).apply();Toast.makeText(activity,"Installation session ended. Check Android for the final result.",Toast.LENGTH_LONG).show();continue}
            if(state in setOf("pending","confirming","submitted")&&id in sessions&&age>7000&&prompted.add(id)){
                val intent=confirmations[id]?:runCatching{Intent.parseUri(r.getString("confirmation"),Intent.URI_INTENT_SCHEME)}.getOrNull()
                val dialog=AlertDialog.Builder(activity).setTitle("Pending app installation").setMessage("Continue Android’s installation confirmation, or cancel the previous session.")
                    .setPositiveButton("Continue"){_,_->if(intent==null||!launch(activity,id,intent)){prompted.remove(id);Toast.makeText(activity,"Confirmation unavailable. Cancel the old session and retry.",Toast.LENGTH_LONG).show()}}
                    .setNegativeButton("Cancel installation"){_,_->runCatching{installer.abandonSession(id)};records(activity).edit().remove(key).apply();confirmations.remove(id);prompted.remove(id)}
                    .setNeutralButton("Later"){_,_->prompted.remove(id)}.create()
                promptId=id;promptDialog=dialog
                dialog.setOnDismissListener{if(promptDialog===dialog){promptDialog=null;promptId=null}}
                dialog.show();break
            }
        }
    }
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
        if(uris.isEmpty()||uris.size>PickerContract.MAX_SELECTION||uris.distinct().size!=uris.size)throw IOException("Invalid APK selection")
        submit(context,uris.map{source(context,it)})
    }

    fun installBundle(context:Context,bundle:PreparedBundle,chosen:List<ApkBundle.Part>){
        try{
            ApkBundle.selectionError(chosen,Build.SUPPORTED_ABIS.toList())?.let{throw IOException(it)}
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
        val stage=File(context.cacheDir,"install/"+UUID.randomUUID())
        if(!stage.mkdirs())throw IOException("Cannot prepare private install workspace")
        try{
        if(stage.usableSpace<total)throw IOException("Not enough free space to verify the APK set")
        val files=sources.mapIndexed{index,source->
            File(stage,"part-$index.apk").also{file->source.open().use{input->file.outputStream().use{out->ApkBundle.copyExact(input,out,source.bytes);out.fd.sync()}}}
        }
        ApkManifest.selectionError(files.map(ApkManifest::read),Build.SUPPORTED_ABIS.toList())?.let{throw IOException(it)}
        val installer=context.packageManager.packageInstaller
        val params=PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply{
            setSize(total)
            if(Build.VERSION.SDK_INT>=31)setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val id=installer.createSession(params)
        var committed=false
        try{
            record(context,id,"preparing")
            installer.openSession(id).use{session->
                files.forEachIndexed{index,file->
                    // The manifest determines base/split identity, not the archive filename.
                    session.openWrite("part-$index.apk",0,file.length()).use{output->
                        file.inputStream().use{input->ApkBundle.copyExact(input,output,file.length())}
                        session.fsync(output)
                    }
                }
                val flags=PendingIntent.FLAG_UPDATE_CURRENT or (if(Build.VERSION.SDK_INT>=31)PendingIntent.FLAG_MUTABLE else 0)
                val callback=PendingIntent.getBroadcast(context,id,resultIntent(context,id),flags)
                record(context,id,"submitted")
                session.commit(callback.intentSender)
                committed=true
            }
        }finally{if(!committed){runCatching{installer.abandonSession(id)};records(context).edit().remove(id.toString()).apply()}}
        }finally{stage.deleteRecursively()}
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
                confirmations[id]=confirmation
                runCatching{record(context,id,"pending","Android confirmation required",confirmation)}
                val activity=active.get()
                if(activity!=null&&!activity.isFinishing&&!activity.isDestroyed){prompted.add(id);if(launch(activity,id,confirmation))return;prompted.remove(id)}
                Toast.makeText(context,"Open Rift to continue installation",Toast.LENGTH_LONG).show()
            }else runCatching{record(context,id,"pending","Confirmation unavailable; cancel and retry")}
            return
        }
        val message=when(status){
            PackageInstaller.STATUS_SUCCESS->"App installed"
            PackageInstaller.STATUS_FAILURE_ABORTED->"Installation cancelled"
            else->"Installation failed: "+intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty().take(180).ifBlank{"Android rejected the package"}
        }
        confirmations.remove(id);prompted.remove(id);dismissPrompt(id)
        runCatching{record(context,id,"finished",message)}
        if(active.get()!=null){Toast.makeText(context,message,Toast.LENGTH_LONG).show();records(context).edit().remove(id.toString()).apply()}
        val flags=PendingIntent.FLAG_NO_CREATE or (if(Build.VERSION.SDK_INT>=31)PendingIntent.FLAG_MUTABLE else 0)
        PendingIntent.getBroadcast(context,id,resultIntent(context,id),flags)?.cancel()
    }
}

/** Explicit, non-exported callback: only this app's session PendingIntent can invoke it. */
class InstallResultReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent)=PackageInstalls.handleResult(context,intent)
}
