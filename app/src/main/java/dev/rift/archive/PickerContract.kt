package dev.rift.archive

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.webkit.MimeTypeMap
import java.util.Locale

/** A narrow, read-only GET_CONTENT contract. No caller-provided filesystem paths. */
object PickerContract {
    const val FOLDER="dev.rift.archive.PICK_LOCAL_FOLDER"
    const val EXTRA_FOLDER="dev.rift.archive.folder"
    const val EXTRA_INITIAL="dev.rift.archive.initial_folder"
    const val MAX_SELECTION=100

    private fun validMime(value:String):Boolean =
        value.length<=160 && value.matches(Regex("[A-Za-z0-9!#\$&^_.+*-]+/[A-Za-z0-9!#\$&^_.+*-]+")) &&
            (!value.contains('*') || value=="*/*" || (value.endsWith("/*") && value.count{it=='*'}==1))

    fun normalize(value:String):String=when(val t=value.substringBefore(';').trim().lowercase(Locale.ROOT)){
        "application/x-zip-compressed"->"application/zip"
        "application/x-rar-compressed","application/x-rar"->"application/vnd.rar"
        "application/x-gzip"->"application/gzip"
        "audio/x-wav"->"audio/wav"
        "audio/x-flac"->"audio/flac"
        "application/xml"->"text/xml"
        "image/jpg"->"image/jpeg"
        "application/x-javascript"->"text/javascript"
        else->t
    }

