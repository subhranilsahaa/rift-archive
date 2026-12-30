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
    assert!(rows["total"].as_i64().unwrap()>0);
    let dest=tempfile::tempdir().unwrap();
    call(json!({"op":"archive_extract","path":path,"destination":dest.path(),"name":"apk","members":["AndroidManifest.xml"]}));
    let manifest=fs::read(dest.path().join("apk/AndroidManifest.xml")).unwrap();
    assert!(manifest.len()>8);assert_eq!(&manifest[..4],&[3,0,8,0]);
    call(json!({"op":"archive_test","path":path}));
}

#[test]
fn browse_edit_selective_extraction(){
    let root=tempfile::tempdir().unwrap();let p=root.path();
    let src=p.join("tree");fs::create_dir_all(src.join("nested")).unwrap();
    fs::write(src.join("nested/a.txt"),b"alpha").unwrap();fs::write(src.join("b.txt"),b"beta").unwrap();
    for (format,password) in [("zip","secret"),("7z","secret")] {
        let archive=p.join(format!("sample.{format}"));
        call(json!({"op":"archive_create","path":p,"name":archive.file_name().unwrap().to_str().unwrap(),"paths":[src],"password":password}));
        let top=call(json!({"op":"archive_browse","path":archive,"password":password}));
        assert_eq!(top["total"],1);assert_eq!(top["items"][0]["name"],"tree");
        let inner=call(json!({"op":"archive_browse","path":archive,"prefix":"tree","password":password}));
        assert_eq!(inner["total"],2);
        let folder=format!("selected-{format}");
        call(json!({"op":"archive_extract","path":archive,"destination":p,"name":folder,"password":password,"members":["tree/nested"]}));
        assert_eq!(fs::read(p.join(&folder).join("tree/nested/a.txt")).unwrap(),b"alpha");
        assert!(!p.join(&folder).join("tree/b.txt").exists());
        fails(json!({"op":"archive_extract","path":archive,"destination":p,"name":"missing","password":password,"members":["not-found"]}));
        let original=fs::read(&archive).unwrap();
        let edit=call(json!({"op":"archive_edit","action":"rename","path":archive,"password":password,"member":"tree/b.txt","name":"renamed.txt"}));
        assert_eq!(fs::read(edit["backup"].as_str().unwrap()).unwrap(),original);
        let d=call(json!({"op":"archive_browse","path":archive,"prefix":"tree","password":password}));
        assert!(d["items"].as_array().unwrap().iter().any(|r|r["name"]=="renamed.txt"));
        call(json!({"op":"archive_edit","action":"delete","path":archive,"password":password,"members":["tree/renamed.txt"]}));
        let extra=p.join("extra.txt");fs::write(&extra,b"extra").unwrap();
        call(json!({"op":"archive_edit","action":"add","path":archive,"password":password,"prefix":"tree","paths":[extra]}));
        call(json!({"op":"archive_test","path":archive,"password":password}));
    }
}
#[test]
fn categories_split_join_and_text(){
    let root=tempfile::tempdir().unwrap();let p=root.path();let sub=p.join("inside");fs::create_dir(&sub).unwrap();
    let file=sub.join("data.txt");let original=b"abcdefghijklmnopqrstuvwxyz";fs::write(&file,original).unwrap();
    let result=call(json!({"op":"search_tree","path":p,"category":"documents","query":"data"}));
    assert_eq!(result["total"],1);
    let parts=call(json!({"op":"split","path":file,"bytes":5}));assert_eq!(parts["count"],6);
    let first=sub.join("data.txt.parts/data.txt.001");
    let joined=call(json!({"op":"join","path":first}));assert_eq!(fs::read(joined["path"].as_str().unwrap()).unwrap(),original);
    fs::remove_file(joined["path"].as_str().unwrap()).unwrap();
    fs::remove_file(sub.join("data.txt.parts/data.txt.003")).unwrap();
    fails(json!({"op":"join","path":first}));
    let text=call(json!({"op":"read_text","path":file}));
    assert_eq!(text["text"],std::str::from_utf8(original).unwrap());
    let result=call(json!({"op":"write_text","path":file,"text":"updated","original":text["text"]}));
    assert_eq!(fs::read(result["backup"].as_str().unwrap()).unwrap(),original);
    fails(json!({"op":"write_text","path":file,"text":"wrong","original":"stale"}));
    assert_eq!(fs::read(file).unwrap(),b"updated");
}
static PICKER_TEST_MUTEX:std::sync::Mutex<()>=std::sync::Mutex::new(());
#[test]
fn picker_snapshot_mime_page_and_cancel(){
    let _guard=PICKER_TEST_MUTEX.lock().unwrap();
    let dir=tempfile::tempdir().unwrap();let p=dir.path().canonicalize().unwrap();
    for n in 0..600{fs::write(p.join(format!("image-{n:04}.jpg")),b"x").unwrap();}
    fs::write(p.join("notes.pdf"),b"x").unwrap();
    fs::write(p.join(".hidden.jpg"),b"x").unwrap();
    fs::create_dir(p.join("a-folder")).unwrap();
    fs::write(p.join("a-folder/inside.jpg"),b"x").unwrap();
    #[cfg(unix)]std::os::unix::fs::symlink(p.join("notes.pdf"),p.join("alias.jpg")).unwrap();
    let id="picker-test-snapshot";
    let req=json!({"op":"picker_begin","session":id,"generation":1,"root":p,"path":p,"mime_types":["image/*"]});
    let first=call(req.clone());assert_eq!(first["total"],601);assert_eq!(first["items"].as_array().unwrap().len(),256);
    assert_eq!(first["items"][0]["name"],"a-folder");
    fs::write(p.join("image-0000-new.jpg"),b"x").unwrap();
    let second=call(json!({"op":"picker_page","session":id,"generation":1,"offset":256}));
    assert_eq!(second["total"],601);assert_eq!(second["items"][0]["name"],"image-0255.jpg");
    let mut recursive=req.clone();recursive["generation"]=json!(2);recursive["recursive"]=json!(true);
    let fresh=call(recursive);assert_eq!(fresh["total"],602);
    fails(json!({"op":"picker_page","session":id,"generation":1,"offset":256}));
    fails(json!({"op":"picker_validate","root":p,"path":p.join("notes.pdf"),"mime_types":["image/*"]}));
    #[cfg(unix)]fails(json!({"op":"picker_validate","root":p,"path":p.join("alias.jpg"),"mime_types":["image/*"]}));
    let selected=call(json!({"op":"picker_validate","root":p,"path":p.join("image-0000.jpg"),"mime_types":["image/jpeg"]}));
    assert_eq!(selected["mime"],"image/jpeg");
    call(json!({"op":"picker_cancel","session":id,"generation":2}));
    fails(json!({"op":"picker_page","session":id,"generation":2,"offset":256}));
    fails(json!({"op":"picker_begin","session":"outside","generation":1,"root":p,"path":p.parent().unwrap(),"mime_types":["*/*"]}));
}
#[test]
fn picker_recents_all_formats_folders_and_mime_aliases(){
    let _guard=PICKER_TEST_MUTEX.lock().unwrap();
    let dir=tempfile::tempdir().unwrap();let p=dir.path().canonicalize().unwrap();
    let a=p.join("one");let b=p.join("two");fs::create_dir(&a).unwrap();fs::create_dir(&b).unwrap();
    let custom=a.join("random.unknown");let pdf=b.join("a.pdf");let zip=b.join("b.zip");
    fs::write(&custom,b"x").unwrap();fs::write(&pdf,b"x").unwrap();fs::write(&zip,b"x").unwrap();
    let mut dates=serde_json::Map::new();dates.insert(custom.to_str().unwrap().into(),json!(4_000_000_000_u64));
    let req=json!({"op":"picker_begin","session":"picker-test-recent","generation":1,"root":a,"path":a,"roots":[a,b],"mime_types":["*/*"],"recursive":true,"category":"recent","sort":"recent","descending":true,"added_dates":dates});
    let data=call(req);assert_eq!(data["total"],3);assert_eq!(data["items"][0]["name"],"random.unknown");
    let aliases=call(json!({"op":"picker_begin","session":"picker-test-alias","generation":1,"root":b,"path":b,"mime_types":["application/x-zip-compressed"]}));
    assert_eq!(aliases["total"],1);assert_eq!(aliases["items"][0]["name"],"b.zip");
    let folders=call(json!({"op":"picker_begin","session":"picker-test-folders","generation":1,"root":p,"path":p,"folders_only":true,"mime_types":["*/*"]}));assert_eq!(folders["total"],2);
    call(json!({"op":"picker_validate","root":p,"path":a,"folders_only":true}));
    for id in ["picker-test-recent","picker-test-alias","picker-test-folders"]{call(json!({"op":"picker_cancel","session":id,"generation":1}));}
}
#[test]
fn indexed_global_search_matches_nested_and_refreshes(){
    let _guard=PICKER_TEST_MUTEX.lock().unwrap();
    let dir=tempfile::tempdir().unwrap();let root=dir.path().canonicalize().unwrap();
    let sub=root.join("Download");fs::create_dir(&sub).unwrap();fs::create_dir(sub.join("Madan folder")).unwrap();
    fs::write(sub.join("Madan Mitra.json"),b"x").unwrap();fs::write(root.join("unrelated.txt"),b"z").unwrap();
    fs::create_dir(root.join(".hidden")).unwrap();fs::write(root.join(".hidden/madan.txt"),b"x").unwrap();
    let req=json!({"op":"picker_begin","root":root,"path":root,"index_roots":[root],"session":"index-test","generation":1,"indexed":true,"scope_all":true,"recursive":true,"include_dirs":true,"query":"madan","mime_types":["*/*"]});
    let first=call(req.clone());assert_eq!(first["total"],2);
    let mut case=req.clone();case["generation"]=json!(2);case["query"]=json!("MADAN");assert_eq!(call(case)["total"],2);
    call(json!({"op":"touch","path":sub,"name":"madan-new.pdf"}));
    let mut next=req.clone();next["generation"]=json!(3);assert_eq!(call(next)["total"],3);
    let mut hidden=req.clone();hidden["generation"]=json!(4);hidden["hidden"]=json!(true);assert_eq!(call(hidden)["total"],4);
    // A cold progressive call must return a valid partial snapshot immediately;
    // complete results converge, regardless of changes to the typed query.
    call(json!({"op":"index_invalidate"}));
    for i in 0..2048 {fs::write(sub.join(format!("sample-{i}.dat")),b"x").unwrap();}
    let mut progressive=req.clone();progressive["generation"]=json!(5);progressive["progressive"]=json!(true);
    let first=call(progressive.clone());assert!(first["indexing"].is_boolean());assert!(first["total"].as_u64().unwrap()<=3);
    progressive["generation"]=json!(6);progressive["query"]=json!("MITRA");
    let deadline=std::time::Instant::now()+std::time::Duration::from_secs(10);
    loop {
        let r=call(progressive.clone());
        if !r["indexing"].as_bool().unwrap(){assert_eq!(r["total"],1);assert!(r["scanned"].as_u64().unwrap()>=2048);break;}
        assert!(std::time::Instant::now()<deadline,"index never completed");
        std::thread::sleep(std::time::Duration::from_millis(20));
    }
    call(json!({"op":"picker_cancel","session":"index-test","generation":6}));
}

