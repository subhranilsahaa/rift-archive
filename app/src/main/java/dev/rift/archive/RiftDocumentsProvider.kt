package dev.rift.archive

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale

/**
 * Read-only source in Android's system Files picker. The manifest requires
 * MANAGE_DOCUMENTS for discovery; a third party gets only Android's explicit
 * document/tree URI grants. Never use Shizuku, app-private files, archive
 * staging locations or an externally supplied absolute path.
 */
class RiftDocumentsProvider:DocumentsProvider(){
    private data class Volume(val id:String,val file:File,val summary:String)
    private data class Entry(val id:SafDocumentId,val file:File,val stat:StructStat){
        val directory:Boolean get()=OsConstants.S_ISDIR(stat.st_mode)
        val mime:String get()=if(directory)Document.MIME_TYPE_DIR else PickerContract.localMime(file.name)
    }

    companion object{
        private val rootColumns=arrayOf(Root.COLUMN_ROOT_ID,Root.COLUMN_DOCUMENT_ID,Root.COLUMN_TITLE,Root.COLUMN_SUMMARY,Root.COLUMN_FLAGS,Root.COLUMN_ICON,Root.COLUMN_MIME_TYPES,Root.COLUMN_AVAILABLE_BYTES)
        private val docColumns=arrayOf(Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE,Document.COLUMN_FLAGS,Document.COLUMN_SIZE,Document.COLUMN_LAST_MODIFIED)
        private var lastPermission:Boolean?=null
        private val observed=java.util.Collections.synchronizedSet(LinkedHashSet<android.net.Uri>())
        private fun observe(uri:android.net.Uri){synchronized(observed){if(observed.size>=96)observed.remove(observed.first());observed.add(uri)}}
        private fun authority(context:Context)="${context.packageName}.documents"
        private fun rootsUri(context:Context)=DocumentsContract.buildRootsUri(authority(context))

        @Suppress("DEPRECATION")
        internal fun hasStorage(context:Context):Boolean=
            if(Build.VERSION.SDK_INT>=30)Environment.isExternalStorageManager()
            else context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED

        /** Notify DocumentsUI after the user grants/revokes local access.
         * No repeated root invalidation during normal activity focus changes. */
        internal fun storageChanged(context:Context){
            // Notify root observers in addition to matching child-directory observers.
            runCatching{context.contentResolver.notifyChange(rootsUri(context),null)}
            val uris=synchronized(observed){observed.toList()};uris.forEach{uri->runCatching{context.contentResolver.notifyChange(uri,null)}}
        }
        @Synchronized internal fun permissionChanged(context:Context,allowed:Boolean){
            if(lastPermission==allowed)return
            lastPermission=allowed
            runCatching{context.contentResolver.notifyChange(rootsUri(context),null)}
        }
    }

