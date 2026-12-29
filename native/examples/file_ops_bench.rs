use rift_core::dispatch;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{fs,io::{Read,BufReader},path::Path,time::Instant};

fn checksum(path:&Path,hash:&mut Sha256){
    if path.is_dir(){
        let mut entries:Vec<_>=fs::read_dir(path).unwrap().map(|e|e.unwrap().path()).collect();
        entries.sort();
        for p in entries{
            hash.update(p.file_name().unwrap().to_string_lossy().as_bytes());
            checksum(&p,hash);
        }
    }else{
        let mut file=BufReader::new(fs::File::open(path).unwrap());
        let mut buf=[0u8;65536];
        loop{let n=file.read(&mut buf).unwrap();if n==0{break;}hash.update(&buf[..n]);}
    }
}
fn digest(path:&Path)->Vec<u8>{let mut hash=Sha256::new();checksum(path,&mut hash);hash.finalize().to_vec()}
fn main(){
    let args:Vec<_>=std::env::args().collect();
    let root=Path::new(&args[1]).canonicalize().unwrap();
    let src=root.join("source");let dst=root.join("rust-dst");fs::create_dir(&dst).unwrap();
    for (op,fixture,label) in [("copy","large.bin","copy_large_64MiB"),("copy","tree","copy_tree_1000x4KiB"),("move","large.bin","move_large_same_volume"),("move","tree","move_tree_same_volume")]{
        let source=src.join(fixture);let target=dst.join(fixture);
        let expected=digest(&source);
        let mut times=Vec::new();
        for i in 0..20{
            let request=json!({"op":op,"paths":[source],"path":dst}).to_string();
            let start=Instant::now();let raw=dispatch(&request,false);let elapsed=start.elapsed().as_secs_f64()*1000.;
            let result:Value=serde_json::from_str(&raw).unwrap();assert_eq!(result["ok"],true,"{result}");
            assert_eq!(digest(&target),expected);
            if op=="move"{assert!(!source.exists());fs::rename(&target,&source).unwrap();}
            else{assert!(source.exists());if target.is_dir(){fs::remove_dir_all(&target).unwrap();}else{fs::remove_file(&target).unwrap();}}
            if i>=5{times.push(elapsed);}
        }
        times.sort_by(f64::total_cmp);
        println!("Rust {label}: median={:.3},p95={:.3}",times[7],times[14]);
    }
    fs::remove_dir(&dst).unwrap();
}