    fun types(intent:Intent):List<String>{
        val main=normalize(intent.type?:"*/*")
        if(!validMime(main))return emptyList()
        val extra=runCatching{intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)}.getOrNull()
        if(extra==null||extra.isEmpty())return listOf(main)
        // Android documents the use of */* with disjoint EXTRA_MIME_TYPES.
        // Intersect redundant constraints rather than expanding an explicit type.
        return extra.asSequence().take(64).map(::normalize).filter(::validMime)
            .mapNotNull{e->when{
                main=="*/*"->e
                e=="*/*"->main
                matches(e,listOf(main))->e
                matches(main,listOf(e))->main
                else->null
            }}.distinct().toList()
    }
    fun matches(type:String,filters:List<String>):Boolean{
        val t=normalize(type)
        return filters.any { f->val n=normalize(f);n=="*/*"||n==t||(n.endsWith("/*")&&t.substringBefore('/')==n.substringBefore('/')) }
    }
    fun localMime(name:String,hint:String=""):String {
        if(hint.isNotEmpty()&&hint!="application/octet-stream")return hint
        val ext=name.substringAfterLast('.',"").lowercase(Locale.ROOT)
        return normalize(MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?:"application/octet-stream")
    }
    // Same extension precedence as the native picker, including exact MIME hints.
    fun recentMime(name:String,filters:List<String>):String{
        val ext=name.substringAfterLast('.',"").lowercase(Locale.ROOT)
        val common=when(ext){
            "jpg","jpeg","jpe"->"image/jpeg"
            "png"->"image/png"
            "gif"->"image/gif"
            "webp"->"image/webp"
            "bmp"->"image/bmp"
            "avif"->"image/avif"
            "heic"->"image/heic"
            "heif"->"image/heif"
            "svg","svgz"->"image/svg+xml"
            "tif","tiff"->"image/tiff"
            "ico"->"image/x-icon"
            "dng"->"image/x-adobe-dng"
            "jxl"->"image/jxl"
            "mp4","m4v"->"video/mp4"
            "mkv"->"video/x-matroska"
            "webm"->"video/webm"
            "mov","qt"->"video/quicktime"
            "avi"->"video/x-msvideo"
            "3gp"->"video/3gpp"
            "3g2"->"video/3gpp2"
            "mpeg","mpg"->"video/mpeg"
            "ts"->"video/mp2t"
            "mp3"->"audio/mpeg"
            "m4a"->"audio/mp4"
            "aac"->"audio/aac"
            "wav"->"audio/wav"
            "flac"->"audio/flac"
            "ogg","oga"->"audio/ogg"
            "opus"->"audio/opus"
            "amr"->"audio/amr"
            "mid","midi"->"audio/midi"
            "wma"->"audio/x-ms-wma"
            "pdf"->"application/pdf"
            "txt","log","ini","conf"->"text/plain"
            "md"->"text/markdown"
            "csv"->"text/csv"
            "tsv"->"text/tab-separated-values"
            "html","htm"->"text/html"
            "css"->"text/css"
            "xml"->"text/xml"
            "json"->"application/json"
            "yaml","yml"->"application/yaml"
            "js"->"text/javascript"
            "rs","kt","java","py","c","cpp","h","sh"->"text/plain"
            "doc"->"application/msword"
            "docx"->"application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xls"->"application/vnd.ms-excel"
            "xlsx"->"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "ppt"->"application/vnd.ms-powerpoint"
            "pptx"->"application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "odt"->"application/vnd.oasis.opendocument.text"
            "ods"->"application/vnd.oasis.opendocument.spreadsheet"
            "odp"->"application/vnd.oasis.opendocument.presentation"
            "rtf"->"application/rtf"
            "epub"->"application/epub+zip"
            "zip"->"application/zip"
            "7z"->"application/x-7z-compressed"
            "rar"->"application/vnd.rar"
            "tar"->"application/x-tar"
            "gz","tgz"->"application/gzip"
            "bz2","tbz2"->"application/x-bzip2"
            "xz","txz"->"application/x-xz"
            "apk"->"application/vnd.android.package-archive"
            "apks"->"application/zip"
            "jar"->"application/java-archive"
            "iso"->"application/x-iso9660-image"
            "ttf"->"font/ttf"
            "otf"->"font/otf"
            "woff"->"font/woff"
            "woff2"->"font/woff2"
            "vcf"->"text/vcard"
            "ics"->"text/calendar"
            "gpx"->"application/gpx+xml"
            "kml"->"application/vnd.google-earth.kml+xml"
            else->"application/octet-stream"
        }
        if(common!="application/octet-stream")return common
        val mapping=MimeTypeMap.getSingleton()
        return filters.lastOrNull{!it.contains('*')&&mapping.getExtensionFromMimeType(it)?.lowercase(Locale.ROOT)==ext}?:localMime(name)
    }
    fun systemOpen(types:List<String>,multi:Boolean,localOnly:Boolean)=Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
        addCategory(Intent.CATEGORY_OPENABLE);type=if(types.size==1)types.first() else "*/*"
        if(types.size>1)putExtra(Intent.EXTRA_MIME_TYPES,types.toTypedArray())
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE,multi)
        putExtra(Intent.EXTRA_LOCAL_ONLY,localOnly)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    fun uris(data:Intent?):List<Uri>{
        if(data==null)return emptyList()
        val result=LinkedHashSet<Uri>()
        data.data?.let{result.add(it)}
        data.clipData?.let{clip->
            if(clip.itemCount>MAX_SELECTION)throw IllegalArgumentException("Select at most $MAX_SELECTION files")
            for(i in 0 until clip.itemCount)clip.getItemAt(i).uri?.let{result.add(it)}
        }
        if(result.size>MAX_SELECTION||result.any{it.scheme!="content"})throw SecurityException("Unsupported file selection")
        return result.toList()
    }
    fun result(uris:List<Uri>,mimeTypes:List<String>):Intent{
        require(uris.isNotEmpty()&&uris.size<=MAX_SELECTION&&uris.all{it.scheme=="content"})
        val data=Intent().addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if(uris.size==1)data.data=uris.first()
        val clip=ClipData("Selected files",mimeTypes.distinct().ifEmpty{listOf("*/*")}.toTypedArray(),ClipData.Item(uris.first()))
        for(uri in uris.drop(1))clip.addItem(ClipData.Item(uri))
        data.clipData=clip
        return data
    }
    fun internalFolder(context:Context,path:String)=Intent(context,PickerActivity::class.java).setAction(FOLDER).putExtra(EXTRA_INITIAL,path)
}

/** Request the fastest supported mode at the current resolution, never a
 * global refresh-rate setting. The OS retains thermal/power control. */
private val requestedViewRates=java.util.WeakHashMap<View,Float>()
@Suppress("DEPRECATION")
fun requestFastDisplay(window:Window,view:View?=null):Float{
    val display=window.decorView.display?:window.windowManager.defaultDisplay
    val current=display.mode
    val best=display.supportedModes.filter{it.physicalWidth==current.physicalWidth&&it.physicalHeight==current.physicalHeight}.maxByOrNull{it.refreshRate}?:current
    val params=window.attributes
    val wantedMode=if(Build.VERSION.SDK_INT>=34)0 else best.modeId
    val wantedRate=if(Build.VERSION.SDK_INT>=34)best.refreshRate else 0f
    // Capture values BEFORE mutating Window's shared LayoutParams. An
    // unconditional assignment causes a relayout every time focus returns.
    if(params.preferredDisplayModeId!=wantedMode||params.preferredRefreshRate!=wantedRate){
        params.preferredDisplayModeId=wantedMode;params.preferredRefreshRate=wantedRate
        window.attributes=params
    }
    if(Build.VERSION.SDK_INT>=35&&view!=null&&requestedViewRates[view]!=best.refreshRate){
        view.setRequestedFrameRate(best.refreshRate);requestedViewRates[view]=best.refreshRate
    }
    return best.refreshRate
}
