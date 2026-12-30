package dev.rift.archive

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ColorDrawable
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
import android.view.Window
import android.view.WindowManager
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
    private data class ListingResult(val rows:List<Item>,val nextOffset:Int,val total:Int,val truncated:Boolean)
    private data class Clipboard(val files:List<Item>,val move:Boolean,val elevated:Boolean)
    private val preferences by lazy { getSharedPreferences("rift_settings", MODE_PRIVATE) }
    private val motion by lazy{RiftMotion(this)}
    private var activityBack:RiftActivityBack?=null
    private var presentedPlace:MotionPlace?=null
    private var actionsKey=""
    private var lastCrumbRoute:List<String>?=null
    private var lastCrumbArchive:ArchiveSession?=null
    private val appFilesRoot by lazy{filesDir.canonicalPath}
    private val worker=Executors.newSingleThreadExecutor()
    private val searchWorker=Executors.newSingleThreadExecutor()
    private val warmWorker=Executors.newSingleThreadExecutor(backgroundThreadFactory("rift-warm-index"))
    private var searchJob:java.util.concurrent.Future<*>?=null
    private val searchSerial=java.util.concurrent.atomic.AtomicLong(0)
    private val searchSession=UUID.randomUUID().toString()
    private var searchBusy=false
    private var pendingSearchResults=false
    private var searchAll=true
    private var searchOffset=0
    private var listingOffset=0
    private var listingToken:String?=null
    private var listingPrivileged=false
    private var folderObserver:android.os.FileObserver?=null
    private var folderChanged=false
    private val folderRefresh=Runnable{if(!isDestroyed&&!isFinishing){invalidateLocalIndex();folderChanged=true;if(!busy&&!searchBusy&&selected.isEmpty()&&::list.isInitialized&&list.firstVisiblePosition==0&&archive==null&&query.isBlank()&&category.isBlank())load() else renderList(false)}}
    private var searchIndexing=false
    private var searchScanned=0
    private val searchHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private val searchDebounce=Runnable{if(!isDestroyed&&!isFinishing)load()}
    private val searchPoll=Runnable{if(!isDestroyed&&!isFinishing&&query.isNotBlank()&&searchIndexing)searchFiles(false,true)}
    private var pausedAt=0L
    private lateinit var breadcrumbBar:LinearLayout
    private lateinit var scopeButton:TextView
    private lateinit var fab:TextView
    private lateinit var thumbnailer:PickerThumbnails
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
    private var onAccent=Color.WHITE
    private var folderTarget:EditText?=null
    private var exportPending:Pair<Item,Boolean>?=null
    private var importPending:Pair<String,Boolean>?=null
    private data class InstallRequest(val uris:List<Uri>,val bundle:Boolean)
    private var installPending:InstallRequest?=null
    // UI-owned snapshot; generation guards prevent callbacks after navigation.
    private var recentSnapshot:RecentListing.Snapshot?=null
    private val recentWorker=Executors.newSingleThreadExecutor()
    private var recentSignal:android.os.CancellationSignal?=null
    private var recentJob:java.util.concurrent.Future<*>?=null
    private var recentGeneration=0L
    private var recentRefreshing=false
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
    private fun button(label:String,main:Boolean=false,click:()->Unit):TextView = text(label,13f,if(main)onAccent else ink,true).apply {
        gravity=Gravity.CENTER; minHeight=dp(44); setPadding(dp(12),dp(8),dp(12),dp(8))
        background=shape(if(main)accent else surface,11,if(main)0 else line);foreground=motion.feedback(if(main)onAccent else ink,11f)
        setOnClickListener { click() }; isClickable=true; isFocusable=true
    }
    private fun appendButton(row:LinearLayout,label:String,main:Boolean=false,click:()->Unit) {
        row.addView(button(label,main,click),LinearLayout.LayoutParams(0,dp(46),1f).apply { marginEnd=dp(6) })
    }
    private fun isGranted():Boolean=if(Build.VERSION.SDK_INT>=30)Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED
    private fun sharedRoot()=Environment.getExternalStorageDirectory().absolutePath
    override fun onCreate(savedInstanceState:Bundle?) {
        RiftTheme.beforeCreate(this)
        super.onCreate(savedInstanceState)
        StageCleanup.schedule(cacheDir,if(Build.VERSION.SDK_INT>=30)getExternalFilesDir("archive-stage") else null)
        val colors=RiftTheme.palette(this);RiftTheme.apply(this,colors)
        dark=colors.dark;bg=colors.bg;surface=colors.surface;ink=colors.ink;muted=colors.muted;line=colors.line;accent=colors.accent;accentSoft=colors.accentSoft;onAccent=colors.onAccent
        hidden=preferences.getBoolean("hidden",false);sort=preferences.getString("sort","name")?:"name"
        root=if(isGranted())sharedRoot() else filesDir.canonicalPath
        current=root
        savedInstanceState?.getStringArrayList("pending_install")?.takeIf{it.isNotEmpty()}?.let{installPending=InstallRequest(it.map(Uri::parse),savedInstanceState.getBoolean("pending_install_bundle"))}
        savedInstanceState?.getString("pending_import")?.let{importPending=it to savedInstanceState.getBoolean("pending_import_elevated")}
        savedInstanceState?.getBundle("pending_export")?.let{b->
            val path=b.getString("path")?:return@let
            exportPending=Item(b.getString("name").orEmpty(),path,false,false,b.getLong("size"),b.getLong("modified")) to b.getBoolean("elevated")
        }
        savedInstanceState?.getString("local_path")?.takeIf{!savedInstanceState.getBoolean("elevated")&&isGranted()&&it.startsWith(root)&&File(it).isDirectory}?.let{current=it}
        if(savedInstanceState?.getBoolean("recent")==true&&isGranted()){category="recent";recursive=true}
        if(savedInstanceState!=null&&!savedInstanceState.getBoolean("elevated")){
            query=savedInstanceState.getString("search_query").orEmpty();searchAll=savedInstanceState.getBoolean("search_all",true)
            if(isGranted()){category=savedInstanceState.getString("category").orEmpty();recursive=savedInstanceState.getBoolean("recursive")}
        }
        gridMode=preferences.getBoolean("grid",false)
        thumbnailer=PickerThumbnails()
        buildUi()
        activityBack=RiftActivityBack(window,motion,body,{consumesBack()},{!busy&&consumesBack()}){onBackPressed()}
        activityBack?.sync()
        if(query.isNotEmpty())search.setText(query)
        requestMaxRefresh()
        shizuku=ShizukuBridge(this) { runOnUiThread {
            if(isFinishing || isDestroyed)return@runOnUiThread
            if(requestedShizuku && shizuku.active) {
                requestedShizuku=false;elevated=true; root=sharedRoot()
                if(!current.startsWith(root))current=root
                selected.clear(); load();warmSearch()
            }
            updateHeader()
        } }
        shizuku.register()
        load();warmSearch()
        if(savedInstanceState==null)body.post{if(!isFinishing&&!isDestroyed)offerRecovery()}
    }
    private fun offerRecovery(){
        if(preferences.contains("import_recovery"))toast("Interrupted import retained · use Import to recover")
        val operations=OperationJournal.recovery(this)
        if(operations.isNotEmpty())AlertDialog.Builder(this).setTitle("Previous file operation").setMessage(operations.joinToString("\n")+"\n\nCheck the output before retrying. Rift will not automatically repeat a file operation.").setPositiveButton("Close",null).show()
        val draft=OperationJournal.readDraft(this)?:return
        if(!isGranted()&&!draft.path.startsWith(filesDir.absolutePath+"/")){OperationJournal.clearDraft(this);return}
        AlertDialog.Builder(this).setTitle("Recover unsaved text?").setMessage(File(draft.path).name).setPositiveButton("Recover"){_,_->showTextEditor(Item(File(draft.path).name,draft.path,false,false,0,0),false,draft.text,draft.digest)}.setNegativeButton("Discard"){_,_->OperationJournal.clearDraft(this)}.show()
    }
    override fun onResume() {
        super.onResume()
        RiftDocumentsProvider.permissionChanged(this,isGranted())
        requestMaxRefresh()
        if(!::shizuku.isInitialized)return
        PackageInstalls.resume(this)
        if(!elevated && isGranted() && root==filesDir.canonicalPath) {root=sharedRoot();current=root;load()}
        updateHeader()
        if(pausedAt>0&&!busy){
            val elapsed=android.os.SystemClock.elapsedRealtime()-pausedAt
            if(elapsed>1500){RecentDates.invalidate();invalidateLocalIndex();if(elevated)warmWorker.submit{runCatching{execute(request("index_invalidate"),true)}};if(query.isNotBlank())load() else if(category.isBlank()&&archive==null&&selected.isEmpty()&&list.firstVisiblePosition==0)load()}
            if(elapsed>1500&&category=="recent"&&query.isBlank())load(preserveRecent=true)
        }
        warmSearch()
    }
    override fun onPause(){pausedAt=android.os.SystemClock.elapsedRealtime();PackageInstalls.detach(this);super.onPause()}
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==20)RiftDocumentsProvider.permissionChanged(this,isGranted())
        if(requestCode==20 && isGranted()){root=sharedRoot();current=root;load();warmSearch()}
    }
    override fun onSaveInstanceState(out:Bundle){
        super.onSaveInstanceState(out);out.putString("local_path",current);out.putBoolean("elevated",elevated);out.putBoolean("recent",category=="recent");out.putString("search_query",if(archive==null)query else "");out.putBoolean("search_all",searchAll);out.putString("category",category);out.putBoolean("recursive",recursive)
        installPending?.let{out.putStringArrayList("pending_install",ArrayList(it.uris.map(Uri::toString)));out.putBoolean("pending_install_bundle",it.bundle)}
        importPending?.let{out.putString("pending_import",it.first);out.putBoolean("pending_import_elevated",it.second)}
        exportPending?.let{(item,privileged)->out.putBundle("pending_export",Bundle().apply{putString("name",item.name);putString("path",item.path);putLong("size",item.size);putLong("modified",item.modified);putBoolean("elevated",privileged)})}
    }
    override fun onDestroy() {
        activityBack?.close();activityBack=null
        folderObserver?.stopWatching();folderObserver=null;searchHandler.removeCallbacks(folderRefresh);cancelListing();PackageInstalls.detach(this)
        if(::shizuku.isInitialized)shizuku.close()
        cancelRecent();recentWorker.shutdownNow()
        searchHandler.removeCallbacksAndMessages(null);cancelSearch();searchWorker.shutdownNow();warmWorker.shutdownNow();if(::thumbnailer.isInitialized)thumbnailer.close()
        worker.shutdown()
        super.onDestroy()
    }
    private fun requestMaxRefresh(){requestedHz=requestFastDisplay(window,if(::list.isInitialized)list else null)}
    override fun onWindowFocusChanged(hasFocus:Boolean){super.onWindowFocusChanged(hasFocus);if(hasFocus)requestMaxRefresh()}
    private fun toolbarIcon(label:String,description:String,click:()->Unit)=IconText(this).apply {
        text=label;setTextColor(ink);gravity=Gravity.CENTER;contentDescription=description;minimumWidth=dp(44);minimumHeight=dp(44)
        foreground=motion.feedback(ink,22f);setOnClickListener{click()};isFocusable=true
    }
    private fun buildUi(){
        body=column().apply{setBackgroundColor(bg)}
        setContentView(body)
        val top=row().apply{setBackgroundColor(surface);setPadding(dp(4),dp(2),dp(4),dp(2))}
        top.addView(toolbarIcon("☰","Locations"){locations()},LinearLayout.LayoutParams(dp(48),dp(54)))
        titleText=text("Internal storage",20f,ink,true).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END}
        top.addView(titleText,LinearLayout.LayoutParams(0,-2,1f))
        layoutButton=toolbarIcon(if(gridMode)"☷" else "▦","Toggle list or grid"){gridMode=!gridMode;preferences.edit().putBoolean("grid",gridMode).apply();layoutButton.text=if(gridMode)"☷" else "▦";val pos=list.firstVisiblePosition;buildBrowser();renderList();list.setSelection(pos);requestMaxRefresh();motion.layoutChanged(list)}
        top.addView(layoutButton,LinearLayout.LayoutParams(dp(44),dp(54)))
        top.addView(toolbarIcon("⋮","More options"){if(archive!=null)archiveTools() else menu()},LinearLayout.LayoutParams(dp(44),dp(54)))
        body.addView(top)
        breadcrumbBar=row().apply{setPadding(dp(6),0,dp(8),0);setBackgroundColor(surface)}
        breadcrumbBar.addView(toolbarIcon("‹","Parent folder"){up()},LinearLayout.LayoutParams(dp(36),dp(36)))
        breadcrumbScroll=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false}
        crumbs=row();breadcrumbScroll.addView(crumbs);breadcrumbBar.addView(breadcrumbScroll,LinearLayout.LayoutParams(0,dp(38),1f));body.addView(breadcrumbBar)
        banner=text("",12f,accent,true).apply{setBackgroundColor(accentSoft);setPadding(dp(16),dp(10),dp(16),dp(10));setOnClickListener{if(!isGranted()&&!elevated)storagePermission() else modeDialog()}}
        body.addView(banner)
        val searchRow=row().apply{setPadding(dp(12),dp(8),dp(12),dp(3))}
        val searchField=row().apply{background=shape(surface,24,line)}
        searchField.addView(toolbarIcon("⌕","Search files"){search.requestFocus();(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(search,InputMethodManager.SHOW_IMPLICIT)},LinearLayout.LayoutParams(dp(48),dp(48)))
        search=EditText(this).apply{
            hint="Search all files";textSize=14f;isSingleLine=true;setTextColor(ink);setHintTextColor(muted);setPadding(0,dp(5),dp(4),dp(5));background=null;inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener{_,_,_->searchHandler.removeCallbacks(searchDebounce);clearFocus();(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken,0);load();true}
            setOnFocusChangeListener{_,_->updateFab()}
            addTextChangedListener(object:TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){
                    val value=s?.toString().orEmpty()
                    if(query!=value){
                        query=value;selected.clear();cancelSearch();motion.reset(list);motion.reset(emptyView)
                        if(archive==null&&value.isNotBlank()){pendingSearchResults=true;this@MainActivity.error="";search.error=null;searchBusy=true;renderList()}
                        updateHeader();updateFab();searchHandler.postDelayed(searchDebounce,SearchTiming.debounce(searchConstrained()))
                    }
                }
                override fun afterTextChanged(s:Editable?){}
            })
        }
        searchField.addView(search,LinearLayout.LayoutParams(0,dp(48),1f))
        searchField.addView(toolbarIcon("×","Clear search"){if(query.isNotEmpty()){query="";search.setText("");cancelSearch();load()}else search.clearFocus()},LinearLayout.LayoutParams(dp(48),dp(48)))
        searchRow.addView(searchField,LinearLayout.LayoutParams(-1,dp(48)));body.addView(searchRow)
        val meta=row().apply{setPadding(dp(16),dp(1),dp(8),dp(3))}
        countText=text("",12f,muted,true);meta.addView(countText,LinearLayout.LayoutParams(0,-2,1f))
        scopeButton=text("All storage",12f,accent,true).apply{gravity=Gravity.CENTER;setPadding(dp(8),dp(6),dp(8),dp(6));setOnClickListener{searchAll=!searchAll;load()}}
        meta.addView(scopeButton,LinearLayout.LayoutParams(-2,dp(48)))
        mode=text("Local",12f,muted,true).apply{gravity=Gravity.CENTER;setPadding(dp(6),0,dp(6),0);setOnClickListener{modeDialog()}}
        meta.addView(mode,LinearLayout.LayoutParams(-2,dp(48)))
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleSmall).apply{visibility=View.GONE};meta.addView(progress,LinearLayout.LayoutParams(dp(20),dp(20)))
        meta.addView(text("Sort",12f,accent,true).apply{gravity=Gravity.CENTER;setPadding(dp(8),0,dp(8),0);setOnClickListener{sortDialog()}},LinearLayout.LayoutParams(-2,dp(48)))
        meta.addView(toolbarIcon("↻","Refresh"){refreshListing()},LinearLayout.LayoutParams(dp(48),dp(48)));body.addView(meta)
        actions=row().apply{setBackgroundColor(surface);setPadding(dp(8),dp(2),dp(2),dp(6));visibility=View.GONE}
        body.addView(actions)
        listHost=FrameLayout(this);body.addView(listHost,LinearLayout.LayoutParams(-1,0,1f));buildBrowser()
        renderActions()
    }
    private fun updateFab(){if(!::fab.isInitialized)return;motion.show(fab,!busy&&!searchBusy&&query.isBlank()&&selected.isEmpty()&&clipboard==null&&archive==null&&category.isEmpty()&&(!::search.isInitialized||!search.hasFocus()),"fab")}
    private fun refreshListing(){
        RecentDates.invalidate()
        runCatching{NativeCore.execute(request("index_invalidate").toString(),false)}
        if(elevated&&::shizuku.isInitialized&&shizuku.active){
            task("Refreshing",false,{execute(request("index_invalidate"),true)},{load()})
        }else load()
    }
    private fun buildBrowser(){
        listHost.removeAllViews()
        list=if(gridMode)GridView(this).apply{numColumns=GridView.AUTO_FIT;columnWidth=dp(135);horizontalSpacing=dp(8);verticalSpacing=dp(8);stretchMode=GridView.STRETCH_COLUMN_WIDTH;setPadding(dp(12),dp(4),dp(12),dp(8));clipToPadding=false}
        else ListView(this).apply{divider=null;dividerHeight=0;setPadding(dp(8),0,dp(8),dp(8));clipToPadding=false}
        list.setSelector(motion.feedback(ink,if(gridMode)14f else 8f));list.setDrawSelectorOnTop(true)
        list.adapter=BrowserAdapter()
        listHost.addView(list,FrameLayout.LayoutParams(-1,-1))
        emptyView=text("",15f,muted).apply{gravity=Gravity.CENTER;setPadding(dp(24),dp(20),dp(24),dp(20));visibility=View.GONE;setOnClickListener{if(error.isNotBlank())modeDialog()}}
        listHost.addView(emptyView,FrameLayout.LayoutParams(-1,-1))
        fab=IconText(this).apply{text="+";setTextColor(onAccent);background=shape(accent,18);foreground=motion.feedback(onAccent,18f);visibility=View.GONE;elevation=dp(3).toFloat();contentDescription="Create file or folder";setOnClickListener{newMenu()}}
        listHost.addView(fab,FrameLayout.LayoutParams(dp(54),dp(54),Gravity.BOTTOM or Gravity.END).apply{marginEnd=dp(16);bottomMargin=dp(18)})
        list.setOnScrollListener(object:AbsListView.OnScrollListener{
            override fun onScrollStateChanged(view:AbsListView?,state:Int){}
            override fun onScroll(view:AbsListView?,first:Int,visible:Int,n:Int){
                if(visible>0&&first+visible>=items.size-20&&items.size<total&&!busy&&!searchBusy&&!searchIndexing&&!pendingSearchResults)list.post{if(items.size<total&&!busy&&!searchBusy&&!searchIndexing&&!pendingSearchResults)load(true)}
            }
        });updateFab()

        list.setOnItemClickListener{_,_,position,_->if(!pendingSearchResults){if(position==items.size){load(true)}else items.getOrNull(position)?.let{activate(it)}}}
        list.setOnItemLongClickListener{_,_,position,_->items.getOrNull(position)?.let{if(!busy&&!pendingSearchResults){if(selected.isEmpty())itemMenu(it) else {if(it.path !in selected)toggle(it);if(archive!=null)archiveSelection() else selectionMenu()}}};true}
    }
    private fun activate(item:Item){
        if(busy||pendingSearchResults)return
        val a=archive
        when{
            selected.isNotEmpty()->toggle(item)
            item.link->showError("Symbolic links are not followed.")
            a!=null&&item.directory->{a.prefix=item.path;resetSearch();load()}
            a!=null->openMember(a,item,false)
            item.directory->go(item.path)
            isInstallable(item.name)->installItems(listOf(item))
            isArchive(item.name)->archiveOpen(item)
            else->open(item,false)
        }
    }
    private inner class BrowserCell(val grid:Boolean):LinearLayout(this@MainActivity){
        val glyph=FileGlyph(Item("","",false,false,0,0),false)
        val thumb=ImageView(this@MainActivity).apply{scaleType=ImageView.ScaleType.CENTER_CROP}
        val media=FrameLayout(this@MainActivity).apply{addView(glyph,FrameLayout.LayoutParams(-1,-1));addView(thumb,FrameLayout.LayoutParams(-1,-1));thumb.visibility=View.GONE}
        val label=text("",14f,ink,true).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}
        val detail=text("",12f,muted).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}
        val parentLine=text("",12f,muted).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.MIDDLE;visibility=View.GONE}
        val overflow=toolbarIcon("⋮","Item actions"){}
        init{
            orientation=if(grid)VERTICAL else HORIZONTAL;gravity=if(grid)Gravity.CENTER else Gravity.CENTER_VERTICAL
            setPadding(dp(10),dp(9),dp(8),dp(9));minimumHeight=dp(if(grid)142 else 64)
            addView(media,LayoutParams(dp(if(grid)64 else 42),dp(if(grid)64 else 42)).apply{if(grid)bottomMargin=dp(6) else marginEnd=dp(12)})
            val labels=column().apply{addView(label);addView(detail.apply{setPadding(0,dp(4),0,0)});addView(parentLine.apply{setPadding(0,dp(3),0,0)})}
            if(grid){label.gravity=Gravity.CENTER;detail.gravity=Gravity.CENTER;addView(labels,LayoutParams(-1,-2))}
            else{addView(labels,LayoutParams(0,-2,1f));addView(overflow,LayoutParams(dp(48),dp(48)));overflow.isFocusable=false}
        }
        fun bind(item:Item){
            val chosen=item.path in selected
            background=shape(if(chosen)accentSoft else if(grid)surface else bg,if(grid)14 else 8)
            glyph.item=item;glyph.chosen=chosen;glyph.invalidate()
            val imageRow=!chosen&&!elevated&&archive==null&&!item.directory&&PickerContract.localMime(item.name).startsWith("image/")
            if(imageRow){if(thumb.visibility!=View.VISIBLE)thumb.visibility=View.VISIBLE;thumbnailer.bind(thumb,item.path,item.modified,item.size)}
            else{thumbnailer.clear(thumb);if(thumb.visibility!=View.GONE)thumb.visibility=View.GONE}
            label.text=if(pendingSearchResults)item.name else highlightFilename(item.name,query,accent)
            detail.text=if(item.link)"Symbolic link" else if(item.directory)"Folder" else size(item.size)+" · "+extension(item.name).uppercase(Locale.ROOT).ifEmpty{"File"}
            val showPath=archive==null&&(query.isNotBlank()||recursive||category.isNotEmpty())
            parentLine.visibility=if(showPath)View.VISIBLE else View.GONE
            if(showPath)parentLine.text=File(item.path).parent.orEmpty().removePrefix(sharedRoot()).ifBlank{"/"}
            overflow.text=if(chosen)"✓" else "⋮";overflow.contentDescription="Actions for "+item.name
            overflow.setOnClickListener{if(busy||pendingSearchResults)return@setOnClickListener;if(selected.isNotEmpty())toggle(item) else itemMenu(item)}
        }
    }
    private inner class BrowserAdapter:BaseAdapter(){
        override fun getCount()=items.size+if(items.size<total&&!pendingSearchResults)1 else 0
        override fun getItem(position:Int)=items.getOrNull(position)
        override fun getItemId(position:Int)=position.toLong()
        override fun getViewTypeCount()=2
        override fun getItemViewType(position:Int)=if(position<items.size)0 else 1
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View{
            if(position==items.size)return (convertView as? TextView?:text("",14f,accent,true).apply{gravity=Gravity.CENTER;minHeight=dp(56)}).apply{text="Load more · ${items.size}/$total"}
            return (convertView as? BrowserCell?:BrowserCell(gridMode)).apply{bind(items[position])}
        }
    }
    private fun resetSearch(){cancelSearch();if(query.isNotEmpty()){query="";search.setText("")};search.clearFocus();(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken,0)}
    private fun updateHeader(){
        activityBack?.sync()
        if(!::mode.isInitialized||!::shizuku.isInitialized)return
        val a=archive
        mode.text=if(elevated)"Shizuku" else "Local";mode.setTextColor(if(elevated)accent else muted)
        mode.background=null;mode.visibility=if(a==null&&query.isNotBlank()&&!elevated)View.GONE else View.VISIBLE
        scopeButton.visibility=if(a==null&&query.isNotBlank())View.VISIBLE else View.GONE;scopeButton.text=if(searchAll)"All storage" else "This folder"
        breadcrumbBar.visibility=if(a!=null||current!=root&&query.isBlank()||category.isNotEmpty()&&query.isBlank())View.VISIBLE else View.GONE
        val rootLabel=if(root==appFilesRoot)"App files" else if(root==sharedRoot())"Internal storage" else File(root).name
        titleText.text=if(a==null&&query.isNotBlank())"Search results" else if(a!=null)if(a.prefix.isEmpty())a.item.name else a.prefix.substringAfterLast('/') else if(category=="recent")"Recent files" else if(category.isNotEmpty())category.replaceFirstChar{it.uppercase()} else if(current==root)rootLabel else File(current).name
        val crumbRoute=listOf(root,current,category,a?.prefix.orEmpty())
        if(lastCrumbRoute!=crumbRoute||lastCrumbArchive!==a){
        lastCrumbRoute=crumbRoute;lastCrumbArchive=a
        crumbs.removeAllViews()
        fun crumb(label:String,click:()->Unit){crumbs.addView(text(label,13f,accent,true).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(9),0,dp(9),0);minHeight=dp(48);setOnClickListener{click()}})}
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
        }
        search.hint=if(a!=null)"Search archive folder" else if(searchAll)"Search all files" else "Search this folder and subfolders"
        val message=when{elevated&&!shizuku.active->"Shizuku disconnected · tap to reconnect";!elevated&&!isGranted()->"Enable all-files access to browse your device";requestedShizuku->"Shizuku · ${shizuku.status()}";else->""}
        banner.visibility=if(message.isEmpty())View.GONE else View.VISIBLE;banner.text=message
    }
    private fun invalidateLocalIndex(){runCatching{NativeCore.execute(request("index_invalidate").toString(),false)}}
    private fun execute(req:JSONObject, privileged:Boolean=elevated, allowPartial:Boolean=false):JSONObject {
        try{
            val d=response(if(privileged)shizuku.execute(req.toString()) else NativeCore.execute(req.toString(),false))
            if(!allowPartial&&(d.optJSONArray("failures")?.length()?:0)>0)
                throw java.io.IOException(batchMessage(d))
            return d
        }
        finally{if(privileged&&req.optString("op") in setOf("mkdir","touch","rename","delete","copy","move","split","join","write_text"))invalidateLocalIndex()}
    }
    private fun resultPaths(d:JSONObject,key:String):Set<String>{val a=d.optJSONArray(key)?:return emptySet();return (0 until a.length()).map{a.optString(it)}.toSet()}
    private fun batchMessage(d:JSONObject):String{
        val a=d.optJSONArray("failures")?:JSONArray()
        return "${d.optInt("count")} completed; ${a.length()} failed.\n"+(0 until minOf(a.length(),8)).joinToString("\n"){a.opt(it).toString()}
    }
    private fun <T> task(label:String,blocking:Boolean=true,job:()->T,success:(T)->Unit,fail:((String)->Unit)?=null){
        if(busy){if(!blocking)pendingRefresh=true;else toast("Another operation is running");return}
        if(blocking)RecentDates.invalidate()
        busy=true;progress.visibility=View.VISIBLE;countText.text=label
        if(label=="Loading files"&&::emptyView.isInitialized)emptyView.visibility=View.GONE
        renderActions()
        val dialog=if(blocking)AlertDialog.Builder(this).setTitle(label)
            .setView(ProgressBar(this).apply {isIndeterminate=true;setPadding(dp(24),dp(20),dp(24),dp(20))})
            .setCancelable(false).create().also{it.show()} else null
        worker.execute {
            val ticket=if(blocking)OperationJournal.begin(applicationContext,label) else null
            val result=if(blocking&&ticket==null)Result.failure<T>(java.io.IOException("Cannot record operation safely")) else runCatching(job)
            OperationJournal.finish(applicationContext,ticket,result.isSuccess&&((result.getOrNull() as? JSONObject)?.optJSONArray("failures")?.length()?:0)==0)
            if(blocking&&label in setOf("Deleting","Moving","Copying","Creating archive","Extracting","Saving text","Rebuilding archive","Importing files","Recovering import","Joining parts","Creating folder","Renaming"))RiftDocumentsProvider.storageChanged(applicationContext)
            runOnUiThread {
                if(isDestroyed || isFinishing)return@runOnUiThread
                OperationJournal.delivered(applicationContext,ticket)
                busy=false;progress.visibility=View.GONE;dialog?.dismiss()
                result.fold(onSuccess=success,onFailure={val message=it.message?:"Operation failed";if(fail!=null)fail(message) else showError(message)})
                renderActions()
                if(pendingRefresh&&!busy){pendingRefresh=false;load()}
            }
        }
    }
    private fun cancelSearch(){
        searchHandler.removeCallbacks(searchDebounce);searchHandler.removeCallbacks(searchPoll)
        val old=searchSerial.getAndIncrement();searchJob?.cancel(true);searchJob=null;searchBusy=false;searchIndexing=false;searchScanned=0
        runCatching{NativeCore.execute(request("picker_cancel","session" to searchSession,"generation" to old).toString(),false)}
        if(elevated&&::shizuku.isInitialized&&!warmWorker.isShutdown)warmWorker.submit{runCatching{execute(request("snapshot_cancel","snapshot_id" to "$searchSession-$old"),true)}}
    }
    private fun warmSearch(){
        if(!::shizuku.isInitialized||(!isGranted()&&!elevated)||isFinishing||isDestroyed||category=="recent"||busy)return
        val privilege=elevated;val base=root
        warmWorker.submit{runCatching{execute(request("index_warm","root" to base,"index_roots" to JSONArray(storageVolumes()),"progressive" to true),privilege)}}
    }
    private fun searchFiles(more:Boolean,partial:Boolean=false){
        if((more||partial)&&searchJob!=null)return
        if(more&&searchIndexing)return
        if(!more&&!partial){motion.reset(list);motion.reset(emptyView);cancelSearch();pendingSearchResults=true;selected.clear();searchOffset=0;error="";truncated=false}
        val gen=searchSerial.get();val term=query;val mode=elevated;val location=current;val base=root;val access=isGranted()||mode
        val scope=searchAll;val order=sort;val showHidden=hidden;val offset=searchOffset
        if(!partial){searchBusy=true;updateHeader();renderList()}
        searchJob=searchWorker.submit{
            try{
                if(searchSerial.get()!=gen)return@submit
                val volumes=if(access)storageVolumes()else listOf(base)
                val req=when{
            mode&&more->request("snapshot_page","snapshot_id" to "$searchSession-$gen","offset" to offset)
            mode->request("search_tree","snapshot_id" to "$searchSession-$gen","root" to base,"path" to location,"index_roots" to JSONArray(volumes),"indexed" to true,"progressive" to true,"scope_all" to scope,"query" to term,"hidden" to showHidden,"sort" to order,"offset" to if(more)offset else 0)
            more->request("picker_page","session" to searchSession,"generation" to gen,"offset" to offset)
            else->request("picker_begin","root" to base,"path" to location,"session" to searchSession,"generation" to gen,"index_roots" to JSONArray(volumes),"indexed" to true,"progressive" to true,"scope_all" to scope,"recursive" to true,"include_dirs" to true,"query" to term,"hidden" to showHidden,"sort" to order,"descending" to (order!="name"),"mime_types" to JSONArray(listOf("*/*")))
                }
                if(searchSerial.get()!=gen)return@submit
                val result=execute(req,mode);val array=result.getJSONArray("items");val found=ArrayList<Item>()
                for(i in 0 until array.length())found.add(Item.from(array.getJSONObject(i)))
                runOnUiThread{
                    if(searchSerial.get()!=gen||query!=term||current!=location||elevated!=mode||isDestroyed||isFinishing)return@runOnUiThread
                    val first=list.firstVisiblePosition
                    val anchor=items.getOrNull(first)?.path
                    val top=list.getChildAt(0)?.top?:0
                    val wasIndexing=searchIndexing
                    searchIndexing=result.optBoolean("indexing");searchScanned=result.optInt("scanned")
                    val nextTotal=result.getInt("total")
                    // Preserve previous rows while an empty progressive generation
                    // is still scanning. They stay visibly dimmed and inert.
                    if(pendingSearchResults&&found.isEmpty()&&searchIndexing&&items.isNotEmpty()){
                        searchBusy=false;searchJob=null;renderList(false)
                        searchHandler.postDelayed(searchPoll,SearchTiming.poll(true,searchScanned,searchConstrained()))
                        return@runOnUiThread
                    }
                    val replacing=pendingSearchResults
                    pendingSearchResults=false
                    val changed=replacing||!partial||nextTotal!=total||wasIndexing!=searchIndexing||found!=items
                    if(!more){items.clear();searchOffset=0}
                    val seen=items.mapTo(HashSet()){it.path};items.addAll(found.filter{seen.add(it.path)});searchOffset=result.optInt("next_offset",searchOffset+array.length());total=if(!searchIndexing&&searchOffset>=nextTotal)items.size else nextTotal;truncated=result.optBoolean("truncated");searchBusy=false;searchJob=null;error=""
                    if(changed){renderList();if(!more&&(!partial||replacing))list.setSelection(0) else if(partial&&anchor!=null){val pos=items.indexOfFirst{it.path==anchor};if(pos>=0){if(list is ListView)(list as ListView).setSelectionFromTop(pos,top) else list.setSelection(pos)}}}
                    if(searchIndexing){if(items.isEmpty())emptyView.text="Scanning storage…\n$searchScanned entries checked";searchHandler.postDelayed(searchPoll,SearchTiming.poll(items.isEmpty(),searchScanned,searchConstrained()))}
                }
            }catch(e:Exception){runOnUiThread{if(searchSerial.get()==gen&&!isFinishing&&!isDestroyed){searchBusy=false;searchIndexing=false;searchJob=null;pendingSearchResults=false;items.clear();total=0;error=e.message?:"Search failed";renderList()}}}
        }
    }
    private fun storageVolumes():List<String>{
        val result=mutableListOf(sharedRoot())
        getExternalFilesDirs(null).filterNotNull().drop(1).forEach{f->
            val p=f.absolutePath.substringBefore("/Android/data/");if(p.startsWith("/storage/")&&!result.contains(p))result.add(p)
        }
        return result.map{runCatching{File(it).canonicalPath}.getOrDefault(it)}.distinct()
    }
    private fun cancelListing(){
        val token=listingToken?:return;val privilege=listingPrivileged;listingToken=null
        if(!warmWorker.isShutdown)warmWorker.submit{runCatching{execute(request("snapshot_cancel","snapshot_id" to token),privilege)}}
    }
    @Suppress("DEPRECATION")
    private fun observeFolder(){
        folderObserver?.stopWatching();folderObserver=null
        if(elevated||archive!=null||query.isNotBlank()||recursive||category.isNotBlank())return
        val location=current
        val mask=android.os.FileObserver.CREATE or android.os.FileObserver.DELETE or android.os.FileObserver.MOVED_FROM or android.os.FileObserver.MOVED_TO or android.os.FileObserver.CLOSE_WRITE or android.os.FileObserver.ATTRIB
        folderObserver=object:android.os.FileObserver(location,mask){
            override fun onEvent(event:Int,path:String?){
                if(path?.startsWith(".rift-")==true)return
                searchHandler.post{if(!isFinishing&&!isDestroyed&&current==location){searchHandler.removeCallbacks(folderRefresh);searchHandler.postDelayed(folderRefresh,450)}}
            }
        }.also{runCatching{it.startWatching()}}
    }
    private fun load(more:Boolean=false,preserveRecent:Boolean=false){
        if(archive==null&&query.isNotBlank()){cancelListing();folderObserver?.stopWatching();folderObserver=null;cancelRecent();searchFiles(more);return}
        if(searchBusy||searchIndexing||searchJob!=null)cancelSearch()
        pendingSearchResults=false
        if(busy){if(!more)cancelListing();pendingRefresh=true;return}
        val a=archive;val requestedPath=current;val requestedMode=elevated;val prefix=a?.prefix;val requestedCategory=category;val requestedQuery=query
        val place=MotionPlace("$requestedMode|$requestedCategory|$recursive|$requestedPath|${a?.working}|$prefix",if(a==null)requestedPath else a.working+"/"+prefix.orEmpty())
        if(a==null&&category=="recent"&&!elevated){cancelListing();folderObserver?.stopWatching();folderObserver=null;loadRecent(more,place,preserveRecent);return}
        cancelRecent()
        if(!more){cancelListing();listingToken=UUID.randomUUID().toString();listingPrivileged=a==null&&requestedMode;folderChanged=false;observeFolder();motion.reset(list);motion.reset(emptyView);items.clear();selected.clear();total=0;listingOffset=0;truncated=false;error="";renderList()}
        updateHeader()
        val requestedOffset=if(more)listingOffset else 0
        val token=listingToken?:return
        val req=when{
            more->request("snapshot_page","snapshot_id" to token,"offset" to requestedOffset)
            a!=null->request("archive_browse","path" to a.working,"prefix" to a.prefix,"password" to a.password,"query" to query,"sort" to sort,"offset" to if(more)listingOffset else 0)
            else->request(if(recursive||category.isNotEmpty())"search_tree" else "list","path" to current,"category" to category,"query" to query,"hidden" to hidden,"sort" to sort,"offset" to if(more)listingOffset else 0)
        }
        if(!more)req.put("snapshot_id",token)
        task("Loading files",false,{
            if(!more&&a==null&&requestedCategory=="recent"&&requestedMode){req.put("roots",JSONArray(storageVolumes())).put("sort",sort)}
            val d=execute(req,if(a!=null)false else requestedMode)
            val array=d.getJSONArray("items")
            val rows=List(array.length()){Item.from(array.getJSONObject(it))}
            ListingResult(rows,d.optInt("next_offset",requestedOffset+rows.size),d.getInt("total"),d.optBoolean("truncated"))
        },{d->
            if(current!=requestedPath||elevated!=requestedMode||archive!==a||a?.prefix!=prefix||category!=requestedCategory||query!=requestedQuery){if(query.isBlank()||archive!=null)load();return@task}
            val seen=items.mapTo(HashSet()){it.path};items.addAll(d.rows.filter{seen.add(it.path)})
            val previousOffset=listingOffset;listingOffset=d.nextOffset;val reported=d.total;total=if(listingOffset>=reported||(d.rows.isEmpty()&&listingOffset<=previousOffset))items.size else reported;truncated=d.truncated;error="";renderList()
            if(d.rows.isEmpty()&&listingOffset>previousOffset&&listingOffset<total)list.post{if(!busy&&current==requestedPath&&query==requestedQuery&&archive===a)load(true)}
            if(!more){
                list.setSelection(0)
                if(requestedQuery.isBlank()){
                    val previous=presentedPlace;presentedPlace=place
                    if(previous!=null&&previous.key!=place.key)motion.folder(if(items.isEmpty())emptyView else list,MotionPolicy.direction(previous.path,place.path))
                }
            }
        },{message->if(more){total=items.size;folderChanged=true;toast(message)}else error=message;renderList()})
    }
    private fun cancelRecent(){
        recentGeneration++;recentSignal?.cancel();recentSignal=null;recentJob?.cancel(true);recentJob=null
        recentSnapshot=null;recentRefreshing=false
    }
    private fun loadRecent(more:Boolean,place:MotionPlace,preserve:Boolean=false){
        if(more){
            val page=recentSnapshot?.page(listingOffset)?:return
            if(page.nextOffset<=listingOffset)return
            items.addAll(page.rows.map{Item(it.name,it.path,false,false,it.size,it.modified)})
            listingOffset=page.nextOffset;total=page.total;truncated=page.truncated;renderList();return
        }
        cancelRecent()
        val retaining=preserve&&items.isNotEmpty()
        if(!retaining){motion.reset(list);motion.reset(emptyView);items.clear();selected.clear();total=0;listingOffset=0;truncated=false;error="";list.setSelection(0)}
        recentRefreshing=true;updateHeader();renderList()
        val generation=recentGeneration;val cancellation=android.os.CancellationSignal();recentSignal=cancellation
        val showHidden=hidden;val recentOrder=sort
        val requestedCount=maxOf(RecentListing.PAGE_SIZE,items.size)
        recentJob=recentWorker.submit{
            try{
                RecentPipeline.load(this,storageVolumes(),showHidden,cancellation){raw,complete->
                    val snapshot=raw.sorted(recentOrder,recentOrder!="name")
                    val prepared=snapshot.prefix(requestedCount).map{Item(it.name,it.path,false,false,it.size,it.modified)}
                    runOnUiThread{
                        if(generation!=recentGeneration||isDestroyed||isFinishing||category!="recent"||elevated||archive!=null||query.isNotBlank())return@runOnUiThread
                        if(busy){pendingRefresh=true;return@runOnUiThread}
                        if(retaining&&!complete)return@runOnUiThread
                        val pos=list.firstVisiblePosition;val anchor=items.getOrNull(pos)?.path;val top=list.getChildAt(0)?.top?:0
                        val count=maxOf(RecentListing.PAGE_SIZE,items.size,anchor?.let{snapshot.indexOf(it)+1}?:0,selected.maxOfOrNull{snapshot.indexOf(it)+1}?:0)
                        val page=if(count==requestedCount)prepared else prepared+snapshot.prefix(count).drop(prepared.size).map{Item(it.name,it.path,false,false,it.size,it.modified)}
                        recentSnapshot=snapshot;recentRefreshing=!complete
                        items.clear();items.addAll(page)
                        selected.retainAll(items.map{it.path}.toSet())
                        listingOffset=page.size;total=snapshot.total;truncated=snapshot.page(0).truncated;error=""
                        renderList()
                        val at=anchor?.let{snapshot.indexOf(it)}?:-1
                        if(at>=0){if(list is ListView)(list as ListView).setSelectionFromTop(at,top) else list.setSelection(at)}else if(pos<=0)list.setSelection(0)
                        val previous=presentedPlace;presentedPlace=place
                        if(previous!=null&&previous.key!=place.key)motion.folder(if(items.isEmpty())emptyView else list,MotionPolicy.direction(previous.path,place.path))
                    }
                }
            }catch(e:Exception){runOnUiThread{
                if(generation==recentGeneration&&!isFinishing&&!isDestroyed){recentRefreshing=false;if(items.isEmpty())error=e.message?:"Unable to open recent files";renderList()}
            }}
        }
    }
    private fun renderList(rebind:Boolean=true){
        if(!::list.isInitialized)return
        val desiredAlpha=if(pendingSearchResults).55f else 1f
        if(list.alpha!=desiredAlpha)list.alpha=desiredAlpha
        if(list.isEnabled==pendingSearchResults)list.isEnabled=!pendingSearchResults
        if(rebind)(list.adapter as BaseAdapter).notifyDataSetChanged()
        countText.text=if(pendingSearchResults||searchBusy&&items.isEmpty())"Searching…" else if(selected.isNotEmpty())"${selected.size} selected" else if(recentRefreshing)if(total==0)"Loading recents…" else "$total · updating" else if(searchIndexing)"$total · indexing" else "$total item${if(total==1)"" else "s"}${if(truncated)" · scan limit reached" else ""}${if(folderChanged)" · folder changed, refresh" else ""}"
        emptyView.text=if(error.isNotBlank())"Unable to open\n$error" else if(recentRefreshing)"Finding recent files…" else if(searchIndexing)"Scanning storage…\n${searchScanned} entries checked" else if(query.isNotBlank())"No matching files" else "This folder is empty"
        emptyView.visibility=if(items.isEmpty()&&!busy&&!searchBusy)View.VISIBLE else View.GONE
        progress.visibility=if(busy||searchBusy||pendingSearchResults||recentRefreshing&&items.isEmpty())View.VISIBLE else View.GONE
        renderActions()
    }
    private fun renderActions(){
        activityBack?.sync()
        if(!::actions.isInitialized)return
        val enabled=!busy&&!searchBusy&&!pendingSearchResults
        val show=selected.isNotEmpty()||clipboard!=null||archive!=null
        if(!show){
            motion.show(actions,false)
            // Keep the hidden (noninteractive) actions for the next identical
            // selection or archive state rather than rebuilding after each task.
            updateFab();return
        }
        val key=when{
            archive!=null&&selected.isNotEmpty()->"archive-selection"
            archive!=null->"archive-tools:${clipboard!=null}"
            selected.isNotEmpty()->"selection"
            else->"clipboard:${clipboard?.files?.size}"
        }
        if(actionsKey==key){for(i in 0 until actions.childCount)actions.getChildAt(i).isEnabled=enabled;motion.show(actions,true);updateFab();return}
        actionsKey=key;actions.removeAllViews()
        if(archive!=null){
            if(selected.isNotEmpty()){
                appendButton(actions,"Extract",true){archive?.let{extractDialog(it.item,it.password,selectedItems().map{m->m.path})}}
                appendButton(actions,"More"){archiveSelection()}
                appendButton(actions,"Clear"){selected.clear();renderList()}
            }else{
                appendButton(actions,"Extract",true){archive?.let{extractDialog(it.item,it.password)}}
                if(clipboard!=null)appendButton(actions,"Add files"){archiveAdd()}
                appendButton(actions,"Tools"){archiveTools()};appendButton(actions,"Close"){closeArchive()}
            }
        }else if(selected.isNotEmpty()){
            appendButton(actions,"Copy"){makeClipboard(false)};appendButton(actions,"Cut"){makeClipboard(true)}
            appendButton(actions,"Actions",true){selectionMenu()};appendButton(actions,"Clear"){selected.clear();renderList()}
        }else if(clipboard!=null){
            appendButton(actions,"Paste (${clipboard!!.files.size})",true){paste()};appendButton(actions,"Cancel"){clipboard=null;renderActions()}
        }
        for(i in 0 until actions.childCount)actions.getChildAt(i).isEnabled=enabled
        motion.show(actions,true)
        updateFab()
    }
    private fun go(path:String) {
        if(busy){toast("Wait for the current operation");return}
        closeArchive(false);if(category=="recent"&&sort=="recent")sort="name";category="";recursive=false;selected.clear(); current=path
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
    private fun consumesBack()=busy||query.isNotBlank()||selected.isNotEmpty()||archive!=null||category.isNotEmpty()||recursive||current!=root
    @Deprecated("Deprecated in Java")
    override fun onBackPressed(){
        when{busy->toast("Operation in progress");query.isNotBlank()->{query="";search.setText("");cancelSearch();load()};selected.isNotEmpty()->{selected.clear();renderList()};archive!=null||category.isNotEmpty()||recursive||current!=root->up();else->super.onBackPressed()}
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
        val browse=column().apply{setPadding(dp(12),dp(10),dp(12),dp(12));setBackgroundColor(surface)}
        val heading=row().apply{setPadding(dp(12),dp(7),dp(8),dp(13))}
        heading.addView(text("Rift",25f,ink,true).apply{gravity=Gravity.CENTER_VERTICAL},LinearLayout.LayoutParams(0,dp(42),1f))
        val dlg=android.app.Dialog(this)
        dlg.window?.let{motion.drawer(it)}
        heading.addView(toolbarIcon("×","Close navigation"){dlg.dismiss()},LinearLayout.LayoutParams(dp(38),dp(42)));browse.addView(heading)
        val scroller=ScrollView(this).apply{isVerticalScrollBarEnabled=false;addView(browse)}
        dlg.setContentView(scroller)
        fun group(label:String){
            browse.addView(View(this).apply{setBackgroundColor(line)},LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(7);bottomMargin=dp(5);marginStart=dp(12);marginEnd=dp(12)})
            browse.addView(text(label,12f,muted,true).apply{setPadding(dp(14),dp(6),0,dp(4))})
        }
        fun entry(symbol:String,label:String,active:Boolean=false,action:()->Unit){
            val entry=row().apply{
                minimumHeight=dp(48);setPadding(dp(12),0,dp(10),0)
                background=shape(if(active)accentSoft else surface,16);foreground=motion.feedback(ink,16f)
                contentDescription=label;isClickable=true;isFocusable=true;setOnClickListener{dlg.dismiss();action()}
            }
            entry.addView(IconText(this).apply{text=symbol;setTextColor(if(active)accent else muted);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(dp(32),dp(40)))
            entry.addView(text(label,14f,if(active)accent else ink,active).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(10),0,0,0);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(0,dp(48),1f))
            browse.addView(entry)
        }
        val primary=sharedRoot()
        val normal=category.isEmpty()&&query.isBlank()&&archive==null
        entry("recent","Recent files",category=="recent"&&query.isBlank()){if(isGranted()||elevated){closeArchive(false);root=primary;current=root;category="recent";recursive=true;sort="recent";resetSearch();load()}else storagePermission()}
        entry("storage","Internal storage",normal&&current==primary){if(isGranted()||elevated){root=primary;go(root)}else storagePermission()}
        entry("download","Downloads",normal&&current=="$primary/Download"){if(isGranted()||elevated){root=primary;go("$root/Download")}else storagePermission()}
        entry("bookmark","Saved locations"){bookmarks()}
        entry("folder","Storage locations"){folderLocations()}
        group("File types")
        for((c,symbol) in listOf("images" to "image","video" to "video","audio" to "audio","documents" to "document","archives" to "archive")){
            entry(symbol,c.replaceFirstChar{it.uppercase()},category==c&&query.isBlank()){if(!isGranted()&&!elevated){storagePermission()}else{closeArchive(false);root=primary;current=root;category=c;recursive=true;resetSearch();load()}}
        }
        group("Access and settings")
        entry("folder","Choose folder…"){if(elevated){folderLocations()}else startActivityForResult(PickerContract.internalFolder(this,current),102)}
        entry("cloud","Import device / cloud"){importFiles()}
        entry("shield",if(elevated)"Storage access · Shizuku" else "Storage access"){modeDialog()}
        entry("theme","Appearance"){RiftTheme.dialog(this){recreate()}}
        dlg.show();dlg.window?.apply{setBackgroundDrawableResource(android.R.color.transparent);setLayout(dp(296).coerceAtMost(resources.displayMetrics.widthPixels-dp(48)),-1);setGravity(Gravity.START or Gravity.TOP)}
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
        val labels=arrayOf("New folder or file","Go to path","Save current location","Storage access","Show ${if(hidden)"fewer files (hide hidden)" else "hidden files"}","Select all loaded files","About Rift",if(recursive)"Search current folder only" else "Search this folder and subfolders","Import device / cloud files","Appearance")
        AlertDialog.Builder(this).setTitle("Tools").setItems(labels){_,i->when(i){
            0->newMenu();1->pathDialog();2->saveBookmark();3->modeDialog();4->{hidden=!hidden;preferences.edit().putBoolean("hidden",hidden).apply();load()}
            5->{selectAllLoaded()}
            6->AlertDialog.Builder(this).setTitle("Rift Archive ${packageManager.getPackageInfo(packageName,0).versionName}").setMessage("Native Kotlin interface. Rust file and archive engine. Shizuku v13+ connector.\n\nNo network permission, ads or account required.\n\nRequested refresh rate: ${requestedHz.toInt()} Hz. Actual display refresh: ${window.decorView.display?.refreshRate?.toInt()?:0} Hz. Android may limit the rate.").setPositiveButton("Close",null).show()
            7->{recursive=!recursive;category="";load()}
            8->importFiles();9->RiftTheme.dialog(this){recreate()}
        }}.show()
    }
    private fun sortDialog(){
        val choices=if(category=="recent")arrayOf("Recently added","Name (A–Z)","Size (largest first)","Modified (newest first)") else arrayOf("Name (A–Z)","Size (largest first)","Modified (newest first)")
        val values=if(category=="recent")arrayOf("recent","name","size","date") else arrayOf("name","size","date")
        AlertDialog.Builder(this).setTitle("Sort by").setSingleChoiceItems(choices,values.indexOf(sort)){d,i->sort=values[i];if(category!="recent")preferences.edit().putString("sort",sort).apply();d.dismiss();load()}.setNegativeButton("Cancel",null).show()
    }
    private fun selectedItems()=items.filter{it.path in selected}
    private fun selectAllLoaded(){
        val eligible=items.filterNot{it.link||it.path in selected};val available=(500-selected.size).coerceAtLeast(0)
        selected.addAll(eligible.take(available).map{it.path})
        if(eligible.size>available)toast("Selection limited to 500 items")
        renderList()
    }
    private fun effectiveItems(files:List<Item>)=files.distinctBy{it.path}.filter{candidate->files.none{f->f.directory&&f.path!=candidate.path&&candidate.path.startsWith(f.path.trimEnd('/')+"/")}}
    private fun toggle(item:Item) {
        if(item.link){toast("Symbolic links are not supported");return}
        if(item.path in selected)selected.remove(item.path) else if(selected.size<500)selected.add(item.path) else {toast("Selection limited to 500 items");return}
        search.clearFocus();(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken,0);renderList()
    }
    private data class SheetAction(val label:String,val icon:String,val danger:Boolean=false,val run:()->Unit)
    private fun actionSheet(title:String,subtitle:String,headerItem:Item?,primary:List<SheetAction>,groups:List<List<SheetAction>>,swipeDismiss:Boolean=false){
        if(isFinishing||isDestroyed)return
        val dialog=Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val panel=RiftActionSheetLayout(this,motion,swipeDismiss){dialog.dismiss()}.apply{
            background=GradientDrawable().apply{setColor(surface);cornerRadii=floatArrayOf(dp(24).toFloat(),dp(24).toFloat(),dp(24).toFloat(),dp(24).toFloat(),0f,0f,0f,0f)}
            setPadding(dp(16),dp(10),dp(16),dp(12))
        }
        if(swipeDismiss)panel.addView(View(this).apply{background=shape(muted,3)},LinearLayout.LayoutParams(dp(32),dp(4)).apply{gravity=Gravity.CENTER_HORIZONTAL;bottomMargin=dp(14)})
        val header=row()
        if(headerItem!=null)header.addView(FileGlyph(headerItem,false),LinearLayout.LayoutParams(dp(42),dp(42)).apply{marginEnd=dp(12)})
        header.addView(column().apply{
            addView(text(title,18f,ink,true).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END})
            addView(text(subtitle,12f,muted).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END;setPadding(0,dp(4),0,0)})
        },LinearLayout.LayoutParams(0,-2,1f))
        header.addView(toolbarIcon("×","Dismiss actions"){dialog.dismiss()},LinearLayout.LayoutParams(dp(44),dp(44)))
        panel.addView(header);panel.dragHeader=header
        val content=column()
        fun dismissAndRun(action:SheetAction){dialog.dismiss();action.run()}
        if(primary.isNotEmpty()){
            val quick=row().apply{setPadding(0,dp(12),0,dp(8))}
            primary.forEachIndexed{i,a->
                val tile=column().apply{
                    gravity=Gravity.CENTER;setPadding(dp(6),dp(8),dp(6),dp(8));minimumHeight=dp(68)
                    val fg=if(i==0)onAccent else ink
                    background=shape(if(i==0)accent else accentSoft,14);foreground=motion.feedback(fg,14f)
                    addView(IconText(this@MainActivity).apply{text=a.icon;setTextColor(fg);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(dp(26),dp(26)))
                    addView(text(a.label,12f,fg,true).apply{gravity=Gravity.CENTER;setPadding(0,dp(6),0,0)})
                    contentDescription=a.label;isFocusable=true;setOnClickListener{dismissAndRun(a)}
                }
                quick.addView(tile,LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=dp(8)})
            }
            content.addView(quick)
        }
        groups.filter{it.isNotEmpty()}.forEachIndexed{i,group->
            if(i>0||primary.isNotEmpty())content.addView(View(this).apply{setBackgroundColor(line)},LinearLayout.LayoutParams(-1,dp(1)).apply{topMargin=dp(5);bottomMargin=dp(5)})
            group.forEach{a->
                val tint=if(a.danger)if(dark)color("#FFB4AB") else color("#B3261E") else ink
                val entry=row().apply{
                    minimumHeight=dp(48);setPadding(dp(8),dp(3),dp(8),dp(3));foreground=motion.feedback(tint,10f)
                    addView(IconText(this@MainActivity).apply{text=a.icon;setTextColor(tint);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(dp(30),dp(40)).apply{marginEnd=dp(12)})
                    addView(text(a.label,15f,tint,a.danger),LinearLayout.LayoutParams(0,-2,1f))
                    contentDescription=a.label;isFocusable=true;setOnClickListener{dismissAndRun(a)}
                };content.addView(entry)
            }
        }
        val scroll=ScrollView(this).apply{isFillViewport=false;isVerticalScrollBarEnabled=false;addView(content)}
        panel.scrollingContent=scroll
        panel.addView(scroll,LinearLayout.LayoutParams(-1,-2))
        dialog.setContentView(panel);dialog.window?.apply{
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT));setDimAmount(.42f);addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setGravity(Gravity.BOTTOM);setWindowAnimations(0);requestFastDisplay(this,null)
            navigationBarColor=surface;decorView.systemUiVisibility=if(dark)0 else View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        dialog.show()
        dialog.window?.setLayout(-1,-2)
        dialog.window?.let{w->
            val back=RiftBackCallback(w,started={panel.predictiveStarted()},
                progressed={p,_->panel.predictiveProgress(p)},cancelled={panel.predictiveCancelled()},
                invoked={panel.predictiveInvoked()})
            dialog.setOnDismissListener{back.close()}
            back.setEnabled(true)
        }
        // The sheet clamps its first measurement and starts motion pre-draw;
        // never schedule a second content layout after the dialog is visible.
        panel.post{panel.enterWhenReady()}
    }
    private fun copyItems(selection:List<Item>,move:Boolean){
        val files=effectiveItems(selection)
        if(files.isEmpty())return
        clipboard=Clipboard(files,move,elevated);selected.clear();renderList();toast("Navigate to the destination and tap Paste")
    }
    private fun itemMenu(item:Item) {
        if(archive!=null){archiveItemMenu(item);return}
        if(item.link){showError("Symbolic links are not supported.");return}
        val packed=!item.directory&&isArchive(item.name)
        val installable=!item.directory&&isInstallable(item.name)
        val primary=if(installable)listOf(SheetAction("Install","download"){installItems(listOf(item))},SheetAction("Browse","archive"){archiveOpen(item)},SheetAction("Extract","archive"){extractDialog(item,"")})
            else if(packed)listOf(SheetAction("Extract","download"){extractDialog(item,"")},SheetAction("Browse","archive"){archiveOpen(item)},SheetAction("Test","shield"){testArchive(item,"")})
            else listOf(SheetAction("Compress","archive"){compress(listOf(item))},SheetAction("Copy","copy"){copyItems(listOf(item),false)},SheetAction("Cut","cut"){copyItems(listOf(item),true)})
        val general=mutableListOf<SheetAction>()
        if(installable)general.add(SheetAction("Test integrity","shield"){testArchive(item,"")})
        if(packed)general.addAll(listOf(SheetAction("Compress","archive"){compress(listOf(item))},SheetAction("Copy","copy"){copyItems(listOf(item),false)},SheetAction("Cut","cut"){copyItems(listOf(item),true)}))
        if(item.directory)general.add(SheetAction("Open folder","folder"){go(item.path)})
        else general.addAll(listOf(SheetAction("Open with…","open"){open(item,false)},SheetAction("Share","share"){open(item,true)}))
        if(query.isNotBlank()||recursive||category.isNotEmpty())File(item.path).parent?.let{parent->general.add(SheetAction("Open containing folder","folder"){go(parent)})}
        general.add(SheetAction("Select multiple","select"){toggle(item)})
        val management=mutableListOf(SheetAction("Rename","edit"){rename(item)},SheetAction("Information","info"){properties(item)})
        if(!item.directory){
            management.add(SheetAction("Export / save to…","download"){exportFile(item)})
            if(extension(item.name) in setOf("txt","md","json","xml","csv","log","ini","conf","html","kt","rs","py","java","sh"))management.add(SheetAction("Edit text","edit"){editText(item)})
            management.add(SheetAction("Split file","split"){splitFile(item)})
            if(item.name.endsWith(".001"))management.add(SheetAction("Join parts","archive"){joinParts(item)})
        }
        actionSheet(item.name,if(item.directory)"Folder" else size(item.size)+" · "+extension(item.name).uppercase(Locale.ROOT).ifBlank{"File"},item,primary,listOf(general,management,listOf(SheetAction("Delete","delete",true){delete(listOf(item))})),swipeDismiss=true)
    }
    private fun selectionMenu(){
        val s=selectedItems();if(s.isEmpty())return
        val primary=listOf(SheetAction("Compress","archive"){compress(s)},SheetAction("Copy","copy"){copyItems(s,false)},SheetAction("Cut","cut"){copyItems(s,true)})
        val common=mutableListOf(SheetAction("Select all loaded","select"){selectAllLoaded()},SheetAction("Clear selection","×"){selected.clear();renderList()})
        if(s.size==1&& !s.first().directory&&isInstallable(s.first().name))common.add(0,SheetAction("Install","download"){installItems(s)})
        else if(s.size>1&&s.size<=PickerContract.MAX_SELECTION&&s.all{!it.directory&&!it.link&&extension(it.name)=="apk"})common.add(0,SheetAction("Install as split package","download"){installItems(s)})
        if(s.size==1){
            val item=s.first()
            if(!item.directory&&isArchive(item.name))common.add(0,SheetAction("Extract","download"){extractDialog(item,"")})
            common.add(SheetAction("Rename","edit"){rename(item)})
            common.add(SheetAction("Information","info"){properties(item)})
        }
        actionSheet("${s.size} selected",if(s.any{it.directory})"Files and folders" else size(s.sumOf{it.size}),null,primary,listOf(common,listOf(SheetAction("Delete selected","delete",true){delete(s)})))
    }
    private fun newMenu(){AlertDialog.Builder(this).setTitle("Create").setItems(arrayOf("Folder","Empty file")){_,i->
        inputDialog(if(i==0)"New folder" else "New file","",if(i==0)"Folder name" else "File name"){name->
            mutate(request(if(i==0)"mkdir" else "touch","path" to current,"name" to name),"Creating","Created")
        }
    }.show()}
    private fun rename(item:Item){inputDialog("Rename",item.name,"New name"){name->
        mutate(request("rename","path" to item.path,"name" to name),"Renaming","Renamed")
    }}
    private fun delete(selection:List<Item>){
        val files=effectiveItems(selection);if(files.isEmpty())return
        AlertDialog.Builder(this).setTitle("Permanently delete?")
            .setMessage(if(files.size==1)"Delete ${files.first().name}? This cannot be undone." else "Delete ${files.size} selected items and their contents? This cannot be undone.")
            .setPositiveButton("Delete"){_,_->
                task("Deleting",true,{execute(request("delete","paths" to JSONArray(files.map{it.path})),allowPartial=true)},{d->
                    if((d.optJSONArray("failures")?.length()?:0)>0)showError(batchMessage(d)) else toast("Deleted")
                    load()
                },{msg->showError(msg);load()})
            }
            .setNegativeButton("Cancel",null).show()
    }
    private fun properties(item:Item) {
        AlertDialog.Builder(this).setTitle(item.name).setMessage("Path: ${item.path}\n\nType: ${if(item.directory)"Directory" else extension(item.name).ifEmpty{"File"}}\nSize: ${if(item.directory)"Directory" else size(item.size)}\nModified: ${DateFormat.getDateTimeInstance().format(Date(item.modified*1000))}").setPositiveButton("Close",null).show()
    }
    private fun makeClipboard(move:Boolean){
        copyItems(selectedItems(),move)
    }
    private fun paste(){
        val c=clipboard?:return
        if(c.elevated!=elevated){showError("Switch back to the storage access mode used to select these files.");return}
        val files=effectiveItems(c.files)
        val req=request(if(c.move)"move" else "copy","paths" to JSONArray(files.map{it.path}),"path" to current)
        val label=if(c.move)"Moving" else "Copying"
        task(label,true,{execute(req,allowPartial=true)},{d->
            val completed=resultPaths(d,"committed");val retained=resultPaths(d,"retained")
            val failures=d.optJSONArray("failures")?.length()?:0
            clipboard=if(failures>0)c.copy(files=files.filterNot{it.path in completed}) else null
            if(failures>0||retained.isNotEmpty())AlertDialog.Builder(this).setTitle(if(failures>0)"Some items need attention" else "Copied safely")
                .setMessage((if(failures>0)batchMessage(d) else "${d.optInt("count")} completed.")+(if(retained.isNotEmpty())"\n\n${retained.size} original(s) were retained because an atomic move was unavailable. Verify the copies before deleting the originals." else ""))
                .setPositiveButton("Close",null).show() else toast("Completed")
            load()
        },{msg->showError("$msg\n\nAny already completed items remain in their destination. Refresh before retrying.");load()})
    }
    private fun joinParts(item:Item){
        fun join(raw:Boolean){task("Joining parts",true,{execute(request("join","path" to item.path,"allow_unverified" to raw))},{d->
            toast(if(d.optBoolean("verified"))"Joined and verified" else "Joined · completeness unverified");load()
        })}
        if(!elevated&&!File(item.path.removeSuffix(".001")+".rift-split.json").exists()){
            AlertDialog.Builder(this).setTitle("Join unverified parts?").setMessage("No Rift checksum manifest was found. Missing final parts cannot be detected. Continue only if you know the set is complete.").setPositiveButton("Join anyway"){_,_->join(true)}.setNegativeButton("Cancel",null).show()
        }else if(elevated){
            AlertDialog.Builder(this).setTitle("Join parts").setMessage("Rift manifests are verified automatically. Without a manifest, completeness cannot be verified.").setPositiveButton("Join"){_,_->join(false)}.setNeutralButton("Allow unverified"){_,_->join(true)}.setNegativeButton("Cancel",null).show()
        }else join(false)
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
    private fun isInstallable(name:String)=extension(name) in setOf("apk","apks")
    private fun isArchive(name:String)=extension(name) in setOf("zip","7z","rar","tar","gz","bz2","xz","tgz","tbz2","txz","apk","apks","jar")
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
    private fun archiveField(value:String="",hintText:String="",secret:Boolean=false)=EditText(this).apply{
        setText(value);hint=hintText;setSingleLine(true);setTextColor(ink);setHintTextColor(muted);textSize=15f
        setPadding(dp(12),dp(10),dp(12),dp(10));minimumHeight=dp(48);background=shape(bg,12,line)
        if(secret){inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD;isSaveEnabled=false;importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO}
    }
    private fun formLabel(form:LinearLayout,label:String,view:View){
        form.addView(text(label,12f,muted,true).apply{setPadding(0,dp(14),0,dp(6))})
        form.addView(view)
    }
    private fun archiveSpinner(labels:List<String>)=Spinner(this).apply{
        background=shape(bg,12,line);minimumHeight=dp(48);setPadding(dp(8),0,dp(8),0)
        adapter=object:ArrayAdapter<String>(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,labels){
            override fun getView(position:Int,convertView:View?,parent:ViewGroup):View=text(getItem(position).orEmpty()+"  ▾",14f,ink,true).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),0,dp(8),0);minHeight=dp(48)}
            override fun getDropDownView(position:Int,convertView:View?,parent:ViewGroup):View=text(getItem(position).orEmpty(),15f,ink).apply{setPadding(dp(16),dp(12),dp(16),dp(12));background=shape(surface,0);minHeight=dp(48)}
        }
        setPopupBackgroundDrawable(shape(surface,10,line))
    }
    private fun destinationField(form:LinearLayout,initial:String):EditText {
        val dest=archiveField(initial,"Destination folder")
        formLabel(form,"Save in",dest)
        if(!elevated&&isGranted())form.addView(button("Choose folder…"){folderTarget=dest;startActivityForResult(PickerContract.internalFolder(this,dest.text.toString()),103)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6)})
        return dest
    }
    private fun passwordField(form:LinearLayout,initial:String=""):Pair<EditText,TextView> {
        val pass=archiveField(initial,"No password",true)
        formLabel(form,"Password",pass)
        val controls=row()
        val hint=text("",12f,muted).apply{setPadding(0,dp(6),0,dp(6))}
        val show=CheckBox(this).apply{
            text="Show";setTextColor(ink);textSize=12f;buttonTintList=android.content.res.ColorStateList.valueOf(accent)
            setOnCheckedChangeListener{_,checked->
                pass.inputType=InputType.TYPE_CLASS_TEXT or if(checked)InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
                pass.setSelection(pass.text.length)
            }
        }
        controls.addView(hint,LinearLayout.LayoutParams(0,-2,1f));controls.addView(show);form.addView(controls)
        return pass to hint
    }
    private fun archiveForm(title:String,subtitle:String,form:LinearLayout,positive:String,onSubmit:(Dialog)->Unit):Dialog{
        val dialog=Dialog(this);dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val panel=column().apply{background=shape(surface,22,line);setPadding(dp(20),dp(20),dp(20),dp(16));isFocusableInTouchMode=true}
        panel.addView(text(title,22f,ink,true));panel.addView(text(subtitle,13f,muted).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END;setPadding(0,dp(6),0,dp(6))})
        panel.addView(form)
        val buttons=row().apply{setPadding(0,dp(12),0,0)}
        appendButton(buttons,"Cancel"){dialog.dismiss()}
        appendButton(buttons,positive,true){onSubmit(dialog)}
        panel.addView(buttons)
        dialog.setContentView(ScrollView(this).apply{isFillViewport=false;addView(panel)})
        dialog.window?.apply{
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT));addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);setDimAmount(.42f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            setWindowAnimations(0);requestFastDisplay(this,null)
        }
        dialog.show();dialog.window?.setLayout((resources.displayMetrics.widthPixels-dp(32)).coerceAtMost(dp(480)),-2)
        panel.requestFocus();motion.enter(panel,yDp=8f,duration=155L,complex=true)
        dialog.setOnDismissListener{if(folderTarget!=null&&folderTarget?.isAttachedToWindow==false)folderTarget=null}
        return dialog
    }
    /** Only the create form gets this layout. Extraction and other dialogs are unchanged. */
    private fun createArchiveForm(subtitle:String,form:LinearLayout,onSubmit:(Dialog)->Unit):Dialog{
        val dialog=Dialog(this);dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val panel=column().apply{background=shape(surface,24,line);setPadding(dp(18),dp(18),dp(18),dp(14));isFocusableInTouchMode=true}
        panel.addView(text("Create archive",21f,ink,true))
        panel.addView(text(subtitle,13f,muted).apply{
            maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.MIDDLE;setPadding(0,dp(4),0,dp(8))
        })
        val body=object:ScrollView(this){
            override fun onMeasure(w:Int,h:Int){
                val cap=(resources.displayMetrics.heightPixels*.56f).toInt()
                val available=View.MeasureSpec.getSize(h)
                super.onMeasure(w,View.MeasureSpec.makeMeasureSpec(if(available>0)minOf(cap,available) else cap,View.MeasureSpec.AT_MOST))
            }
        }.apply{isFillViewport=false;clipToPadding=false;isVerticalScrollBarEnabled=false;addView(form)}
        panel.addView(body,LinearLayout.LayoutParams(-1,-2))
        val buttons=row().apply{setPadding(0,dp(14),0,0)}
        buttons.addView(button("Cancel"){dialog.dismiss()}.apply{background=shape(surface,14)},LinearLayout.LayoutParams(0,dp(48),1f).apply{marginEnd=dp(8)})
        buttons.addView(button("Compress",true){onSubmit(dialog)}.apply{background=shape(accent,14)},LinearLayout.LayoutParams(0,dp(48),2f))
        panel.addView(buttons)
        dialog.setContentView(panel)
        dialog.window?.apply{
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT));addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);setDimAmount(.46f)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            setWindowAnimations(0);requestFastDisplay(this,null)
        }
        dialog.show();dialog.window?.setLayout((resources.displayMetrics.widthPixels-dp(32)).coerceAtMost(dp(420)),-2)
        panel.requestFocus();motion.enter(panel,yDp=6f,duration=150L,complex=false)
        dialog.setOnDismissListener{if(folderTarget!=null&&folderTarget?.isAttachedToWindow==false)folderTarget=null}
        return dialog
    }
    private fun compress(selection:List<Item>){
        val files=effectiveItems(selection)
        if(files.isEmpty()||!localArchive())return
        val single=files.singleOrNull()
        val formats=ArchiveFormat.choices(single!=null&&!single.directory&&!single.link)
        val form=column()
        var chosen=formats.first()
        fun defaultName(f:ArchiveFormat)=ArchiveFormat.defaultName(single?.name,single?.directory==true,f)
        val name=archiveField(defaultName(chosen),"Archive filename")
        formLabel(form,"Archive filename",name)
        val dest=archiveField(single?.let{File(it.path).parent}?:current,"Destination folder")
        val destinationRow=row()
        destinationRow.addView(dest,LinearLayout.LayoutParams(0,-2,1f))
        if(!elevated&&isGranted()){
            destinationRow.addView(button("Browse"){folderTarget=dest;startActivityForResult(PickerContract.internalFolder(this,dest.text.toString()),103)}.apply{
                contentDescription="Choose destination folder";background=shape(accentSoft,12)
            },LinearLayout.LayoutParams(-2,dp(48)).apply{marginStart=dp(8)})
        }
        formLabel(form,"Save to",destinationRow)
        val format=archiveSpinner(formats.map{it.label});format.contentDescription="Archive format"
        val level=archiveSpinner(chosen.levels.map{it.first});level.contentDescription="Compression level"
        level.setSelection(chosen.levels.indexOfFirst{it.first=="Balanced"}.coerceAtLeast(0))
        val controls=row().apply{gravity=Gravity.TOP}
        controls.addView(column().apply{formLabel(this,"Format",format)},LinearLayout.LayoutParams(0,-2,1f).apply{marginEnd=dp(8)})
        controls.addView(column().apply{formLabel(this,"Compression",level)},LinearLayout.LayoutParams(0,-2,1f))
        form.addView(controls)
        val detail=text(chosen.description,12f,muted).apply{setPadding(0,dp(5),0,dp(2))};form.addView(detail)
        val password=archiveField("","Password",true)
        val passwordBox=column().apply{visibility=View.GONE}
        val passwordRow=row()
        passwordRow.addView(password,LinearLayout.LayoutParams(0,-2,1f))
        var reveal=false
        val visibility=button("Show"){}.apply{contentDescription="Show password";background=shape(accentSoft,12)}
        visibility.setOnClickListener{
            reveal=!reveal
            password.transformationMethod=if(reveal)android.text.method.HideReturnsTransformationMethod.getInstance() else android.text.method.PasswordTransformationMethod.getInstance()
            password.setSelection(password.text.length);visibility.text=if(reveal)"Hide" else "Show";visibility.contentDescription=if(reveal)"Hide password" else "Show password"
        }
        passwordRow.addView(visibility,LinearLayout.LayoutParams(-2,dp(48)).apply{marginStart=dp(8)})
        passwordBox.addView(passwordRow)
        val passwordHint=text("AES-256 content encryption",12f,muted).apply{setPadding(0,dp(6),0,dp(2))}
        val encryptionInfo=text("File names are not encrypted.",12f,muted)
        passwordBox.addView(passwordHint);passwordBox.addView(encryptionInfo)
        val protection=text("Add password  +",14f,accent,true).apply{gravity=Gravity.CENTER_VERTICAL;minHeight=dp(48);foreground=motion.feedback(accent,12f);setPadding(dp(4),0,dp(4),0)}
        fun updateProtection(expanded:Boolean){
            passwordBox.visibility=if(expanded)View.VISIBLE else View.GONE
            protection.text=when{expanded->"Password protection  −";password.text.isNotEmpty()->"Password set  +";!chosen.encrypted->"Password unavailable for "+chosen.label;else->"Add password  +"}
            protection.isEnabled=chosen.encrypted||password.text.isNotEmpty()||expanded
            protection.alpha=if(protection.isEnabled)1f else .65f
        }
        protection.setOnClickListener{
            val expanded=passwordBox.visibility!=View.VISIBLE
            if(!expanded&&reveal){reveal=false;password.transformationMethod=android.text.method.PasswordTransformationMethod.getInstance();visibility.text="Show";visibility.contentDescription="Show password"}
            updateProtection(expanded)
        }
        form.addView(protection,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(5)})
        form.addView(passwordBox)
        updateProtection(false)
        format.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:AdapterView<*>?){}
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long){
                val next=formats[position]
                if(next==chosen)return
                val old=chosen
                name.setText(if(name.text.toString()==defaultName(old))defaultName(next) else ArchiveFormat.changeName(name.text.toString(),old,next))
                chosen=next;detail.text=next.description
                val options=next.levels
                level.adapter=archiveSpinner(options.map{it.first}).adapter
                level.setSelection(options.indexOfFirst{it.first=="Balanced"}.coerceAtLeast(0));level.isEnabled=options.size>1
                passwordHint.text=if(next.encrypted)"AES-256 content encryption" else "This format does not support passwords."
                encryptionInfo.visibility=if(next.encrypted)View.VISIBLE else View.GONE
                encryptionInfo.text=if(next==ArchiveFormat.SEVEN_Z)"With a password, 7z also encrypts file names." else "File names are not encrypted."
                // Never silently discard a previously entered password.
                password.isEnabled=next.encrypted||password.text.isNotEmpty()
                if(!next.encrypted&&password.text.isNotEmpty())password.error="Clear password or choose ZIP / 7z."
                else password.error=null
                updateProtection(if(!next.encrypted)password.text.isNotEmpty() else passwordBox.visibility==View.VISIBLE)
            }
        }
        createArchiveForm(if(single!=null)single.name else "${files.size} selected items",form){dialog->
            val value=name.text.toString().trim();val destination=dest.text.toString().trim()
            if(value.isEmpty()||value.contains('/')||value.contains('\\')||value=="."||value==".."){name.error="Enter a valid filename";return@createArchiveForm}
            if(destination.isEmpty()||!destination.startsWith("/")){dest.error="Enter an absolute folder path";return@createArchiveForm}
            val selectedFormat=formats[format.selectedItemPosition];val pass=password.text.toString()
            if(pass.isNotEmpty()&&!selectedFormat.encrypted){updateProtection(true);password.error="Clear password or choose ZIP / 7z";return@createArchiveForm}
            val out=selectedFormat.outputName(value)
            val compressionLevel=selectedFormat.levels[level.selectedItemPosition.coerceIn(0,selectedFormat.levels.lastIndex)].second
            val req=request("archive_create","path" to destination,"name" to out,"paths" to JSONArray(files.map{it.path}),"password" to pass,"level" to compressionLevel)
            dialog.dismiss()
            if(!elevated)mutate(req,"Creating archive","Archive created")
            else {
                task("Creating archive",true,{
                    val stage=privateArchiveStage()
                    try{
                        val inputs=File(stage,"inputs");inputs.mkdir()
                        execute(request("copy","path" to inputs.absolutePath,"paths" to JSONArray(files.map{it.path})),true)
                        req.put("path",stage.absolutePath).put("paths",JSONArray(files.map{File(inputs,it.name).absolutePath}))
                        val result=execute(req,false)
                        execute(request("move","path" to destination,"paths" to JSONArray(listOf(result.getString("path")))),true)
                    }finally{stage.deleteRecursively()}
                },{toast("Archive created");load()})
            }
        }
    }
    private fun privateArchiveStage():File{
        if(Build.VERSION.SDK_INT<30)throw java.io.IOException("Privileged plaintext staging requires Android 11 or newer. Use local storage mode.")
        val root=getExternalFilesDir("archive-stage")?:throw java.io.IOException("Private staging unavailable")
        val stage=File(root,UUID.randomUUID().toString())
        if(!stage.mkdirs())throw java.io.IOException("Cannot prepare private staging")
        return stage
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
            3->{selectAllLoaded()}
            4->archiveAdd();5->closeArchive()
        }}.show()
    }
    private fun archiveItemMenu(item:Item){
        val a=archive?:return
        val primary=mutableListOf<SheetAction>()
        if(!item.directory&&isInstallable(item.name))primary.add(SheetAction("Install","download"){openMember(a,item,false)})
        primary.add(SheetAction("Extract","download"){extractDialog(a.item,a.password,listOf(item.path))})
        if(!item.directory){if(!isInstallable(item.name))primary.add(SheetAction("Open","open"){openMember(a,item,false)});primary.add(SheetAction("Share","share"){openMember(a,item,true)})}
        else primary.add(SheetAction("Browse","folder"){activate(item)})
        val editable=!a.elevatedOrigin&&extension(a.item.name) in setOf("zip","7z")
        val options=mutableListOf(SheetAction("Select multiple","select"){toggle(item)})
        if(editable)options.add(SheetAction("Rename member","edit"){inputDialog("Rename member",item.name,"New name"){archiveEdit(request("archive_edit","action" to "rename","member" to item.path,"name" to it))}})
        actionSheet(item.name,a.item.name,item,primary,listOf(options,if(editable)listOf(SheetAction("Delete member","delete",true){archiveDelete(listOf(item.path))}) else emptyList()))
    }
    private fun archiveSelection(){
        val a=archive?:return;val s=selectedItems();if(s.isEmpty())return
        val editable=!a.elevatedOrigin&&extension(a.item.name) in setOf("zip","7z")
        val options=mutableListOf(SheetAction("Select all loaded","select"){selectAllLoaded()},SheetAction("Clear selection","×"){selected.clear();renderList()})
        if(editable&&s.size==1)options.add(SheetAction("Rename member","edit"){val item=s.first();inputDialog("Rename member",item.name,"New name"){archiveEdit(request("archive_edit","action" to "rename","member" to item.path,"name" to it))}})
        actionSheet("${s.size} selected",a.item.name,null,listOf(SheetAction("Extract","download"){extractDialog(a.item,a.password,s.map{it.path})}),listOf(options,if(editable)listOf(SheetAction("Delete selected","delete",true){archiveDelete(s.map{it.path})}) else emptyList()))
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
        task("Rebuilding archive",true,{
            val workspace=File(cacheDir,"archive-edits/"+UUID.randomUUID());if(!workspace.mkdirs())throw java.io.IOException("Cannot prepare private workspace")
            try{req.put("workspace",workspace.absolutePath);execute(req,false)}finally{workspace.deleteRecursively()}
        },{d->toast("Archive updated · backup saved");load();AlertDialog.Builder(this).setTitle("Archive updated").setMessage("Original backup: "+d.optString("backup")+"\n\nThe archive was recompressed. Some member metadata or timestamps may differ.").setPositiveButton("Close",null).show()})
    }
    private fun openMember(a:ArchiveSession,item:Item,share:Boolean){
        task("Preparing archive member",true,{
            val folder=File(cacheDir,"handoff/"+UUID.randomUUID());if(!folder.mkdirs())throw java.io.IOException("Cannot prepare member")
            try{
                execute(request("archive_extract","path" to a.working,"destination" to folder.absolutePath,"name" to "contents","password" to a.password,"members" to JSONArray(listOf(item.path))),false)
                HandoffProvider.uriFor(this,File(File(folder,"contents"),item.path))
            }catch(e:Exception){folder.deleteRecursively();throw e}
        },{uri->if(!share&&isInstallable(item.name))requestInstall(InstallRequest(listOf(uri),extension(item.name)=="apks")) else launchHandoff(item,uri,share)})
    }
    private fun splitFile(item:Item){inputDialog("Split into raw .001 volumes","100","Part size in MiB"){v->
        val n=v.toLongOrNull();if(n==null||n !in 1..16384){showError("Enter 1–16384 MiB");return@inputDialog}
        mutate(request("split","path" to item.path,"bytes" to n*1024*1024),"Splitting file","Parts created")
    }}
    private fun editText(item:Item){
        val privileged=elevated
        task("Reading text",true,{
            val original=if(privileged)android.os.ParcelFileDescriptor.AutoCloseInputStream(shizuku.openFile(item.path)).use{TextTransport.read(it)}
            else execute(request("read_text","path" to item.path),false).getString("text")
            original to TextTransport.sha256(original)
        },{(original,digest)->showTextEditor(item,privileged,original,digest)})
    }
    private fun showTextEditor(item:Item,privileged:Boolean,initial:String,digest:String){
            val field=EditText(this).apply{setText(initial);gravity=Gravity.TOP;inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE;minLines=12;setTypeface(Typeface.MONOSPACE);textSize=13f;isSaveEnabled=false}
            val scroller=ScrollView(this).apply{addView(field)}
            val dialog=AlertDialog.Builder(this).setTitle(item.name).setView(scroller).setPositiveButton("Save backup & replace",null).setNegativeButton("Discard",null).create()
            val checkpoint=Runnable{if(!privileged){val d=OperationJournal.Draft(item.path,digest,field.text.toString());worker.execute{OperationJournal.saveDraft(applicationContext,d)}}}
            if(!privileged){field.addTextChangedListener(object:TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){searchHandler.removeCallbacks(checkpoint);searchHandler.postDelayed(checkpoint,350)}
                override fun afterTextChanged(s:Editable?){}
            });dialog.setOnCancelListener{searchHandler.removeCallbacks(checkpoint);checkpoint.run()}}
            dialog.setOnShowListener{dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener{searchHandler.removeCallbacks(checkpoint);if(!privileged)worker.execute{OperationJournal.clearDraft(applicationContext)};dialog.dismiss()};dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                if(busy){toast("Wait for the current operation");return@setOnClickListener}
                val edited=field.text.toString();searchHandler.removeCallbacks(checkpoint);if(!privileged)checkpoint.run()
                val bytes=runCatching{TextTransport.bytes(edited)}.getOrElse{field.error=it.message?:"Invalid UTF-8";return@setOnClickListener}
                val save=dialog.getButton(AlertDialog.BUTTON_POSITIVE);save.isEnabled=false;field.isEnabled=false;dialog.setCancelable(false);dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled=false
                task("Saving text",true,{
                    if(privileged){
                        val stage=File(cacheDir,"text/"+UUID.randomUUID());if(!stage.mkdirs())throw java.io.IOException("Cannot prepare text")
                        val staged=File(stage,"content")
                        try{
                            staged.writeBytes(bytes)
                            android.os.ParcelFileDescriptor.open(staged,android.os.ParcelFileDescriptor.MODE_READ_ONLY).use{fd->
                                response(shizuku.writeText(item.path,digest,fd))
                            }
                        }finally{stage.deleteRecursively();invalidateLocalIndex()}
                    }else execute(request("write_text","path" to item.path,"original_sha256" to digest,"text" to edited),false)
                },{if(!privileged)OperationJournal.clearDraft(this);dialog.dismiss();toast("Saved · backup created");load()},{msg->field.isEnabled=true;save.isEnabled=true;dialog.setCancelable(true);dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled=true;field.error=msg;showError(msg)})
            }}
            dialog.show()
    }
    private fun passwordPrompt(submit:(String)->Unit){
        val form=column();val (field,hint)=passwordField(form);hint.text="Password is used only for this archive."
        archiveForm("Archive password","Enter the password to unlock the contents.",form,"Continue"){d->val value=field.text.toString();d.dismiss();submit(value)}
    }
    private fun extractDialog(item:Item,password:String,members:List<String>?=null,initialDestination:String?=null,initialName:String?=null){
        if(!localArchive())return
        val base=item.name.replace(Regex("(?i)\\.(tar\\.(gz|bz2|xz)|zip|7z|rar|tar|tgz|tbz2|txz|gz|bz2|xz|apk|jar)$"),"").ifBlank{"Extracted"}
        val form=column()
        val dest=destinationField(form,initialDestination?:File(item.path).parent?:current)
        val name=archiveField(initialName?:base,"New folder name")
        formLabel(form,"New folder name",name)
        form.addView(text("Rift creates a new folder and does not overwrite existing files.",12f,muted).apply{setPadding(0,dp(7),0,0)})
        val (pass,hint)=passwordField(form,password);hint.text="Required for encrypted archives."
        archiveForm("Extract archive",if(members==null)item.name else "${members.size} selected archive members",form,"Extract"){d->
            val destination=dest.text.toString().trim();val output=name.text.toString().trim();val pw=pass.text.toString();val a=archive?.takeIf{it.item.path==item.path}
            if(destination.isEmpty()||!destination.startsWith("/")){dest.error="Enter an absolute folder path";return@archiveForm}
            if(output.isEmpty()||output.contains('/')||output.contains('\\')||output=="."||output==".."){name.error="Enter a valid folder name";return@archiveForm}
            d.dismiss()
            val privileged=a?.elevatedOrigin?:elevated
            task("Extracting",true,{
                val working=a?.working?:stageArchive(item,privileged)
                try{
                    val req=request("archive_extract","path" to working,"destination" to destination,"name" to output,"password" to pw)
                    if(members!=null)req.put("members",JSONArray(members))
                    if(privileged){
                        if(!isGranted())throw java.io.IOException("Grant all-files access for secure shared-storage staging")
                        val stage=privateArchiveStage()
                        req.put("destination",stage.absolutePath)
                        try{val result=execute(req,false);execute(request("move","path" to destination,"paths" to JSONArray(listOf(result.getString("path")))),true);result}
                        finally{stage.deleteRecursively()}
                    }else execute(req,false)
                }finally{if(a==null&&privileged)File(working).parentFile?.deleteRecursively()}
            },{toast("Extracted");load()},{msg->
                AlertDialog.Builder(this).setTitle("Extraction failed").setMessage(msg)
                    .setPositiveButton("Retry…"){_,_->extractDialog(item,"",members,destination,output)}
                    .setNegativeButton("Close",null).show();renderList()
            })
        }
    }
    private fun testArchive(item:Item,password:String){
        val a=archive?.takeIf{it.item.path==item.path};val privileged=a?.elevatedOrigin?:elevated
        task("Testing integrity",true,{val working=a?.working?:stageArchive(item,privileged);try{execute(request("archive_test","path" to working,"password" to password),false)}finally{if(a==null&&privileged)File(working).parentFile?.deleteRecursively()}},{AlertDialog.Builder(this).setTitle("Integrity test passed").setMessage("All supported archive members could be decoded.").setPositiveButton("Close",null).show();renderList()},
            {msg->AlertDialog.Builder(this).setTitle("Integrity test failed").setMessage(msg).setPositiveButton("Try password"){_,_->passwordPrompt{testArchive(item,it)}}.setNegativeButton("Close",null).show();renderList()})
    }
    private fun recoverImport(){
        val recovery=runCatching{JSONObject(preferences.getString("import_recovery",null)?:return)}.getOrNull()?:return
        val stage=File(recovery.getString("path")).canonicalFile;val target=recovery.getString("target");val privileged=recovery.optBoolean("privileged")
        val roots=listOfNotNull(File(cacheDir,"imports").canonicalFile,if(Build.VERSION.SDK_INT>=30)getExternalFilesDir("archive-stage")?.canonicalFile else null)
        if(roots.none{stage.parentFile==it}||!stage.isDirectory){preferences.edit().remove("import_recovery").apply();showError("Previous import staging is unavailable");return}
        if(privileged!=elevated){showError("Switch to the original storage access mode before recovering the import.");return}
        AlertDialog.Builder(this).setTitle("Recover interrupted import").setMessage("Retry remaining staged files into $target. Existing files will never be overwritten.").setPositiveButton("Retry"){_,_->
            task("Recovering import",true,{
                val paths=stage.listFiles()?.filter{it.isFile}?.map{it.absolutePath}.orEmpty();if(paths.isEmpty()){stage.delete();preferences.edit().remove("import_recovery").apply();return@task}
                val result=execute(request("move","path" to target,"paths" to JSONArray(paths)),privileged,true)
                resultPaths(result,"committed").forEach{path->if(File(path).parentFile==stage)File(path).deleteRecursively()}
                if((result.optJSONArray("failures")?.length()?:0)>0)throw java.io.IOException(batchMessage(result))
                stage.deleteRecursively();preferences.edit().remove("import_recovery").apply()
            },{toast("Import recovered");load()})
        }.setNegativeButton("Later",null).setNeutralButton("Discard staged files"){_,_->AlertDialog.Builder(this).setTitle("Discard recovered copies?").setMessage("These private copies may be the only accessible copies of files from an interrupted import.").setPositiveButton("Discard"){_,_->stage.deleteRecursively();preferences.edit().remove("import_recovery").apply()}.setNegativeButton("Keep",null).show()}.show()
    }
    private fun importFiles(){
        if(busy||archive!=null)return
        if(preferences.contains("import_recovery")){recoverImport();return}
        val target=current
        if(elevated&&!isGranted()){showError("Grant all-files access to stage imported files safely.");return}
        importPending=target to elevated
        val intent=Intent(this,PickerActivity::class.java).setAction(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
        startActivityForResult(intent,101)
    }
    private fun exportFile(item:Item){
        if(busy)return
        exportPending=item to elevated
        val mime=PickerContract.localMime(item.name)
        val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE,item.name)
        runCatching{startActivityForResult(intent,104)}.onFailure{exportPending=null;showError("Android save picker is unavailable")}
    }
    private fun incomingName(uri:Uri,index:Int):String{
        val raw=runCatching{contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())it.getString(0)else null}}.getOrNull().orEmpty()
        var name=raw.take(512).map{if(it=='/'||it=='\\'||it.isISOControl())'_' else it}.joinToString("").trim()
        while(name.toByteArray(Charsets.UTF_8).size>230)name=name.dropLast(if(name.length>=2&&name.last().isLowSurrogate()&&name[name.length-2].isHighSurrogate())2 else 1)
        return name.takeIf{it.isNotEmpty()&&it!="."&&it!=".."}?:"Imported-$index"
    }
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        when(requestCode){
            105->{
                val pending=installPending;installPending=null
                if(pending!=null){if(packageManager.canRequestPackageInstalls())continueInstall(pending) else toast("Installation permission was not granted")}
            }
            102->if(resultCode==RESULT_OK){data?.getStringExtra(PickerContract.EXTRA_FOLDER)?.let{root=storageRootOf(it);go(it)}}
            103->{if(resultCode==RESULT_OK)data?.getStringExtra(PickerContract.EXTRA_FOLDER)?.let{folderTarget?.setText(it)};folderTarget=null}
            101->{
                val pending=importPending;importPending=null
                if(resultCode!=RESULT_OK||pending==null)return
                val uris=runCatching{PickerContract.uris(data)}.getOrElse{showError(it.message?:"Invalid file selection");return}
                if(uris.isEmpty())return
                val (target,privileged)=pending
                task("Importing files",true,{
                    val stage=if(privileged)privateArchiveStage() else File(cacheDir,"imports/"+UUID.randomUUID()).also{if(!it.mkdirs())throw java.io.IOException("Cannot prepare import")}
                    val names=HashSet<String>();val outputs=ArrayList<String>()
                    var completedStage=false
                    try{
                        for((index,uri) in uris.withIndex()){
                            val base=incomingName(uri,index+1);var name=base;var n=2
                            while(!names.add(name)){name=base.substringBeforeLast('.',base)+" ("+(n++)+")"+if(base.contains('.'))"."+base.substringAfterLast('.')else ""}
                            val out=File(stage,name)
                            val fd=contentResolver.openFileDescriptor(uri,"r")?:throw java.io.IOException("Provider could not open "+name)
                            try{response(NativeCore.stageFile(fd.detachFd(),out.absolutePath))}finally{fd.close()}
                            outputs.add(out.absolutePath)
                        }
                        completedStage=true
                        if(!preferences.edit().putString("import_recovery",JSONObject().put("path",stage.absolutePath).put("target",target).put("privileged",privileged).toString()).commit())throw java.io.IOException("Could not record recovery path")
                        val result=execute(request("move","path" to target,"paths" to JSONArray(outputs)),privileged,true)
                        val committed=resultPaths(result,"committed");committed.forEach{path->if(File(path).parentFile==stage)File(path).deleteRecursively()}
                        if((result.optJSONArray("failures")?.length()?:0)>0)throw java.io.IOException(batchMessage(result))
                        stage.deleteRecursively();preferences.edit().remove("import_recovery").apply();result
                    }catch(e:Exception){
                        if(!completedStage)stage.deleteRecursively() else preferences.edit().putString("import_recovery",JSONObject().put("path",stage.absolutePath).put("target",target).put("privileged",privileged).toString()).commit()
                        throw java.io.IOException((e.message?:"Import failed")+if(completedStage)"\nUncommitted files retained privately. Tap Import again to recover." else "")
                    }
                },{toast("Imported ${uris.size} file(s)");load()},{msg->showError(msg);load()})
            }
            104->{
                val pending=exportPending;exportPending=null
                val uri=data?.data
                if(resultCode!=RESULT_OK||pending==null||uri?.scheme!="content")return
                val (item,privileged)=pending
                task("Saving to provider",true,{
                    val source=if(privileged)shizuku.openFile(item.path)else android.os.ParcelFileDescriptor.adoptFd(NativeCore.openReadFd(execute(request("open","path" to item.path),false).getString("path")))
                    val written=source.use{input->
                        val output=contentResolver.openFileDescriptor(uri,"wt")?:throw java.io.IOException("Provider rejected truncating output")
                        output.use{response(NativeCore.copyFd(input.detachFd(),it.detachFd()))}
                    }
                    val expectedBytes=written.getLong("bytes");val expectedHash=written.getString("sha256")
                    val readback=runCatching{contentResolver.openInputStream(uri)}.getOrNull()?:return@task false
                    val digest=java.security.MessageDigest.getInstance("SHA-256");var total=0L;val buf=ByteArray(128*1024)
                    readback.use{input->while(true){val n=input.read(buf);if(n<0)break;if(n==0)continue;total+=n;if(total>expectedBytes)throw java.io.IOException("Provider output contains unexpected trailing bytes");digest.update(buf,0,n)}}
                    val verified=digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
                    if(total!=expectedBytes||verified!=expectedHash)throw java.io.IOException("Provider output failed checksum verification")
                    true
                },{verified->toast(if(verified)"File saved and verified" else "File written · provider does not allow verification")},{msg->showError("$msg\nThe provider may have left an incomplete output file.")})
            }
        }
    }
    private fun installItems(files:List<Item>){
        if(busy||files.isEmpty()||files.any{it.directory||it.link||!isInstallable(it.name)})return
        if(files.size>PickerContract.MAX_SELECTION){showError("Select at most ${PickerContract.MAX_SELECTION} APK files");return}
        val bundle=files.size==1&&extension(files.first().name)=="apks"
        if(!bundle&&files.any{extension(it.name)!="apk"}){showError("Select one APKS bundle or APK files from one split package.");return}
        val privileged=elevated
        val prepare={
            task("Preparing installation",true,{
                val stages=mutableListOf<File>()
                try{
                    val local=files.map{item->
                        if(!privileged)File(execute(request("open","path" to item.path),false).getString("path"))
                        else{
                            val folder=File(cacheDir,"handoff/"+UUID.randomUUID())
                            if(!folder.mkdirs())throw java.io.IOException("Cannot prepare installer file")
                            stages.add(folder)
                            val out=File(folder,item.name)
                            shizuku.openFile(item.path).use{response(NativeCore.stageFile(it.detachFd(),out.absolutePath))}
                            out
                        }
                    }
                    InstallRequest(HandoffProvider.urisFor(this,local),bundle)
                }catch(e:Exception){stages.forEach{it.deleteRecursively()};throw e}
            },{requestInstall(it)})
        }
        if(files.size>1)AlertDialog.Builder(this).setTitle("Install split package?")
            .setMessage("Install these ${files.size} APK files as one app. They must belong to the same package and version.")
            .setPositiveButton("Continue"){_,_->prepare()}.setNegativeButton("Cancel",null).show()
        else prepare()
    }
    private fun requestInstall(request:InstallRequest){
        if(!packageManager.canRequestPackageInstalls()){
            AlertDialog.Builder(this).setTitle("Allow app installs")
                .setMessage("Android requires permission to install apps from Rift. Enable Allow from this source, then return to continue. Android will still ask you to confirm each installation.")
                .setPositiveButton("Settings"){_,_->
                    installPending=request
                    runCatching{startActivityForResult(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")),105)}
                        .onFailure{installPending=null;showError("Android's install permission settings are unavailable.")}
                }.setNegativeButton("Cancel",null).show()
            return
        }
        continueInstall(request)
    }
    private fun continueInstall(request:InstallRequest){
        if(request.bundle){
            task("Reading split APK bundle",true,{PackageInstalls.prepareBundle(this,request.uris.single())},{bundle->choosePackageParts(bundle)})
        }else{
            task("Preparing Android installer",true,{PackageInstalls.installUris(this,request.uris)},{toast("Confirm the installation in Android");renderList()})
        }
    }
    private fun choosePackageParts(bundle:PackageInstalls.PreparedBundle){
        val entries=bundle.entries
        val defaults=ApkBundle.defaultSelection(entries,Build.SUPPORTED_ABIS.toList())
        val checked=BooleanArray(entries.size){entries[it].name in defaults}
        var submitted=false
        val dialog=AlertDialog.Builder(this).setTitle("Install APK bundle")
            .setMultiChoiceItems(entries.map{it.name+" · "+size(it.size)}.toTypedArray(),checked){_,which,value->checked[which]=value}
            .setPositiveButton("Install",null).setNegativeButton("Cancel",null).create()
        dialog.setOnDismissListener{if(!submitted)bundle.file.parentFile?.deleteRecursively()}
        dialog.setOnShowListener{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val chosen=entries.filterIndexed{i,_->checked[i]}
                val message=ApkBundle.selectionError(chosen,Build.SUPPORTED_ABIS.toList())
                if(message!=null){toast(message);return@setOnClickListener}
                submitted=true;dialog.dismiss()
                task("Preparing Android installer",true,{PackageInstalls.installBundle(this,bundle,chosen)},{toast("Confirm the installation in Android");renderList()})
            }
        }
        dialog.show()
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
                try{val descriptor=shizuku.openFile(item.path)
                    response(NativeCore.stageFile(descriptor.detachFd(),out.absolutePath));out
                }catch(e:Exception){folder.deleteRecursively();throw e}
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
