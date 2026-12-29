//! In-process shared filename index: one bounded immutable generation per
//! storage-root set, reused by the picker and browser. Cold scans are cancellable,
//! independent of rendering. Filename/type discovery is separated from metadata
//! hydration: only visible local results need a stat for name sorting, cached
//! for this generation. Metadata sorting hydrates all matches.
use super::*;
use std::sync::{Arc,Mutex,OnceLock,Condvar,atomic::{AtomicBool,Ordering}};
use std::time::{Duration,Instant};
use std::collections::{HashMap, VecDeque};
use std::hash::{BuildHasherDefault, Hasher};
const LIMIT:usize=150_000;
const TTL:Duration=Duration::from_secs(120);
const POSTING_BUDGET:usize=5_000_000;
fn gram(w:&[u8])->u32{((w[0] as u32)<<16)|((w[1] as u32)<<8)|w[2] as u32}
// Trigrams are bounded, fixed-width integer keys, not arbitrary user strings.
// An avalanche mix avoids expensive string-oriented hashing and distributes
// all 24-bit gram values efficiently across hash-table buckets.
#[derive(Default)]
struct GramHasher(u64);
impl Hasher for GramHasher {
    fn finish(&self)->u64{self.0}
    fn write(&mut self,bytes:&[u8]){
        let mut n=0u32;
        for &b in bytes.iter().take(4){n=(n<<8)|u32::from(b);}
        self.write_u32(n);
    }
    fn write_u32(&mut self,n:u32){
        let x=(n as u64).wrapping_mul(0x9e3779b97f4a7c15);
        self.0=x^(x>>32);
    }
}
type Postings=HashMap<u32,Vec<u32>,BuildHasherDefault<GramHasher>>;
struct EntryMetadata{size:u64,modified:u64}
pub(super) struct IndexedRow{
    pub path:PathBuf,pub name:String,pub sort_name:String,pub directory:bool,hidden:bool,
    metadata:OnceLock<Option<EntryMetadata>>,
}
impl IndexedRow{
    fn new(path:PathBuf,name:String,directory:bool,hidden:bool,meta:Option<&Metadata>)->Self{
        let metadata=OnceLock::new();
        if let Some(m)=meta{let _=metadata.set(Some(Self::stat(m)));}
        let sort_name=name.to_lowercase();
        Self{path,name,sort_name,directory,hidden,metadata}
    }
    fn stat(m:&Metadata)->EntryMetadata{
        EntryMetadata{size:m.len(),modified:m.modified().ok().and_then(|t|t.duration_since(UNIX_EPOCH).ok()).map(|d|d.as_secs()).unwrap_or(0)}
    }
    pub(super) fn metadata(&self)->Option<(u64,u64)>{
        // Never follow a final-component symlink or a changed entry type. Actual file operations
        // still revalidate the complete target path independently.
        let meta=self.metadata.get_or_init(||{
            let m=fs::symlink_metadata(&self.path).ok()?;
            if m.file_type().is_symlink()||!(m.is_file()||m.is_dir())||m.is_dir()!=self.directory{return None;}
            Some(Self::stat(&m))
        }).as_ref()?;
        Some((meta.size,meta.modified))
    }
    pub(super) fn hydrate(&self)->Option<FileRow>{
        let (size,modified)=self.metadata()?;
        Some(FileRow{path:self.path.clone(),name:self.name.clone(),sort_name:self.sort_name.clone(),directory:self.directory,link:false,size,modified,added:modified})
    }
}
pub(super) type SharedRow=Arc<IndexedRow>;
struct Index{rows:Vec<SharedRow>,truncated:bool,postings:Option<Postings>}
struct Progress{index:Option<Arc<Index>>,chunks:Vec<Arc<[SharedRow]>>,scanned:usize,done:bool,error:Option<String>,finished:Option<Instant>}
struct BuildSlot{roots:Vec<PathBuf>,elevated:bool,progress:Mutex<Progress>,ready:Condvar,cancel:AtomicBool}
static INDEX:OnceLock<Mutex<Option<Arc<BuildSlot>>>>=OnceLock::new();
fn state()->&'static Mutex<Option<Arc<BuildSlot>>>{INDEX.get_or_init(||Mutex::new(None))}
pub(super) fn invalidate(){
    if let Ok(mut s)=state().lock(){if let Some(old)=s.take(){old.cancel.store(true,Ordering::Relaxed);old.ready.notify_all();}}
}
fn roots(v:&Value,elevated:bool)->Result<Vec<PathBuf>>{
    let mut roots=Vec::new();
    if let Some(a)=v["index_roots"].as_array(){
        if a.is_empty()||a.len()>8{return Err(invalid("Invalid storage roots"));}
        for p in a{
            let p=p.as_str().ok_or_else(||invalid("Invalid root"))?;
            match checked(Path::new(p),elevated){Ok(p) if p.is_dir()=>roots.push(p),_=>{}}
        }
    }else{roots.push(required_path(v,"root",elevated)?);}
    roots.sort();roots.dedup();
    if roots.is_empty(){return Err(invalid("No accessible storage"));}
    Ok(roots)
}
fn publish(slot:&BuildSlot,batch:&mut Vec<SharedRow>,visited:usize)->Result<()>{
    let mut p=slot.progress.lock().map_err(|_|invalid("Search index unavailable"))?;
    if !batch.is_empty(){p.chunks.push(Arc::from(std::mem::take(batch)));}
    p.scanned=visited;
    Ok(())
}
fn build(slot:&BuildSlot)->Result<Index>{
    // Breadth-first: common user folders appear before deep application caches.
    let mut queue:VecDeque<_>=slot.roots.iter().cloned().map(|p|(p,false,0usize)).collect();
    let mut hidden_dirs=VecDeque::new();
    let mut batch=Vec::new();let mut truncated=false;let mut visited=0;
    let mut published=Instant::now();
    'scan:while let Some((dir,hidden,depth))=queue.pop_front().or_else(||hidden_dirs.pop_front()){
        if slot.cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
        if depth>100{truncated=true;continue;}
        let Ok(entries)=fs::read_dir(dir)else{continue};
        for entry in entries.flatten(){
            if slot.cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
            if visited>=LIMIT{truncated=true;break 'scan;}visited+=1;
            if batch.len()>=256||published.elapsed()>=Duration::from_millis(80){
                publish(slot,&mut batch,visited)?;published=Instant::now();
            }
            let name=entry.file_name();let Some(name)=name.to_str()else{continue};
            if name.starts_with(".rift-"){continue;}
            let path=entry.path();
            // Local storage commonly exposes d_type in readdir. Avoid a stat
            // for every nonmatching file; privileged scans retain eager metadata.
            let meta=if slot.elevated{match entry.metadata(){Ok(m)=>Some(m),Err(_)=>continue}}else{None};
            let kind=match &meta{Some(m)=>m.file_type(),None=>match entry.file_type(){Ok(t)=>t,Err(_)=>continue}};
            if kind.is_symlink()||(!kind.is_dir()&&!kind.is_file()){continue;}
            let hidden=hidden||name.starts_with('.');
            if kind.is_dir(){
                let next=(path.clone(),hidden,depth+1);
                if hidden{hidden_dirs.push_back(next);}
                else if depth==0&&matches!(name,"Download"|"Documents"|"DCIM"|"Pictures"|"Music"|"Movies"){queue.push_front(next);}
                else{queue.push_back(next);}
            }
            batch.push(Arc::new(IndexedRow::new(path,name.to_owned(),kind.is_dir(),hidden,meta.as_ref())));
        }
    }
    publish(slot,&mut batch,visited)?;
    let chunks=slot.progress.lock().map_err(|_|invalid("Search index unavailable"))?.chunks.clone();
    let mut rows:Vec<_>=chunks.iter().flat_map(|chunk|chunk.iter().cloned()).collect();
    // Sort once per index generation; warm name searches preserve this order.
    rows.sort_unstable_by(|a,b|b.directory.cmp(&a.directory).then_with(||a.sort_name.cmp(&b.sort_name)).then_with(||a.path.cmp(&b.path)));
    let mut postings=Some(Postings::default());let mut count=0;
    for (id,e) in rows.iter().enumerate(){
        if slot.cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
        if let Some(map)=&mut postings{
            for w in e.sort_name.as_bytes().windows(3){
                let bucket=map.entry(gram(w)).or_default();
                if bucket.last().copied()!=Some(id as u32){bucket.push(id as u32);count+=1;}
            }
            // A hard memory ceiling; unusually long/random names gracefully
            // fall back to a linear in-memory index rather than OOM.
            if count>POSTING_BUDGET||map.len()>200_000{postings=None;break;}
        }
    }
    Ok(Index{rows,truncated,postings})
}
fn start(v:&Value,elevated:bool)->Result<Arc<BuildSlot>>{
    let wanted=roots(v,elevated)?;
    let mut s=state().lock().map_err(|_|invalid("Search index unavailable"))?;
    if let Some(old)=s.as_ref(){
        if old.roots==wanted&&old.elevated==elevated{
            let p=old.progress.lock().map_err(|_|invalid("Search index unavailable"))?;
            if p.finished.is_none_or(|t|t.elapsed()<TTL){return Ok(old.clone());}
        }
    }
    if let Some(old)=s.take(){old.cancel.store(true,Ordering::Relaxed);old.ready.notify_all();}
    let slot=Arc::new(BuildSlot{roots:wanted,elevated,progress:Mutex::new(Progress{index:None,chunks:Vec::new(),scanned:0,done:false,error:None,finished:None}),ready:Condvar::new(),cancel:AtomicBool::new(false)});
    let worker=slot.clone();
    std::thread::Builder::new().name("rift-index".into()).spawn(move||{
        let result=std::panic::catch_unwind(std::panic::AssertUnwindSafe(||build(&worker))).unwrap_or_else(|_|Err(invalid("Search indexing failed")));
        if let Ok(mut p)=worker.progress.lock(){
            match result{Ok(index)=>{p.index=Some(Arc::new(index));p.chunks.clear();},Err(e)=>p.error=Some(e.to_string())}
            p.done=true;p.finished=Some(Instant::now());worker.ready.notify_all();
        }
    })?;
    *s=Some(slot.clone());Ok(slot)
}
struct View{index:Option<Arc<Index>>,chunks:Vec<Arc<[SharedRow]>>,indexing:bool,scanned:usize}
fn view(v:&Value,elevated:bool,cancel:&AtomicBool)->Result<View>{
    let progressive=v["progressive"].as_bool().unwrap_or(false);
    loop{
        if cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
        let slot=start(v,elevated)?;
        let mut p=slot.progress.lock().map_err(|_|invalid("Search index unavailable"))?;
        while !p.done&&!progressive&&!slot.cancel.load(Ordering::Relaxed){
            if cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
            p=slot.ready.wait_timeout(p,Duration::from_millis(30)).map_err(|_|invalid("Search index unavailable"))?.0;
        }
        // An unrelated mutation may invalidate the shared index while a reader
        // is waiting. Retry synchronously; progressive callers poll the new
        // generation without ever blocking on a stale build.
        if slot.cancel.load(Ordering::Relaxed){
            if progressive{return Ok(View{index:None,chunks:Vec::new(),indexing:true,scanned:0});}
            continue;
        }
        if let Some(e)=&p.error{return Err(invalid(e));}
        return Ok(View{index:p.index.clone(),chunks:p.chunks.clone(),indexing:!p.done,scanned:p.scanned});
    }
}
pub(super) fn warm(v:&Value,elevated:bool)->Result<Value>{
    let cancel=AtomicBool::new(false);let data=view(v,elevated,&cancel)?;
    Ok(json!({"count":data.index.as_ref().map_or(data.scanned,|i|i.rows.len()),"truncated":data.index.as_ref().is_some_and(|i|i.truncated),"indexing":data.indexing,"scanned":data.scanned}))
}
pub(super) struct SearchResult{pub rows:Vec<SharedRow>,pub truncated:bool,pub indexing:bool,pub scanned:usize}
pub(super) fn query(v:&Value,elevated:bool,cancel:&AtomicBool)->Result<SearchResult>{
    let data=view(v,elevated,cancel)?;
    let query=optional(v,"query").to_lowercase();
    let scope=if v["scope_all"].as_bool().unwrap_or(false){None}else{Some(required_path(v,"path",elevated)?)};
    let hidden=v["hidden"].as_bool().unwrap_or(false);
    let mut rows=Vec::new();
    let mut accept=|e:&SharedRow|->Result<()>{
        if cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
        if (!hidden&&e.hidden)||!e.sort_name.contains(&query)||scope.as_ref().is_some_and(|p|!e.path.starts_with(p)){return Ok(());}
        rows.push(e.clone());Ok(())
    };
    let mut truncated=false;
    if let Some(index)=&data.index{
        truncated=index.truncated;
        if query.len()>=3&&index.postings.is_some(){
            let map=index.postings.as_ref().unwrap();
            let mut shortest:Option<&Vec<u32>>=None;
            for w in query.as_bytes().windows(3){
                let Some(ids)=map.get(&gram(w))else{return Ok(SearchResult{rows:Vec::new(),truncated,indexing:false,scanned:data.scanned});};
                if shortest.is_none_or(|old|ids.len()<old.len()){shortest=Some(ids);}
            }
            if let Some(ids)=shortest{for &id in ids{accept(&index.rows[id as usize])?;}}
        }else{for e in &index.rows{accept(e)?;}}
    }else{
        for chunk in &data.chunks{for e in chunk.iter(){accept(e)?;}}
        rows.sort_unstable_by(|a,b|b.directory.cmp(&a.directory).then_with(||a.sort_name.cmp(&b.sort_name)).then_with(||a.path.cmp(&b.path)));
    }
    Ok(SearchResult{rows,truncated,indexing:data.indexing,scanned:data.scanned})
}

/// Materialize only a page of names; skip entries that vanished or changed type.
/// next_offset tracks candidates consumed, not output rows, so vanished files
/// cannot cause duplicates or stuck pagination.
pub(super) fn materialize_page(rows:&[SharedRow],offset:usize,limit:usize,cancel:&AtomicBool)->Result<(Vec<FileRow>,usize)>{
    let mut next=offset.min(rows.len());
    let mut page=Vec::with_capacity(limit.min(rows.len().saturating_sub(next)));
    while next<rows.len()&&page.len()<limit{
        if cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
        let row=&rows[next];next+=1;
        if let Some(row)=row.hydrate(){page.push(row);}
    }
    Ok((page,next))
}
