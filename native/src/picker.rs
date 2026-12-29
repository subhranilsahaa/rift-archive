//! Session-bound immutable file-picker snapshots. Never decode file bytes while
//! listing; only serialize the visible page. All Android provider access is
//! handled by the unprivileged UI through Storage Access Framework grants.
use super::*;
use serde::Serialize;
use std::{
    borrow::Cow,
    collections::HashMap,
    sync::{Arc, Mutex, OnceLock, atomic::{AtomicBool, Ordering}},
    time::{Duration, Instant},
};

const PICK_PAGE:usize=256;
const MAX_SESSIONS:usize=4;
const TTL:Duration=Duration::from_secs(600);
struct Session {
    generation:u64,
    cancelled:Arc<AtomicBool>,
    last:Instant,
    snapshot:Option<Arc<Snapshot>>,
}
enum SnapshotRows { Files(Vec<FileRow>), Indexed(Vec<search_index::SharedRow>) }
impl SnapshotRows {
    fn len(&self)->usize{match self{Self::Files(rows)=>rows.len(),Self::Indexed(rows)=>rows.len()}}
}
struct Snapshot {rows:SnapshotRows, truncated:bool, indexing:bool, scanned:usize, options:Value}
static SESSIONS:OnceLock<Mutex<HashMap<String,Session>>>=OnceLock::new();
fn store()->&'static Mutex<HashMap<String,Session>>{SESSIONS.get_or_init(||Mutex::new(HashMap::new()))}
fn session_id(v:&Value)->Result<&str>{
    let id=string(v,"session")?;
    if id.is_empty()||id.len()>80||!id.bytes().all(|b|b.is_ascii_alphanumeric()||b==b'-'){return Err(invalid("Invalid picker session"));}
    Ok(id)
}
fn generation(v:&Value)->Result<u64>{v["generation"].as_u64().ok_or_else(||invalid("Missing picker generation"))}
fn ext(name:&str)->&str{name.rsplit_once('.').map(|(_,e)|e).unwrap_or("")}
pub(super) fn mime(name:&str)->&'static str{
    match ext(name).to_ascii_lowercase().as_str(){
        "jpg"|"jpeg"|"jpe"=>"image/jpeg","png"=>"image/png","gif"=>"image/gif","webp"=>"image/webp","bmp"=>"image/bmp",
        "avif"=>"image/avif","heic"=>"image/heic","heif"=>"image/heif","svg"|"svgz"=>"image/svg+xml","tif"|"tiff"=>"image/tiff",
        "ico"=>"image/x-icon","dng"=>"image/x-adobe-dng","jxl"=>"image/jxl",
        "mp4"|"m4v"=>"video/mp4","mkv"=>"video/x-matroska","webm"=>"video/webm","mov"|"qt"=>"video/quicktime",
        "avi"=>"video/x-msvideo","3gp"=>"video/3gpp","3g2"=>"video/3gpp2","mpeg"|"mpg"=>"video/mpeg","ts"=>"video/mp2t",
        "mp3"=>"audio/mpeg","m4a"=>"audio/mp4","aac"=>"audio/aac","wav"=>"audio/wav","flac"=>"audio/flac","ogg"|"oga"=>"audio/ogg",
        "opus"=>"audio/opus","amr"=>"audio/amr","mid"|"midi"=>"audio/midi","wma"=>"audio/x-ms-wma",
        "pdf"=>"application/pdf","txt"|"log"|"ini"|"conf"=>"text/plain","md"=>"text/markdown","csv"=>"text/csv","tsv"=>"text/tab-separated-values",
        "html"|"htm"=>"text/html","css"=>"text/css","xml"=>"text/xml","json"=>"application/json","yaml"|"yml"=>"application/yaml",
        "js"=>"text/javascript","rs"|"kt"|"java"|"py"|"c"|"cpp"|"h"|"sh"=>"text/plain",
        "doc"=>"application/msword","docx"=>"application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls"=>"application/vnd.ms-excel","xlsx"=>"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt"=>"application/vnd.ms-powerpoint","pptx"=>"application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "odt"=>"application/vnd.oasis.opendocument.text","ods"=>"application/vnd.oasis.opendocument.spreadsheet",
        "odp"=>"application/vnd.oasis.opendocument.presentation","rtf"=>"application/rtf","epub"=>"application/epub+zip",
        "zip"=>"application/zip","7z"=>"application/x-7z-compressed","rar"=>"application/vnd.rar","tar"=>"application/x-tar",
        "gz"|"tgz"=>"application/gzip","bz2"|"tbz2"=>"application/x-bzip2","xz"|"txz"=>"application/x-xz",
        "apk"=>"application/vnd.android.package-archive","apks"=>"application/zip","jar"=>"application/java-archive","iso"=>"application/x-iso9660-image",
        "ttf"=>"font/ttf","otf"=>"font/otf","woff"=>"font/woff","woff2"=>"font/woff2",
        "vcf"=>"text/vcard","ics"=>"text/calendar","gpx"=>"application/gpx+xml","kml"=>"application/vnd.google-earth.kml+xml",
        _=>"application/octet-stream",
    }
}
fn canonical_mime(t:&str)->&str{
    match t{
        "application/x-zip-compressed"=>"application/zip","application/x-rar-compressed"|"application/x-rar"=>"application/vnd.rar",
        "application/x-gzip"=>"application/gzip","audio/x-wav"=>"audio/wav","audio/x-flac"=>"audio/flac",
        "application/xml"=>"text/xml","image/jpg"=>"image/jpeg","application/x-javascript"=>"text/javascript",
        _=>t,
    }
}
fn matches_mime(t:&str,filter:&str)->bool{
    let t=canonical_mime(t);let filter=canonical_mime(filter);
    filter=="*/*"||filter==t||filter.strip_suffix("/*").is_some_and(|prefix|t.split_once('/').is_some_and(|(major,_)|major==prefix))
}
fn permitted_mime<'a>(name:&str,v:&'a Value)->&'a str{
    // Android supplies extension hints for exact MIME types beyond the common
    // static table. No user-supplied glob can escape the MIME filter.
    let common=mime(name);
    if common!="application/octet-stream"{common}
    else{v["extensions"].get(ext(name).to_ascii_lowercase()).and_then(Value::as_str).unwrap_or(common)}
}
fn matching_path(name:&str,path:&Path,directory:bool,v:&Value)->bool{
    if directory{return !v["recursive"].as_bool().unwrap_or(false)||v["folders_only"].as_bool().unwrap_or(false)||v["include_dirs"].as_bool().unwrap_or(false);}
    if v["folders_only"].as_bool().unwrap_or(false){return false;}
    let all=v["mime_types"].as_array().map(|a|a.iter().any(|v|v=="*/*")).unwrap_or(true);
    if all&&matches!(optional(v,"category"),""|"recent"){return true;}
    let t=permitted_mime(name,v);
    if let Some(filters)=v["mime_types"].as_array(){
        if !all&&(filters.is_empty()||!filters.iter().any(|f|f.as_str().is_some_and(|f|matches_mime(t,f)))){return false;}
    }
    match optional(v,"category"){
        "images"=>t.starts_with("image/"),"video"=>t.starts_with("video/"),"audio"=>t.starts_with("audio/"),
        "documents"=>t.starts_with("text/")||matches!(t,"application/pdf"|"application/json"|"application/rtf"|"application/msword"|"application/vnd.ms-excel"|"application/vnd.ms-powerpoint"|"application/epub+zip")||t.starts_with("application/vnd.openxmlformats")||t.starts_with("application/vnd.oasis"),
        "archives"=>archive_format(path).is_ok(),
        _=>true,
    }
}
fn matching(row:&FileRow,v:&Value)->bool{matching_path(&row.name,&row.path,row.directory,v)}
fn root_path(v:&Value)->Result<PathBuf>{required_path(v,"root",false)}
fn scoped(p:&Path,root:&Path)->Result<PathBuf>{
    let checked_path=checked(p,false)?;
    if !checked_path.starts_with(root){return Err(invalid("Location is outside the selected storage volume"));}
    // A path component may have changed into a symlink since a listing.
    if checked_path!=p{return Err(invalid("Aliased picker paths are not supported"));}
    Ok(checked_path)
}
fn sorted(rows:&mut [FileRow],v:&Value){
    let order=optional(v,"sort");
    let desc=v["descending"].as_bool().unwrap_or(false);
    rows.sort_unstable_by(|a,b|b.directory.cmp(&a.directory).then_with(||{
        let primary=match order{"size"=>a.size.cmp(&b.size),"date"=>a.modified.cmp(&b.modified),"recent"=>a.added.cmp(&b.added),_=>a.sort_name.cmp(&b.sort_name)};
        let primary=if desc{primary.reverse()}else{primary};
        primary.then_with(||a.sort_name.cmp(&b.sort_name)).then_with(||a.path.cmp(&b.path))
    }));
}
fn row_json(r:&FileRow,v:&Value)->Value{
    json!({"name":r.name,"path":r.path.to_string_lossy(),"directory":r.directory,"size":r.size,"modified":r.modified,"added":r.added,"mime":if r.directory{"vnd.android.document/directory"}else{permitted_mime(&r.name,v)}})
}
// Serialize the visible page directly. Borrow names and paths from immutable
// snapshots, avoiding the repeated FileRow clones and per-row JSON maps on a
// warm search. Serde still performs the identical JSON escaping and number encoding.
#[derive(Serialize)]
struct PageRow<'a>{
    name:&'a str,path:Cow<'a,str>,directory:bool,size:u64,modified:u64,added:u64,mime:&'a str,
}
#[derive(Serialize)]
struct PageResult<'a>{
    items:Vec<PageRow<'a>>,total:usize,next_offset:usize,truncated:bool,indexing:bool,scanned:usize,
}
#[derive(Serialize)]
struct Success<T>{ok:bool,data:T}
fn success<T:Serialize>(data:T)->Result<String>{Ok(serde_json::to_string(&Success{ok:true,data})?)}
fn page_row<'a>(name:&'a str,path:&'a Path,directory:bool,size:u64,modified:u64,added:u64,options:&'a Value)->PageRow<'a>{
    PageRow{name,path:path.to_string_lossy(),directory,size,modified,added,mime:if directory{"vnd.android.document/directory"}else{permitted_mime(name,options)}}
}
fn result(s:&Snapshot,offset:usize,cancel:&AtomicBool)->Result<String>{
    let offset=offset.min(s.rows.len());
    let mut items=Vec::with_capacity(PICK_PAGE.min(s.rows.len().saturating_sub(offset)));
    let next=match &s.rows{
        SnapshotRows::Files(rows)=>{
            for r in rows.iter().skip(offset).take(PICK_PAGE){
                items.push(page_row(&r.name,&r.path,r.directory,r.size,r.modified,r.added,&s.options));
            }
            offset.saturating_add(PICK_PAGE).min(rows.len())
        }
        SnapshotRows::Indexed(rows)=>{
            // next_offset counts consumed candidates, including vanished rows.
            let mut next=offset;
            while next<rows.len()&&items.len()<PICK_PAGE{
                if cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
                let r=&rows[next];next+=1;
                if let Some((size,modified))=r.metadata(){
                    items.push(page_row(&r.name,&r.path,r.directory,size,modified,modified,&s.options));
                }
            }
            next
        }
    };
    success(PageResult{items,total:s.rows.len(),next_offset:next,truncated:s.truncated,indexing:s.indexing,scanned:s.scanned})
}
fn scan_one(v:&Value,cancel:&AtomicBool,remaining:&mut usize)->Result<Snapshot>{
    let root=root_path(v)?;
    let input=Path::new(string(v,"path")?);
    let dir=scoped(input,&root)?;
    if !dir.is_dir(){return Err(invalid("Select a folder"));}
    let recursive=v["recursive"].as_bool().unwrap_or(false);
    let hidden=v["hidden"].as_bool().unwrap_or(false);
    let query=optional(v,"query").to_lowercase();
    let mut stack=vec![(dir,0usize)];let mut rows=Vec::new();let mut truncated=false;
    'scan:while let Some((p,depth))=stack.pop(){
        if cancel.load(Ordering::Relaxed){return Err(invalid("Picker scan cancelled"));}
        if depth>100{truncated=true;continue;}
        let dir=match fs::read_dir(&p){Ok(d)=>d,Err(e) if depth==0=>return Err(e.into()),Err(_)=>continue};
        for entry in dir.flatten(){
            if cancel.load(Ordering::Relaxed){return Err(invalid("Picker scan cancelled"));}
            if *remaining==0{truncated=true;break 'scan;}*remaining-=1;
            let name=entry.file_name();
            let Some(name)=name.to_str() else{continue}; // URI handoff requires lossless UTF-8 paths.
            if !hidden&&name.starts_with('.') {continue;}
            let path=entry.path();
            let Ok(m)=fs::symlink_metadata(&path) else{continue};
            if m.file_type().is_symlink()||(!m.is_dir()&&!m.is_file()){continue;}
            if recursive&&m.is_dir() {stack.push((path.clone(),depth+1));}
            // No file-descriptor reads or thumbnail work in the scan.
            let row=FileRow::from_metadata(path,name.to_owned(),&m);
            let row=if optional(v,"sort")=="recent"{
                let mut row=row.with_added(&m);
                if let Some(indexed)=row.path.to_str().and_then(|p|v["added_dates"].get(p)).and_then(Value::as_u64){row.added=row.added.max(indexed);}
                row
            }else{row};
            if (query.is_empty()||row.sort_name.contains(&query))&&matching(&row,v){rows.push(row);}
        }
    }
    sorted(&mut rows,v);
    let mut options=v.clone();if let Some(o)=options.as_object_mut(){o.remove("added_dates");}Ok(Snapshot{rows:SnapshotRows::Files(rows),truncated,indexing:false,scanned:0,options})
}
fn scan(v:&Value,cancel:&AtomicBool)->Result<Snapshot>{
    if v["indexed"].as_bool().unwrap_or(false){
        let search_index::SearchResult{mut rows,truncated,indexing,scanned}=search_index::query(v,false,cancel)?;
        rows.retain(|row|matching_path(&row.name,&row.path,row.directory,v));
        let rows=if matches!(optional(v,"sort"),""|"name"){
            if v["descending"].as_bool().unwrap_or(false){
                rows.sort_unstable_by(|a,b|b.directory.cmp(&a.directory).then_with(||b.sort_name.cmp(&a.sort_name)).then_with(||a.path.cmp(&b.path)));
            }
            SnapshotRows::Indexed(rows)
        }else{
            let mut hydrated=Vec::new();
            for row in rows{
                if cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
                if let Some(row)=row.hydrate(){hydrated.push(row);}
            }
            sorted(&mut hydrated,v);
            SnapshotRows::Files(hydrated)
        };
        let mut options=v.clone();if let Some(o)=options.as_object_mut(){o.remove("added_dates");}
        return Ok(Snapshot{rows,truncated,indexing,scanned,options});
    }
    let mut budget=MAX_ENTRIES;
    if let Some(roots)=v["roots"].as_array(){
        if roots.is_empty()||roots.len()>8||optional(v,"sort")!="recent"{return Err(invalid("Invalid recent storage volumes"));}
        let mut combined=Vec::new();let mut truncated=false;let mut successes=0;
        for root in roots{
            if budget==0{truncated=true;break;}
            let mut request=v.clone();request["root"]=root.clone();request["path"]=root.clone();
            match scan_one(&request,cancel,&mut budget){
                Ok(s)=>{if let SnapshotRows::Files(rows)=s.rows{combined.extend(rows);truncated|=s.truncated;successes+=1;}},
                Err(e)=>{if cancel.load(Ordering::Relaxed){return Err(e);}truncated=true;}
            }
        }
        if successes==0{return Err(invalid("No accessible storage volumes"));}
        sorted(&mut combined,v);
        let mut options=v.clone();if let Some(o)=options.as_object_mut(){o.remove("added_dates");}Ok(Snapshot{rows:SnapshotRows::Files(combined),truncated,indexing:false,scanned:0,options})
    }else{scan_one(v,cancel,&mut budget)}
}
pub(super) fn dispatch(v:&Value,elevated:bool)->Result<String>{
    if elevated{return Err(invalid("Picker sessions run only in the ordinary app"));}
    match string(v,"op")?{
        "picker_begin"=>{
            let id=session_id(v)?.to_owned(); let gen=generation(v)?;
            let cancel=Arc::new(AtomicBool::new(false));
            {
                let mut sessions=store().lock().map_err(|_|invalid("Picker unavailable"))?;
                sessions.retain(|_,s|{let retain=s.last.elapsed()<TTL;if !retain{s.cancelled.store(true,Ordering::Relaxed);}retain});
                if let Some(previous)=sessions.get(&id){if previous.generation>gen{return Err(invalid("Stale picker request"));}}
                if let Some(previous)=sessions.remove(&id){previous.cancelled.store(true,Ordering::Relaxed);}
                if sessions.len()>=MAX_SESSIONS{if let Some(key)=sessions.iter().min_by_key(|(_,s)|s.last).map(|(k,_)|k.clone()){if let Some(s)=sessions.remove(&key){s.cancelled.store(true,Ordering::Relaxed);}}}
                sessions.insert(id.clone(),Session{generation:gen,cancelled:cancel.clone(),last:Instant::now(),snapshot:None});
            }
            let snapshot=Arc::new(scan(v,&cancel)?);
            let output=result(&snapshot,0,&cancel)?;
            let mut sessions=store().lock().map_err(|_|invalid("Picker unavailable"))?;
            let s=sessions.get_mut(&id).filter(|s|s.generation==gen&&!cancel.load(Ordering::Relaxed)).ok_or_else(||invalid("Stale picker request"))?;
            s.snapshot=Some(snapshot);s.last=Instant::now();
            Ok(output)
        },
        "picker_page"=>{
            let id=session_id(v)?;let gen=generation(v)?;
            let (snapshot,cancel)={
                let mut sessions=store().lock().map_err(|_|invalid("Picker unavailable"))?;
                let s=sessions.get_mut(id).filter(|s|s.generation==gen&&s.last.elapsed()<TTL&&!s.cancelled.load(Ordering::Relaxed)).ok_or_else(||invalid("Picker listing expired; refresh"))?;
                let snapshot=s.snapshot.as_ref().ok_or_else(||invalid("Picker listing not ready"))?.clone();
                s.last=Instant::now();(snapshot,s.cancelled.clone())
            };
            let output=result(&snapshot,v["offset"].as_u64().unwrap_or(0).min(150_000) as usize,&cancel)?;
            if cancel.load(Ordering::Relaxed){return Err(invalid("Stale picker request"));}
            Ok(output)
        },
        "picker_cancel"=>{
            let id=session_id(v)?;let gen=generation(v)?;
            let mut sessions=store().lock().map_err(|_|invalid("Picker unavailable"))?;
            if sessions.get(id).is_some_and(|s|s.generation<=gen){if let Some(s)=sessions.remove(id){s.cancelled.store(true,Ordering::Relaxed);}}
            success(json!({}))
        },
        "picker_validate"=>{
            let root=root_path(v)?;let p=scoped(Path::new(string(v,"path")?),&root)?;
            let m=not_link(&p)?;
            let row=FileRow::from_metadata(p.clone(),p.file_name().unwrap_or_default().to_string_lossy().into_owned(),&m);
            if row.directory!=v["folders_only"].as_bool().unwrap_or(false)||!matching(&row,v){return Err(invalid("This selection is not permitted"));}
            let mut j=row_json(&row,v);j["mime"]=json!(permitted_mime(&row.name,v));success(j)
        },
        _=>Err(invalid("Unknown picker operation"))
    }
}