#[test]
fn partitioned_pages_match_full_order() {
    let root=tempfile::tempdir().unwrap();
    let p=root.path();
    for i in (0..449).rev(){
        let path=p.join(format!("File-{:03}.txt",i));
        if i%17==0{fs::create_dir(path).unwrap();}
        else{fs::write(path,vec![b'x';(i%23)+1]).unwrap();}
    }
    for order in ["name","size","date"]{
        let mut expected:Vec<_>=fs::read_dir(p).unwrap().map(|e|{
            let e=e.unwrap();let m=e.metadata().unwrap();
            (e.file_name().into_string().unwrap(),m.is_dir(),m.len(),m.modified().unwrap().duration_since(std::time::UNIX_EPOCH).unwrap().as_secs())
        }).collect();
        expected.sort_by(|a,b|b.1.cmp(&a.1).then_with(||match order{"size"=>b.2.cmp(&a.2),"date"=>b.3.cmp(&a.3),_=>std::cmp::Ordering::Equal}).then_with(||a.0.to_lowercase().cmp(&b.0.to_lowercase())));
        let mut actual=Vec::new();
        for offset in [0,180,360,540]{
            let result=call(json!({"op":"list","path":p,"sort":order,"offset":offset}));
            assert_eq!(result["total"],449);
            actual.extend(result["items"].as_array().unwrap().iter().map(|r|r["name"].as_str().unwrap().to_owned()));
        }
        assert_eq!(actual,expected.into_iter().map(|e|e.0).collect::<Vec<_>>());
    }
}

