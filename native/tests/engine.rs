use rift_core::dispatch;
use serde_json::{json,Value};
use std::{fs,io::Write};
fn call(v:Value)->Value {
    let r:Value=serde_json::from_str(&dispatch(&v.to_string(),false)).unwrap();
    assert_eq!(r["ok"],true,"request={v}\nresult={r}");
    r["data"].clone()
}
fn fails(v:Value) {
    let r:Value=serde_json::from_str(&dispatch(&v.to_string(),false)).unwrap();
    assert_eq!(r["ok"],false,"request={v}\nresult={r}");
}
#[test]
fn filesystem_workflow() {
    let root=tempfile::tempdir().unwrap();
    let path=root.path();
    call(json!({"op":"mkdir","path":path,"name":"source"}));
    call(json!({"op":"mkdir","path":path,"name":"destination"}));
    let source=path.join("source");
    fs::write(source.join("hello.txt"),b"hello Rust").unwrap();
    assert_eq!(call(json!({"op":"list","path":source}))["total"],1);
    call(json!({"op":"copy","path":path.join("destination"),"paths":[source]}));
    assert_eq!(fs::read(path.join("destination/source/hello.txt")).unwrap(),b"hello Rust");
    fails(json!({"op":"copy","path":path.join("destination"),"paths":[source]}));
    fails(json!({"op":"copy","path":source,"paths":[source]}));
    call(json!({"op":"rename","path":source.join("hello.txt"),"name":"renamed.txt"}));
    call(json!({"op":"move","path":path.join("destination"),"paths":[source.join("renamed.txt")]}));
    assert!(!source.join("renamed.txt").exists());
    assert_eq!(fs::read(path.join("destination/renamed.txt")).unwrap(),b"hello Rust");
    call(json!({"op":"delete","paths":[path.join("destination/source")]}));
    assert!(!path.join("destination/source").exists());
    fails(json!({"op":"mkdir","path":path,"name":"../escaped"}));
}
#[test]
fn formats_and_encryption() {
    let root=tempfile::tempdir().unwrap();
    let p=root.path();
    let src=p.join("source");
    fs::create_dir(&src).unwrap();
    fs::create_dir(src.join("empty")).unwrap();
    fs::write(src.join("hello.txt"),b"hello Rust").unwrap();
    fs::write(src.join("empty.txt"),b"").unwrap();
    for (idx,(suffix,password)) in [("zip",""),("zip","rift-test"),("7z",""),("7z","rift-test"),("tar",""),("tar.gz",""),("tar.bz2",""),("tar.xz","")].into_iter().enumerate(){
        let name=format!("test-{idx}.{suffix}");
        call(json!({"op":"archive_create","path":p,"name":name,"paths":[src],"password":password,"level":3}));
        let archive=p.join(&name);
        let rows=call(json!({"op":"archive_list","path":archive,"password":password}));
        assert_eq!(rows["total"],4,"{suffix}");
        call(json!({"op":"archive_test","path":archive,"password":password}));
        if !password.is_empty(){fails(json!({"op":"archive_test","path":archive,"password":"wrong"}));}
        let dest=format!("extract-{idx}");
        call(json!({"op":"archive_extract","path":archive,"destination":p,"name":dest,"password":password}));
        assert_eq!(fs::read(p.join(&dest).join("source/hello.txt")).unwrap(),b"hello Rust");
        assert!(p.join(&dest).join("source/empty").is_dir());
        assert_eq!(fs::metadata(p.join(&dest).join("source/empty.txt")).unwrap().len(),0);
        fails(json!({"op":"archive_extract","path":archive,"destination":p,"name":dest,"password":password}));
    }
}
#[test]
fn traversal_and_symlink_rejected() {
    let root=tempfile::tempdir().unwrap();
    let p=root.path();
    let archive=p.join("bad.zip");
    let mut z=zip::ZipWriter::new(fs::File::create(&archive).unwrap());
    z.start_file("../escaped.txt",zip::write::SimpleFileOptions::default()).unwrap();
    z.write_all(b"bad").unwrap();z.finish().unwrap();
    fails(json!({"op":"archive_extract","path":archive,"destination":p,"name":"target"}));
    assert!(!p.join("target").exists());
    assert!(!p.join("escaped.txt").exists());
    #[cfg(unix)]{
        std::os::unix::fs::symlink(&archive,p.join("link.zip")).unwrap();
        fails(json!({"op":"archive_create","path":p,"name":"link.tar","paths":[p.join("link.zip")]}));
    }
}
#[test]
fn scoped_privileged_requests() {
    let r:Value=serde_json::from_str(&dispatch(&json!({"op":"list","path":"/tmp"}).to_string(),true)).unwrap();
    assert_eq!(r["ok"],false);
}
#[test]
fn optional_rar_fixture() {
    let Ok(path)=std::env::var("RIFT_RAR_FIXTURE") else{return;};
    let root=tempfile::tempdir().unwrap();
    let rows=call(json!({"op":"archive_list","path":path}));
    assert!(rows["total"].as_i64().unwrap()>0);
    call(json!({"op":"archive_test","path":path}));
    call(json!({"op":"archive_extract","path":path,"destination":root.path(),"name":"rar"}));
}
#[test]
fn optional_apk_fixture() {
    let Ok(path)=std::env::var("RIFT_APK_FIXTURE") else{return;};
    let rows=call(json!({"op":"archive_list","path":path}));
    assert!(rows["total"].as_i64().unwrap()>400);
    call(json!({"op":"archive_test","path":path}));
}