    private val app:Context get()=requireNotNull(context)
    @Suppress("DEPRECATION")
    override fun onCreate():Boolean{
        val c=context?:return false
        // Volumes may mount/eject while Android's file picker is already open.
        val filter=IntentFilter().apply{
            addAction(Intent.ACTION_MEDIA_MOUNTED);addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT);addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);addDataScheme("file")
        }
        val receiver=object:BroadcastReceiver(){
            override fun onReceive(context:Context,intent:Intent){context.contentResolver.notifyChange(rootsUri(context),null)}
        }
        runCatching{
            if(Build.VERSION.SDK_INT>=33)c.registerReceiver(receiver,filter,Context.RECEIVER_EXPORTED)
            else c.registerReceiver(receiver,filter)
        }
        return true
    }

    @Suppress("DEPRECATION")
    private fun volumes():List<Volume>{
        if(!hasStorage(app))return emptyList()
        val result=ArrayList<Volume>()
        runCatching{Environment.getExternalStorageDirectory().canonicalFile}.getOrNull()
            ?.takeIf{it.isDirectory&&it.canRead()}?.let{result.add(Volume("primary",it,"Internal shared storage"))}
        // The OS supplies app-specific directories on mounted removable volumes.
        // Derive only their public volume root; never expose the private path.
        app.getExternalFilesDirs(null).filterNotNull().drop(1).forEach{dir->
            val root=runCatching{File(dir.absolutePath.substringBefore("/Android/data/")).canonicalFile}.getOrNull()
            if(root!=null&&root.parent=="/storage"&&root.name.matches(Regex("[A-Fa-f0-9]{4}-[A-Fa-f0-9]{4}"))&&root.isDirectory&&root.canRead()&&result.none{it.file==root}){
                result.add(Volume("volume-${root.name.lowercase(Locale.ROOT)}",root,"Removable storage · ${root.name}"))
            }
        }
        return result
    }

    private fun fingerprint(stat:StructStat):String{
        // Directory grants follow the same inode as children are added. A
        // file grant is version-bound and becomes invalid after replacement/edit.
        val key=if(OsConstants.S_ISDIR(stat.st_mode))"d:${stat.st_dev}:${stat.st_ino}" else "f:${stat.st_dev}:${stat.st_ino}:${stat.st_size}:${stat.st_mtime}:${stat.st_ctime}"
        val hex="0123456789abcdef";val bytes=java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return buildString(64){for(b in bytes){val n=b.toInt() and 255;append(hex[n ushr 4]);append(hex[n and 15])}}
    }
    private fun missing():Nothing=throw FileNotFoundException("Document unavailable")
    private fun parse(id:String)=SafDocumentId.parse(id)?:missing()
    private fun resolve(id:SafDocumentId,volume:Volume):Entry{
        if(id.root!=volume.id)missing()
        val file=id.parts.fold(volume.file){parent,name->File(parent,name)}
        // Both the document and all its ancestors must resolve exactly to the
        // path assembled under this OS-provided volume. Reject symlinks.
        val stat=try{
            if(file.canonicalPath!=file.absolutePath||!file.canRead())missing()
            Os.lstat(file.absolutePath)
        }catch(e:Exception){missing()}
        if(!OsConstants.S_ISDIR(stat.st_mode)&&!OsConstants.S_ISREG(stat.st_mode))missing()
        if(!id.matchesIdentity(fingerprint(stat)))missing()
        return Entry(id,file,stat)
    }
    private fun volumeFor(id:SafDocumentId)=volumes().firstOrNull{it.id==id.root}?:missing()
    private fun resolve(id:String):Entry{val parsed=parse(id);return resolve(parsed,volumeFor(parsed))}
    private fun cursor(projection:Array<out String>?,defaults:Array<String>)=MatrixCursor(projection?.map{it}?.toTypedArray()?:defaults)
    private fun addDocument(out:MatrixCursor,entry:Entry){
        out.addRow(out.columnNames.map{column->when(column){
            Document.COLUMN_DOCUMENT_ID->entry.id.value
            Document.COLUMN_DISPLAY_NAME->if(entry.id.parts.isEmpty())if(entry.id.root=="primary")"Internal storage" else entry.file.name else entry.file.name
            Document.COLUMN_MIME_TYPE->entry.mime
            Document.COLUMN_FLAGS->0 // no write, delete, create, move or rename
            Document.COLUMN_SIZE->if(entry.directory)null else entry.stat.st_size
            Document.COLUMN_LAST_MODIFIED->entry.stat.st_mtime*1000L
            Document.COLUMN_ICON->if(entry.id.parts.isEmpty())R.drawable.ic_rift else null
            else->null
        }}.toTypedArray())
    }

    override fun queryRoots(projection:Array<out String>?):Cursor{
        val out=cursor(projection,rootColumns)
        for(v in volumes()){
            out.addRow(out.columnNames.map{column->when(column){
                Root.COLUMN_ROOT_ID->v.id
                Root.COLUMN_DOCUMENT_ID->SafDocumentId(v.id,emptyList()).value
                Root.COLUMN_TITLE->if(v.id=="primary")"Rift Archive" else "Rift Archive · ${v.file.name}"
                Root.COLUMN_SUMMARY->v.summary
                Root.COLUMN_FLAGS->Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_IS_CHILD
                Root.COLUMN_ICON->R.drawable.ic_rift
                Root.COLUMN_MIME_TYPES->"*/*"
                Root.COLUMN_AVAILABLE_BYTES->v.file.usableSpace
                else->null
            }}.toTypedArray())
        }
        out.setNotificationUri(app.contentResolver,rootsUri(app))
        return out
    }

    override fun queryDocument(documentId:String,projection:Array<out String>?):Cursor=
        cursor(projection,docColumns).apply{addDocument(this,resolve(documentId))}

    override fun queryChildDocuments(parentDocumentId:String,projection:Array<out String>?,sortOrder:String?):Cursor{
        val parentId=parse(parentDocumentId);val volume=volumeFor(parentId);val parent=resolve(parentId,volume)
        if(!parent.directory)missing()
        val out=cursor(projection,docColumns)
        // Hold a securely opened directory. Enumerate the pinned descriptor,
        // not a pathname that could be swapped for a symlink during listing.
        val fd=try{ParcelFileDescriptor.adoptFd(NativeCore.openDirectoryFd(parent.file.absolutePath))}
            catch(_:Exception){out.close();missing()}
        try{
            val entries=ArrayList<Entry>()
            fd.use{opened->
                val identity=Os.fstat(opened.fileDescriptor)
                if(identity.st_dev!=parent.stat.st_dev||identity.st_ino!=parent.stat.st_ino)missing()
                val anchored=File("/proc/self/fd/${opened.fd}")
                for(name in anchored.list()?:missing()){
                    val id=parentId.child(name)?:continue
                    val stat=try{Os.lstat(File(anchored,name).absolutePath)}catch(_:Exception){continue}
                    if(!OsConstants.S_ISDIR(stat.st_mode)&&!OsConstants.S_ISREG(stat.st_mode))continue
                    entries.add(Entry(id.withIdentity(fingerprint(stat)),File(parent.file,name),stat))
                }
            }
            val sort=sortOrder.orEmpty().lowercase(Locale.ROOT);val descending=sort.contains("desc")
            val cmp=when{sort.contains(Document.COLUMN_SIZE)->compareBy<Entry>{it.stat.st_size};sort.contains(Document.COLUMN_LAST_MODIFIED)->compareBy<Entry>{it.stat.st_mtime};else->compareBy<Entry>{it.file.name.lowercase(Locale.ROOT)}}
            entries.sortWith(compareByDescending<Entry>{it.directory}.then(if(descending)cmp.reversed() else cmp).thenBy{it.file.name})
            entries.forEach{addDocument(out,it)}
            val after=resolve(parentId,volume)
            if(!hasStorage(app)||after.stat.st_dev!=parent.stat.st_dev||after.stat.st_ino!=parent.stat.st_ino)missing()
        }catch(e:Exception){out.close();throw e}
        val notification=DocumentsContract.buildChildDocumentsUri(authority(app),parentDocumentId);observe(notification)
        out.setNotificationUri(app.contentResolver,notification)
        return out
    }

    override fun getDocumentType(documentId:String):String=resolve(documentId).mime

    override fun isChildDocument(parentDocumentId:String,documentId:String):Boolean=try{
        val parent=resolve(parentDocumentId)
        val child=resolve(documentId)
        parent.directory&&child.id.isDescendantOf(parent.id)
    }catch(_:Exception){false}

    override fun openDocument(documentId:String,mode:String,signal:CancellationSignal?):ParcelFileDescriptor{
        if(mode!="r")throw FileNotFoundException("Rift documents are read-only")
        signal?.throwIfCanceled()
        val entry=resolve(documentId)
        if(entry.directory)missing()
        // The existing Rust descriptor opener walks every path component
        // with O_NOFOLLOW and rejects non-regular files. Compare identity too.
        val fd=try{ParcelFileDescriptor.adoptFd(NativeCore.openReadFd(entry.file.absolutePath))}
            catch(_:Exception){missing()}
        try{
            val stat=Os.fstat(fd.fileDescriptor)
            if(stat.st_dev!=entry.stat.st_dev||stat.st_ino!=entry.stat.st_ino||!OsConstants.S_ISREG(stat.st_mode)||!entry.id.matchesIdentity(fingerprint(stat)))missing()
            signal?.throwIfCanceled()
            return fd
        }catch(e:Exception){fd.close();throw e}
    }
}