#[test]
fn lazy_index_metadata_filtering_and_paging() {
    let _guard=PICKER_TEST_MUTEX.lock().unwrap();
    let dir=tempfile::tempdir().unwrap();
    let p=dir.path().canonicalize().unwrap();
    for i in 0..620{
        fs::write(p.join(format!("Madan-{:03}.txt",i)),vec![b'a';i+1]).unwrap();
    }
    fs::write(p.join("মদন মিত্র.txt"),b"unicode").unwrap();
    fs::write(p.join("Madan.png"),b"image").unwrap();
    fs::create_dir(p.join("Madan-folder")).unwrap();
    #[cfg(unix)]
    std::os::unix::fs::symlink(p.join("Madan-000.txt"),p.join("Madan-link.txt")).unwrap();
    let mut req=json!({"op":"picker_begin","root":p,"path":p,"index_roots":[p],"session":"lazy-metadata-test","generation":1,"indexed":true,"scope_all":true,"recursive":true,"include_dirs":false,"query":"madan","mime_types":["text/plain"],"sort":"size","descending":true});
    let first=call(req.clone());assert_eq!(first["total"],620);
    assert_eq!(first["items"][0]["size"],620);
    assert_eq!(first["items"][0]["name"],"Madan-619.txt");
    let mut names=Vec::new();
    for offset in [0,256,512]{
        let page=call(json!({"op":"picker_page","session":"lazy-metadata-test","generation":1,"offset":offset}));
        assert_eq!(page["total"],620);
        names.extend(page["items"].as_array().unwrap().iter().map(|r|r["name"].as_str().unwrap().to_owned()));
    }
    assert_eq!(names.len(),620);
    assert_eq!(names.into_iter().collect::<std::collections::HashSet<_>>().len(),620);
    req["generation"]=json!(2);req["query"]=json!("মদন");req["sort"]=json!("name");
    let unicode=call(req.clone());assert_eq!(unicode["total"],1);assert_eq!(unicode["items"][0]["size"],7);
    req["generation"]=json!(3);req["query"]=json!("nothing-matches");assert_eq!(call(req.clone())["total"],0);
    req["generation"]=json!(4);req["query"]=json!("m");assert_eq!(call(req.clone())["total"],620);
    req["generation"]=json!(5);req["query"]=json!("madan");req["descending"]=json!(false);
    call(json!({"op":"index_invalidate"}));
    let page1=call(req.clone());assert_eq!(page1["next_offset"],256);
    // Remove a not-yet-materialized entry without invalidating the index.
    // Page offsets must still advance past the vanished candidate.
    fs::remove_file(p.join("Madan-300.txt")).unwrap();
    let page2=call(json!({"op":"picker_page","session":"lazy-metadata-test","generation":5,"offset":page1["next_offset"]}));
    assert_eq!(page2["items"].as_array().unwrap().len(),256);
    assert_eq!(page2["next_offset"],513);
    assert!(!page2["items"].as_array().unwrap().iter().any(|r|r["name"]=="Madan-300.txt"));
    let page3=call(json!({"op":"picker_page","session":"lazy-metadata-test","generation":5,"offset":page2["next_offset"]}));
    assert_eq!(page3["next_offset"],620);
    assert_eq!(page3["items"].as_array().unwrap().len(),107);
    call(json!({"op":"picker_cancel","session":"lazy-metadata-test","generation":5}));
}

