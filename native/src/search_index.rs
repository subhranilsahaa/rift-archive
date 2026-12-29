//! In-process shared filename index: one bounded immutable generation per
//! storage-root set, reused by the picker and browser. Cold scans are cancellable,
//! independent of rendering, and warm queries never touch the filesystem.
use super::*;
use std::sync::{Arc,Mutex,OnceLock,Condvar,atomic::{AtomicBool,Ordering}};
use std::time::{Duration,Instant};
use std::collections::HashMap;
const LIMIT:usize=150_000;
const TTL:Duration=Duration::from_secs(45);
const POSTING_BUDGET:usize=5_000_000;
fn gram(w:&[u8])->u32{((w[0] as u32)<<16)|((w[1] as u32)<<8)|w[2] as u32}
#[derive(Clone)]
pub(super) struct IndexedRow{pub row:FileRow,pub hidden:bool}
pub(super) struct Index{pub rows:Vec<IndexedRow>,pub truncated:bool,built:Instant,roots:Vec<PathBuf>,postings:Option<HashMap<u32,Vec<u32>>>}
struct State{index:Option<Arc<Index>>,building:bool,revision:u64}
static INDEX:OnceLock<(Mutex<State>,Condvar)>=OnceLock::new();
fn state()->&'static (Mutex<State>,Condvar){INDEX.get_or_init(||(Mutex::new(State{index:None,building:false,revision:0}),Condvar::new()))}
pub(super) fn invalidate(){
    let (lock,cv)=state();
    if let Ok(mut s)=lock.lock(){s.revision=s.revision.wrapping_add(1);s.index=None;cv.notify_all();}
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
fn build(roots:Vec<PathBuf>,cancel:&AtomicBool)->Result<Index>{
    let mut stack:Vec<_>=roots.iter().cloned().map(|p|(p,false,0usize)).collect();
    let mut rows=Vec::new();let mut truncated=false;let mut visited=0;
    'scan:while let Some((dir,hidden,depth))=stack.pop(){
        if cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
        if depth>100{truncated=true;continue;}
        let Ok(entries)=fs::read_dir(dir)else{continue};
        for entry in entries.flatten(){
            if cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
            visited+=1;if visited>LIMIT{truncated=true;break 'scan;}
            let name=entry.file_name();let Some(name)=name.to_str()else{continue};
            // Rift work folders contain private staging and backups; never index
            // incomplete work or follow links from a writable directory.
            if name.starts_with(".rift-"){continue;}
            let path=entry.path();let Ok(meta)=fs::symlink_metadata(&path)else{continue};
            if meta.file_type().is_symlink()||(!meta.is_dir()&&!meta.is_file()){continue;}
            let hidden=hidden||name.starts_with('.');
            if meta.is_dir(){stack.push((path.clone(),hidden,depth+1));}
            rows.push(IndexedRow{row:FileRow::from_metadata(path,name.to_owned(),&meta),hidden});
        }
    }
    // Sort once per index generation; warm name searches preserve this order.
    rows.sort_unstable_by(|a,b|b.row.directory.cmp(&a.row.directory).then_with(||a.row.sort_name.cmp(&b.row.sort_name)).then_with(||a.row.path.cmp(&b.row.path)));
    let mut postings=Some(HashMap::<u32,Vec<u32>>::new());let mut count=0;
    for (id,e) in rows.iter().enumerate(){
        if cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
        if let Some(map)=&mut postings{
            for w in e.row.sort_name.as_bytes().windows(3){
                let bucket=map.entry(gram(w)).or_default();
                if bucket.last().copied()!=Some(id as u32){bucket.push(id as u32);count+=1;}
            }
            // A hard memory ceiling; unusually long/random names gracefully
            // fall back to a linear in-memory index rather than OOM.
            if count>POSTING_BUDGET||map.len()>200_000{postings=None;break;}
        }
    }
    Ok(Index{rows,truncated,built:Instant::now(),roots,postings})
}
pub(super) fn get(v:&Value,elevated:bool,cancel:&AtomicBool)->Result<Arc<Index>>{
    let wanted=roots(v,elevated)?;
    let (lock,cv)=state();
    loop{
        if cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
        let mut s=lock.lock().map_err(|_|invalid("Search index unavailable"))?;
        if let Some(i)=&s.index{if i.roots==wanted&&i.built.elapsed()<TTL{return Ok(i.clone());}}
        if s.building{let _guard=cv.wait_timeout(s,Duration::from_millis(30)).map_err(|_|invalid("Search index unavailable"))?;continue;}
        s.building=true;let revision=s.revision;drop(s);
        let data=build(wanted.clone(),cancel);
        let mut s=lock.lock().map_err(|_|invalid("Search index unavailable"))?;
        s.building=false;
        let result=data.map(Arc::new);
        let same=s.revision==revision;
        if let Ok(i)=&result{if same{s.index=Some(i.clone());}}
        cv.notify_all();if !same&&result.is_ok(){drop(s);continue;}
        return result;
    }
}
pub(super) fn warm(v:&Value,elevated:bool)->Result<Value>{
    let cancel=AtomicBool::new(false);let index=get(v,elevated,&cancel)?;
    Ok(json!({"count":index.rows.len(),"truncated":index.truncated}))
}
pub(super) fn query(v:&Value,elevated:bool,cancel:&AtomicBool)->Result<(Vec<FileRow>,bool)>{
    let index=get(v,elevated,cancel)?;
    let query=optional(v,"query").to_lowercase();
    let scope=if v["scope_all"].as_bool().unwrap_or(false){None}else{Some(required_path(v,"path",elevated)?)};
    let hidden=v["hidden"].as_bool().unwrap_or(false);
    let mut rows=Vec::new();
    let mut accept=|e:&IndexedRow|->Result<()>{
        if cancel.load(Ordering::Relaxed){return Err(invalid("Search cancelled"));}
        if (!hidden&&e.hidden)||!e.row.sort_name.contains(&query)||scope.as_ref().is_some_and(|p|!e.row.path.starts_with(p)){return Ok(());}
        rows.push(e.row.clone());Ok(())
    };
    if query.as_bytes().len()>=3&&index.postings.is_some(){
        let map=index.postings.as_ref().unwrap();
        let mut shortest:Option<&Vec<u32>>=None;
        for w in query.as_bytes().windows(3){
            let Some(ids)=map.get(&gram(w))else{return Ok((Vec::new(),index.truncated));};
            if shortest.is_none_or(|old|ids.len()<old.len()){shortest=Some(ids);}
        }
        if let Some(ids)=shortest{for &id in ids{accept(&index.rows[id as usize])?;}}
    }else{for e in &index.rows{accept(e)?;}}
    Ok((rows,index.truncated))
}
