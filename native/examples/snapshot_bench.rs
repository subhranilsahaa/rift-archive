use serde_json::{json,Value};
use std::time::Instant;
fn call(req:Value)->(f64,Value){
    let req=req.to_string(); let t=Instant::now();
    let raw=rift_core::dispatch(&req,false); let ms=t.elapsed().as_secs_f64()*1000.;
    let reply:Value=serde_json::from_str(&raw).unwrap();
    assert_eq!(reply["ok"],true,"{reply}"); (ms,reply["data"].clone())
}
fn report(n:&str,mut times:Vec<f64>){
    times.sort_by(f64::total_cmp);
    println!("Rust {n}: median={:.4},p95={:.4}",times[12],times[23]);
}
fn main(){
    let arg:Vec<String>=std::env::args().collect();
    let path=&arg[1];let n:usize=arg[2].parse().unwrap();
    let mut first=vec![];let mut cached=vec![];let mut fresh=vec![];
    for i in 0..35{
        let id=format!("bench-{i}");
        let (a,page)=call(json!({"op":"list","path":path,"sort":"name","snapshot_id":id}));
        assert_eq!(page["total"],n); assert_eq!(page["items"].as_array().unwrap().len(),180);
        let offset=page["next_offset"].as_u64().unwrap(); assert_eq!(offset,180);
        let (b,p2)=call(json!({"op":"snapshot_page","snapshot_id":id,"offset":offset}));
        let (c,requery)=call(json!({"op":"list","path":path,"sort":"name","offset":offset}));
        assert_eq!(p2["items"],requery["items"]);assert_eq!(p2["total"],n);
        if i>=10{first.push(a);cached.push(b);fresh.push(c);}
        call(json!({"op":"snapshot_cancel","snapshot_id":id}));
    }
    report("snapshot_first",first);report("snapshot_page_2",cached);report("rescan_page_2",fresh);
}