#[test]
fn archive_formats_levels_and_failed_password_cleanup() {
    let root=tempfile::tempdir().unwrap();
    let p=root.path();
    let source=p.join("sample.txt");
    let payload=b"Rift archive test data\n".repeat(4096);
    fs::write(&source,&payload).unwrap();
    for (i,(format,level,password)) in [
        ("zip",0,""),("zip",9,"secret"),("7z",1,""),("7z",6,"secret"),("7z",9,"secret"),
        ("gz",3,""),("bz2",6,""),("xz",9,""),
    ].into_iter().enumerate(){
        let name=format!("sample-{i}.{format}");
        call(json!({"op":"archive_create","path":p,"name":name,"paths":[source],"password":password,"level":level}));
        let archive=p.join(&name);
        if !password.is_empty() {
            fails(json!({"op":"archive_extract","path":archive,"destination":p,"name":"wrong","password":"invalid"}));
            assert!(!p.join("wrong").exists());
        }
        let dest=format!("decoded-{i}");
        call(json!({"op":"archive_extract","path":archive,"destination":p,"name":dest,"password":password}));
        let output=if matches!(format,"gz"|"bz2"|"xz"){format!("sample-{i}")}else{"sample.txt".to_owned()};
        assert_eq!(fs::read(p.join(dest).join(output)).unwrap(),payload);
    }
    for format in ["tar","tar.gz","tar.bz2","tar.xz","gz","bz2","xz"] {
        let name=format!("encrypted.{format}");
        fails(json!({"op":"archive_create","path":p,"name":name,"paths":[source],"password":"secret"}));
        assert!(!p.join(name).exists());
    }
    let another=p.join("another.txt");fs::write(&another,b"a").unwrap();
    fails(json!({"op":"archive_create","path":p,"name":"multi.gz","paths":[source,another]}));
    assert!(!p.join("multi.gz").exists());
    assert!(!fs::read_dir(p).unwrap().any(|e|e.unwrap().file_name().to_string_lossy().starts_with(".rift-extract-")));
    assert_eq!(fs::read(source).unwrap(),payload);
}

