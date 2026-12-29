use std::time::Instant;
fn main(){
    let args:Vec<_>=std::env::args().collect();
    let path=&args[1];let expected:usize=args[2].parse().unwrap();
    let req=serde_json::json!({"op":"list","path":path,"sort":"name"}).to_string();
    let mut times=Vec::new();
    for i in 0..35{
        let start=Instant::now();
        let output=rift_core::dispatch(&req,false);
        let elapsed=start.elapsed().as_secs_f64()*1000.;
        let parsed:serde_json::Value=serde_json::from_str(&output).unwrap();
        assert_eq!(parsed["data"]["total"],expected);
        assert_eq!(parsed["data"]["items"].as_array().unwrap().len(),180.min(expected));
        if i>=10{times.push(elapsed);}
    }
    times.sort_by(f64::total_cmp);
    println!("Rust,{},median={:.3},p95={:.3}",expected,times[12],times[23]);
}
