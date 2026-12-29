use serde_json::{json,Value};
use std::{fs,time::Instant};
fn timed(req:&str)->(f64,Value){
    let t=Instant::now();let output=rift_core::dispatch(req,false);let elapsed=t.elapsed().as_secs_f64()*1000.;
    let v:Value=serde_json::from_str(&output).unwrap();assert_eq!(v["ok"],true,"{v}");
    (elapsed,v["data"].clone())
}
fn summarize(label:&str,mut v:Vec<f64>){v.sort_by(f64::total_cmp);println!("{label}: median {:.3} ms, p95 {:.3} ms",v[v.len()/2],v[(v.len()*95).div_ceil(100)-1]);}
fn main(){
    let root=tempfile::tempdir().unwrap();let path=root.path().canonicalize().unwrap();
    for i in 0..10_000_u32 {let j=(i*7919)%10_000;fs::write(path.join(format!("File-{j:05}.txt")),b"test").unwrap();}
    let mut initial=Vec::new();let mut cached=Vec::new();let mut rescans=Vec::new();
    for gen in 1..=30 {
        let req=json!({"op":"picker_begin","path":path,"root":path,"session":"benchmark","generation":gen,"mime_types":["*/*"],"sort":"name"}).to_string();
        let (duration,r)=timed(&req);assert_eq!(r["total"],10_000);assert_eq!(r["items"].as_array().unwrap().len(),256);
        let page=json!({"op":"picker_page","session":"benchmark","generation":gen,"offset":256}).to_string();
        let (page_time,r)=timed(&page);assert_eq!(r["items"][0]["name"],"File-00256.txt");
        let normal=json!({"op":"list","path":path,"sort":"name","offset":256}).to_string();
        let (normal_time,r)=timed(&normal);assert_eq!(r["items"][0]["name"],"File-00256.txt");
        if gen>5{initial.push(duration);cached.push(page_time);rescans.push(normal_time);}
    }
    summarize("Initial picker scan",initial);summarize("Cached page (256 rows)",cached);summarize("Fresh list scan (180 rows)",rescans);
}