#[test]
fn archive_edit_preserves_encryption_and_text_hash() {
    use sha2::{Sha256,Digest};
    let root=tempfile::tempdir().unwrap();let p=root.path();
    let file=p.join("notes.txt");let original="a\u{0001}β".repeat(60_000); // below 256 KiB; JSON escaping is larger
    fs::write(&file,&original).unwrap();
    let digest=format!("{:x}",Sha256::digest(original.as_bytes()));
    let edit=call(json!({"op":"write_text","path":file,"original_sha256":digest,"text":"updated"}));
    assert_eq!(fs::read_to_string(edit["backup"].as_str().unwrap()).unwrap(),original);
    fails(json!({"op":"write_text","path":file,"original_sha256":digest,"text":"stale"}));
    assert_eq!(fs::read_to_string(&file).unwrap(),"updated");
    for format in ["zip","7z"] {
        for (i,password) in ["","secret"].into_iter().enumerate(){
            let name=format!("edit-{i}.{format}");
            call(json!({"op":"archive_create","path":p,"name":name,"paths":[file],"password":password}));
            let archive=p.join(&name);
            if format=="7z"&&!password.is_empty(){
                // Tiny archives used to be able to fall back to a plaintext header.
                assert!(sevenz_rust::Archive::open(&archive).is_err());
            }
            let credential=if password.is_empty(){"unused-password"}else{password};
            call(json!({"op":"archive_edit","action":"rename","path":archive,"member":"notes.txt","name":"changed.txt","password":credential}));
            let data=call(json!({"op":"archive_list","path":archive,"password":password}));
            assert_eq!(data["items"][0]["encrypted"],!password.is_empty());
            if password.is_empty(){call(json!({"op":"archive_test","path":archive}));}
            else{
                fails(json!({"op":"archive_test","path":archive,"password":"wrong"}));
                if format=="7z"{assert!(sevenz_rust::Archive::open(&archive).is_err());}
            }
        }
    }
}

