package dev.rift.archive

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private data class Item(val name:String,val path:String,val directory:Boolean,val link:Boolean,val size:Long,val modified:Long) {
        companion object {
            fun from(j:JSONObject)=Item(j.getString("name"),j.getString("path"),j.optBoolean("directory"),j.optBoolean("link"),j.optLong("size"),j.optLong("modified"))
        }
    }
    private data class Clipboard(val files:List<Item>,val move:Boolean,val elevated:Boolean)
    private val preferences by lazy { getSharedPreferences("rift_settings", MODE_PRIVATE) }
    private val worker=Executors.newSingleThreadExecutor()
    private lateinit var shizuku:ShizukuBridge
    private var elevated=false
    private var requestedShizuku=false
    private var busy=false
    private var pendingRefresh=false
    private var hidden=false
    private var sort="name"
    private var current=""
    private var root=""
    private var query=""
    private var error=""
    private var total=0
    private val items=mutableListOf<Item>()
    private val selected=linkedSetOf<String>()
    private var clipboard:Clipboard?=null
    private lateinit var body:LinearLayout
    private lateinit var list:LinearLayout
    private lateinit var scroll:ScrollView
    private lateinit var pathText:TextView
    private lateinit var countText:TextView
    private lateinit var mode:TextView
    private lateinit var banner:TextView
    private lateinit var actions:LinearLayout
    private lateinit var search:EditText
    private lateinit var progress:ProgressBar
    private var dark=false
    private var bg=0; private var surface=0; private var ink=0; private var muted=0; private var line=0; private var accent=0; private var accentSoft=0

    private fun dp(n:Int)=(n*resources.displayMetrics.density+0.5f).toInt()
    private fun color(hex:String)=Color.parseColor(hex)
    private fun text(value:String,size:Float=14f,c:Int=ink,bold:Boolean=false)=TextView(this).apply {
        text=value; textSize=size; setTextColor(c)
        typeface=Typeface.create("sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL)
        includeFontPadding=false
    }
    private fun shape(c:Int,r:Int=12,stroke:Int=0)=GradientDrawable().apply {
        setColor(c); cornerRadius=dp(r).toFloat(); if(stroke!=0)setStroke(dp(1),stroke)
    }
    private fun row()=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL }
    private fun column()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun space(h:Int)=View(this).apply { layoutParams=LinearLayout.LayoutParams(-1,dp(h)) }
    private fun button(label:String,main:Boolean=false,click:()->Unit):TextView = text(label,13f,if(main)Color.WHITE else ink,true).apply {
        gravity=Gravity.CENTER; minHeight=dp(44); setPadding(dp(12),dp(8),dp(12),dp(8))
        background=shape(if(main)color("#365CF5") else surface,11,if(main)0 else line)
        setOnClickListener { click() }; isClickable=true; isFocusable=true
    }
    private fun appendButton(row:LinearLayout,label:String,main:Boolean=false,click:()->Unit) {
        row.addView(button(label,main,click),LinearLayout.LayoutParams(0,dp(46),1f).apply { marginEnd=dp(6) })
    }
    private fun isGranted():Boolean=if(Build.VERSION.SDK_INT>=30)Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED
    private fun sharedRoot()=Environment.getExternalStorageDirectory().absolutePath
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        dark=resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES
        bg=color(if(dark)"#111723" else "#F5F7FC");surface=color(if(dark)"#192232" else "#FFFFFF")
        ink=color(if(dark)"#F2F5FE" else "#172338");muted=color(if(dark)"#9BA8BE" else "#68758B")
        line=color(if(dark)"#2C394E" else "#E3E8F1");accent=color(if(dark)"#A1B1FF" else "#365CF5")
        accentSoft=color(if(dark)"#273657" else "#E8EDFF")
        hidden=preferences.getBoolean("hidden",false);sort=preferences.getString("sort","name")?:"name"
        root=if(isGranted())sharedRoot() else filesDir.canonicalPath
        current=root
        buildUi()
        shizuku=ShizukuBridge(this) { runOnUiThread {
            if(isFinishing || isDestroyed)return@runOnUiThread
            if(requestedShizuku && shizuku.active) {
                requestedShizuku=false;elevated=true; root=sharedRoot()
                if(!current.startsWith(root))current=root
                selected.clear(); load()
            }
            updateHeader()
        } }
        shizuku.register()
        load()
    }
    override fun onResume() {
        super.onResume()
        if(!::shizuku.isInitialized)return
        if(!elevated && isGranted() && root==filesDir.canonicalPath) {root=sharedRoot();current=root;load()}
        updateHeader()
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==20 && isGranted()){root=sharedRoot();current=root;load()}
    }
    override fun onDestroy() {
        if(::shizuku.isInitialized)shizuku.close()
        worker.shutdown()
        super.onDestroy()
    }
    private fun buildUi(){
        body=column().apply {setBackgroundColor(bg);setPadding(dp(16),dp(12),dp(16),dp(10))}
        setContentView(body)
        val top=row()
        val title=column().apply {
            addView(text("Rift",28f,ink,true))
            addView(text("FILE MANAGER",10f,muted,true).apply {letterSpacing=.13f;setPadding(0,dp(3),0,0)})
        }
        top.addView(title,LinearLayout.LayoutParams(0,-2,1f))
        mode=button("Local") { modeDialog() }.apply {minWidth=dp(102)}
        top.addView(mode,LinearLayout.LayoutParams(-2,dp(44)))
        body.addView(top);body.addView(space(14))
        val location=column().apply {background=shape(surface,14,line);setPadding(dp(14),dp(12),dp(14),dp(10))}
        val nav=row()
        val navLabel=text("LOCATION",10f,muted,true).apply{letterSpacing=.1f}
        nav.addView(navLabel,LinearLayout.LayoutParams(0,-2,1f))
        val places=text("Locations",13f,accent,true).apply{setPadding(dp(8),dp(6),0,dp(6));setOnClickListener{locations()}}
        nav.addView(places);location.addView(nav)
        pathText=text("",16f,ink,true).apply {maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.START;setPadding(0,dp(4),0,dp(8));setOnClickListener{pathDialog()}}
        location.addView(pathText)
        val shortcuts=row()
        appendButton(shortcuts,"↑  Up"){up()}
        appendButton(shortcuts,"Home"){go(root)}
        appendButton(shortcuts,"★ Saved"){bookmarks()}
        appendButton(shortcuts,"⋯ Menu"){menu()}
        location.addView(shortcuts);body.addView(location);body.addView(space(10))
        banner=text("",13f,accent,true).apply {background=shape(accentSoft,10);setPadding(dp(12),dp(11),dp(12),dp(11));setOnClickListener {if(elevated)modeDialog() else if(!isGranted())storagePermission() else modeDialog()}}
        body.addView(banner);body.addView(space(8))
        val searchRow=row()
        search=EditText(this).apply {
            hint="Search this folder";textSize=14f;isSingleLine=true;setTextColor(ink);setHintTextColor(muted)
            setPadding(dp(14),dp(6),dp(10),dp(6));background=shape(surface,10,line)
            inputType=InputType.TYPE_CLASS_TEXT
            addTextChangedListener(object:TextWatcher {
                private val refresh=Runnable{query=text.toString();selected.clear();load()}
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){removeCallbacks(refresh);postDelayed(refresh,200)}
                override fun afterTextChanged(s:Editable?){}
            })
        }
        searchRow.addView(search,LinearLayout.LayoutParams(0,dp(46),1f).apply{marginEnd=dp(8)})
        searchRow.addView(button("Sort") {sortDialog()},LinearLayout.LayoutParams(-2,dp(46)))
        body.addView(searchRow);body.addView(space(10))
        val meta=row()
        countText=text("",12f,muted,true)
        meta.addView(countText,LinearLayout.LayoutParams(0,-2,1f))
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleSmall).apply {visibility=View.GONE}
        meta.addView(progress,LinearLayout.LayoutParams(dp(22),dp(22)))
        val refresh=text("↻",24f,accent,true).apply {setPadding(dp(12),0,dp(5),0);contentDescription="Refresh";setOnClickListener{load()}}
        meta.addView(refresh);body.addView(meta);body.addView(space(5))
        scroll=ScrollView(this).apply {isFillViewport=false;clipToPadding=false}
        list=column();scroll.addView(list);body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        body.addView(space(6));actions=row();body.addView(actions)
        renderActions()
    }
    private fun updateHeader() {
        if(!::mode.isInitialized)return
        mode.text=if(elevated)"Shizuku" else "Local"
        mode.setTextColor(if(elevated)accent else ink)
        mode.background=shape(if(elevated)accentSoft else surface,11,line)
        pathText.text=current
        val message=when {
            elevated && !shizuku.active -> "Shizuku disconnected · Tap to reconnect"
            elevated -> "Shizuku · ${shizuku.status()} · Shared storage"
            !isGranted() -> "Enable storage access to browse your device"
            requestedShizuku -> "Shizuku · ${shizuku.status()}"
            else -> ""
        }
        banner.visibility=if(message.isEmpty())View.GONE else View.VISIBLE;banner.text=message
    }
    private fun execute(req:JSONObject, privileged:Boolean=elevated):JSONObject =
        response(if(privileged)shizuku.execute(req.toString()) else NativeCore.execute(req.toString(),false))
    private fun <T> task(label:String,blocking:Boolean=true,job:()->T,success:(T)->Unit,fail:((String)->Unit)?=null){
        if(busy){if(!blocking)pendingRefresh=true;else toast("Another operation is running");return}
        busy=true;progress.visibility=View.VISIBLE;countText.text=label
        renderActions()
        val dialog=if(blocking)AlertDialog.Builder(this).setTitle(label)
            .setView(ProgressBar(this).apply {isIndeterminate=true;setPadding(dp(24),dp(20),dp(24),dp(20))})
            .setCancelable(false).create().also{it.show()} else null
        worker.execute {
            val result=runCatching(job)
            runOnUiThread {
                if(isDestroyed || isFinishing)return@runOnUiThread
                busy=false;progress.visibility=View.GONE;dialog?.dismiss()
                result.fold(onSuccess=success,onFailure={val message=it.message?:"Operation failed";if(fail!=null)fail(message) else showError(message)})
                renderActions()
                if(pendingRefresh&&!busy){pendingRefresh=false;load()}
            }
        }
    }
    private fun load(more:Boolean=false){
        if(busy){pendingRefresh=true;return}
        val requestedPath=current;val requestedMode=elevated
        if(!more){items.clear();selected.clear();total=0;error="";renderList()}
        updateHeader()
        val req=request("list","path" to current,"query" to query,"hidden" to hidden,"sort" to sort,"offset" to if(more)items.size else 0)
        task("Loading files",false,{execute(req,requestedMode)},{d->
            if(current!=requestedPath || elevated!=requestedMode){load();return@task}
            val array=d.getJSONArray("items");for(i in 0 until array.length())items.add(Item.from(array.getJSONObject(i)))
            total=d.getInt("total");error="";renderList();if(!more)scroll.scrollTo(0,0)
        },{message->error=message;renderList()})
    }
    private fun renderList() {
        list.removeAllViews()
        countText.text=if(selected.isNotEmpty())"${selected.size} selected" else "${total} item${if(total==1)"" else "s"}"
        if(error.isNotBlank() || items.isEmpty()){
            val empty=column().apply {gravity=Gravity.CENTER;setPadding(dp(12),dp(46),dp(12),dp(32))}
            empty.addView(text(if(error.isNotBlank())"Can't open this folder" else if(query.isNotBlank())"No matches" else "This folder is empty",18f,ink,true))
            empty.addView(text(if(error.isNotBlank())error else if(query.isNotBlank())"Try a different search." else "Create a folder or paste files here.",13f,muted).apply {gravity=Gravity.CENTER;setPadding(0,dp(10),0,dp(14))})
            if(error.isNotBlank())empty.addView(button(if(elevated)"Connection options" else "Storage options",true){modeDialog()})
            list.addView(empty);renderActions();return
        }
        for(item in items){
            val chosen=item.path in selected
            val r=row().apply {setPadding(dp(12),dp(10),dp(9),dp(10));background=shape(if(chosen)accentSoft else surface,10);minimumHeight=dp(66)}
            val glyph=FileGlyph(item,chosen)
            r.addView(glyph,LinearLayout.LayoutParams(dp(43),dp(43)).apply {marginEnd=dp(12)})
            val labels=column()
            labels.addView(text(item.name,15f,ink,true).apply {maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END})
            val detail=if(item.link)"Symbolic link" else if(item.directory)"Folder" else "${size(item.size)}  ·  ${extension(item.name).ifEmpty{"File"}.uppercase(Locale.ROOT)}"
            labels.addView(text(detail,12f,muted).apply{setPadding(0,dp(5),0,0)})
            r.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            val overflow=text(if(chosen)"✓" else "⋮",23f,if(chosen)accent else muted,true).apply{
                gravity=Gravity.CENTER;contentDescription="Actions for ${item.name}";setOnClickListener{if(selected.isNotEmpty())toggle(item) else itemMenu(item)}
            }
            r.addView(overflow,LinearLayout.LayoutParams(dp(44),dp(44)))
            r.setOnClickListener{
                if(busy)return@setOnClickListener
                if(selected.isNotEmpty())toggle(item)
                else if(item.link)showError("Symbolic links are not followed.")
                else if(item.directory)go(item.path)
                else if(isArchive(item.name))archiveOpen(item)
                else open(item,false)
            }
            r.setOnLongClickListener{if(!busy)toggle(item);true}
            list.addView(r,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(5)})
        }
        if(items.size<total)list.addView(button("Load more · ${items.size}/${total}"){load(true)})
        renderActions()
    }
    private fun renderActions() {
        if(!::actions.isInitialized)return
        actions.removeAllViews()
        if(busy){appendButton(actions,"Working…"){};return}
        if(selected.isNotEmpty()) {
            appendButton(actions,"Copy"){makeClipboard(false)}
            appendButton(actions,"Move"){makeClipboard(true)}
            appendButton(actions,"Archive",true){compress(selectedItems())}
            appendButton(actions,"More"){selectionMenu()}
        }else if(clipboard!=null) {
            appendButton(actions,"Paste (${clipboard!!.files.size})",true){paste()}
            appendButton(actions,"Cancel"){clipboard=null;renderActions()}
            appendButton(actions,"New"){newMenu()}
        }else{
            appendButton(actions,"New",true){newMenu()}
            appendButton(actions,"Select"){if(items.isNotEmpty())toggle(items.first())}
            appendButton(actions,"Tools"){menu()}
        }
    }
    private fun go(path:String) {
        if(busy){toast("Wait for the current operation");return}
        selected.clear(); current=path
        if(query.isNotEmpty()){query="";search.setText("")}
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken,0)
        search.clearFocus();load()
    }
    private fun up(){
        if(selected.isNotEmpty()){selected.clear();renderList();return}
        if(current==root){toast("At storage root");return}
        val parent=File(current).parent?:root
        if(parent==root || parent.startsWith("$root/"))go(parent) else go(root)
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed(){
        when{busy->toast("Operation in progress");selected.isNotEmpty()->{selected.clear();renderList()};current!=root->up();else->super.onBackPressed()}
    }
    private fun pathDialog(){
        inputDialog("Go to location",current,"Absolute path"){p->
            if(p.startsWith("/storage/") || p.startsWith(filesDir.canonicalPath)){root=if(p.startsWith("/storage/"))storageRootOf(p) else filesDir.canonicalPath;go(p)}
            else showError("Choose a path in shared or app storage")
        }
    }
    private fun storageRootOf(p:String):String{
        val parts=p.split('/').filter{it.isNotEmpty()}
        return if(parts.size>=3&&parts[1]=="emulated")"/"+parts.take(3).joinToString("/") else "/"+parts.take(2).joinToString("/")
    }
    private fun storagePermission(){
        if(Build.VERSION.SDK_INT>=30){
            runCatching{startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:$packageName")))}
                .onFailure{startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))}
        }else requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE,Manifest.permission.WRITE_EXTERNAL_STORAGE),20)
    }
    private fun modeDialog(){
        val description="Local uses normal Android storage permissions.\n\nShizuku uses its authorized shell/root file service for shared storage, including Android/data and Android/obb where the OS permits. Archive decoding runs only in Local mode.\n\n${shizuku.status()}"
        AlertDialog.Builder(this).setTitle("Storage access").setMessage(description)
            .setPositiveButton("Shizuku"){_,_->if(shizuku.active){elevated=true;root=sharedRoot();if(!current.startsWith(root))current=root;load()}else{requestedShizuku=true;shizuku.connect();updateHeader();if(!shizuku.available)showError("Install and start Shizuku 13+ first, then return to Rift.")}}
            .setNeutralButton("Grant storage"){_,_->storagePermission()}
            .setNegativeButton("Local"){_,_->requestedShizuku=false;elevated=false;root=if(isGranted())sharedRoot() else filesDir.canonicalPath;if(!current.startsWith(root))current=root;load()}
            .show()
    }
    private fun locations(){
        val primary=sharedRoot()
        val locs=mutableListOf("Internal storage" to primary,"Downloads" to "$primary/Download","Documents" to "$primary/Documents","Android/data" to "$primary/Android/data","Android/obb" to "$primary/Android/obb")
        if(!elevated)locs.add("App files" to filesDir.canonicalPath)
        getExternalFilesDirs(null).filterNotNull().drop(1).forEach{f->
            val volume=f.absolutePath.substringBefore("/Android/data/")
            if(volume.startsWith("/storage/")&&locs.none{it.second==volume})locs.add("Removable storage · ${File(volume).name}" to volume)
        }
        AlertDialog.Builder(this).setTitle("Locations").setItems(locs.map{it.first}.toTypedArray()){_,i->
            val path=locs[i].second
            if(path==filesDir.canonicalPath){root=path;go(path)}
            else if(!elevated&&!isGranted()){storagePermission()}
            else {root=storageRootOf(path);go(path)}
        }.show()
    }
    private fun bookmarks(){
        val saved=preferences.getStringSet("bookmarks",emptySet())!!.toMutableList().sorted()
        if(saved.isEmpty()){AlertDialog.Builder(this).setTitle("Saved locations").setMessage("Save your current folder to jump back to it later.").setPositiveButton("Save this folder"){_,_->saveBookmark()}.setNegativeButton("Close",null).show();return}
        AlertDialog.Builder(this).setTitle("Saved locations").setItems(saved.toTypedArray()){_,i->
            val p=saved[i];if(p.startsWith("/storage/"))root=storageRootOf(p) else if(!elevated)root=filesDir.canonicalPath;go(p)
        }.setPositiveButton("Save current"){_,_->saveBookmark()}.setNeutralButton("Remove"){_,_->
            AlertDialog.Builder(this).setTitle("Remove saved location").setItems(saved.toTypedArray()){_,i->
                preferences.edit().putStringSet("bookmarks",saved.filterIndexed{idx,_->idx!=i}.toSet()).apply()
            }.show()
        }.show()
    }
    private fun saveBookmark(){val saved=preferences.getStringSet("bookmarks",emptySet())!!.toMutableSet();saved.add(current);preferences.edit().putStringSet("bookmarks",saved).apply();toast("Location saved")}
    private fun menu(){
        val labels=arrayOf("New folder or file","Go to path","Save current location","Storage access","Show ${if(hidden)"fewer files (hide hidden)" else "hidden files"}","Select all loaded files","About Rift")
        AlertDialog.Builder(this).setTitle("Tools").setItems(labels){_,i->when(i){
            0->newMenu();1->pathDialog();2->saveBookmark();3->modeDialog();4->{hidden=!hidden;preferences.edit().putBoolean("hidden",hidden).apply();load()}
            5->{selected.addAll(items.filterNot{it.link}.map{it.path});renderList()}
            6->AlertDialog.Builder(this).setTitle("Rift Archive 0.1.0").setMessage("Native Kotlin interface. Rust file and archive engine. Shizuku v13+ connector.\n\nNo network permission, ads or account required.").setPositiveButton("Close",null).show()
        }}.show()
    }
    private fun sortDialog(){
        val choices=arrayOf("Name (A–Z)","Size (largest first)","Modified (newest first)")
        val values=arrayOf("name","size","date")
        AlertDialog.Builder(this).setTitle("Sort by").setSingleChoiceItems(choices,values.indexOf(sort)){d,i->sort=values[i];preferences.edit().putString("sort",sort).apply();d.dismiss();load()}.setNegativeButton("Cancel",null).show()
    }
    private fun selectedItems()=items.filter{it.path in selected}
    private fun toggle(item:Item) {
        if(item.link){toast("Symbolic links are not supported");return}
        if(!selected.add(item.path))selected.remove(item.path)
        renderList()
    }
    private fun itemMenu(item:Item) {
        if(item.link){showError("Symbolic links are not supported.");return}
        val labels=mutableListOf("Rename","Copy","Move","Properties","Delete")
        if(!item.directory){labels.add(0,"Open with…");labels.add(1,"Share")}
        if(isArchive(item.name)&&!item.directory){labels.add("View archive");labels.add("Extract");labels.add("Test archive")}
        AlertDialog.Builder(this).setTitle(item.name).setItems(labels.toTypedArray()){_,idx->when(labels[idx]){
            "Open with…"->open(item,false);"Share"->open(item,true);"Rename"->rename(item)
            "Copy"->{clipboard=Clipboard(listOf(item),false,elevated);renderActions();toast("Ready to paste")}
            "Move"->{clipboard=Clipboard(listOf(item),true,elevated);renderActions();toast("Navigate to the destination")}
            "Properties"->properties(item);"Delete"->delete(listOf(item))
            "View archive"->archiveOpen(item);"Extract"->extractDialog(item,"");"Test archive"->testArchive(item,"")
        }}.show()
    }
    private fun selectionMenu(){
        val s=selectedItems()
        val labels=mutableListOf("Select all loaded","Clear selection","Delete selected")
        if(s.size==1)labels.addAll(listOf("Rename","Properties"))
        AlertDialog.Builder(this).setTitle("${s.size} selected").setItems(labels.toTypedArray()){_,i->when(labels[i]){
            "Select all loaded"->{selected.addAll(items.filterNot{it.link}.map{it.path});renderList()}
            "Clear selection"->{selected.clear();renderList()}
            "Delete selected"->delete(s)
            "Rename"->rename(s.first())
            "Properties"->properties(s.first())
        }}.show()
    }
    private fun newMenu(){AlertDialog.Builder(this).setTitle("Create").setItems(arrayOf("Folder","Empty file")){_,i->
        inputDialog(if(i==0)"New folder" else "New file","",if(i==0)"Folder name" else "File name"){name->
            mutate(request(if(i==0)"mkdir" else "touch","path" to current,"name" to name),"Creating","Created")
        }
    }.show()}
    private fun rename(item:Item){inputDialog("Rename",item.name,"New name"){name->
        mutate(request("rename","path" to item.path,"name" to name),"Renaming","Renamed")
    }}
    private fun delete(files:List<Item>){
        if(files.isEmpty())return
        AlertDialog.Builder(this).setTitle("Permanently delete?")
            .setMessage(if(files.size==1)"Delete ${files.first().name}? This cannot be undone." else "Delete ${files.size} selected items and their contents? This cannot be undone.")
            .setPositiveButton("Delete"){_,_->mutate(request("delete","paths" to JSONArray(files.map{it.path})),"Deleting","Deleted")}
            .setNegativeButton("Cancel",null).show()
    }
    private fun properties(item:Item) {
        AlertDialog.Builder(this).setTitle(item.name).setMessage("Path: ${item.path}\n\nType: ${if(item.directory)"Directory" else extension(item.name).ifEmpty{"File"}}\nSize: ${if(item.directory)"Directory" else size(item.size)}\nModified: ${DateFormat.getDateTimeInstance().format(Date(item.modified*1000))}").setPositiveButton("Close",null).show()
    }
    private fun makeClipboard(move:Boolean){
        val s=selectedItems();if(s.isEmpty())return
        clipboard=Clipboard(s,move,elevated);selected.clear();renderList();toast("Navigate to the destination and tap Paste")
    }
    private fun paste(){
        val c=clipboard?:return
        if(c.elevated!=elevated){showError("Switch back to the storage access mode used to select these files.");return}
        val req=request(if(c.move)"move" else "copy","paths" to JSONArray(c.files.map{it.path}),"path" to current)
        val label=if(c.move)"Moving" else "Copying"
        task(label,true,{execute(req)},{clipboard=null;toast("Completed");load()},{msg->showError("$msg\n\nAny already completed items remain in their destination. Refresh before retrying.");load()})
    }
    private fun mutate(req:JSONObject,work:String,done:String){
        val currentMode=elevated
        task(work,true,{execute(req,currentMode)},{toast(done);load()},{msg->showError(msg);load()})
    }
    private fun inputDialog(title:String,initial:String,hint:String,submit:(String)->Unit){
        val field=EditText(this).apply{setText(initial);this.hint=hint;setSingleLine(true);setSelection(text.length)}
        val wrap=column().apply{setPadding(dp(22),dp(8),dp(22),0);addView(field)}
        val d=AlertDialog.Builder(this).setTitle(title).setView(wrap).setPositiveButton("OK",null).setNegativeButton("Cancel",null).create()
        d.setOnShowListener{d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{val value=field.text.toString();if(value.isBlank()){field.error="Required"}else{d.dismiss();submit(value)}}}
        d.show()
    }
    private fun extension(name:String)=name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    private fun isArchive(name:String)=extension(name) in setOf("zip","7z","rar","tar","gz","bz2","xz","tgz","tbz2","txz","apk","jar")
    private fun size(bytes:Long):String {
        if(bytes<1024)return "$bytes B"
        val units=arrayOf("KiB","MiB","GiB","TiB")
        var n=bytes/1024.0;var i=0;while(n>=1024&&i<units.lastIndex){n/=1024;i++}
        return String.format(Locale.US,"%.1f %s",n,units[i])
    }
    private fun localArchive():Boolean {
        if(elevated){showError("For safety, archive parsing is available in Local mode only. Copy the archive to a normal shared folder using Shizuku, then switch to Local.");return false}
        return true
    }
    private fun compress(files:List<Item>){
        if(files.isEmpty()||!localArchive())return
        val formats=arrayOf("ZIP","7z","TAR","TAR.GZ","TAR.BZ2","TAR.XZ")
        val endings=arrayOf(".zip",".7z",".tar",".tar.gz",".tar.bz2",".tar.xz")
        val form=column().apply{setPadding(dp(22),dp(10),dp(22),0)}
        val name=EditText(this).apply {hint="Archive name";setSingleLine(true);setText(if(files.size==1)files.first().name.substringBeforeLast('.',files.first().name) else "Archive")}
        val format=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,formats)}
        val level=Spinner(this).apply{adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,arrayOf("Store / fastest","Normal","Maximum"));setSelection(1)}
        format.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?){}
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){level.isEnabled=position!=1&&position!=2}
        }
        val password=EditText(this).apply{hint="Optional password (ZIP / 7z)";isSingleLine=true;inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD}
        fun field(label:String,view:View){form.addView(text(label,12f,muted,true).apply{setPadding(0,dp(12),0,dp(4))});form.addView(view)}
        field("Name",name);field("Format",format);field("Compression",level);field("Password",password)
        val dialog=AlertDialog.Builder(this).setTitle("Create archive").setView(form).setPositiveButton("Create",null).setNegativeButton("Cancel",null).create()
        dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val value=name.text.toString().trim();if(value.isEmpty()){name.error="Required";return@setOnClickListener}
            val suffix=endings[format.selectedItemPosition]
            val pass=password.text.toString()
            if(pass.isNotEmpty()&&format.selectedItemPosition>1){password.error="Choose ZIP or 7z";return@setOnClickListener}
            val out=if(value.endsWith(suffix,true))value else value+suffix
            dialog.dismiss()
            mutate(request("archive_create","path" to current,"name" to out,"paths" to JSONArray(files.map{it.path}),"password" to pass,"level" to intArrayOf(0,6,9)[level.selectedItemPosition]),"Creating archive","Archive created")
        }}
        dialog.show()
    }
    private fun archiveOpen(item:Item,password:String="",offset:Int=0){
        if(!localArchive())return
        task("Reading archive",true,{execute(request("archive_list","path" to item.path,"password" to password,"offset" to offset))},{d->
            val entries=d.getJSONArray("items"); val total=d.optInt("total")
            val container=column().apply{setPadding(dp(18),dp(4),dp(18),dp(12))}
            container.addView(text("$total entries · ${size(item.size)} compressed",13f,muted,true).apply{setPadding(0,dp(8),0,dp(10))})
            for(i in 0 until entries.length()){
                val e=entries.getJSONObject(i)
                val name=e.getString("name")
                val type=if(e.optBoolean("directory"))"Folder" else if(e.optLong("size")==0L)"File" else size(e.optLong("size"))
                container.addView(text(name,14f,ink,true).apply{setPadding(0,dp(9),0,dp(4))})
                container.addView(text(type+if(e.optBoolean("encrypted"))" · Encrypted" else "",12f,muted).apply{setPadding(0,0,0,dp(9))})
                container.addView(View(this).apply{setBackgroundColor(line);layoutParams=LinearLayout.LayoutParams(-1,dp(1))})
            }
            val scroller=ScrollView(this).apply{addView(container)}
            val dlg=AlertDialog.Builder(this).setTitle(item.name).setView(scroller)
                .setPositiveButton("Extract"){_,_->extractDialog(item,password)}
                .setNeutralButton("Test"){_,_->testArchive(item,password)}
                .setNegativeButton("Close",null).create()
            if(offset+entries.length()<total)container.addView(button("Next entries"){dlg.dismiss();archiveOpen(item,password,offset+entries.length())})
            if(offset>0)container.addView(button("Previous entries"){dlg.dismiss();archiveOpen(item,password,(offset-180).coerceAtLeast(0))})
            container.addView(space(8));container.addView(button("Set password"){dlg.dismiss();passwordPrompt{archiveOpen(item,it)}})
            dlg.show()
        },{msg->AlertDialog.Builder(this).setTitle("Cannot read archive").setMessage(msg).setPositiveButton("Try password"){_,_->passwordPrompt{archiveOpen(item,it)}}.setNegativeButton("Close",null).show()})
    }
    private fun passwordPrompt(submit:(String)->Unit){
        val field=EditText(this).apply{hint="Archive password";inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD}
        val wrap=column().apply{setPadding(dp(22),0,dp(22),0);addView(field)}
        AlertDialog.Builder(this).setTitle("Archive password").setView(wrap).setPositiveButton("Continue"){_,_->submit(field.text.toString())}.setNegativeButton("Cancel",null).show()
    }
    private fun extractDialog(item:Item,password:String){
        if(!localArchive())return
        val base=item.name.replace(Regex("(?i)\\.(tar\\.(gz|bz2|xz)|zip|7z|rar|tar|tgz|tbz2|txz|gz|bz2|xz|apk|jar)$"),"").ifBlank{"Extracted"}
        val form=column().apply{setPadding(dp(22),dp(8),dp(22),0)}
        val dest=EditText(this).apply{setText(current);hint="Destination folder";isSingleLine=true}
        val name=EditText(this).apply{setText(base);hint="New folder name";isSingleLine=true}
        val pass=EditText(this).apply{hint="Password (optional)";setText(password);inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD}
        form.addView(text("Destination folder",12f,muted,true));form.addView(dest)
        form.addView(text("Extract into a new folder",12f,muted,true));form.addView(name)
        form.addView(text("Password",12f,muted,true));form.addView(pass)
        AlertDialog.Builder(this).setTitle("Extract archive").setView(form).setPositiveButton("Extract"){_,_->
            mutate(request("archive_extract","path" to item.path,"destination" to dest.text.toString(),"name" to name.text.toString(),"password" to pass.text.toString()),"Extracting","Extracted")
        }.setNegativeButton("Cancel",null).show()
    }
    private fun testArchive(item:Item,password:String){
        if(!localArchive())return
        task("Testing integrity",true,{execute(request("archive_test","path" to item.path,"password" to password))},{AlertDialog.Builder(this).setTitle("Integrity test passed").setMessage("All supported archive members could be decoded.").setPositiveButton("Close",null).show();renderList()},
            {msg->AlertDialog.Builder(this).setTitle("Integrity test failed").setMessage(msg).setPositiveButton("Try password"){_,_->passwordPrompt{testArchive(item,it)}}.setNegativeButton("Close",null).show();renderList()})
    }
    private fun open(item:Item,share:Boolean){
        val privileged=elevated
        task(if(share)"Preparing share" else "Opening file",true,{
            val file=if(privileged){
                // Platform hand-off: request a read-only descriptor, stage bytes in Rust.
                val base=File(cacheDir,"handoff")
                val folder=File(base,UUID.randomUUID().toString())
                if(!folder.mkdirs())throw java.io.IOException("Unable to prepare file for handoff")
                val out=File(folder,item.name)
                val descriptor=shizuku.openFile(item.path)
                response(NativeCore.stageFile(descriptor.detachFd(),out.absolutePath));out
            }else{
                File(execute(request("open","path" to item.path),false).getString("path"))
            }
            HandoffProvider.uriFor(this,file)
        },{uri->
            val mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension(item.name))?:"application/octet-stream"
            val intent=if(share)Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM,uri)
                else Intent(Intent.ACTION_VIEW).setDataAndType(uri,mime)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData=android.content.ClipData.newRawUri(item.name,uri)
            runCatching{startActivity(Intent.createChooser(intent,if(share)"Share file" else "Open with"))}.onFailure{showError("No compatible app found")}
            renderList()
        })
    }
    private fun toast(message:String)=Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
    private fun showError(message:String){AlertDialog.Builder(this).setTitle("Rift").setMessage(message).setPositiveButton("Close",null).show()}
    private inner class FileGlyph(private val item:Item,private val chosen:Boolean):View(this@MainActivity) {
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas:Canvas) {
            val s=width/44f;canvas.save();canvas.scale(s,s)
            paint.color=if(chosen)accent else when {item.directory->color(if(dark)"#6F9AFF" else "#365CF5");isArchive(item.name)->color("#C87832");else->color(if(dark)"#8C9CB3" else "#6D7C96")}
            if(chosen){canvas.drawRoundRect(3f,3f,41f,41f,10f,10f,paint);paint.color=Color.WHITE;paint.style=Paint.Style.STROKE;paint.strokeWidth=3f;paint.strokeCap=Paint.Cap.ROUND;canvas.drawPath(Path().apply{moveTo(12f,22f);lineTo(19f,29f);lineTo(32f,15f)},paint);paint.style=Paint.Style.FILL}
            else if(item.directory){canvas.drawRoundRect(4f,9f,25f,24f,4f,4f,paint);canvas.drawRoundRect(4f,14f,40f,35f,5f,5f,paint);paint.color=if(dark)color("#A9BFFF") else color("#9CB1FF");canvas.drawRoundRect(4f,17f,40f,35f,5f,5f,paint)}
            else{
                canvas.drawRoundRect(9f,3f,35f,41f,5f,5f,paint);paint.color=Color.WHITE;paint.textSize=9f;paint.typeface=Typeface.DEFAULT_BOLD;paint.textAlign=Paint.Align.CENTER
                canvas.drawText(extension(item.name).uppercase(Locale.ROOT).take(4).ifEmpty{"FILE"},22f,26f,paint)
            }
            canvas.restore()
        }
    }
}
