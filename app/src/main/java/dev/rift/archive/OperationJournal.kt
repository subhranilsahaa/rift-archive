package dev.rift.archive

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Local recovery information, never credentials or archive passwords. */
internal object OperationJournal{
    private val process=UUID.randomUUID().toString()
    private fun prefs(c:Context)=c.getSharedPreferences("rift_operation_journal",Context.MODE_PRIVATE)
    fun begin(c:Context,label:String):String?{
        val id=UUID.randomUUID().toString()
        val r=JSONObject().put("label",label).put("state","running").put("process",process).put("time",System.currentTimeMillis())
        return if(prefs(c).edit().putString(id,r.toString()).commit())id else null
    }
    fun finish(c:Context,id:String?,success:Boolean){
        if(id==null)return
        val p=prefs(c);val r=runCatching{JSONObject(p.getString(id,null)?:return)}.getOrNull()?:return
        r.put("state",if(success)"complete" else "failed");p.edit().putString(id,r.toString()).commit()
    }
    fun delivered(c:Context,id:String?){if(id!=null)prefs(c).edit().remove(id).apply()}
    fun recovery(c:Context):List<String>{
        val p=prefs(c);val out=ArrayList<String>();val e=p.edit()
        for((id,value) in p.all){
            val r=runCatching{JSONObject(value as String)}.getOrNull()
            if(r==null||System.currentTimeMillis()-r.optLong("time")>7*StageCleanup.TTL){e.remove(id);continue}
            if(r.optString("state")=="running"&&r.optString("process")==process)continue
            val message=when(r.optString("state")){"complete"->"Completed";"failed"->"Failed";else->"Interrupted"}
            out.add("${r.optString("label")}: $message");e.remove(id)
        }
        e.apply();return out
    }
    private fun draftFile(c:Context)=AtomicFile(File(c.cacheDir,"rift-text-draft.json"))
    data class Draft(val path:String,val digest:String,val text:String)
    /** Only the ordinary text editor checkpoints, in app-private cache. */
    fun saveDraft(c:Context,d:Draft){
        if(d.text.toByteArray(Charsets.UTF_8).size>262144)return
        val file=draftFile(c);var output:java.io.FileOutputStream?=null
        try{output=file.startWrite();output.write(JSONObject().put("path",d.path).put("digest",d.digest).put("text",d.text).put("time",System.currentTimeMillis()).toString().toByteArray(Charsets.UTF_8));file.finishWrite(output)}
        catch(_:Exception){output?.let{file.failWrite(it)}}
    }
    fun readDraft(c:Context):Draft?=runCatching{
        val file=draftFile(c);if(file.baseFile.length()>2*1024*1024)return null
        val r=JSONObject(file.readFully().toString(Charsets.UTF_8))
        if(System.currentTimeMillis()-r.optLong("time")>StageCleanup.TTL){file.delete();return null}
        Draft(r.getString("path"),r.getString("digest"),r.getString("text"))
    }.getOrNull()
    fun clearDraft(c:Context){draftFile(c).delete()}
}