#[test]
fn picker_direct_serialization_preserves_contract(){
    let _guard=PICKER_TEST_MUTEX.lock().unwrap();
    let dir=tempfile::tempdir().unwrap();let root=dir.path().canonicalize().unwrap();
    let name=if cfg!(windows){"Madan café.txt"}else{"Madan \"café\".txt"};
    let path=root.join(name);
    fs::write(&path,b"abc").unwrap();
    let mut req=json!({"op":"picker_begin","root":root,"path":root,"index_roots":[root],"session":"serialization-test","generation":1,"query":"","mime_types":["*/*"]});
    let direct=call(req.clone());
    assert_eq!(direct["items"][0]["name"],name);
    assert_eq!(direct["items"][0]["path"],path.to_string_lossy().as_ref());
    assert_eq!(direct["items"][0]["size"],3);
    assert_eq!(direct["items"][0]["mime"],"text/plain");
    assert_eq!(direct["next_offset"],1);
    req["generation"]=json!(2);req["query"]=json!("MADAN");req["indexed"]=json!(true);req["scope_all"]=json!(true);req["recursive"]=json!(true);
    let indexed=call(req.clone());
    assert_eq!(indexed["items"],direct["items"]);
    assert_eq!(indexed["total"],1);
    assert_eq!(indexed["next_offset"],1);
    assert_eq!(indexed["indexing"],false);
    call(json!({"op":"picker_cancel","session":"serialization-test","generation":2}));
    fails(json!({"op":"picker_page","session":"serialization-test","generation":2,"offset":0}));
}

#[test]
fn apk_and_apks_remain_readable_archives(){
    let root=tempfile::tempdir().unwrap();let p=root.path();
    for ext in ["apk","apks"]{
        let archive=p.join(format!("package.{ext}"));
        let mut zip=zip::ZipWriter::new(fs::File::create(&archive).unwrap());
        zip.start_file("base.apk",zip::write::SimpleFileOptions::default()).unwrap();
        zip.write_all(b"dummy archive member").unwrap();zip.finish().unwrap();
        assert_eq!(call(json!({"op":"archive_browse","path":archive}))["total"],1);
        call(json!({"op":"archive_test","path":archive}));
        let name=format!("extract-{ext}");
        call(json!({"op":"archive_extract","path":archive,"destination":p,"name":name}));
        assert_eq!(fs::read(p.join(name).join("base.apk")).unwrap(),b"dummy archive member");
    }
}

