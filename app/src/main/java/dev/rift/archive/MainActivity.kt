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
    private lateinit var list:AbsListView
    private lateinit var listHost:FrameLayout
    private lateinit var emptyView:TextView
    private lateinit var crumbs:LinearLayout
    private lateinit var breadcrumbScroll:HorizontalScrollView
    private lateinit var titleText:TextView
    private lateinit var layoutButton:TextView
    private var gridMode=false
    private var recursive=false
    private var category=""
    private var truncated=false
    private var requestedHz=0f
    private data class ArchiveSession(val item:Item,val working:String,val elevatedOrigin:Boolean,var password:String,var prefix:String="")
    private var archive:ArchiveSession?=null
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
        gridMode=preferences.getBoolean("grid",false)
        buildUi()
        requestMaxRefresh()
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
        requestMaxRefresh()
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
    @Suppress("DEPRECATION")
    private fun requestMaxRefresh() {
        val display=window.decorView.display ?: windowManager.defaultDisplay
        val currentMode=display.mode
        val max=display.supportedModes.filter{it.physicalWidth==currentMode.physicalWidth&&it.physicalHeight==currentMode.physicalHeight}.maxByOrNull{it.refreshRate}?:currentMode
        requestedHz=max.refreshRate
        val params=window.attributes
        if(Build.VERSION.SDK_INT>=34){params.preferredDisplayModeId=0;params.preferredRefreshRate=requestedHz}
        else{params.preferredRefreshRate=0f;params.preferredDisplayModeId=max.modeId}
        window.attributes=params
        if(Build.VERSION.SDK_INT>=35 && ::list.isInitialized){
            list.setRequestedFrameRate(requestedHz)
        }
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){super.onWindowFocusChanged(hasFocus);if(hasFocus)requestMaxRefresh()}
    private fun toolbarIcon(label:String,description:String,click:()->Unit)=text(label,24f,ink,true).apply {
        gravity=Gravity.CENTER;contentDescription=description;minimumWidth=dp(44);minimumHeight=dp(48)
        setOnClickListener{click()}
    }
    private fun buildUi(){
        body=column().apply{setBackgroundColor(bg)}
        setContentView(body)
        val top=row().apply{setBackgroundColor(surface);setPadding(dp(8),dp(4),dp(8),dp(4))}
        top.addView(toolbarIcon("☰","Navigation drawer"){locations()},LinearLayout.LayoutParams(dp(48),dp(52)))
        titleText=text("Internal storage",20f,ink,true).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END}
        top.addView(titleText,LinearLayout.LayoutParams(0,-2,1f))
        layoutButton=toolbarIcon(if(gridMode)"☷" else "▦","Toggle list or grid"){gridMode=!gridMode;preferences.edit().putBoolean("grid",gridMode).apply();layoutButton.text=if(gridMode)"☷" else "▦";buildBrowser();renderList();requestMaxRefresh()}
        top.addView(layoutButton,LinearLayout.LayoutParams(dp(48),dp(52)))
        top.addView(toolbarIcon("⋮","More options"){if(archive!=null)archiveTools() else menu()},LinearLayout.LayoutParams(dp(42),dp(52)))
        body.addView(top)
        val navigation=row().apply{setPadding(dp(8),0,dp(8),0);setBackgroundColor(surface)}
        navigation.addView(toolbarIcon("‹","Parent folder"){up()},LinearLayout.LayoutParams(dp(40),dp(46)))
        breadcrumbScroll=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false}
        crumbs=row();breadcrumbScroll.addView(crumbs)
        navigation.addView(breadcrumbScroll,LinearLayout.LayoutParams(0,dp(46),1f))
        mode=button("Local"){modeDialog()}.apply{minWidth=dp(72);textSize=11f}
        navigation.addView(mode,LinearLayout.LayoutParams(-2,dp(38)))
        body.addView(navigation)
        banner=text("",12f,accent,true).apply{setBackgroundColor(accentSoft);setPadding(dp(16),dp(10),dp(16),dp(10));setOnClickListener{if(!isGranted()&&!elevated)storagePermission() else modeDialog()}}
        body.addView(banner)
        val searchRow=row().apply{setPadding(dp(12),dp(10),dp(12),dp(6))}
        search=EditText(this).apply{
            hint="Search this folder";textSize=14f;isSingleLine=true;setTextColor(ink);setHintTextColor(muted)
            setPadding(dp(14),dp(6),dp(10),dp(6));background=shape(surface,24,line);inputType=InputType.TYPE_CLASS_TEXT
            addTextChangedListener(object:TextWatcher{
                private val refresh=Runnable{query=text.toString();selected.clear();load()}
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){removeCallbacks(refresh);postDelayed(refresh,200)}
                override fun afterTextChanged(s:Editable?){}
            })
        }
        searchRow.addView(search,LinearLayout.LayoutParams(0,dp(44),1f).apply{marginEnd=dp(8)})
        searchRow.addView(button("Sort"){sortDialog()},LinearLayout.LayoutParams(-2,dp(44)))
        body.addView(searchRow)
        val meta=row().apply{setPadding(dp(16),dp(3),dp(12),dp(6))}
        countText=text("",12f,muted,true);meta.addView(countText,LinearLayout.LayoutParams(0,-2,1f))
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleSmall).apply{visibility=View.GONE}
        meta.addView(progress,LinearLayout.LayoutParams(dp(22),dp(22)))
        meta.addView(toolbarIcon("↻","Refresh"){load()},LinearLayout.LayoutParams(dp(40),dp(34)));body.addView(meta)
        listHost=FrameLayout(this);body.addView(listHost,LinearLayout.LayoutParams(-1,0,1f));buildBrowser()
        actions=row().apply{setBackgroundColor(surface);setPadding(dp(8),dp(8),dp(2),dp(8))};body.addView(actions)
        renderActions()
    }
    private fun buildBrowser(){
        listHost.removeAllViews()
        list=if(gridMode)GridView(this).apply{numColumns=GridView.AUTO_FIT;columnWidth=dp(135);horizontalSpacing=dp(8);verticalSpacing=dp(8);stretchMode=GridView.STRETCH_COLUMN_WIDTH;setPadding(dp(12),dp(4),dp(12),dp(8));clipToPadding=false}
        else ListView(this).apply{divider=null;dividerHeight=0;setPadding(dp(8),0,dp(8),dp(8));clipToPadding=false}
        list.setSelector(android.R.color.transparent)
        list.adapter=BrowserAdapter()
        listHost.addView(list,FrameLayout.LayoutParams(-1,-1))
        emptyView=text("",15f,muted).apply{gravity=Gravity.CENTER;setPadding(dp(24),dp(20),dp(24),dp(20));visibility=View.GONE;setOnClickListener{if(error.isNotBlank())modeDialog()}}
        listHost.addView(emptyView,FrameLayout.LayoutParams(-1,-1))
        list.setOnItemClickListener{_,_,position,_->if(position==items.size){load(true)}else items.getOrNull(position)?.let{activate(it)}}
        list.setOnItemLongClickListener{_,_,position,_->items.getOrNull(position)?.let{if(!busy)toggle(it)};true}
    }
    private fun activate(item:Item){
        if(busy)return
        val a=archive
        when{
            selected.isNotEmpty()->toggle(item)
            item.link->showError("Symbolic links are not followed.")
            a!=null&&item.directory->{a.prefix=item.path;resetSearch();load()}
            a!=null->openMember(a,item,false)
            item.directory->go(item.path)
            isArchive(item.name)->archiveOpen(item)
            else->open(item,false)
        }
    }
    private inner class BrowserCell(val grid:Boolean):LinearLayout(this@MainActivity){
        val glyph=FileGlyph(Item("","",false,false,0,0),false)
        val label=text("",14f,ink,true).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}
        val detail=text("",11f,muted).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}
        val overflow=toolbarIcon("⋮","Item actions"){}
        init{
            orientation=if(grid)VERTICAL else HORIZONTAL;gravity=if(grid)Gravity.CENTER else Gravity.CENTER_VERTICAL
            setPadding(dp(10),dp(9),dp(8),dp(9));minimumHeight=dp(if(grid)142 else 64)
            addView(glyph,LayoutParams(dp(if(grid)54 else 42),dp(if(grid)54 else 42)).apply{if(grid)bottomMargin=dp(6) else marginEnd=dp(12)})
            val labels=column().apply{addView(label);addView(detail.apply{setPadding(0,dp(4),0,0)})}
            if(grid){label.gravity=Gravity.CENTER;detail.gravity=Gravity.CENTER;addView(labels,LayoutParams(-1,-2))}
            else{addView(labels,LayoutParams(0,-2,1f));addView(overflow,LayoutParams(dp(44),dp(44)));overflow.isFocusable=false}
        }
        fun bind(item:Item){
            val chosen=item.path in selected
            background=shape(if(chosen)accentSoft else if(grid)surface else bg,if(grid)14 else 8)
            glyph.item=item;glyph.chosen=chosen;glyph.invalidate()
            label.text=item.name
            detail.text=if(item.link)"Symbolic link" else if(item.directory)"Folder" else size(item.size)+if(recursive||category.isNotEmpty())" · "+File(item.path).parentFile?.name.orEmpty() else " · "+extension(item.name).uppercase(Locale.ROOT).ifEmpty{"File"}
            overflow.text=if(chosen)"✓" else "⋮";overflow.contentDescription="Actions for "+item.name
            overflow.setOnClickListener{if(busy)return@setOnClickListener;if(selected.isNotEmpty())toggle(item) else itemMenu(item)}
        }
    }
    private inner class BrowserAdapter:BaseAdapter(){
        override fun getCount()=items.size+if(items.size<total)1 else 0
        override fun getItem(position:Int)=items.getOrNull(position)
        override fun getItemId(position:Int)=position.toLong()
        override fun getViewTypeCount()=2
        override fun getItemViewType(position:Int)=if(position<items.size)0 else 1
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View{
            if(position==items.size)return (convertView as? TextView?:text("",14f,accent,true).apply{gravity=Gravity.CENTER;minHeight=dp(56)}).apply{text="Load more · ${items.size}/$total"}
            return (convertView as? BrowserCell?:BrowserCell(gridMode)).apply{bind(items[position])}
        }
    }
    private fun resetSearch(){if(query.isNotEmpty()){query="";search.setText("")};search.clearFocus();(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken,0)}
    private fun updateHeader(){
        if(!::mode.isInitialized||!::shizuku.isInitialized)return
        val a=archive
        mode.text=if(elevated)"Shizuku" else "Local";mode.setTextColor(if(elevated)accent else ink)
        mode.background=shape(if(elevated)accentSoft else surface,20,line)
        val rootLabel=if(root==filesDir.canonicalPath)"App files" else if(root==sharedRoot())"Internal storage" else File(root).name
        titleText.text=if(a!=null)if(a.prefix.isEmpty())a.item.name else a.prefix.substringAfterLast('/') else if(category.isNotEmpty())category.replaceFirstChar{it.uppercase()} else if(current==root)rootLabel else File(current).name
        crumbs.removeAllViews()
        fun crumb(label:String,click:()->Unit){crumbs.addView(text(label,13f,accent,true).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(9),0,dp(9),0);minHeight=dp(44);setOnClickListener{click()}})}
        fun separator(){crumbs.addView(text("›",17f,muted))}
        if(a!=null){
            crumb(a.item.name){a.prefix="";resetSearch();load()}
            var path="";for(part in a.prefix.split('/').filter{it.isNotEmpty()}){path=if(path.isEmpty())part else "$path/$part";val target=path;separator();crumb(part){a.prefix=target;resetSearch();load()}}
        }else{
            crumb(rootLabel){go(root)}
            var path=root;for(part in current.removePrefix(root).split('/').filter{it.isNotEmpty()}){path+="/$part";val target=path;separator();crumb(part){go(target)}}
            if(category.isNotEmpty()){separator();crumb(category.replaceFirstChar{it.uppercase()}){load()}}
        }
        breadcrumbScroll.post{breadcrumbScroll.fullScroll(View.FOCUS_RIGHT)}
        search.hint=if(a!=null)"Search archive folder" else if(recursive||category.isNotEmpty())"Search all matching files" else "Search this folder"
        val message=when{elevated&&!shizuku.active->"Shizuku disconnected · tap to reconnect";!elevated&&!isGranted()->"Enable all-files access to browse your device";requestedShizuku->"Shizuku · ${shizuku.status()}";else->""}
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
        val a=archive;val requestedPath=current;val requestedMode=elevated;val prefix=a?.prefix
        if(!more){items.clear();selected.clear();total=0;truncated=false;error="";renderList()}
        updateHeader()
        val req=if(a!=null)request("archive_browse","path" to a.working,"prefix" to a.prefix,"password" to a.password,"query" to query,"sort" to sort,"offset" to if(more)items.size else 0)
            else request(if(recursive||category.isNotEmpty())"search_tree" else "list","path" to current,"category" to category,"query" to query,"hidden" to hidden,"sort" to sort,"offset" to if(more)items.size else 0)
        task("Loading files",false,{execute(req,if(a!=null)false else requestedMode)},{d->
            if(current!=requestedPath||elevated!=requestedMode||archive!==a||a?.prefix!=prefix){load();return@task}
            val array=d.getJSONArray("items");for(i in 0 until array.length())items.add(Item.from(array.getJSONObject(i)))
            total=d.getInt("total");truncated=d.optBoolean("truncated");error="";renderList();if(!more)list.setSelection(0)
        },{message->error=message;renderList()})
    }
    private fun renderList(){
        if(!::list.isInitialized)return
        (list.adapter as BaseAdapter).notifyDataSetChanged()
        countText.text=if(selected.isNotEmpty())"${selected.size} selected" else "$total item${if(total==1)"" else "s"}${if(truncated)" · scan limit reached" else ""}"
        emptyView.text=if(error.isNotBlank())"Unable to open\n$error" else if(query.isNotBlank())"No matching files" else "This folder is empty"
        emptyView.visibility=if(items.isEmpty()&&!busy)View.VISIBLE else View.GONE
        renderActions()
    }
    private fun renderActions() {
        if(!::actions.isInitialized)return
        actions.removeAllViews()
        if(busy){appendButton(actions,"Working…"){};return}
        if(archive!=null){
            if(selected.isNotEmpty()){
                appendButton(actions,"Extract",true){archive?.let{extractDialog(it.item,it.password,selectedItems().map{m->m.path})}}
                appendButton(actions,"More"){archiveSelection()}
                appendButton(actions,"Clear"){selected.clear();renderList()}
            }else{
                appendButton(actions,"Extract",true){archive?.let{extractDialog(it.item,it.password)}}
                if(clipboard!=null)appendButton(actions,"Add files"){archiveAdd()}
                appendButton(actions,"Tools"){archiveTools()}
                appendButton(actions,"Close"){closeArchive()}
            }
            return
        }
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
        closeArchive(false);category="";recursive=false;selected.clear(); current=path
        if(query.isNotEmpty()){query="";search.setText("")}
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken,0)
        search.clearFocus();load()
    }
    private fun up(){
        if(selected.isNotEmpty()){selected.clear();renderList();return}
        archive?.let{a->if(a.prefix.isEmpty())closeArchive() else{a.prefix=a.prefix.substringBeforeLast('/',"");resetSearch();load()};return}
        if(category.isNotEmpty()||recursive){category="";recursive=false;resetSearch();load();return}
        if(current==root){toast("At storage root");return}
        val parent=File(current).parent?:root
        if(parent==root || parent.startsWith("$root/"))go(parent) else go(root)
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed(){
        when{busy->toast("Operation in progress");selected.isNotEmpty()->{selected.clear();renderList()};archive!=null||category.isNotEmpty()||recursive||current!=root->up();else->super.onBackPressed()}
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
        if(archive!=null)closeArchive()
        val description="Local uses normal Android storage permissions.\n\nShizuku uses its authorized shell/root file service for shared storage, including Android/data and Android/obb where the OS permits. Archive decoding always runs in the unprivileged app, including staged Shizuku files.\n\n${shizuku.status()}"
        AlertDialog.Builder(this).setTitle("Storage access").setMessage(description)
            .setPositiveButton("Shizuku"){_,_->if(shizuku.active){elevated=true;root=sharedRoot();if(!current.startsWith(root))current=root;load()}else{requestedShizuku=true;shizuku.connect();updateHeader();if(!shizuku.available)showError("Install and start Shizuku 13+ first, then return to Rift.")}}
            .setNeutralButton("Grant storage"){_,_->storagePermission()}
            .setNegativeButton("Local"){_,_->requestedShizuku=false;elevated=false;root=if(isGranted())sharedRoot() else filesDir.canonicalPath;if(!current.startsWith(root))current=root;load()}
            .show()
    }
    private fun locations(){
        if(busy)return
        val browse=column().apply{setPadding(dp(16),dp(12),dp(16),dp(16));setBackgroundColor(surface)}
        browse.addView(text("Rift",25f,ink,true).apply{setPadding(dp(10),dp(8),0,dp(14))})
        val dlg=android.app.Dialog(this)
        val scroller=ScrollView(this).apply{addView(browse)}
        dlg.setContentView(scroller)
        fun entry(label:String,action:()->Unit){browse.addView(text(label,16f,ink,true).apply{minHeight=dp(48);gravity=Gravity.CENTER_VERTICAL;setPadding(dp(14),dp(5),dp(12),dp(5));setOnClickListener{dlg.dismiss();action()}})}
        entry("Folder locations"){folderLocations()}
        entry("Internal storage"){if(isGranted()||elevated){root=sharedRoot();go(root)}else storagePermission()}
        entry("Downloads"){if(isGranted()||elevated){root=sharedRoot();go("$root/Download")}else storagePermission()}
        entry("Saved locations"){bookmarks()}
        browse.addView(text("Browse by type",12f,muted,true).apply{setPadding(dp(14),dp(14),0,dp(6))})
        for(c in listOf("images","video","audio","documents","archives"))entry(c.replaceFirstChar{it.uppercase()}){if(!isGranted()&&!elevated){storagePermission()}else{closeArchive(false);root=sharedRoot();current=root;category=c;recursive=true;resetSearch();load()}}
        entry("Storage access"){modeDialog()}
        dlg.show();dlg.window?.apply{setBackgroundDrawableResource(android.R.color.transparent);setLayout(dp(310).coerceAtMost(resources.displayMetrics.widthPixels-dp(30)),-1);setGravity(Gravity.START or Gravity.TOP)}
    }
    private fun folderLocations(){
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
        val labels=arrayOf("New folder or file","Go to path","Save current location","Storage access","Show ${if(hidden)"fewer files (hide hidden)" else "hidden files"}","Select all loaded files","About Rift",if(recursive)"Search current folder only" else "Search this folder and subfolders")
        AlertDialog.Builder(this).setTitle("Tools").setItems(labels){_,i->when(i){
            0->newMenu();1->pathDialog();2->saveBookmark();3->modeDialog();4->{hidden=!hidden;preferences.edit().putBoolean("hidden",hidden).apply();load()}
            5->{selected.addAll(items.filterNot{it.link}.map{it.path});renderList()}
            6->AlertDialog.Builder(this).setTitle("Rift Archive 0.2.0").setMessage("Native Kotlin interface. Rust file and archive engine. Shizuku v13+ connector.\n\nNo network permission, ads or account required.\n\nRequested refresh rate: ${requestedHz.toInt()} Hz. Actual display refresh: ${window.decorView.display?.refreshRate?.toInt()?:0} Hz. Android may limit the rate.").setPositiveButton("Close",null).show()
            7->{recursive=!recursive;category="";load()}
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
        if(archive!=null){archiveItemMenu(item);return}
        if(item.link){showError("Symbolic links are not supported.");return}
        val labels=mutableListOf("Rename","Copy","Move","Properties","Delete")
        if(!item.directory){labels.add(0,"Open with…");labels.add(1,"Share");labels.add("Split file");if(item.name.endsWith(".001"))labels.add("Join parts");if(extension(item.name) in setOf("txt","md","json","xml","csv","log","ini","conf","html","kt","rs","py","java","sh"))labels.add("Edit text")}
        if(isArchive(item.name)&&!item.directory){labels.add("View archive");labels.add("Extract");labels.add("Test archive")}
        AlertDialog.Builder(this).setTitle(item.name).setItems(labels.toTypedArray()){_,idx->when(labels[idx]){
            "Open with…"->open(item,false);"Share"->open(item,true);"Rename"->rename(item)
            "Copy"->{clipboard=Clipboard(listOf(item),false,elevated);renderActions();toast("Ready to paste")}
            "Move"->{clipboard=Clipboard(listOf(item),true,elevated);renderActions();toast("Navigate to the destination")}
            "Properties"->properties(item);"Delete"->delete(listOf(item))
            "Split file"->splitFile(item);"Join parts"->mutate(request("join","path" to item.path),"Joining parts","Joined");"Edit text"->editText(item)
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
        if(elevated&&!isGranted()){showError("Grant all-files access first for secure archive staging.");return false}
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
            val req=request("archive_create","path" to current,"name" to out,"paths" to JSONArray(files.map{it.path}),"password" to pass,"level" to intArrayOf(0,6,9)[level.selectedItemPosition])
            if(!elevated)mutate(req,"Creating archive","Archive created")
            else {
                val destination=current
                task("Creating archive",true,{
                    val stage=File(sharedRoot(),".rift-stage-"+UUID.randomUUID());if(!stage.mkdir())throw java.io.IOException("Cannot create staging folder")
                    try{
                        val inputs=File(stage,"inputs");inputs.mkdir()
                        execute(request("copy","path" to inputs.absolutePath,"paths" to JSONArray(files.map{it.path})),true)
                        req.put("path",stage.absolutePath).put("paths",JSONArray(files.map{File(inputs,it.name).absolutePath}))
                        val result=execute(req,false)
                        execute(request("move","path" to destination,"paths" to JSONArray(listOf(result.getString("path")))),true)
                        execute(request("delete","paths" to JSONArray(listOf(stage.absolutePath))),true)
                    }catch(e:Exception){throw java.io.IOException((e.message?:"Creation failed")+"\nStaging folder: "+stage.absolutePath)}
                },{toast("Archive created");load()})
            }
        }}
        dialog.show()
    }
    private fun stageArchive(item:Item,privileged:Boolean):String{
        if(!privileged)return item.path
        val folder=File(cacheDir,"archives/"+UUID.randomUUID())
        if(!folder.mkdirs())throw java.io.IOException("Cannot stage archive")
        val out=File(folder,item.name)
        try{response(NativeCore.stageFile(shizuku.openFile(item.path).detachFd(),out.absolutePath));return out.absolutePath}
        catch(e:Exception){folder.deleteRecursively();throw e}
    }
    private fun archiveOpen(item:Item,password:String=""){
        val privileged=elevated
        task("Reading archive",true,{
            val working=stageArchive(item,privileged)
            try{execute(request("archive_browse","path" to working,"password" to password),false);ArchiveSession(item,working,privileged,password)}
            catch(e:Exception){if(privileged)File(working).parentFile?.deleteRecursively();throw e}
        },{a->closeArchive(false);archive=a;recursive=false;category="";resetSearch();load()},
            {msg->AlertDialog.Builder(this).setTitle("Cannot read archive").setMessage(msg).setPositiveButton("Try password"){_,_->passwordPrompt{archiveOpen(item,it)}}.setNegativeButton("Close",null).show()})
    }
    private fun closeArchive(refresh:Boolean=true){
        val a=archive;archive=null
        if(a!=null&&a.elevatedOrigin)File(a.working).parentFile?.deleteRecursively()
        if(refresh){resetSearch();load()}
    }
    private fun archiveTools(){
        val a=archive?:return
        val choices=arrayOf("Extract entire archive","Test integrity","Set password","Select all loaded","Add copied files","Close archive")
        AlertDialog.Builder(this).setTitle(a.item.name).setItems(choices){_,i->when(i){
            0->extractDialog(a.item,a.password);1->testArchive(a.item,a.password)
            2->passwordPrompt{a.password=it;load()}
            3->{selected.addAll(items.map{it.path});renderList()}
            4->archiveAdd();5->closeArchive()
        }}.show()
    }
    private fun archiveItemMenu(item:Item){
        val a=archive?:return
        val choices=mutableListOf("Extract","Rename","Delete")
        if(!item.directory)choices.addAll(0,listOf("Open with…","Share"))
        AlertDialog.Builder(this).setTitle(item.name).setItems(choices.toTypedArray()){_,i->when(choices[i]){
            "Extract"->extractDialog(a.item,a.password,listOf(item.path))
            "Rename"->inputDialog("Rename member",item.name,"New name"){archiveEdit(request("archive_edit","action" to "rename","member" to item.path,"name" to it))}
            "Delete"->archiveDelete(listOf(item.path))
            "Open with…"->openMember(a,item,false);"Share"->openMember(a,item,true)
        }}.show()
    }
    private fun archiveSelection(){
        val a=archive?:return
        val choices=mutableListOf("Extract selected","Delete selected","Select all loaded")
        if(selected.size==1)choices.add("Rename")
        AlertDialog.Builder(this).setTitle("${selected.size} selected").setItems(choices.toTypedArray()){_,i->when(choices[i]){
            "Extract selected"->extractDialog(a.item,a.password,selectedItems().map{it.path})
            "Delete selected"->archiveDelete(selectedItems().map{it.path})
            "Select all loaded"->{selected.addAll(items.map{it.path});renderList()}
            "Rename"->{val item=selectedItems().first();inputDialog("Rename member",item.name,"New name"){archiveEdit(request("archive_edit","action" to "rename","member" to item.path,"name" to it))}}
        }}.show()
    }
    private fun archiveDelete(members:List<String>){
        AlertDialog.Builder(this).setTitle("Delete archive members?").setMessage("The archive will be rebuilt and tested. A backup of the original will be kept.")
            .setPositiveButton("Delete"){_,_->archiveEdit(request("archive_edit","action" to "delete","members" to JSONArray(members)))}
            .setNegativeButton("Cancel",null).show()
    }
    private fun archiveAdd(){
        val a=archive?:return
        val c=clipboard?:run{toast("Copy files in a normal folder first");return}
        if(c.elevated){showError("Copy the source files in Local mode first.");return}
        if(c.files.any{it.path==a.item.path}){showError("Cannot add an archive to itself.");return}
        AlertDialog.Builder(this).setTitle("Add files to archive?").setMessage("A tested replacement and backup will be created. Source files will not be deleted.")
            .setPositiveButton("Add"){_,_->archiveEdit(request("archive_edit","action" to "add","prefix" to a.prefix,"paths" to JSONArray(c.files.map{it.path})))}
            .setNegativeButton("Cancel",null).show()
    }
    private fun archiveEdit(req:JSONObject){
        val a=archive?:return
        if(a.elevatedOrigin){showError("Copy this archive to local storage before editing.");return}
        if(extension(a.item.name) !in setOf("zip","7z")){showError("ZIP and 7z editing is supported.");return}
        req.put("path",a.working).put("password",a.password)
        task("Rebuilding archive",true,{execute(req,false)},{d->toast("Archive updated · backup saved");load();AlertDialog.Builder(this).setTitle("Archive updated").setMessage("Original backup: "+d.optString("backup")).setPositiveButton("Close",null).show()})
    }
    private fun openMember(a:ArchiveSession,item:Item,share:Boolean){
        task("Preparing archive member",true,{
            val folder=File(cacheDir,"handoff/"+UUID.randomUUID());if(!folder.mkdirs())throw java.io.IOException("Cannot prepare member")
            execute(request("archive_extract","path" to a.working,"destination" to folder.absolutePath,"name" to "contents","password" to a.password,"members" to JSONArray(listOf(item.path))),false)
            HandoffProvider.uriFor(this,File(File(folder,"contents"),item.path))
        },{uri->launchHandoff(item,uri,share)})
    }
    private fun splitFile(item:Item){inputDialog("Split into raw .001 volumes","100","Part size in MiB"){v->
        val n=v.toLongOrNull();if(n==null||n !in 1..16384){showError("Enter 1–16384 MiB");return@inputDialog}
        mutate(request("split","path" to item.path,"bytes" to n*1024*1024),"Splitting file","Parts created")
    }}
    private fun editText(item:Item){
        val privileged=elevated
        task("Reading text",true,{execute(request("read_text","path" to item.path),privileged).getString("text")},{original->
            val field=EditText(this).apply{setText(original);gravity=Gravity.TOP;inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE;minLines=12;setTypeface(Typeface.MONOSPACE);textSize=13f}
            val scroller=ScrollView(this).apply{addView(field)}
            AlertDialog.Builder(this).setTitle(item.name).setView(scroller).setPositiveButton("Save backup & replace"){_,_->
                task("Saving text",true,{execute(request("write_text","path" to item.path,"original" to original,"text" to field.text.toString()),privileged)},{d->toast("Saved · backup created");load()})
            }.setNegativeButton("Cancel",null).show()
        })
    }
    private fun passwordPrompt(submit:(String)->Unit){
        val field=EditText(this).apply{hint="Archive password";inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD}
        val wrap=column().apply{setPadding(dp(22),0,dp(22),0);addView(field)}
        AlertDialog.Builder(this).setTitle("Archive password").setView(wrap).setPositiveButton("Continue"){_,_->submit(field.text.toString())}.setNegativeButton("Cancel",null).show()
    }
    private fun extractDialog(item:Item,password:String,members:List<String>?=null){
        val base=item.name.replace(Regex("(?i)\\.(tar\\.(gz|bz2|xz)|zip|7z|rar|tar|tgz|tbz2|txz|gz|bz2|xz|apk|jar)$"),"").ifBlank{"Extracted"}
        val form=column().apply{setPadding(dp(22),dp(8),dp(22),0)}
        val dest=EditText(this).apply{setText(current);hint="Destination folder";isSingleLine=true}
        val name=EditText(this).apply{setText(base);hint="New folder name";isSingleLine=true}
        val pass=EditText(this).apply{hint="Password (optional)";setText(password);inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD}
        form.addView(text("Destination folder",12f,muted,true));form.addView(dest)
        form.addView(text("Extract into a new folder",12f,muted,true));form.addView(name)
        form.addView(text("Password",12f,muted,true));form.addView(pass)
        AlertDialog.Builder(this).setTitle("Extract archive").setView(form).setPositiveButton("Extract"){_,_->
            val destination=dest.text.toString();val output=name.text.toString();val pw=pass.text.toString();val a=archive?.takeIf{it.item.path==item.path}
            val privileged=a?.elevatedOrigin?:elevated
            task("Extracting",true,{
                val working=a?.working?:stageArchive(item,privileged)
                try{
                    val req=request("archive_extract","path" to working,"destination" to destination,"name" to output,"password" to pw)
                    if(members!=null)req.put("members",JSONArray(members))
                    if(privileged){
                        if(!isGranted())throw java.io.IOException("Grant all-files access for secure shared-storage staging")
                        val stage=File(sharedRoot(),".rift-stage-"+UUID.randomUUID());if(!stage.mkdir())throw java.io.IOException("Cannot prepare staging")
                        req.put("destination",stage.absolutePath)
                        try{val result=execute(req,false);execute(request("move","path" to destination,"paths" to JSONArray(listOf(result.getString("path")))),true);stage.delete();result}
                        catch(e:Exception){throw java.io.IOException((e.message?:"Extraction failed")+"\nStaging folder: "+stage.absolutePath)}
                    }else execute(req,false)
                }finally{if(a==null&&privileged)File(working).parentFile?.deleteRecursively()}
            },{toast("Extracted");load()})
        }.setNegativeButton("Cancel",null).show()
    }
    private fun testArchive(item:Item,password:String){
        val a=archive?.takeIf{it.item.path==item.path};val privileged=a?.elevatedOrigin?:elevated
        task("Testing integrity",true,{val working=a?.working?:stageArchive(item,privileged);try{execute(request("archive_test","path" to working,"password" to password),false)}finally{if(a==null&&privileged)File(working).parentFile?.deleteRecursively()}},{AlertDialog.Builder(this).setTitle("Integrity test passed").setMessage("All supported archive members could be decoded.").setPositiveButton("Close",null).show();renderList()},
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
        },{uri->launchHandoff(item,uri,share)})
    }
    private fun launchHandoff(item:Item,uri:Uri,share:Boolean){
        val mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension(item.name))?:"application/octet-stream"
        val intent=if(share)Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM,uri) else Intent(Intent.ACTION_VIEW).setDataAndType(uri,mime)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);intent.clipData=android.content.ClipData.newRawUri(item.name,uri)
        runCatching{startActivity(Intent.createChooser(intent,if(share)"Share file" else "Open with"))}.onFailure{showError("No compatible app found")}
        renderList()
    }
    private fun toast(message:String)=Toast.makeText(this,message,Toast.LENGTH_SHORT).show()
    private fun showError(message:String){AlertDialog.Builder(this).setTitle("Rift").setMessage(message).setPositiveButton("Close",null).show()}
    private inner class FileGlyph(var item:Item,var chosen:Boolean):View(this@MainActivity) {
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
