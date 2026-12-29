// Compare real Rust indexed search with matching Java benchmark fixture.
use serde_json::{json,Value};
use std::time::Instant;
fn run(req:Value)->(f64,Value){let req=req.to_string();let now=Instant::now();let raw=rift_core::dispatch(&req,false);let ms=now.elapsed().as_secs_f64()*1000.;let res:Value=serde_json::from_str(&raw).unwrap();assert_eq!(res["ok"],true,"{res}");(ms,res["data"].clone())}
fn summarize(label:&str,mut times:Vec<f64>){times.sort_by(f64::total_cmp);println!("{label}: median={:.3},p95={:.3}",times[times.len()/2],times[(times.len()*95).div_ceil(100)-1]);}
fn main(){
    let args:Vec<String>=std::env::args().collect();let p=&args[1];let expected:u64=args[2].parse().unwrap();
    let mut cold=Vec::new();let mut warm=Vec::new();let mut progressive=Vec::new();let mut first_match=Vec::new();
    for gen in 1..=35{
        run(json!({"op":"index_invalidate"}));
        let req=json!({"op":"picker_begin","root":p,"path":p,"index_roots":[p],"session":"searchbench","generation":gen*2,"indexed":true,"scope_all":true,"recursive":true,"include_dirs":true,"query":"madan","mime_types":["*/*"],"sort":"name"});
        let (ms,r)=run(req.clone());assert_eq!(r["total"],expected);
        let mut req=req;req["generation"]=json!(gen*2+1);req["query"]=json!("MADAN");
        let (fast,r)=run(req);assert_eq!(r["total"],expected);
        if gen>10{cold.push(ms);warm.push(fast);}
        run(json!({"op":"index_invalidate"}));
        let mut partial=json!({"op":"picker_begin","root":p,"path":p,"index_roots":[p],"session":"progressbench","generation":gen,"indexed":true,"progressive":true,"scope_all":true,"recursive":true,"include_dirs":true,"query":"madan","mime_types":["*/*"],"sort":"name"});
        let started=Instant::now();let (first,mut r)=run(partial.clone());assert!(r["total"].as_u64().unwrap()<=expected);
        while r["total"]==0&&r["indexing"]==true {
            std::thread::sleep(std::time::Duration::from_millis(5));
            r=run(partial.clone()).1;
        }
        assert!(r["total"].as_u64().unwrap()>0);
        let match_ms=started.elapsed().as_secs_f64()*1000.;
        partial["progressive"]=json!(false);let (_,complete)=run(partial);assert_eq!(complete["total"],expected);
        if gen>10{progressive.push(first);first_match.push(match_ms);}
    }
    summarize("Rust cold index + query",cold);summarize("Rust warm indexed query",warm);summarize("Rust cold progressive response (may be partial)",progressive);summarize("Rust cold first matching result (5ms polling)",first_match);
}