#[test]
fn split_manifest_detects_missing_tail_extra_and_corruption(){
    let root=tempfile::tempdir().unwrap();let p=root.path();
    let src=p.join("bytes");fs::write(&src,b"abcdefghij").unwrap();
    call(json!({"op":"split","path":src,"bytes":4}));
    let parts=p.join("bytes.parts");let first=parts.join("bytes.001");let tail=parts.join("bytes.003");
    fs::remove_file(&tail).unwrap();
    fails(json!({"op":"join","path":first}));assert!(!parts.join("bytes").exists());
    fs::write(&tail,b"ij").unwrap();
    fs::write(parts.join("bytes.004"),b"x").unwrap();
    fails(json!({"op":"join","path":first}));
    fs::remove_file(parts.join("bytes.004")).unwrap();
    fs::write(&first,b"xxxx").unwrap();
    fails(json!({"op":"join","path":first}));
    fs::write(&first,b"abcd").unwrap();
    let joined=call(json!({"op":"join","path":first}));
    assert_eq!(joined["verified"],true);assert_eq!(fs::read(parts.join("bytes")).unwrap(),b"abcdefghij");
    fs::remove_file(parts.join("bytes")).unwrap();
    fs::remove_file(parts.join("bytes.rift-split.json")).unwrap();
    fails(json!({"op":"join","path":first}));
    assert_eq!(call(json!({"op":"join","path":first,"allow_unverified":true}))["verified"],false);
    let empty=p.join("empty");fs::write(&empty,b"").unwrap();call(json!({"op":"split","path":empty,"bytes":4}));
    assert_eq!(call(json!({"op":"join","path":p.join("empty.parts/empty.001")}))["bytes"],0);
}
#[test]
fn overlapping_batch_paths_are_processed_once(){
    let root=tempfile::tempdir().unwrap();let p=root.path();let src=p.join("source");let dst=p.join("destination");
    fs::create_dir_all(src.join("nested")).unwrap();fs::create_dir(&dst).unwrap();
    let f=src.join("nested/a");fs::write(&f,b"x").unwrap();
    let moved=call(json!({"op":"move","paths":[f,src],"path":dst}));assert_eq!(moved["count"],1);assert_eq!(moved["failures"],json!([]));
    assert!(!src.exists());assert_eq!(fs::read(dst.join("source/nested/a")).unwrap(),b"x");
    let deleted=call(json!({"op":"delete","paths":[dst.join("source"),dst.join("source/nested/a")]}));
    assert_eq!(deleted["count"],1);assert_eq!(deleted["failures"],json!([]));
}
#[cfg(target_os="linux")]
#[test]
fn cross_volume_move_copies_but_retains_original(){
    use std::os::unix::fs::MetadataExt;
    let root=tempfile::tempdir().unwrap();let dst=tempfile::tempdir_in("/dev/shm").unwrap();
    assert_ne!(fs::metadata(root.path()).unwrap().dev(),fs::metadata(dst.path()).unwrap().dev());
    let src=root.path().join("source");fs::create_dir(&src).unwrap();fs::write(src.join("data"),b"important").unwrap();
    let result=call(json!({"op":"move","paths":[src],"path":dst.path()}));
    assert_eq!(result["count"],1);assert_eq!(result["retained"],json!([src]));assert_eq!(result["failures"],json!([]));
    assert_eq!(fs::read(src.join("data")).unwrap(),b"important");
    assert_eq!(fs::read(dst.path().join("source/data")).unwrap(),b"important");
}

#[cfg(target_os="linux")]
#[test]
fn cross_volume_move_does_not_lose_acknowledged_concurrent_writes(){
    use std::{thread,time::{Duration,Instant}};
    let root=tempfile::tempdir().unwrap();let dst=tempfile::tempdir_in("/dev/shm").unwrap();
    let source=root.path().join("source");fs::create_dir(&source).unwrap();
    for i in 0..1000{fs::write(source.join(format!("file-{i:04}")),vec![42u8;1024]).unwrap();}
    let writer_source=source.clone();let writer_dst=dst.path().to_owned();
    let writer=thread::spawn(move||{
        let deadline=Instant::now()+Duration::from_secs(5);
        while Instant::now()<deadline{
            if fs::read_dir(&writer_dst).unwrap().any(|e|e.unwrap().file_name().to_string_lossy().starts_with(".rift-copy-")){
                fs::write(writer_source.join("new-after-enumeration"),b"acknowledged late write").unwrap();
                fs::write(writer_source.join("file-0000"),b"acknowledged modification").unwrap();
                fs::rename(writer_source.join("file-0999"),writer_source.join("renamed-by-writer")).unwrap();
                return;
            }
            thread::sleep(Duration::from_micros(100));
        }
        panic!("Did not observe transfer staging");
    });
    let outcome=call(json!({"op":"move","paths":[source],"path":dst.path()}));writer.join().unwrap();
    assert_eq!(fs::read(source.join("new-after-enumeration")).unwrap(),b"acknowledged late write");
    assert_eq!(fs::read(source.join("file-0000")).unwrap(),b"acknowledged modification");
    assert_eq!(fs::read(source.join("renamed-by-writer")).unwrap(),vec![42u8;1024]);
    assert!(outcome["count"]==0||outcome["retained"]==json!([source]));
}
#[cfg(unix)]
#[test]
fn batch_failure_reports_committed_and_failed_paths(){
    let root=tempfile::tempdir().unwrap();let p=root.path();
    let first=p.join("first");fs::write(&first,b"success").unwrap();
    let second=p.join("second");fs::create_dir(&second).unwrap();
    std::os::unix::fs::symlink(&first,second.join("link")).unwrap();
    let dst=p.join("destination");fs::create_dir(&dst).unwrap();
    let outcome=call(json!({"op":"copy","paths":[first,second],"path":dst}));
    assert_eq!(outcome["count"],1);assert_eq!(outcome["committed"],json!([first]));
    assert_eq!(outcome["failures"].as_array().unwrap().len(),1);
    assert_eq!(outcome["failures"][0]["path"],json!(second));
    assert_eq!(fs::read(dst.join("first")).unwrap(),b"success");assert!(!dst.join("second").exists());
}

