package dev.rift.archive

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

/**
 * Local GET_CONTENT picker and private destination-folder chooser.
 * Local scan/paging/selection validation happens in Rust. Cloud providers
 * remain behind SAF grants; this activity never enumerates providers directly.
 */
class PickerActivity:Activity(){
    private data class Entry(val name:String,val id:String,val root:String,val mime:String,val dir:Boolean,val size:Long,val modified:Long,val added:Long,val remote:Boolean=false)
    private data class Volume(val label:String,val path:String)
    private data class Tree(val uri:Uri,val id:String,val label:String)
    private val prefs by lazy{getSharedPreferences("rift_settings",MODE_PRIVATE)}
    private val pickerPrefs by lazy{getSharedPreferences("rift_picker",MODE_PRIVATE)}
    private lateinit var palette:RiftPalette
    private lateinit var list:AbsListView
    private lateinit var listHost:FrameLayout
    private lateinit var empty:TextView
    private lateinit var title:TextView
    private lateinit var metadata:TextView
    private lateinit var crumbView:LinearLayout
    private lateinit var crumbScroll:HorizontalScrollView
    private lateinit var search:EditText
    private lateinit var layoutButton:TextView
    private lateinit var recursiveButton:TextView
    private lateinit var choose:TextView
    private lateinit var selectionButton:TextView
    private lateinit var loading:ProgressBar
    private lateinit var filterBar:LinearLayout
    private lateinit var confirmBar:LinearLayout
    private lateinit var rootView:LinearLayout
    private var types=listOf("*/*")
    private var multi=false;private var localOnly=false;private var foldersOnly=false
    private var root="";private var current=""
    private var tree:Tree?=null
    private val treeStack=ArrayList<Pair<String,String>>()
    private var category="";private var recursive=false;private var recent=false;private var searchAll=true
    private var grid=false;private var hidden=false;private var sort="name";private var descending=false
    private var lastQuery=""
    private var suppressSearch=false
    private var pendingSearchResults=false
    private var busy=false;private var paging=false;private var finishingSelection=false
    private var truncated=false;private var total=0
    private var error=""
    private val rows=ArrayList<Entry>()
    private val chosen=LinkedHashMap<String,Entry>()
    private val thumbnails=PickerThumbnails()
    private val motion by lazy{RiftMotion(this)}
    private var activityBack:RiftActivityBack?=null
    private var presentedPlace:MotionPlace?=null
    private val reader=Executors.newSingleThreadExecutor()
    private val warmer=Executors.newSingleThreadExecutor(backgroundThreadFactory("rift-picker-warm"))
    private var job:Future<*>?=null
    private var signal:CancellationSignal?=null
    private val serial=AtomicLong(0)
    private val session=UUID.randomUUID().toString()
    private val handler=Handler(Looper.getMainLooper())
    private var previousGranted=false
    private var cloudPage=emptyList<Entry>()
    private var nativeOffset=0
    private var recentSnapshot:RecentListing.Snapshot?=null
    private var recentRefreshing=false
    private var recentVolumes=emptyList<String>()
    private var indexing=false
    private var scanned=0
    private val indexPoll=Runnable{if(indexing&&!isDestroyed&&!isFinishing)reload(true)}
    private var pendingCloud=false
    private var pausedAt=0L
    private val searchRun=Runnable{lastQuery=search.text.toString();reload()}
    private fun dp(v:Int)=(v*resources.displayMetrics.density+.5f).toInt()
    private fun row()=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    private fun col()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    private fun text(value:String,sp:Float=14f,color:Int=palette.ink,bold:Boolean=false)=TextView(this).apply{
        text=value;textSize=sp;setTextColor(color);typeface=Typeface.create("sans-serif",if(bold)Typeface.BOLD else Typeface.NORMAL);includeFontPadding=false
    }
    private fun shape(color:Int,radius:Int=12,stroke:Int=0)=GradientDrawable().apply{setColor(color);cornerRadius=dp(radius).toFloat();if(stroke!=0)setStroke(dp(1),stroke)}
    private fun action(label:String,primary:Boolean=false,click:()->Unit)=text(label,14f,if(primary)palette.onAccent else palette.ink,true).apply{
        gravity=Gravity.CENTER;minHeight=dp(44);setPadding(dp(12),dp(8),dp(12),dp(8));background=shape(if(primary)palette.accent else palette.surface,22,if(primary)0 else palette.line);foreground=motion.feedback(if(primary)palette.onAccent else palette.ink,22f);setOnClickListener{click()};isFocusable=true
    }
    private fun icon(label:String,desc:String,click:()->Unit)=IconText(this).apply{
        text=label;setTextColor(palette.ink);gravity=Gravity.CENTER;contentDescription=desc;minimumHeight=dp(44);minimumWidth=dp(44);foreground=motion.feedback(palette.ink,22f);setOnClickListener{click()};isFocusable=true
    }
    private fun hasStorage()=if(Build.VERSION.SDK_INT>=30)Environment.isExternalStorageManager() else checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED
    private fun volumes():List<Volume>{
        val result=ArrayList<Volume>()
        // Canonical paths are minted by the app, never accepted from external callers.
        runCatching{Environment.getExternalStorageDirectory().canonicalPath}.getOrNull()?.let{result.add(Volume("Internal storage",it))}
        getExternalFilesDirs(null).filterNotNull().drop(1).forEach{f->
            val path=runCatching{File(f.absolutePath.substringBefore("/Android/data/")).canonicalPath}.getOrNull()
            if(path!=null&&path.startsWith("/storage/")&&result.none{it.path==path})result.add(Volume("Removable storage · "+File(path).name,path))
        }
        return result
    }
    private fun scope(path:String):String?=volumes().map{it.path}.firstOrNull{path==it||path.startsWith("$it/")}
    private fun validLocal(path:String,dir:Boolean=true):Boolean=scope(path)!=null&&runCatching{val f=File(path);f.canonicalPath==path&&if(dir)f.isDirectory else f.isFile}.getOrDefault(false)
    override fun onCreate(state:Bundle?){
        RiftTheme.beforeCreate(this);super.onCreate(state)
        setResult(RESULT_CANCELED)
        // Internal folder selection exposes a path only to our own caller.
        foldersOnly=intent.action==PickerContract.FOLDER&&callingPackage==packageName
        if(!foldersOnly&&intent.action!=Intent.ACTION_GET_CONTENT){finish();return}
        types=if(foldersOnly)listOf("*/*") else PickerContract.types(intent)
        if(types.isEmpty()){finish();return}
        multi=!foldersOnly&&intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,false)
        localOnly=foldersOnly||intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY,false)
        palette=RiftTheme.palette(this);RiftTheme.apply(this,palette)
        grid=state?.getBoolean("grid")?:pickerPrefs.getBoolean("grid",false);hidden=pickerPrefs.getBoolean("hidden",false)
        sort=state?.getString("sort")?:pickerPrefs.getString("sort","name")?:"name"
        descending=state?.getBoolean("descending")?:pickerPrefs.getBoolean("descending",false)
        val vs=volumes();root=vs.firstOrNull()?.path.orEmpty();current=root
        val start=state?.getString("current")?:if(foldersOnly)intent.getStringExtra(PickerContract.EXTRA_INITIAL)else pickerPrefs.getString("last_folder",null)
        if(start!=null&&validLocal(start)){current=start;root=scope(start)!!}
        recent=state?.getBoolean("recent")?:(!foldersOnly&&pickerPrefs.getBoolean("start_recent",true))
        category=state?.getString("category").orEmpty();searchAll=state?.getBoolean("search_all")?:true;recursive=state?.getBoolean("recursive")?:false
        lastQuery=state?.getString("query").orEmpty()
        state?.getString("selected")?.let{encoded->runCatching{
            val a=JSONArray(encoded);for(i in 0 until a.length().coerceAtMost(PickerContract.MAX_SELECTION)){
                val j=a.getJSONObject(i);val entry=decodeEntry(j,j.getString("root"),j.optBoolean("remote"))
                if(!entry.dir&&(!localOnly||!entry.remote)&&PickerContract.matches(entry.mime,types))chosen[entry.id]=entry
            }
        }}
        if(!localOnly)state?.getString("tree")?.let{value->
            val uri=Uri.parse(value)
            if(contentResolver.persistedUriPermissions.any{it.uri==uri&&it.isReadPermission})runCatching{
                val a=JSONArray(state.getString("tree_stack")?:"[]");for(i in 0 until a.length()){val j=a.getJSONArray(i);treeStack.add(j.getString(0) to j.getString(1))}
                if(treeStack.isNotEmpty()){tree=Tree(uri,DocumentsContract.getTreeDocumentId(uri),treeStack.first().second);recent=false}
            }
        }
        buildUi()
        activityBack=RiftActivityBack(window,motion,rootView,{consumesBack()},{!finishingSelection&&(lastQuery.isNotEmpty()||hasParentBack())}){onBackPressed()}
        activityBack?.sync()
        previousGranted=hasStorage();reload();warmIndex();requestFastDisplay(window,list)
    }
    override fun onResume(){
        super.onResume();if(!::list.isInitialized)return;requestFastDisplay(window,list)
        val granted=hasStorage();RiftDocumentsProvider.permissionChanged(this,granted);val changed=granted!=previousGranted
        previousGranted=granted
        val elapsed=if(pausedAt>0)android.os.SystemClock.elapsedRealtime()-pausedAt else 0
        if(!changed&&elapsed>1500&&recent&&lastQuery.isBlank()&&tree==null&&!pendingCloud&&!finishingSelection){RecentDates.invalidate();runCatching{NativeCore.execute(request("index_invalidate").toString(),false)};reload(preserveRecent=true)}else if(changed||(elapsed>1500&&tree==null&&!pendingCloud&&!finishingSelection&&!recent)){
            runCatching{NativeCore.execute(request("index_invalidate").toString(),false)}
            reload();warmIndex()
        }
    }
    override fun onPause(){pausedAt=android.os.SystemClock.elapsedRealtime();super.onPause()}
    override fun onWindowFocusChanged(hasFocus:Boolean){super.onWindowFocusChanged(hasFocus);if(hasFocus&&::list.isInitialized)requestFastDisplay(window,list)}
    override fun onSaveInstanceState(out:Bundle){
        super.onSaveInstanceState(out);out.putString("current",current);out.putBoolean("grid",grid);out.putBoolean("recent",recent);out.putString("category",category);out.putBoolean("recursive",recursive);out.putBoolean("search_all",searchAll);out.putString("query",lastQuery);out.putString("sort",sort);out.putBoolean("descending",descending)
        val a=JSONArray();chosen.values.forEach{e->a.put(JSONObject().put("name",e.name).put("path",e.id).put("root",e.root).put("mime",e.mime).put("directory",e.dir).put("size",e.size).put("modified",e.modified).put("added",e.added).put("remote",e.remote))};out.putString("selected",a.toString())
        tree?.let{t->out.putString("tree",t.uri.toString());out.putString("tree_stack",JSONArray(treeStack.map{JSONArray(listOf(it.first,it.second))}).toString())}
    }
    override fun onDestroy(){activityBack?.close();activityBack=null;handler.removeCallbacksAndMessages(null);cancelWork();reader.shutdownNow();warmer.shutdownNow();thumbnails.close();super.onDestroy()}
    private fun cancelWork(){
        handler.removeCallbacks(indexPoll);indexing=false;scanned=0;recentSnapshot=null;recentRefreshing=false
        signal?.cancel();signal=null;job?.cancel(true);job=null
        val old=serial.getAndIncrement()
        runCatching{NativeCore.execute(request("picker_cancel","session" to session,"generation" to old).toString(),false)}
    }
    private fun buildUi(){
        rootView=col().apply{setBackgroundColor(palette.bg)}
        setContentView(rootView)
        val top=row().apply{setBackgroundColor(palette.surface);setPadding(dp(4),dp(4),dp(4),dp(4))}
        top.addView(icon("☰","Locations"){locations()},LinearLayout.LayoutParams(dp(48),dp(52)))
        title=text(if(foldersOnly)"Choose a folder" else "Choose files",21f,palette.ink,true).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END}
        top.addView(title,LinearLayout.LayoutParams(0,-2,1f))
        layoutButton=icon(if(grid)"☷" else "▦","Switch list or grid"){grid=!grid;pickerPrefs.edit().putBoolean("grid",grid).apply();layoutButton.text=if(grid)"☷" else "▦";val pos=list.firstVisiblePosition;buildList();list.setSelection(pos);requestFastDisplay(window,list);motion.layoutChanged(list)}
        top.addView(layoutButton,LinearLayout.LayoutParams(dp(48),dp(52)))
        val compactParent=icon("‹","Parent folder"){up()}.apply{visibility=View.GONE}
        val compactOptions=icon("⋮","Picker options"){options()}.apply{visibility=View.GONE}
        top.addView(compactParent,LinearLayout.LayoutParams(dp(48),dp(48)))
        top.addView(icon("×","Cancel selection"){finish()},LinearLayout.LayoutParams(dp(48),dp(52)));rootView.addView(top)
        val nav=row().apply{setBackgroundColor(palette.surface);setPadding(dp(4),0,dp(4),0)}
        nav.addView(icon("‹","Parent folder"){up()},LinearLayout.LayoutParams(dp(48),dp(48)))
        crumbScroll=HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;isFillViewport=false}
        crumbView=row();crumbScroll.addView(crumbView);nav.addView(crumbScroll,LinearLayout.LayoutParams(0,dp(48),1f))
        nav.addView(icon("⋮","Picker options"){options()},LinearLayout.LayoutParams(dp(48),dp(48)));rootView.addView(nav)
        val find=row().apply{setPadding(dp(12),dp(10),dp(12),dp(4))}
        search=EditText(this).apply{hint="Search all files";setSingleLine(true);setTextColor(palette.ink);setHintTextColor(palette.muted);textSize=14f;setPadding(dp(14),dp(8),dp(8),dp(8));background=shape(palette.surface,22,palette.line);setText(lastQuery);inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener{_,_,_->handler.removeCallbacks(searchRun);clearFocus();(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken,0);reload();true}
            addTextChangedListener(object:TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){if(!suppressSearch){handler.removeCallbacks(searchRun);cancelWork();lastQuery=s?.toString().orEmpty();motion.reset(list);motion.reset(empty);busy=true;pendingSearchResults=lastQuery.isNotBlank();if(!pendingSearchResults){rows.clear();total=0};refreshRows();handler.postDelayed(searchRun,SearchTiming.debounce(searchConstrained()))}}
                override fun afterTextChanged(s:Editable?){}
            })
        }
        find.addView(search,LinearLayout.LayoutParams(0,dp(48),1f))
        find.addView(icon("×","Clear search"){clearSearch();reload()},LinearLayout.LayoutParams(dp(48),dp(48)))
        rootView.addView(find)
        var compactSearchOpen=lastQuery.isNotBlank()
        val compactSearch=icon("⌕","Show search"){compactSearchOpen=!compactSearchOpen;if(compactSearchOpen){find.visibility=View.VISIBLE;search.requestFocus();(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(search,InputMethodManager.SHOW_IMPLICIT)}else{search.clearFocus();(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken,0);find.visibility=View.GONE}}.apply{visibility=View.GONE}
        top.addView(compactSearch,top.childCount-1,LinearLayout.LayoutParams(dp(48),dp(48)))
        top.addView(compactOptions,top.childCount-1,LinearLayout.LayoutParams(dp(48),dp(48)))
        val sortRow=row().apply{setPadding(dp(12),dp(3),dp(12),dp(3))}
        recursiveButton=action("All storage"){if(tree!=null){toast("Search is limited to this connected folder");return@action};searchAll=!searchAll;if(lastQuery.isNotBlank())reload()else refreshHeader()}
        sortRow.addView(recursiveButton,LinearLayout.LayoutParams(-2,dp(48)).apply{marginEnd=dp(8)})
        sortRow.addView(action("Sort"){sortDialog()},LinearLayout.LayoutParams(-2,dp(48)))
        sortRow.addView(View(this),LinearLayout.LayoutParams(0,1,1f))
        sortRow.addView(icon("↻","Refresh"){RecentDates.invalidate();runCatching{NativeCore.execute(request("index_invalidate").toString(),false)};reload()},LinearLayout.LayoutParams(dp(48),dp(48)))
        rootView.addView(sortRow)
        val filtersHost=if(!foldersOnly)HorizontalScrollView(this).apply{isHorizontalScrollBarEnabled=false;filterBar=row().apply{setPadding(dp(12),dp(2),dp(4),dp(5))};addView(filterBar);this@PickerActivity.rootView.addView(this)} else null
        val meta=row().apply{setPadding(dp(16),dp(5),dp(12),dp(6))}
        metadata=text("",12f,palette.muted,true);meta.addView(metadata,LinearLayout.LayoutParams(0,-2,1f))
        loading=ProgressBar(this,null,android.R.attr.progressBarStyleSmall).apply{visibility=View.GONE};meta.addView(loading,LinearLayout.LayoutParams(dp(22),dp(22)));rootView.addView(meta)
        confirmBar=row().apply{setBackgroundColor(palette.surface);setPadding(dp(12),dp(4),dp(12),dp(6))}
        selectionButton=action(if(foldersOnly)"New folder" else "Selected"){if(foldersOnly)newFolder()else reviewSelection()}
        confirmBar.addView(selectionButton,LinearLayout.LayoutParams(-2,dp(44)).apply{marginEnd=dp(8)})
        choose=action(if(foldersOnly)"Use this folder" else "Open",true){confirmSelection()}
        confirmBar.addView(choose,LinearLayout.LayoutParams(0,dp(48),1f));
        listHost=FrameLayout(this);rootView.addView(listHost,LinearLayout.LayoutParams(-1,0,1f));rootView.addView(confirmBar);buildList()
        fun visible(view:View,show:Boolean){val value=if(show)View.VISIBLE else View.GONE;if(view.visibility!=value)view.visibility=value}
        fun adapt(){
            val height=rootView.height;if(height<=0)return
            val compact=height<dp(500);val tiny=height<dp(250)
            visible(nav,!compact);visible(sortRow,!compact);filtersHost?.let{visible(it,!compact)}
            visible(layoutButton,!compact);visible(compactParent,compact);visible(compactSearch,compact);visible(compactOptions,compact)
            visible(find,!compact||compactSearchOpen||search.hasFocus())
            visible(top,!(tiny&&search.hasFocus()));visible(meta,!tiny)
        }
        rootView.addOnLayoutChangeListener{_,_,_,_,_,_,_,_,_->adapt()};search.setOnFocusChangeListener{_,_->adapt()}
        refreshHeader();refreshFooter()
    }
    private fun buildList(){
        listHost.removeAllViews()
        list=if(grid)GridView(this).apply{numColumns=GridView.AUTO_FIT;columnWidth=dp(128);verticalSpacing=dp(8);horizontalSpacing=dp(8);stretchMode=GridView.STRETCH_COLUMN_WIDTH;setPadding(dp(12),dp(4),dp(12),dp(8));clipToPadding=false}
            else ListView(this).apply{divider=null;dividerHeight=0;setPadding(dp(8),0,dp(8),dp(8));clipToPadding=false}
        list.setSelector(motion.feedback(palette.ink,if(grid)14f else 8f));list.setDrawSelectorOnTop(true);list.adapter=Adapter()
        listHost.addView(list,FrameLayout.LayoutParams(-1,-1))
        empty=text("",15f,palette.muted).apply{gravity=Gravity.CENTER;setPadding(dp(26),dp(12),dp(26),dp(12));visibility=View.GONE;setOnClickListener{if(!hasStorage()&&tree==null)storagePermission()else reload()}}
        listHost.addView(empty,FrameLayout.LayoutParams(-1,-1))
        list.setOnItemClickListener{_,_,position,_->if(!pendingSearchResults)rows.getOrNull(position)?.let{activate(it)}?:loadMore()}
        list.setOnItemLongClickListener{_,_,position,_->if(!pendingSearchResults)rows.getOrNull(position)?.let{entryOptions(it)};true}
        list.setOnScrollListener(object:AbsListView.OnScrollListener{
            override fun onScrollStateChanged(view:AbsListView?,state:Int){}
            override fun onScroll(view:AbsListView?,first:Int,visible:Int,totalItems:Int){if(visible>0&&first+visible>=rows.size-24&&rows.size<total&&!busy&&!paging)loadMore()}
        })
        refreshRows()
    }
    private var lastHeaderCrumbs:List<String>?=null
    private var lastHeaderFilters:List<String>?=null
    private var headerVolumeRoot:String?=null
    private var headerVolumeLabel="Storage"
    private fun refreshHeader(){
        if(headerVolumeRoot!=root){headerVolumeRoot=root;headerVolumeLabel=volumes().firstOrNull{it.path==root}?.label?:"Storage"}
        title.text=when{foldersOnly->"Choose folder";lastQuery.isNotBlank()->"Search results";recent->"Recent files";tree!=null->treeStack.lastOrNull()?.second?:tree!!.label;category.isNotEmpty()->category.replaceFirstChar{it.uppercase()};current==root->headerVolumeLabel;else->File(current).name}
        val headerCrumbs=listOf(root,current,recent.toString(),tree?.uri?.toString().orEmpty())+treeStack.flatMap{listOf(it.first,it.second)}
        if(lastHeaderCrumbs!=headerCrumbs){
        lastHeaderCrumbs=headerCrumbs
        crumbView.removeAllViews()
        fun crumb(label:String,click:()->Unit){crumbView.addView(text(label,13f,palette.accent,true).apply{gravity=Gravity.CENTER_VERTICAL;minHeight=dp(44);setPadding(dp(8),0,dp(8),0);setOnClickListener{click()}})}
        fun divider(){crumbView.addView(text("›",17f,palette.muted))}
        if(tree!=null){treeStack.forEachIndexed{i,pair->if(i>0)divider();crumb(pair.second){while(treeStack.size>i+1)treeStack.removeAt(treeStack.lastIndex);clearSearch();reload()}}}
        else if(recent){crumb("All storage"){locations()};divider();crumb("Recently added"){reload()}}
        else{
            crumb(headerVolumeLabel){navigate(root)}
            var p=root
            for(part in current.removePrefix(root).split('/').filter{it.isNotBlank()}){p+="/$part";val dst=p;divider();crumb(part){navigate(dst)}}
        }
        crumbScroll.post{crumbScroll.fullScroll(View.FOCUS_RIGHT)}
        }
        recursiveButton.text=if(tree!=null)"Provider folder" else if(searchAll)"All storage" else "This folder"
        recursiveButton.isEnabled=tree==null
        val filterKey=listOf(recent.toString(),category,(tree!=null).toString(),localOnly.toString())
        if(::filterBar.isInitialized&&lastHeaderFilters!=filterKey){
            lastHeaderFilters=filterKey
            filterBar.removeAllViews()
            fun chip(label:String,active:Boolean,click:()->Unit){
                val t=action(label,active,click).apply{minHeight=dp(48);textSize=12f}
                filterBar.addView(t,LinearLayout.LayoutParams(-2,dp(48)).apply{marginEnd=dp(6)})
            }
            chip("Recent",recent){showRecent()}
            chip("Browse",!recent&&category.isEmpty()&&tree==null){tree=null;treeStack.clear();recent=false;category="";recursive=false;clearSearch();reload()}
            if(tree==null)for(c in listOf("images","video","audio","documents","archives"))chip(c.replaceFirstChar{it.uppercase()},category==c){tree=null;recent=false;category=if(category==c)"" else c;recursive=category.isNotEmpty();current=root;clearSearch();reload()}
            chip(if(localOnly)"System files" else "Cloud & other",false){systemFiles()}
        }
    }
    private fun refreshRows(rebind:Boolean=true){
        if(!::list.isInitialized)return
        val desiredAlpha=if(pendingSearchResults).55f else 1f
        if(list.alpha!=desiredAlpha)list.alpha=desiredAlpha
        if(list.isEnabled==pendingSearchResults)list.isEnabled=!pendingSearchResults
        if(rebind)(list.adapter as? BaseAdapter)?.notifyDataSetChanged()
        metadata.text=when{pendingSearchResults->"Searching…";busy->"Loading…";error.isNotEmpty()->"Unavailable";recentRefreshing->"$total · updating";indexing->"$total · indexing";else->"$total item${if(total==1)"" else "s"}${if(truncated)" · scan limit reached" else ""}"}
        loading.visibility=if(busy||paging||pendingSearchResults)View.VISIBLE else View.GONE
        empty.visibility=if(rows.isEmpty()&&!busy)View.VISIBLE else View.GONE
        empty.text=when{error.isNotEmpty()->"$error\n\nTap to retry";tree==null&&!hasStorage()->"Allow device file access\n\nTap here, or choose System files / Cloud & other.";indexing->"Scanning storage…\n$scanned entries checked";lastQuery.isNotEmpty()->"No matching files";else->"No matching files in this location"}
        refreshFooter()
    }
    private fun refreshFooter(){
        activityBack?.sync()
        if(!::choose.isInitialized)return
        motion.show(confirmBar,foldersOnly||chosen.isNotEmpty())
        choose.text=if(foldersOnly)"Use this folder" else if(chosen.isEmpty())"Open" else "Open (${chosen.size})"
        choose.isEnabled=!finishingSelection&&!pendingSearchResults&&(if(foldersOnly)hasStorage()&&tree==null&&!busy else chosen.isNotEmpty())
        choose.alpha=if(choose.isEnabled)1f else .45f
        selectionButton.text=if(foldersOnly)"New folder" else "Selected ${chosen.size}"
        selectionButton.isEnabled=!finishingSelection
    }
    private fun clearSearch(){handler.removeCallbacks(searchRun);suppressSearch=true;search.setText("");suppressSearch=false;lastQuery="";pendingSearchResults=false;search.clearFocus();(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken,0)}
    private fun decodeEntry(j:JSONObject,scope:String,remote:Boolean=false):Entry{
        val name=j.getString("name");val m=j.optString("mime")
        return Entry(name,j.getString("path"),scope,if(remote)m else PickerContract.localMime(name,m),j.optBoolean("directory"),j.optLong("size"),j.optLong("modified"),j.optLong("added",j.optLong("modified")),remote)
    }
    private fun native(req:JSONObject)=response(NativeCore.execute(req.toString(),false))
    private fun filters(req:JSONObject):JSONObject{
        val aliases=JSONObject()
        for(m in types.filter{!it.contains('*')})MimeTypeMap.getSingleton().getExtensionFromMimeType(m)?.let{aliases.put(it.lowercase(Locale.ROOT),m)}
        return req.put("mime_types",JSONArray(types)).put("extensions",aliases).put("folders_only",foldersOnly)
    }
    private fun nativePage(generation:Long,offset:Int)=native(request("picker_page","session" to session,"generation" to generation,"offset" to offset))
    private fun jsonEntries(data:JSONObject,volumes:List<String>):List<Entry>{
        val a=data.getJSONArray("items");return (0 until a.length()).mapNotNull{i->
            val j=a.getJSONObject(i);val path=j.getString("path");val volume=volumes.firstOrNull{path==it||path.startsWith("$it/")}?:return@mapNotNull null
            decodeEntry(j,volume).takeIf{it.dir||PickerContract.matches(it.mime,types)}
        }
    }
    private fun warmIndex(){
        if(!hasStorage()||foldersOnly||recent||busy)return
        warmer.submit{runCatching{val roots=volumes().map{it.path};if(roots.isNotEmpty())native(request("index_warm","root" to roots.first(),"index_roots" to JSONArray(roots),"progressive" to true))}}
    }
    private fun reload(partial:Boolean=false,preserveRecent:Boolean=false){
        val retaining=preserveRecent&&recent&&rows.isNotEmpty()
        if(finishingSelection)return
        if(!partial){motion.reset(list);motion.reset(empty);cancelWork();busy=!retaining;paging=false;if(!pendingSearchResults&&!retaining){rows.clear();total=0};nativeOffset=0;error="";truncated=false;cloudPage=emptyList();recentRefreshing=retaining
            refreshHeader();refreshRows();if(!pendingSearchResults&&!retaining)list.setSelection(0)}
        val gen=serial.get()
        val t=tree;val location=current;val vol=root;val searching=lastQuery.isNotBlank()&&tree==null;val isRecent=recent&&!searching;val all=recursive||category.isNotEmpty()||recent||searching
        if(t==null&&!hasStorage()){busy=false;pendingSearchResults=false;rows.clear();total=0;refreshRows();return}
        val cancellation=CancellationSignal();signal=cancellation
        val q=lastQuery;val order=sort;val desc=descending;val hide=hidden
        val treeId=treeStack.lastOrNull()?.first?:t?.id
        val place=MotionPlace("$vol|$location|$recent|$category|$recursive|${t?.uri}|$treeId",if(t==null)location else t.uri.toString()+"/"+treeStack.joinToString("/"){it.first})
        val scanVolumes=if(isRecent||(searching&&searchAll))volumes().map{it.path}else listOf(vol)
        if(isRecent&&t==null&&!foldersOnly){loadRecent(gen,scanVolumes,hide,cancellation,place,retaining);return}
        val req=filters(request("picker_begin","root" to vol,"path" to location,"session" to session,"generation" to gen,"query" to q,"hidden" to hide,"recursive" to all,"category" to category,"sort" to if(isRecent)"recent" else order,"descending" to if(isRecent)true else desc))
        if(isRecent)req.put("roots",JSONArray(scanVolumes))
        if(searching)req.put("indexed",true).put("progressive",true).put("scope_all",searchAll).put("index_roots",JSONArray(volumes().map{it.path})).put("include_dirs",true).put("category",if(recent)"" else  category).put("sort",if(order=="recent")"name" else order)
        job=reader.submit{
            try{
                val result:List<Entry>;val count:Int;val limit:Boolean;var cache=emptyList<Entry>();val offset:Int;var moreIndex=false;var checked=0
                if(t!=null){
                    val listing=queryTree(t,treeId?:t.id,cancellation,q,order,desc,hide);cache=listing.first
                    result=cache.take(256);count=cache.size;limit=listing.second;offset=0
                }else{
                    if(!searching&&(isRecent||order=="recent"))req.put("added_dates",RecentDates.read(this,cancellation))
                    if(serial.get()!=gen)return@submit
                    val data=native(req)
                    result=jsonEntries(data,scanVolumes);count=data.getInt("total");limit=data.optBoolean("truncated");offset=data.optInt("next_offset",data.getJSONArray("items").length());moreIndex=data.optBoolean("indexing");checked=data.optInt("scanned")
                }
                if(serial.get()!=gen)return@submit
                runOnUiThread{
                    if(serial.get()!=gen||isDestroyed||isFinishing)return@runOnUiThread
                    val pos=list.firstVisiblePosition;val anchor=rows.getOrNull(pos)?.id;val top=list.getChildAt(0)?.top?:0
                    if(pendingSearchResults&&result.isEmpty()&&moreIndex&&rows.isNotEmpty()){
                        busy=false;indexing=true;scanned=checked;refreshRows(false)
                        handler.postDelayed(indexPoll,SearchTiming.poll(true,scanned,searchConstrained()));return@runOnUiThread
                    }
                    val replacing=pendingSearchResults;pendingSearchResults=false
                    val changed=replacing||!partial||rows!=result||total!=count||indexing!=moreIndex
                    cloudPage=cache;nativeOffset=offset;rows.clear();rows.addAll(result);total=if(t==null&&!moreIndex&&offset>=count)rows.size else count;truncated=limit;busy=false;indexing=moreIndex;scanned=checked
                    if(changed){refreshRows();if(replacing)list.setSelection(0) else if(partial&&anchor!=null){val at=rows.indexOfFirst{it.id==anchor};if(at>=0){if(list is ListView)(list as ListView).setSelectionFromTop(at,top) else list.setSelection(at)}}}
                    if(!partial&&q.isBlank()){
                        val previous=presentedPlace;presentedPlace=place
                        if(previous!=null&&previous.key!=place.key)motion.folder(if(rows.isEmpty())empty else list,MotionPolicy.direction(previous.path,place.path))
                    }
                    if(indexing){if(rows.isEmpty())empty.text="Scanning storage…\n$scanned entries checked";handler.postDelayed(indexPoll,SearchTiming.poll(rows.isEmpty(),scanned,searchConstrained()))}
                    else if(rows.isEmpty()&&nativeOffset<total)loadMore()
                }
            }catch(e:Exception){
                if(serial.get()!=gen)return@submit
                runOnUiThread{if(serial.get()==gen&&!isFinishing&&!isDestroyed){busy=false;indexing=false;pendingSearchResults=false;rows.clear();total=0;error=e.message?:"Unable to open location";refreshRows()}}
            }
        }
    }
    private fun recentEntries(snapshot:RecentListing.Snapshot,count:Int,volumes:List<String>):List<Entry> =
        snapshot.prefix(count).mapNotNull{r->
            val scope=volumes.firstOrNull{r.path.startsWith("$it/")}?:return@mapNotNull null
            Entry(r.name,r.path,scope,PickerContract.recentMime(r.name,types),false,r.size,r.modified,r.added)
        }
    private fun loadRecent(gen:Long,vols:List<String>,showHidden:Boolean,cancellation:CancellationSignal,place:MotionPlace,retaining:Boolean=false){
        recentVolumes=vols
        val requestedTypes=types.toList();val requestedSort=sort;val requestedDescending=descending;val preparedCount=maxOf(RecentListing.PAGE_SIZE,rows.size)
        job=reader.submit{
            try{
                RecentPipeline.load(this,vols,showHidden,cancellation,mimeTypes=requestedTypes,accept={PickerContract.matches(PickerContract.recentMime(it.name,requestedTypes),requestedTypes)}){rawSnapshot,complete->
                    val snapshot=rawSnapshot.sorted(requestedSort,requestedDescending)
                    val prepared=recentEntries(snapshot,preparedCount,vols)
                    runOnUiThread{
                        if(serial.get()!=gen||isDestroyed||isFinishing||!recent||lastQuery.isNotBlank()||tree!=null)return@runOnUiThread
                        if(retaining&&!complete)return@runOnUiThread
                        val pos=list.firstVisiblePosition;val anchor=rows.getOrNull(pos)?.id;val top=list.getChildAt(0)?.top?:0
                        val count=maxOf(RecentListing.PAGE_SIZE,rows.size,anchor?.let{snapshot.indexOf(it)+1}?:0)
                        recentSnapshot=snapshot;recentRefreshing=!complete
                        rows.clear();rows.addAll(if(count<=preparedCount)prepared.take(count) else prepared+recentEntries(snapshot,count,vols).drop(prepared.size));nativeOffset=rows.size;total=snapshot.total
                        truncated=snapshot.page(0).truncated;busy=rows.isEmpty()&&!complete;pendingSearchResults=false
                        refreshRows()
                        val at=anchor?.let{snapshot.indexOf(it)}?:-1
                        if(at>=0){if(list is ListView)(list as ListView).setSelectionFromTop(at,top) else list.setSelection(at)}else if(pos<=0)list.setSelection(0)
                        val previous=presentedPlace;presentedPlace=place
                        if(previous!=null&&previous.key!=place.key)motion.folder(if(rows.isEmpty())empty else list,MotionPolicy.direction(previous.path,place.path))
                    }
                }
            }catch(e:Exception){runOnUiThread{
                if(serial.get()==gen&&!isDestroyed&&!isFinishing){busy=false;recentRefreshing=false;pendingSearchResults=false;if(rows.isEmpty())error=e.message?:"Unable to open recent files";refreshRows()}
            }}
        }
    }
    private fun loadMore(){
        if(busy||paging||indexing||pendingSearchResults||finishingSelection||rows.size>=total)return
        recentSnapshot?.let{snapshot->
            val page=snapshot.page(nativeOffset)
            val batch=page.rows.mapNotNull{r->val scope=recentVolumes.firstOrNull{r.path.startsWith("$it/")}?:return@mapNotNull null;Entry(r.name,r.path,scope,PickerContract.recentMime(r.name,types),false,r.size,r.modified,r.added)}
            rows.addAll(batch);nativeOffset=page.nextOffset;total=page.total;refreshRows();return
        }
        if(tree!=null){
            val end=(rows.size+256).coerceAtMost(cloudPage.size)
            if(end>rows.size){rows.addAll(cloudPage.subList(rows.size,end));refreshRows()}
            return
        }
        if(nativeOffset>=total){total=rows.size;refreshRows();return}
        paging=true;loading.visibility=View.VISIBLE
        val gen=serial.get();val vols=if(recent||(lastQuery.isNotBlank()&&searchAll))volumes().map{it.path}else listOf(root);val offset=nativeOffset
        job=reader.submit{
            try{val data=nativePage(gen,offset);val batch=jsonEntries(data,vols);val consumed=data.getJSONArray("items").length();val next=data.optInt("next_offset",offset+consumed)
                runOnUiThread{
                    if(serial.get()!=gen||isFinishing||isDestroyed)return@runOnUiThread
                    rows.addAll(batch);nativeOffset=next;paging=false
                    if(nativeOffset>=total||consumed==0)total=rows.size
                    refreshRows()
                    if(batch.isEmpty()&&nativeOffset<total)loadMore()
                }
            }catch(e:Exception){runOnUiThread{if(serial.get()==gen&&!isDestroyed){paging=false;error=e.message?:"Cannot load more";total=rows.size;refreshRows();toast("Refresh to reload files")}}}
        }
    }
    private fun queryTree(t:Tree,id:String,cancel:CancellationSignal,q:String,order:String,desc:Boolean,showHidden:Boolean):Pair<List<Entry>,Boolean>{
        val uri=DocumentsContract.buildChildDocumentsUriUsingTree(t.uri,id)
        val projection=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED,DocumentsContract.Document.COLUMN_FLAGS)
        val result=ArrayList<Entry>();val lower=q.lowercase(Locale.ROOT);var limit=false
        val cursor=contentResolver.query(uri,projection,null,null,null,cancel)?:throw java.io.IOException("Provider is unavailable")
        cursor.use{
            var visited=0
            while(it.moveToNext()){
                if(visited++>=50_000){limit=true;break}
                cancel.throwIfCanceled()
                val documentId=it.getString(0)?:continue;val name=it.getString(1)?:continue;val mime=it.getString(2)?:"application/octet-stream"
                val dir=mime==DocumentsContract.Document.MIME_TYPE_DIR
                if(!showHidden&&name.startsWith("."))continue
                if(!name.lowercase(Locale.ROOT).contains(lower))continue
                if(!dir&&(it.getInt(5) and DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT)!=0)continue
                if(!dir&&!PickerContract.matches(mime,types))continue
                val doc=DocumentsContract.buildDocumentUriUsingTree(t.uri,documentId)
                result.add(Entry(name,doc.toString(),t.uri.toString(),mime,dir,if(it.isNull(3))0 else it.getLong(3),it.getLong(4)/1000,it.getLong(4)/1000,true))
            }
        }
        result.sortWith(Comparator{a,b->
            if(a.dir!=b.dir)return@Comparator if(a.dir)-1 else 1
            val n=when(order){"size"->a.size.compareTo(b.size);"date","recent"->a.modified.compareTo(b.modified);else->a.name.compareTo(b.name,true)}
            (if(desc)-n else n).takeIf{it!=0}?:a.name.compareTo(b.name,true).takeIf{it!=0}?:a.id.compareTo(b.id)
        })
        return result to limit
    }
    private fun activate(e:Entry){
        if(finishingSelection||pendingSearchResults)return
        if(e.dir){
            if(e.remote){treeStack.add(DocumentsContract.getDocumentId(Uri.parse(e.id)) to e.name);clearSearch();reload()}
            else navigate(e.id)
        }else if(!foldersOnly){
            if(chosen.containsKey(e.id))chosen.remove(e.id)
            else if(!multi){chosen.clear();chosen[e.id]=e}
            else if(chosen.size<PickerContract.MAX_SELECTION)chosen[e.id]=e else toast("Select at most ${PickerContract.MAX_SELECTION} files")
            search.clearFocus();(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(search.windowToken,0)
            refreshRows()
        }
    }
    private fun navigate(path:String){
        val volume=scope(path)?:return showError("This folder is outside device storage")
        tree=null;treeStack.clear();recent=false;category="";recursive=false;root=volume;current=path;clearSearch();reload()
    }
    private fun showRecent(){
        if(foldersOnly)return
        tree=null;treeStack.clear();recent=true;category="";recursive=true;sort="recent";descending=true;clearSearch();reload()
    }
    private fun up(){
        if(tree!=null){if(treeStack.size>1){treeStack.removeAt(treeStack.lastIndex);clearSearch();reload()}else locations();return}
        if(recent||category.isNotEmpty()){navigate(root);return}
        if(current!=root)navigate(File(current).parent?:root)else locations()
    }
    private fun hasParentBack()=tree!=null&&treeStack.size>1||tree==null&&!recent&&(current!=root||category.isNotEmpty()||recursive)
    private fun consumesBack()=finishingSelection||lastQuery.isNotEmpty()||hasParentBack()||chosen.isNotEmpty()
    @Deprecated("Deprecated in Java")
    override fun onBackPressed(){
        if(finishingSelection)return
        if(lastQuery.isNotEmpty()){clearSearch();reload();return}
        if(hasParentBack()){up();return}
        if(chosen.isNotEmpty()){AlertDialog.Builder(this).setTitle("Discard selection?").setPositiveButton("Discard"){_,_->finish()}.setNegativeButton("Keep selecting",null).show()}
        else finish()
    }
    private fun locations(){
        if(finishingSelection)return
        val labels=ArrayList<String>();val actions=ArrayList<()->Unit>()
        fun add(label:String,click:()->Unit){labels.add(label);actions.add(click)}
        if(!foldersOnly)add("Recent files"){showRecent()}
        for(volume in volumes())add(volume.label){if(hasStorage())navigate(volume.path)else storagePermission()}
        val primary=volumes().firstOrNull()?.path
        if(primary!=null)for((label,folder) in listOf("Downloads" to "Download","Pictures" to "Pictures","Documents" to "Documents","Music" to "Music","DCIM" to "DCIM")){
            add(label){if(hasStorage())navigate("$primary/$folder")else storagePermission()}
        }
        for(saved in prefs.getStringSet("bookmarks",emptySet()).orEmpty().filter{scope(it)!=null}.sorted())add("★ "+File(saved).name){if(hasStorage())navigate(saved)else storagePermission()}
        if(!foldersOnly){
            add(if(localOnly)"System files (local only)" else "Cloud & other locations"){systemFiles()}
            if(!localOnly){
                for(grant in contentResolver.persistedUriPermissions.filter{it.isReadPermission&&DocumentsContract.isTreeUri(it.uri)}){
                    val uri=grant.uri;val id=runCatching{DocumentsContract.getTreeDocumentId(uri)}.getOrNull()?:continue
                    val label=pickerPrefs.getString("tree_label_"+uri.toString(),id.substringAfterLast(':'))?:id
                    add("Connected · $label"){openTree(uri,label)}
                }
                add("Connect a provider folder…"){connectTree()}
                add("Manage connected folders"){manageTrees()}
            }
            add("Recently selected"){pickedRecently()}
        }
        add("Grant device storage access"){storagePermission()}
        AlertDialog.Builder(this).setTitle("Locations").setItems(labels.toTypedArray()){_,i->actions[i]()}.setNegativeButton("Close",null).show()
    }
    private fun options(){
        val labels=ArrayList<String>();val actions=ArrayList<()->Unit>()
        fun add(s:String,a:()->Unit){labels.add(s);actions.add(a)}
        add("Sort files"){sortDialog()};add("Refresh"){RecentDates.invalidate();runCatching{native(request("index_invalidate"))};reload()}
        add(if(grid)"Switch to list" else "Switch to grid"){grid=!grid;pickerPrefs.edit().putBoolean("grid",grid).apply();layoutButton.text=if(grid)"☷" else "▦";buildList()}
        if(tree==null)add(if(searchAll)"Search this folder" else "Search all storage"){searchAll=!searchAll;reload()}
        if(!foldersOnly){add(if(localOnly)"System files" else "Cloud & other locations"){systemFiles()};add("Clear recent selection history"){pickerPrefs.edit().remove("history").remove("last_folder").apply();toast("History cleared")};add("Recent files"){showRecent()};for(c in listOf("images","video","audio","documents","archives"))add(c.replaceFirstChar{it.uppercase()}){tree=null;recent=false;category=c;recursive=true;current=root;clearSearch();reload()}}
        add(if(hidden)"Hide hidden files" else "Show hidden files"){hidden=!hidden;pickerPrefs.edit().putBoolean("hidden",hidden).apply();reload()}
        if(tree==null&&current.isNotBlank())add("Bookmark this folder"){val b=prefs.getStringSet("bookmarks",emptySet()).orEmpty().toMutableSet();b.add(current);prefs.edit().putStringSet("bookmarks",b).apply();toast("Folder saved")}
        if(multi)add("Select all loaded files"){for(row in rows)if(!row.dir&&chosen.size<PickerContract.MAX_SELECTION)chosen[row.id]=row;refreshRows();if(rows.count{!it.dir}>PickerContract.MAX_SELECTION)toast("Selection limited to ${PickerContract.MAX_SELECTION}")}
        if(!foldersOnly)add("Clear selection"){chosen.clear();refreshRows()}
        if(!foldersOnly)add(if(pickerPrefs.getBoolean("start_recent",true))"Start in last folder" else "Start in Recent files"){pickerPrefs.edit().putBoolean("start_recent",!pickerPrefs.getBoolean("start_recent",true)).apply();toast("Startup location saved")}
        add("Appearance"){RiftTheme.dialog(this){recreate()}}
        AlertDialog.Builder(this).setTitle("Picker options").setItems(labels.toTypedArray()){_,i->actions[i]()}.show()
    }
    private fun sortDialog(){
        val choices=arrayOf("Name A–Z","Name Z–A","Newest modified","Oldest modified","Largest size","Smallest size","Recently added")
        val selected=when(sort){"name"->if(descending)1 else 0;"date"->if(descending)2 else 3;"size"->if(descending)4 else 5;else->6}
        AlertDialog.Builder(this).setTitle("Sort by").setSingleChoiceItems(choices,selected){d,i->
            d.dismiss()
            sort=when(i){0,1->"name";2,3->"date";4,5->"size";else->"recent"}
            descending=i in listOf(1,2,4,6);pickerPrefs.edit().putString("sort",sort).putBoolean("descending",descending).apply();reload()
        }.setNegativeButton("Cancel",null).show()
    }
    private fun entryOptions(e:Entry){
        if(e.dir){AlertDialog.Builder(this).setTitle(e.name).setItems(arrayOf("Open folder","Bookmark folder")){_,i->if(i==0)activate(e)else if(!e.remote){val saved=prefs.getStringSet("bookmarks",emptySet()).orEmpty().toMutableSet();saved.add(e.id);prefs.edit().putStringSet("bookmarks",saved).apply();toast("Folder saved")}else toast("Use connected folders")}.show();return}
        AlertDialog.Builder(this).setTitle(e.name).setItems(arrayOf(if(chosen.containsKey(e.id))"Deselect" else "Select","Preview with another app","Details")){_,i->when(i){
            0->activate(e);1->preview(e);2->AlertDialog.Builder(this).setTitle(e.name).setMessage("${size(e.size)}\n${e.mime}\n"+if(e.remote)"Connected provider" else e.id).setPositiveButton("Close",null).show()
        }}.show()
    }
    private fun preview(e:Entry){
        if(finishingSelection)return
        val token=serial.get()
        reader.submit{
            try{val uri=prepare(listOf(e)).first();runOnUiThread{if(serial.get()==token&&!isFinishing&&!isDestroyed){
                val intent=Intent(Intent.ACTION_VIEW).setDataAndType(uri,e.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply{clipData=android.content.ClipData.newRawUri(e.name,uri)}
                runCatching{startActivity(Intent.createChooser(intent,"Preview file"))}.onFailure{showError("No compatible preview app")}
            }}}catch(ex:Exception){runOnUiThread{if(!isFinishing&&!isDestroyed)showError(ex.message?:"Preview unavailable")}}
        }
    }
    private fun reviewSelection(){
        if(chosen.isEmpty()){toast("Tap files to select them");return}
        val entries=chosen.values.toList()
        AlertDialog.Builder(this).setTitle("${entries.size} selected").setItems(entries.map{it.name+" · "+size(it.size)+" · remove"}.toTypedArray()){_,i->chosen.remove(entries[i].id);refreshRows();reviewSelection()}
            .setPositiveButton("Done",null).setNeutralButton("Clear"){_,_->chosen.clear();refreshRows()}.show()
    }
    private fun prepare(entries:List<Entry>):List<Uri>{
        val local=entries.filter{!it.remote}
        val verified=local.map{e->
            if(scope(e.id)!=e.root)throw SecurityException("Selection is outside accessible storage")
            val data=native(filters(request("picker_validate","root" to e.root,"path" to e.id)))
            val mime=PickerContract.localMime(data.getString("name"),data.optString("mime"))
            if(!PickerContract.matches(mime,types))throw SecurityException("File type no longer matches")
            File(data.getString("path")) to mime
        }
        val minted=if(verified.isEmpty())emptyList()else HandoffProvider.urisFor(this,verified.map{it.first},verified.map{it.second})
        var index=0
        return entries.map{e->
            if(!e.remote)minted[index++]
            else{
                if(localOnly)throw SecurityException("This request is local-only")
                val uri=Uri.parse(e.id);val treeUri=Uri.parse(e.root)
                if(contentResolver.persistedUriPermissions.none{it.uri==treeUri&&it.isReadPermission}||!DocumentsContract.isDocumentUri(this,uri)||uri.authority!=treeUri.authority||DocumentsContract.getTreeDocumentId(uri)!=DocumentsContract.getTreeDocumentId(treeUri))throw SecurityException("Provider folder access has expired")
                val type=contentResolver.getType(uri)?:throw java.io.IOException("Provider file is unavailable")
                if(!PickerContract.matches(type,types))throw SecurityException("File type no longer matches")
                uri
            }
        }
    }
    private fun confirmSelection(){
        if(finishingSelection||!choose.isEnabled)return
        if(foldersOnly){
            val p=current;val vol=root;finishingSelection=true;refreshFooter()
            reader.submit{try{val data=native(filters(request("picker_validate","root" to vol,"path" to p)))
                runOnUiThread{if(!isDestroyed&&!isFinishing){setResult(RESULT_OK,Intent().putExtra(PickerContract.EXTRA_FOLDER,data.getString("path")));finish()}}
            }catch(e:Exception){runOnUiThread{finishingSelection=false;refreshFooter();showError(e.message?:"Folder is unavailable")}}};return
        }
        val entries=chosen.values.toList()
        if(entries.isEmpty()||(!multi&&entries.size!=1))return
        finishingSelection=true;refreshFooter()
        reader.submit{
            try{
                val uris=prepare(entries)
                val history=runCatching{JSONArray(pickerPrefs.getString("history","[]"))}.getOrDefault(JSONArray())
                val all=LinkedHashSet<String>();entries.filterNot{it.remote}.forEach{all.add(it.id)}
                for(i in 0 until history.length())all.add(history.optString(i))
                pickerPrefs.edit().putString("history",JSONArray(all.take(60)).toString()).putString("last_folder",current).apply()
                runOnUiThread{if(!isDestroyed&&!isFinishing){setResult(RESULT_OK,PickerContract.result(uris,entries.map{it.mime}));finish()}}
            }catch(e:Exception){runOnUiThread{if(!isDestroyed&&!isFinishing){finishingSelection=false;refreshFooter();showError(e.message?:"Selection unavailable")}}}
        }
    }
    private fun pickedRecently(){
        if(!hasStorage()){storagePermission();return}
        motion.reset(list);motion.reset(empty);cancelWork();val gen=serial.get();busy=true;paging=false;rows.clear();total=0;error="";tree=null;recent=false;category="";recursive=false;refreshRows()
        job=reader.submit{
            val result=ArrayList<Entry>()
            val a=runCatching{JSONArray(pickerPrefs.getString("history","[]"))}.getOrDefault(JSONArray())
            for(i in 0 until a.length()){
                if(serial.get()!=gen)return@submit
                val p=a.optString(i);val vol=scope(p)?:continue
                runCatching{val d=native(filters(request("picker_validate","root" to vol,"path" to p)));result.add(decodeEntry(d,vol))}
            }
            runOnUiThread{if(serial.get()==gen&&!isFinishing&&!isDestroyed){rows.addAll(result);total=result.size;busy=false;title.text="Recently selected";refreshRows();presentedPlace=MotionPlace("history","history");motion.folder(if(rows.isEmpty())empty else list,1)}}
        }
    }
    private fun newFolder(){
        if(!foldersOnly||!hasStorage()||busy)return
        val field=EditText(this).apply{hint="Folder name";setSingleLine(true)}
        AlertDialog.Builder(this).setTitle("Create folder").setView(field).setPositiveButton("Create"){_,_->
            val name=field.text.toString();val parent=current
            reader.submit{try{native(request("mkdir","path" to parent,"name" to name));runOnUiThread{if(!isFinishing&&!isDestroyed)navigate("$parent/$name")}}catch(e:Exception){runOnUiThread{showError(e.message?:"Cannot create folder")}}}
        }.setNegativeButton("Cancel",null).show()
    }
    private fun storagePermission(){
        if(Build.VERSION.SDK_INT>=30)runCatching{startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:$packageName")))}.onFailure{startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))}
        else requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE,Manifest.permission.WRITE_EXTERNAL_STORAGE),75)
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){super.onRequestPermissionsResult(requestCode,permissions,grantResults);if(requestCode==75){previousGranted=hasStorage();RiftDocumentsProvider.permissionChanged(this,previousGranted);reload()}}
    private fun systemFiles(){
        if(foldersOnly||finishingSelection)return
        if(chosen.isNotEmpty())AlertDialog.Builder(this).setTitle("Choose from another provider?").setMessage("The provider selection will replace the current selection.").setPositiveButton("Continue"){_,_->launchSystem()}.setNegativeButton("Cancel",null).show()
        else launchSystem()
    }
    private fun launchSystem(){
        pendingCloud=true
        runCatching{startActivityForResult(PickerContract.systemOpen(types,multi,localOnly),81)}.onFailure{pendingCloud=false;showError("Android system file picker is unavailable")}
    }
    private fun connectTree(){
        if(localOnly||foldersOnly)return
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        runCatching{startActivityForResult(intent,82)}.onFailure{showError("This device does not support connecting provider folders")}
    }
    private fun openTree(uri:Uri,label:String){
        if(localOnly||!DocumentsContract.isTreeUri(uri))return
        val id=DocumentsContract.getTreeDocumentId(uri);tree=Tree(uri,id,label);treeStack.clear();treeStack.add(id to label);recent=false;category="";recursive=false;clearSearch();reload()
    }
    private fun manageTrees(){
        val grants=contentResolver.persistedUriPermissions.filter{it.isReadPermission&&DocumentsContract.isTreeUri(it.uri)}
        if(grants.isEmpty()){toast("No connected folders");return}
        AlertDialog.Builder(this).setTitle("Disconnect folder").setItems(grants.map{pickerPrefs.getString("tree_label_"+it.uri,it.uri.authority)?:it.uri.toString()}.toTypedArray()){_,i->
            val g=grants[i]
            val released=runCatching{contentResolver.releasePersistableUriPermission(g.uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)}
            if(released.isFailure){showError("Could not disconnect this folder. Try revoking its access in Android settings.");return@setItems}
            pickerPrefs.edit().remove("tree_label_"+g.uri).apply()
            chosen.entries.removeAll{it.value.remote&&it.value.root==g.uri.toString()}
            if(tree?.uri==g.uri)navigate(root)else refreshRows()
        }.setNegativeButton("Cancel",null).show()
    }
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==81){
            pendingCloud=false
            if(resultCode!=RESULT_OK)return
            finishingSelection=true;refreshFooter()
            reader.submit{
                try{
                    val uris=PickerContract.uris(data)
                    if(uris.isEmpty()||(!multi&&uris.size!=1))throw java.io.IOException("Invalid file selection")
                    val mimes=uris.map{uri->
                        val type=contentResolver.getType(uri)?:"application/octet-stream"
                        if(!PickerContract.matches(type,types))throw SecurityException("Provider returned an unsupported file type")
                        type
                    }
                    // Forward only transient read access granted by Android.
                    runOnUiThread{if(!isDestroyed&&!isFinishing){setResult(RESULT_OK,PickerContract.result(uris,mimes));finish()}}
                }catch(e:Exception){runOnUiThread{if(!isDestroyed&&!isFinishing){finishingSelection=false;refreshFooter();showError(e.message?:"Unable to select provider file")}}}
            }
        }else if(requestCode==82&&resultCode==RESULT_OK&&!localOnly){
            val uri=data?.data?:return
            try{
                if(!DocumentsContract.isTreeUri(uri))throw SecurityException("Invalid provider folder")
                contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val label=DocumentsContract.getTreeDocumentId(uri).substringAfterLast(':').ifBlank{uri.authority?:"Provider"}
                pickerPrefs.edit().putString("tree_label_"+uri,label).apply();openTree(uri,label)
            }catch(e:Exception){showError("This provider does not grant folder access. Use Cloud & other locations to select individual files.")}
        }
    }
    private fun toast(s:String)=Toast.makeText(this,s,Toast.LENGTH_SHORT).show()
    private fun showError(s:String){if(!isFinishing&&!isDestroyed)AlertDialog.Builder(this).setTitle("Rift picker").setMessage(s).setPositiveButton("Close",null).show()}
    private fun size(n:Long):String=when{n<1024->"$n B";n<1024*1024->String.format(Locale.ROOT,"%.1f KB",n/1024.0);n<1024L*1024*1024->String.format(Locale.ROOT,"%.1f MB",n/1048576.0);else->String.format(Locale.ROOT,"%.1f GB",n/1073741824.0)}
    private inner class Cell(private val isGrid:Boolean):LinearLayout(this@PickerActivity){
        private val image=ImageView(this@PickerActivity).apply{scaleType=ImageView.ScaleType.CENTER_CROP;clipToOutline=true}
        private val mark=text("",15f,palette.accent,true).apply{gravity=Gravity.CENTER}
        private val glyph=text("",23f,palette.accent,true).apply{gravity=Gravity.CENTER}
        private val label=text("",14f,palette.ink,true).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}
        private val detail=text("",12f,palette.muted).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}
        private val badge=FrameLayout(this@PickerActivity).apply{addView(glyph,FrameLayout.LayoutParams(-1,-1));addView(image,FrameLayout.LayoutParams(-1,-1));addView(mark,FrameLayout.LayoutParams(dp(22),dp(22),Gravity.END or Gravity.TOP))}
        init{
            orientation=if(isGrid)VERTICAL else HORIZONTAL;gravity=if(isGrid)Gravity.CENTER else Gravity.CENTER_VERTICAL
            setPadding(dp(10),dp(8),dp(10),dp(8));minimumHeight=dp(if(isGrid)148 else 68)
            addView(badge,LayoutParams(dp(if(isGrid)80 else 48),dp(if(isGrid)72 else 48)).apply{if(isGrid)bottomMargin=dp(6)else marginEnd=dp(12)})
            val labels=col().apply{addView(label);addView(detail.apply{setPadding(0,dp(4),0,0)})}
            if(isGrid){label.gravity=Gravity.CENTER;detail.gravity=Gravity.CENTER;addView(labels,LayoutParams(-1,-2))}else addView(labels,LayoutParams(0,-2,1f))
        }
        fun bind(e:Entry){
            val picked=chosen.containsKey(e.id);isSelected=picked
            background=shape(if(picked)palette.accentSoft else if(isGrid)palette.surface else palette.bg,12)
            label.text=if(pendingSearchResults)e.name else highlightFilename(e.name,lastQuery,palette.accent)
            detail.text=if(e.dir)"Folder" else size(e.size)+(if((recent||recursive||category.isNotEmpty())&&!e.remote)" · "+File(e.id).parentFile?.name.orEmpty()else "")
            glyph.text=if(e.dir)"▰" else when(e.mime.substringBefore('/')){"image"->"▧";"video"->"▶";"audio"->"♫";else->e.name.substringAfterLast('.',"FILE").uppercase(Locale.ROOT).take(4)}
            glyph.textSize=if(e.dir)26f else 13f;glyph.background=shape(palette.accentSoft,10);glyph.setTextColor(palette.accent)
            mark.text=if(picked)"✓" else "";mark.background=if(picked)shape(palette.surface,20)else null
            if(!e.remote&&!e.dir&&e.mime.startsWith("image/"))thumbnails.bind(image,e.id,e.modified,e.size)else thumbnails.clear(image)
            contentDescription=e.name+if(picked)", selected" else if(e.dir)", folder" else ""
        }
    }
    private inner class Adapter:BaseAdapter(){
        override fun getCount()=rows.size+if(rows.size<total&&!pendingSearchResults)1 else 0
        override fun getItem(position:Int)=rows.getOrNull(position)
        override fun getItemId(position:Int)=position.toLong()
        override fun getViewTypeCount()=2
        override fun getItemViewType(position:Int)=if(position<rows.size)0 else 1
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View{
            if(position>=rows.size)return (convertView as? TextView?:text("",12f,palette.accent,true).apply{gravity=Gravity.CENTER;minHeight=dp(52)}).apply{text=if(paging)"Loading…" else "Load more · ${rows.size}/$total"}
            return (convertView as? Cell?:Cell(grid)).apply{bind(rows[position])}
        }
    }
}
