//! Per-route listing snapshots. Tokens are scoped to the actual process and
//! privilege argument, never to a user-supplied privilege flag.
use super::*;
use std::{collections::HashMap,sync::{Arc,Mutex,OnceLock,atomic::AtomicBool},time::{Duration,Instant}};
const TTL:Duration=Duration::from_secs(180);
enum Rows{Files(Vec<FileRow>,bool),Virtual(Vec<Value>),Indexed(Vec<search_index::SharedRow>)}
struct Snapshot{rows:Rows,truncated:bool,born:Instant}
type Key=(bool,String);
#[derive(Default)]
struct State{snapshots:HashMap<Key,Arc<Snapshot>>,cancelled:HashMap<Key,Instant>}
static STATE:OnceLock<Mutex<State>>=OnceLock::new();
fn state()->&'static Mutex<State>{STATE.get_or_init(||Mutex::new(State::default()))}
fn key(v:&Value,elevated:bool)->Option<Key>{
    let id=v["snapshot_id"].as_str()?;
    if id.is_empty()||id.len()>80||!id.bytes().all(|b|b.is_ascii_alphanumeric()||b==b'-'||b==b'_'){return None;}
    Some((elevated,id.to_owned()))
}
pub(super) fn cancelled(v:&Value,elevated:bool)->bool{
    let Some(k)=key(v,elevated) else{return false};
    state().lock().unwrap().cancelled.get(&k).is_some_and(|t|t.elapsed()<TTL)
}
pub(super) fn cancel(v:&Value,elevated:bool)->Result<Value>{
    let k=key(v,elevated).ok_or_else(||invalid("Missing listing generation"))?;
    let mut s=state().lock().unwrap();s.snapshots.remove(&k);
    s.cancelled.retain(|_,t|t.elapsed()<TTL);
    if s.cancelled.len()>=64{s.cancelled.clear();}
    s.cancelled.insert(k,Instant::now());Ok(json!({}))
}
fn begin(v:&Value,elevated:bool,rows:Rows,truncated:bool)->Result<Value>{
    let k=key(v,elevated).ok_or_else(||invalid("Invalid listing generation"))?;
    let snap=Arc::new(Snapshot{rows,truncated,born:Instant::now()});
    {
        let mut s=state().lock().unwrap();
        if s.cancelled.get(&k).is_some_and(|t|t.elapsed()<TTL){return Err(invalid("Listing cancelled"));}
        s.snapshots.retain(|_,r|r.born.elapsed()<TTL);
        if s.snapshots.len()>=4{
            if let Some(old)=s.snapshots.iter().min_by_key(|(_,r)|r.born).map(|(k,_)|k.clone()){s.snapshots.remove(&old);}
        }
        s.snapshots.insert(k,snap.clone());
    }
    render(&snap,0)
}
pub(super) fn page(v:&Value,elevated:bool)->Result<Value>{
    let k=key(v,elevated).ok_or_else(||invalid("Missing listing generation"))?;
    let snap=state().lock().unwrap().snapshots.get(&k).filter(|r|r.born.elapsed()<TTL).cloned().ok_or_else(||invalid("Listing expired; refresh to continue"))?;
    render(&snap,v["offset"].as_u64().unwrap_or(0).min(usize::MAX as u64) as usize)
}
fn render(s:&Snapshot,offset:usize)->Result<Value>{
    let (items,total,next)=match &s.rows{
        Rows::Files(rows,lazy)=>{
            let total=rows.len();let start=offset.min(total);let end=start.saturating_add(PAGE).min(total);
            let items=rows[start..end].iter().filter_map(|r|{
                let mut row=r.clone();
                if *lazy{
                    let m=fs::symlink_metadata(&row.path).ok()?;
                    if m.is_dir()!=row.directory||m.file_type().is_symlink()!=row.link{return None;}
                    row.modified=m.modified().ok().and_then(|t|t.duration_since(UNIX_EPOCH).ok()).map(|d|d.as_secs()).unwrap_or(0);
                    row.added=row.modified;row.size=m.len();
                }
                Some(row.into_json())
            }).collect::<Vec<_>>();(items,total,end)
        },
        Rows::Virtual(rows)=>{let total=rows.len();let start=offset.min(total);let end=start.saturating_add(PAGE).min(total);(rows[start..end].to_vec(),total,end)},
        Rows::Indexed(rows)=>{let (items,next)=search_index::materialize_page(rows,offset,PAGE,&AtomicBool::new(false))?;(items.into_iter().map(FileRow::into_json).collect(),rows.len(),next)}
    };
    Ok(json!({"items":items,"total":total,"next_offset":next,"truncated":s.truncated,"indexing":false}))
}
pub(super) fn files(mut rows:Vec<FileRow>,v:&Value,lazy:bool,elevated:bool,truncated:bool)->Result<Value>{
    if key(v,elevated).is_none(){let mut result=file_page_with_metadata(rows,v,lazy);result["truncated"]=json!(truncated);return Ok(result);}
    let order=optional(v,"sort");
    rows.sort_unstable_by(|a,b|b.directory.cmp(&a.directory)
        .then_with(||match order{"size"=>b.size.cmp(&a.size),"date"=>b.modified.cmp(&a.modified),"recent"=>b.added.cmp(&a.added),_=>std::cmp::Ordering::Equal})
        .then_with(||a.sort_name.cmp(&b.sort_name)).then_with(||a.path.cmp(&b.path)));
    begin(v,elevated,Rows::Files(rows,lazy),truncated)
}
pub(super) fn virtual_rows(rows:Vec<Value>,v:&Value,elevated:bool)->Result<Value>{
    if key(v,elevated).is_none(){return Ok(super::page(rows,v));}
    begin(v,elevated,Rows::Virtual(rows),false)
}
pub(super) fn indexed(rows:Vec<search_index::SharedRow>,v:&Value,elevated:bool,truncated:bool)->Result<Value>{
    begin(v,elevated,Rows::Indexed(rows),truncated)
}