#[test]
fn listing_generation_has_stable_pages_and_is_cancellable(){
    let root=tempfile::tempdir().unwrap();let p=root.path();
    for i in 0..400{fs::write(p.join(format!("doc-{i:04}.txt")),b"x").unwrap();}
    let first=call(json!({"op":"list","path":p,"sort":"name","snapshot_id":"list-test-immutable"}));
    assert_eq!(first["total"],400);assert_eq!(first["next_offset"],180);
    fs::write(p.join("AAA-new.txt"),b"new").unwrap();
    let next=call(json!({"op":"snapshot_page","snapshot_id":"list-test-immutable","offset":180}));
    assert_eq!(next["total"],400);assert_eq!(next["items"][0]["name"],"doc-0180.txt");
    assert_eq!(first["items"][179]["name"],"doc-0179.txt");
    let denied:Value=serde_json::from_str(&dispatch(&json!({"op":"snapshot_page","snapshot_id":"list-test-immutable","offset":180}).to_string(),true)).unwrap();
    assert_eq!(denied["ok"],false);
    call(json!({"op":"snapshot_cancel","snapshot_id":"list-test-immutable"}));
    fails(json!({"op":"snapshot_page","snapshot_id":"list-test-immutable","offset":180}));
    fails(json!({"op":"list","path":p,"snapshot_id":"list-test-immutable"}));
    let fresh=call(json!({"op":"list","path":p,"snapshot_id":"list-test-fresh"}));
    assert_eq!(fresh["total"],401);assert_eq!(fresh["items"][0]["name"],"AAA-new.txt");
}
#[test]
fn recent_snapshot_and_archive_virtual_pages_are_stable(){
    let root=tempfile::tempdir().unwrap();let p=root.path();let dir=p.join("files");fs::create_dir(&dir).unwrap();
    for i in 0..190{fs::write(dir.join(format!("member-{i:04}.txt")),b"a").unwrap();}
    let recents=call(json!({"op":"search_tree","path":dir,"category":"recent","sort":"name","snapshot_id":"recent-test"}));
    assert_eq!(recents["total"],190);assert_eq!(call(json!({"op":"snapshot_page","snapshot_id":"recent-test","offset":180}))["items"].as_array().unwrap().len(),10);
    call(json!({"op":"archive_create","path":p,"name":"archive.zip","paths":[dir]}));
    let first=call(json!({"op":"archive_browse","path":p.join("archive.zip"),"prefix":"files","snapshot_id":"archive-test"}));
    assert_eq!(first["total"],190);assert_eq!(call(json!({"op":"snapshot_page","snapshot_id":"archive-test","offset":180}))["items"].as_array().unwrap().len(),10);
}
