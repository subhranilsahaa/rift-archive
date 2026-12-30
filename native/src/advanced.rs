//! Virtual archive directories and bounded, transactional file operations.
use super::*;
use std::collections::BTreeMap;

pub(super) fn sorted(rows:Vec<Value>,v:&Value,elevated:bool)->Result<Value> {
    // Precompute normalized sort keys once per entry, not per comparison.
    let mut rows:Vec<_>=rows.into_iter().map(|row|{
        let key=row["name"].as_str().unwrap_or("").to_lowercase();
        let directory=row["directory"].as_bool().unwrap_or(false);
        let size=row["size"].as_u64().unwrap_or(0);
        let date=row["modified"].as_u64().unwrap_or(0);
        (directory,key,size,date,row)
    }).collect();
    let order=optional(v,"sort");
    rows.sort_unstable_by(|a,b|b.0.cmp(&a.0)
        .then_with(||match order{"size"=>b.2.cmp(&a.2),"date"=>b.3.cmp(&a.3),_=>std::cmp::Ordering::Equal})
        .then_with(||a.1.cmp(&b.1)).then_with(||a.4["path"].as_str().cmp(&b.4["path"].as_str())));
    listing::virtual_rows(rows.into_iter().map(|r|r.4).collect(),v,elevated)
}
pub(super) fn member_selection(v:&Value)->Result<Vec<PathBuf>>{
    let Some(a)=v.get("members") else{return Ok(Vec::new())};
    let a=a.as_array().ok_or_else(||invalid("Invalid member selection"))?;
    if a.is_empty()||a.len()>500{return Err(invalid("Select between 1 and 500 archive members"));}
    a.iter().map(|x|safe_member(x.as_str().ok_or_else(||invalid("Invalid member"))?)).collect()
}
pub(super) fn browse(v:&Value,elevated:bool)->Result<Value>{
    let p=required_path(v,"path",elevated)?;
    let prefix=if optional(v,"prefix").is_empty(){PathBuf::new()}else{safe_member(optional(v,"prefix"))?};
    let mut rows=BTreeMap::<PathBuf,Value>::new();
    let q=optional(v,"query").to_lowercase();
    for m in archive_members(&p,optional(v,"password"))? {
        let raw=string(&m,"name")?;
        if raw=="."||raw=="./"{continue;}
        let rel=safe_member(raw)?;
        let Ok(rem)=rel.strip_prefix(&prefix) else{continue};
        let mut parts=rem.components();
        let Some(first)=parts.next() else{continue};
        let name=first.as_os_str().to_string_lossy();
        if !name.to_lowercase().contains(&q){continue;}
        let virtual_path=prefix.join(first.as_os_str());
        let nested=parts.next().is_some();
        let directory=nested||m["directory"].as_bool().unwrap_or(false);
        let row=json!({"name":name,"path":virtual_path,"directory":directory,"size":if directory{0}else{m["size"].as_u64().unwrap_or(0)},"encrypted":m["encrypted"],"modified":0});
        if let Some(existing)=rows.get(&virtual_path){if existing["directory"]!=directory{return Err(invalid("Conflicting archive paths"));}}
        rows.insert(virtual_path,row);
    }
    sorted(rows.into_values().collect(),v,elevated)
}
pub(super) fn search_tree(v:&Value,elevated:bool)->Result<Value>{
    if v["indexed"].as_bool().unwrap_or(false){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let search_index::SearchResult{rows,truncated,indexing,scanned}=search_index::query(v,elevated,&cancel)?;
        if !indexing&&v["snapshot_id"].as_str().is_some(){
            if matches!(optional(v,"sort"),""|"name"){return listing::indexed(rows,v,elevated,truncated);}
            return listing::files(rows.iter().filter_map(|r|r.hydrate()).collect(),v,false,elevated,truncated);
        }
        let mut result=if matches!(optional(v,"sort"),""|"name"){
            let total=rows.len();let offset=v["offset"].as_u64().unwrap_or(0).min(total as u64) as usize;
            let (page,next)=search_index::materialize_page(&rows,offset,PAGE,&cancel)?;
            json!({"items":page.into_iter().map(FileRow::into_json).collect::<Vec<_>>(),"total":total,"next_offset":next})
        }else{file_page(rows.iter().filter_map(|r|r.hydrate()).collect(),v)};
        result["truncated"]=json!(truncated);result["indexing"]=json!(indexing);result["scanned"]=json!(scanned);return Ok(result);
    }

    let base=required_path(v,"path",elevated)?;
    let mut bases=vec![base];
    if optional(v,"category")=="recent"{if let Some(roots)=v["roots"].as_array(){if roots.len()>16{return Err(invalid("Too many storage volumes"));}for root in roots{let p=checked(Path::new(root.as_str().ok_or_else(||invalid("Invalid storage root"))?),elevated)?;if !bases.contains(&p){bases.push(p);}}}}
    let query=optional(v,"query").to_lowercase();
    let cat=optional(v,"category");
    let hidden=v["hidden"].as_bool().unwrap_or(false);
    let mut stack=bases.into_iter().map(|base|(base,0usize)).collect::<Vec<_>>();
    let mut rows=Vec::new();let mut visited=0;let mut truncated=false;
    'scan: while let Some((dir,depth))=stack.pop(){
        if depth>=100{truncated=true;continue;}
        let Ok(entries)=fs::read_dir(dir) else{continue};
        for e in entries.flatten(){
            if listing::cancelled(v,elevated){return Err(invalid("Listing cancelled"));}
            visited+=1;if visited>MAX_ENTRIES{truncated=true;break 'scan;}
            let p=e.path();let name=e.file_name().to_string_lossy().into_owned();
            if !hidden&&name.starts_with('.') {continue;}
            let Ok(m)=fs::symlink_metadata(&p) else{continue};
            if m.file_type().is_symlink(){continue;}
            if m.is_dir(){stack.push((p.clone(),depth+1));}
            let ext=p.extension().and_then(|s|s.to_str()).unwrap_or("").to_lowercase();
            let matches=match cat{
                "images"=>m.is_file()&&["jpg","jpeg","png","webp","gif","heic","avif","bmp","svg"].contains(&ext.as_str()),
                "video"=>m.is_file()&&["mp4","mkv","webm","mov","avi","3gp"].contains(&ext.as_str()),
                "audio"=>m.is_file()&&["mp3","flac","wav","m4a","aac","ogg","opus"].contains(&ext.as_str()),
                "documents"=>m.is_file()&&["pdf","txt","md","doc","docx","xls","xlsx","ppt","pptx","odt","epub","csv"].contains(&ext.as_str()),
                "archives"=>m.is_file()&&archive_format(&p).is_ok(),
                "recent"=>m.is_file(),
                _=>true
            };
            if matches&&name.to_lowercase().contains(&query){let row=FileRow::from_metadata(p,name,&m);rows.push(if cat=="recent"{let mut row=row.with_added(&m);if let Some(added)=row.path.to_str().and_then(|p|v["added_dates"].get(p)).and_then(Value::as_u64){row.added=row.added.max(added);}row}else{row});}
        }
    }
    let mut recent=v.clone();if cat=="recent"&&optional(v,"sort").is_empty(){recent["sort"]=json!("recent");}listing::files(rows,&recent,false,elevated,truncated)
}
fn backup(p:&Path)->Result<PathBuf>{
    // Original remains untouched until a complete replacement and backup exist.
    for n in 1..=999{
        let name=format!("{}.rift-backup-{n}",p.file_name().ok_or_else(||invalid("Missing name"))?.to_string_lossy());
        let dst=p.with_file_name(name);
        if fs::symlink_metadata(&dst).is_ok(){continue;}
        copy_one(p,&dst)?; File::open(&dst)?.sync_all()?;return Ok(dst);
    }
    Err(invalid("Too many backups"))
}
pub(super) fn edit(v:&Value,elevated:bool)->Result<Value>{
    if elevated{return Err(invalid("Edit archives in local storage"));}
    let p=required_path(v,"path",false)?;
    let ext=p.extension().and_then(|s|s.to_str()).unwrap_or("").to_lowercase();
    if ext!="zip"&&ext!="7z"{return Err(invalid("Editing is supported for ZIP and 7z only"));}
    let pass=optional(v,"password");
    let members=archive_members(&p,pass)?;
    // Password entry is a credential for reading, not permission to change
    // encryption. Detect the original 7z header policy independently.
    let encrypted=members.iter().any(|m|m["encrypted"]==true);
    if encrypted&&pass.is_empty(){return Err(invalid("Enter the archive password before editing"));}
    if encrypted&&members.iter().any(|m|m["directory"]!=true&&m["size"].as_u64().unwrap_or(0)>0&&m["encrypted"]!=true){
        return Err(invalid("Editing mixed encrypted/unencrypted archives is not supported; extract or create a new archive instead"));
    }
    let header_encrypted=ext=="7z"&&!pass.is_empty()&&sevenz_rust::Archive::open(&p).is_err();
    // Conservative workspace estimate: decoded files, replacement and original
    // backup (plus small header overhead). Actual codec size can still vary.
    #[cfg(any(target_os="linux",target_os="android"))]
    {
        use std::{ffi::CString,os::unix::ffi::OsStrExt};
        let expanded=members.iter().fold(0u64,|acc,m|acc.saturating_add(m["size"].as_u64().unwrap_or(0)));
        let added=if string(v,"action")?=="add"{entries(&paths(v,false)?)?.iter().fold(0u64,|acc,(_,_,m)|if m.is_file(){acc.saturating_add(m.len())}else{acc})}else{0};
        let estimate=expanded.saturating_add(added).saturating_mul(2).saturating_add(fs::metadata(&p)?.len()).saturating_add(1024*1024);
        let parent=CString::new(p.parent().unwrap().as_os_str().as_bytes())?;
        let mut stat=std::mem::MaybeUninit::<libc::statvfs>::uninit();
        if unsafe{libc::statvfs(parent.as_ptr(),stat.as_mut_ptr())}==0{
            let stat=unsafe{stat.assume_init()};
            let available=(stat.f_bavail as u64).saturating_mul(stat.f_frsize as u64);
            if available<estimate{return Err(invalid("Not enough free space to safely rebuild this archive and retain its backup"));}
        }
    }
    let output_pass=if encrypted||header_encrypted{pass}else{""};
    let workspace=v.get("workspace").and_then(Value::as_str).map(PathBuf::from);
    #[cfg(target_os="android")]
    if workspace.is_none(){return Err(invalid("Private archive workspace required"));}
    let stage=tempfile::Builder::new().prefix(".rift-edit-").tempdir_in(workspace.as_deref().unwrap_or(p.parent().unwrap()))?;
    let workspace=stage.path().join("contents");fs::create_dir(&workspace)?;
    read_archive(&p,pass,Some(&workspace))?;
    match string(v,"action")?{
        "delete"=>{for rel in member_selection(v)?{let target=workspace.join(rel);not_link(&target)?;remove(&target)?;}},
        "rename"=>{let rel=safe_member(string(v,"member")?)?;let src=workspace.join(rel);not_link(&src)?;let dst=safe_target(src.parent().unwrap(),string(v,"name")?)?;publish(&src,&dst)?;},
        "add"=>{let dest=if optional(v,"prefix").is_empty(){workspace.clone()}else{workspace.join(safe_member(optional(v,"prefix"))?)};not_link(&dest)?;for src in paths(v,false)?{let name=src.file_name().and_then(|x|x.to_str()).ok_or_else(||invalid("Invalid filename"))?;copy_one(&src,&safe_target(&dest,name)?)?;}},
        _=>return Err(invalid("Unknown archive edit")),
    }
    let sources=fs::read_dir(&workspace)?.map(|e|e.map(|x|x.path())).collect::<std::io::Result<Vec<_>>>()?;
    // Keep empty ZIP archives valid, including when the final member is deleted.
    let replacement=stage.path().join(format!("replacement.{ext}"));
    create_archive_with_header(&replacement,&sources,output_pass,6,header_encrypted)?;
    read_archive(&replacement,output_pass,None)?;
    let mut staged=tempfile::NamedTempFile::new_in(p.parent().unwrap())?;
    io::copy(&mut File::open(&replacement)?,staged.as_file_mut())?;
    staged.as_file().sync_all()?;
    if hash_file(&replacement)?!=hash_file(staged.path())?{return Err(invalid("Replacement verification failed"));}
    let saved=backup(&p)?;
    fs::rename(staged.path(),&p)?;
    Ok(json!({"path":p,"backup":saved}))
}
// A Rift split set is self-verifying. External raw sets remain supported only
// after an explicit acknowledgement that a missing final part is unknowable.
pub(super) fn split(v:&Value,elevated:bool)->Result<Value>{
    use sha2::{Digest,Sha256};
    let p=required_path(v,"path",elevated)?;
    let n=v["bytes"].as_u64().ok_or_else(||invalid("Missing part size"))?;
    if n<1||!p.is_file(){return Err(invalid("Choose a file and valid part size"));}
    let initial=fs::metadata(&p)?;let len=initial.len();let count=len.div_ceil(n).max(1);
    if count>999{return Err(invalid("Maximum 999 parts"));}
    let parent=p.parent().unwrap();
    let base=p.file_name().and_then(|x|x.to_str()).ok_or_else(||invalid("Invalid filename"))?;
    let dst=safe_target(parent,&format!("{base}.parts"))?;
    let stage=tempfile::Builder::new().prefix(".rift-split-").tempdir_in(parent)?;
    let mut input=File::open(&p)?;let mut whole=Sha256::new();let mut parts=Vec::new();let mut buf=[0u8;64*1024];
    let mut total=0u64;
    for i in 1..=count{
        let expected=n.min(len-total);let mut out=new_file(&stage.path().join(format!("{base}.{i:03}")))?;
        let mut part=Sha256::new();let mut read=0u64;
        while read<expected{
            let cap=(expected-read).min(buf.len() as u64) as usize;
            let got=input.read(&mut buf[..cap])?;
            if got==0{return Err(invalid("Source shortened during split"));}
            out.write_all(&buf[..got])?;whole.update(&buf[..got]);part.update(&buf[..got]);read+=got as u64;
        }
        out.sync_all()?;total+=read;
        parts.push(json!({"index":i,"size":read,"sha256":format!("{:x}",part.finalize())}));
    }
    if input.read(&mut buf[..1])?!=0||total!=len||fs::metadata(&p)?.len()!=len||fs::metadata(&p)?.modified().ok()!=initial.modified().ok(){
        return Err(invalid("Source changed during split"));
    }
    let digest=format!("{:x}",whole.finalize());
    if hash_file(&p)?!=digest{return Err(invalid("Source content changed during split"));}
    let manifest=json!({"version":1,"base":base,"size":len,"count":count,"sha256":digest,"parts":parts});
    let mut out=new_file(&stage.path().join(format!("{base}.rift-split.json")))?;
    serde_json::to_writer(&mut out,&manifest)?;out.sync_all()?;drop(out);
    publish(stage.path(),&dst)?;
    Ok(json!({"path":dst,"count":count,"verified":true}))
}
pub(super) fn join(v:&Value,elevated:bool)->Result<Value>{
    use sha2::{Digest,Sha256};
    let p=required_path(v,"path",elevated)?;
    let name=p.file_name().and_then(|x|x.to_str()).ok_or_else(||invalid("Invalid filename"))?;
    let base=name.strip_suffix(".001").ok_or_else(||invalid("Select the first .001 part"))?;
    let parent=p.parent().unwrap();
    let mut parts=BTreeMap::new();
    let prefix=format!("{base}.");
    for e in fs::read_dir(parent)?{let q=e?.path();let n=q.file_name().unwrap().to_string_lossy();if let Some(s)=n.strip_prefix(&prefix){if s.len()==3&&s.bytes().all(|b|b.is_ascii_digit()){let i=s.parse::<usize>()?;if i==0{return Err(invalid("Invalid part number"));}not_link(&q)?;parts.insert(i,q);}}}
    let manifest_path=parent.join(format!("{base}.rift-split.json"));
    let manifest=match fs::symlink_metadata(&manifest_path){
        Ok(m)=>{
            if !m.is_file()||m.file_type().is_symlink()||m.len()>256*1024{return Err(invalid("Invalid split manifest"));}
            let v:Value=serde_json::from_reader(File::open(&manifest_path)?)?;
            if v["version"]!=1||v["base"]!=base{return Err(invalid("Split manifest does not match selected parts"));}
            let count=v["count"].as_u64().filter(|n|*n>=1&&*n<=999).ok_or_else(||invalid("Invalid part count"))? as usize;
            if count!=parts.len()||v["parts"].as_array().map(|a|a.len())!=Some(count){return Err(invalid("Missing or extra split parts"));}
            Some(v)
        },
        Err(e) if e.kind()==io::ErrorKind::NotFound=>{
            if v["allow_unverified"]!=true{return Err(invalid("No Rift manifest. Completeness cannot be verified; explicitly confirm raw join."));}
            None
        },
        Err(e)=>return Err(e.into()),
    };
    let first=fs::metadata(&p)?.len();let last=parts.len();
    if last==0{return Err(invalid("No split parts"));}
    let dst=safe_target(parent,base)?;
    let mut stage=tempfile::Builder::new().prefix(".rift-join-").tempfile_in(parent)?;
    let mut whole=Sha256::new();let mut buf=[0u8;64*1024];let mut total=0u64;
    for i in 1..=last{
        let q=parts.get(&i).ok_or_else(||invalid("Missing split part"))?;
        let m=not_link(q)?;
        if !m.is_file()||m.len()>first||(i<last&&m.len()!=first){return Err(invalid("Inconsistent split part size"));}
        let mut input=File::open(q)?;let mut part=Sha256::new();let mut read=0u64;
        loop{let n=input.read(&mut buf)?;if n==0{break;}
            read=read.checked_add(n as u64).ok_or_else(||invalid("Part size overflow"))?;
            if read>m.len(){return Err(invalid("Split part changed during join"));}
            stage.as_file_mut().write_all(&buf[..n])?;whole.update(&buf[..n]);part.update(&buf[..n]);
        }
        if read!=m.len(){return Err(invalid("Split part changed during join"));}
        if let Some(v)=&manifest{
            let entry=&v["parts"][i-1];
            if entry["index"]!=i||entry["size"]!=read||entry["sha256"]!=format!("{:x}",part.finalize()){
                return Err(invalid(format!("Part {i:03} failed checksum verification")));
            }
        }
        total=total.checked_add(read).ok_or_else(||invalid("Joined size overflow"))?;
    }
    if let Some(v)=&manifest{
        if v["size"]!=total||v["sha256"]!=format!("{:x}",whole.finalize()){return Err(invalid("Joined manifest checksum or size mismatch"));}
    }
    stage.as_file().sync_all()?;publish_completed_archive(stage.path(),&dst)?;
    Ok(json!({"path":dst,"count":last,"verified":manifest.is_some(),"bytes":total}))
}
pub(super) fn text_file(v:&Value,elevated:bool)->Result<Value>{
    let p=required_path(v,"path",elevated)?;
    let m=not_link(&p)?;
    if !m.is_file()||m.len()>262144{return Err(invalid("Text editor supports UTF-8 files up to 256 KiB"));}
    let existing=fs::read_to_string(&p)?;
    if v["op"]=="read_text"{return Ok(json!({"text":existing}));}
    let content=string(v,"text")?;
    if content.len()>262144{return Err(invalid("Text is too large"));}
    let matches=if let Some(expected)=v["original_sha256"].as_str(){
        use sha2::{Sha256,Digest};
        expected.len()==64&&format!("{:x}",Sha256::digest(existing.as_bytes()))==expected
    }else{existing==string(v,"original")?};
    if !matches{return Err(invalid("File changed since opening; reopen it"));}
    let mut stage=tempfile::Builder::new().prefix(".rift-text-").tempfile_in(p.parent().unwrap())?;
    stage.as_file_mut().write_all(content.as_bytes())?;stage.as_file().sync_all()?;
    let saved=backup(&p)?;stage.persist(&p).map_err(|e|e.error)?;
    Ok(json!({"backup":saved}))
}
