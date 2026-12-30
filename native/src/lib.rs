//! Original file engine. Android UI and Binder only send typed JSON requests.
use serde_json::{json, Value};
mod advanced;
mod picker;
mod listing;
mod search_index;
use std::{
    collections::HashSet,
    fs::{self, File, Metadata, OpenOptions},
    io::{self, Read, Write},
    path::{Component, Path, PathBuf},
    time::UNIX_EPOCH,
};
type Result<T> = std::result::Result<T, Box<dyn std::error::Error>>;
const MAX_ENTRIES: usize = 50_000;
const MAX_EXPANDED: u64 = 16 * 1024 * 1024 * 1024;
const PAGE: usize = 180;
fn invalid(msg: impl Into<String>) -> Box<dyn std::error::Error> {
    io::Error::new(io::ErrorKind::InvalidInput, msg.into()).into()
}
fn string<'a>(v: &'a Value, key: &str) -> Result<&'a str> {
    v.get(key).and_then(Value::as_str).ok_or_else(|| invalid(format!("Missing {key}")))
}
fn optional<'a>(v: &'a Value, key: &str) -> &'a str {
    v.get(key).and_then(Value::as_str).unwrap_or("")
}
fn basename(name: &str) -> Result<&str> {
    if name.is_empty() || name == "." || name == ".." || name.contains(['/', '\\', '\0']) || name.as_bytes().len() > 255 {
        return Err(invalid("Enter a single valid file or folder name"));
    }
    Ok(name)
}
fn not_link(p: &Path) -> Result<Metadata> {
    let m = fs::symlink_metadata(p)?;
    if m.file_type().is_symlink() || (!m.is_file() && !m.is_dir()) {
        return Err(invalid("Symbolic links and special files are not supported"));
    }
    Ok(m)
}
fn canonical_storage_root(p: &Path) -> bool {
    // Do not expose system partitions or private app storage to privileged callers.
    let mut c = p.components();
    if c.next() != Some(Component::RootDir) || c.next() != Some(Component::Normal("storage".as_ref())) {return false;}
    let Some(Component::Normal(volume)) = c.next() else {return false;};
    let volume = volume.to_string_lossy();
    if volume == "emulated" {
        return matches!(c.next(), Some(Component::Normal(x)) if x.to_string_lossy().chars().all(|a| a.is_ascii_digit()));
    }
    volume.len() == 9 && volume.as_bytes()[4] == b'-' &&
        volume.chars().enumerate().all(|(i,ch)| i == 4 || ch.is_ascii_hexdigit())
}
fn checked(p: &Path, elevated: bool) -> Result<PathBuf> {
    if !p.is_absolute() || p.components().any(|c| matches!(c, Component::ParentDir)) {
        return Err(invalid("Invalid absolute path"));
    }
    let real = p.canonicalize()?;
    not_link(p)?;
    if elevated {
        if !canonical_storage_root(&real) || !canonical_storage_root(p) {
            return Err(invalid("Shizuku is limited to shared storage"));
        }
        // Do not follow a link anywhere under a privileged path.
        if real != p {return Err(invalid("Aliased or symbolic privileged paths are not allowed"));}
    }
    Ok(real)
}
fn required_path(v: &Value, key: &str, elevated: bool) -> Result<PathBuf> {
    checked(Path::new(string(v, key)?), elevated)
}
fn safe_target(parent: &Path, name: &str) -> Result<PathBuf> {
    let p = parent.join(basename(name)?);
    if fs::symlink_metadata(&p).is_ok() {return Err(invalid(format!("Already exists: {name}")));}
    Ok(p)
}
fn mutable_path(p: &Path, elevated: bool) -> Result<()> {
    if p.parent().is_none() || (elevated && !p.parent().map(canonical_storage_root).unwrap_or(false)) {
        return Err(invalid("A storage root cannot be changed"));
    }
    Ok(())
}
fn info(p: &Path, m: &Metadata) -> Value {
    json!({"name":p.file_name().map(|n|n.to_string_lossy()).unwrap_or_default(),
        "path":p.to_string_lossy(),"directory":m.is_dir(),"link":m.file_type().is_symlink(),
        "size":m.len(),"modified":m.modified().ok().and_then(|t|t.duration_since(UNIX_EPOCH).ok()).map(|d|d.as_secs()).unwrap_or(0)})
}
// Keep rows as compact typed data through sorting. Construct JSON only for the
// requested page, avoiding thousands of maps/strings that never cross JNI.
#[derive(Clone)]
struct FileRow {
    path:PathBuf,
    name:String,
    sort_name:String,
    directory:bool,
    link:bool,
    size:u64,
    modified:u64,
    added:u64,
}
impl FileRow {
    fn from_metadata(path:PathBuf,name:String,m:&Metadata)->Self {
        let sort_name=name.to_lowercase();
        let modified=m.modified().ok().and_then(|t|t.duration_since(UNIX_EPOCH).ok()).map(|d|d.as_secs()).unwrap_or(0);
        Self{path,name,sort_name,directory:m.is_dir(),link:m.file_type().is_symlink(),size:m.len(),modified,added:modified}
    }
    fn with_added(mut self,m:&Metadata)->Self {
        self.added=m.created().ok().and_then(|t|t.duration_since(UNIX_EPOCH).ok()).map(|d|d.as_secs()).unwrap_or(self.modified);
        self
    }
    fn into_json(self)->Value {
        json!({"name":self.name,"path":self.path.to_string_lossy(),"directory":self.directory,"link":self.link,"size":self.size,"modified":self.modified,"added":self.added})
    }
}
fn file_page(rows:Vec<FileRow>,v:&Value)->Value {
    file_page_with_metadata(rows,v,false)
}
fn file_page_with_metadata(mut rows:Vec<FileRow>,v:&Value,lazy:bool)->Value {
    let order=optional(v,"sort");
    let compare=|a:&FileRow,b:&FileRow|b.directory.cmp(&a.directory)
        .then_with(||match order{"size"=>b.size.cmp(&a.size),"date"=>b.modified.cmp(&a.modified),"recent"=>b.added.cmp(&a.added),_=>std::cmp::Ordering::Equal})
        .then_with(||a.sort_name.cmp(&b.sort_name)).then_with(||a.path.cmp(&b.path));
    let total=rows.len();let offset=(v["offset"].as_u64().unwrap_or(0) as usize).min(total);
    // Partition around the requested window, then sort only that page. The
    // comparator is a total order so consecutive pages match a full sort.
    let end=offset.saturating_add(PAGE).min(total);
    if offset<end{
        if offset>0{rows.select_nth_unstable_by(offset,&compare);}
        if end<total{rows[offset..].select_nth_unstable_by(end-offset,&compare);}
        rows[offset..end].sort_unstable_by(compare);
    }
    let items=rows.into_iter().skip(offset).take(end-offset).filter_map(|mut row|{
        if lazy{
            let m=fs::symlink_metadata(&row.path).ok()?;
            if m.is_dir()!=row.directory||m.file_type().is_symlink()!=row.link{return None;}
            row.modified=m.modified().ok().and_then(|t|t.duration_since(UNIX_EPOCH).ok()).map(|d|d.as_secs()).unwrap_or(0);
            row.added=row.modified;row.size=m.len();
        }
        Some(row.into_json())
    }).collect::<Vec<_>>();
    json!({"items":items,"total":total,"next_offset":end})
}
fn list(p:&Path,v:&Value,elevated:bool)->Result<Value> {
    let query=optional(v,"query").to_lowercase();
    let hidden=v["hidden"].as_bool().unwrap_or(false);
    let lazy=!elevated&&matches!(optional(v,"sort"),""|"name");
    let mut rows=Vec::new();
    for e in fs::read_dir(p)? {
        if listing::cancelled(v,elevated){return Err(invalid("Listing cancelled"));}
        let e=e?;
        let name=e.file_name().to_string_lossy().into_owned();
        if !hidden&&name.starts_with('.') {continue;}
        let sort_name=name.to_lowercase();
        if !query.is_empty()&&!sort_name.contains(&query){continue;}
        let path=e.path();
        if lazy{
            if let Ok(kind)=e.file_type(){rows.push(FileRow{path,name,sort_name,directory:kind.is_dir(),link:kind.is_symlink(),size:0,modified:0,added:0});}
        }else if let Ok(m)=fs::symlink_metadata(&path){rows.push(FileRow::from_metadata(path,name,&m));}
        if rows.len()>=MAX_ENTRIES{return Err(invalid("Folder has too many entries; use search"));}
    }
    listing::files(rows,v,lazy,elevated,false)
}
fn page(rows: Vec<Value>, v:&Value) -> Value {
    let total = rows.len();
    let offset = (v["offset"].as_u64().unwrap_or(0) as usize).min(total);
    json!({"items":rows.into_iter().skip(offset).take(PAGE).collect::<Vec<_>>(),"total":total})
}
fn paths(v: &Value, elevated: bool) -> Result<Vec<PathBuf>> {
    let a = v["paths"].as_array().ok_or_else(|| invalid("Select files first"))?;
    if a.is_empty() || a.len()>500 {return Err(invalid("Select between 1 and 500 files"));}
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for s in a {
        let p = checked(Path::new(s.as_str().ok_or_else(|| invalid("Invalid path"))?),elevated)?;
        if seen.insert(p.clone()) {out.push(p);}
    }
    Ok(out)
}
// Path::starts_with compares components, not string prefixes. Only selected
// ancestor directories can subsume descendants; canonical paths are checked first.
fn collapse_paths(paths:Vec<PathBuf>)->Vec<PathBuf>{
    let folders:Vec<_>=paths.iter().filter(|p|p.is_dir()).cloned().collect();
    paths.into_iter().filter(|p|!folders.iter().any(|d|d!=p&&p.starts_with(d))).collect()
}
fn walk(p: &Path, relative: &Path, out: &mut Vec<(PathBuf,PathBuf,Metadata)>, depth:usize) -> Result<()> {
    if depth > 100 || out.len() >= MAX_ENTRIES {return Err(invalid("Directory is too large or deeply nested"));}
    let m = not_link(p)?;
    let dir = m.is_dir();
    out.push((p.into(), relative.into(), m));
    if dir {
        for e in fs::read_dir(p)? {
            let e = e?;
            walk(&e.path(), &relative.join(e.file_name()), out, depth+1)?;
        }
    }
    Ok(())
}
fn entries(src: &[PathBuf]) -> Result<Vec<(PathBuf,PathBuf,Metadata)>> {
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for p in src {
        let name = p.file_name().ok_or_else(|| invalid("Cannot select a storage root"))?;
        if !seen.insert(name.to_owned()) {return Err(invalid("Duplicate source name"));}
        walk(p,Path::new(name),&mut out,0)?;
    }
    Ok(out)
}
fn new_file(p:&Path)->Result<File> {Ok(OpenOptions::new().create_new(true).write(true).open(p)?)}
fn copy_one(src:&Path,dst:&Path)->Result<()> {copy_tree(src,dst,false)}
fn copy_tree(src:&Path,dst:&Path,verify:bool)->Result<()> {
    if dst.starts_with(src) {return Err(invalid("Cannot copy a folder into itself"));}
    let mut tree = Vec::new();
    walk(src,Path::new(""),&mut tree,0)?;
    // Work in a new staging folder so a failed copy does not leave partial output.
    let stage = tempfile::Builder::new().prefix(".rift-copy-").tempdir_in(dst.parent().ok_or_else(||invalid("Missing parent"))?)?;
    let payload = stage.path().join("payload");
    for (p,r,m) in tree {
        let dest = if r.as_os_str().is_empty() {payload.clone()} else {payload.join(r)};
        if m.is_dir() {fs::create_dir(&dest)?;}
        else {
            let mut input=File::open(&p)?;
            let mut out=new_file(&dest)?;
            let copied=io::copy(&mut input,&mut out)?;
            if verify {
                out.sync_all()?;
                if copied!=m.len()||fs::metadata(&p)?.len()!=copied||hash_file(&p)?!=hash_file(&dest)?{
                    return Err(invalid("Source changed while copying; originals retained"));
                }
            }
        }
    }
    publish(&payload,dst)?;
    Ok(())
}
fn hash_file(path:&Path)->Result<String>{
    use sha2::{Digest,Sha256};
    let mut input=File::open(path)?;let mut digest=Sha256::new();
    let mut buf=[0u8;64*1024];
    loop{let n=input.read(&mut buf)?;if n==0{break;}digest.update(&buf[..n]);}
    Ok(format!("{:x}",digest.finalize()))
}
// Atomic rename only. There is deliberately NO recursive delete fallback on a
// live source: an open writer can add/modify data after any comparison.
fn rename_noreplace(src:&Path,dst:&Path)->io::Result<()>{
    #[cfg(any(target_os="linux", target_os="android"))]
    {
        use std::{ffi::CString, os::unix::ffi::OsStrExt};
        let a=CString::new(src.as_os_str().as_bytes()).map_err(|_|io::Error::new(io::ErrorKind::InvalidInput,"Invalid source path"))?;
        let b=CString::new(dst.as_os_str().as_bytes()).map_err(|_|io::Error::new(io::ErrorKind::InvalidInput,"Invalid destination path"))?;
        let result=unsafe{libc::syscall(libc::SYS_renameat2,libc::AT_FDCWD,a.as_ptr(),libc::AT_FDCWD,b.as_ptr(),1u32)};
        if result==0{return Ok(());}
        Err(io::Error::last_os_error())
    }
    #[cfg(not(any(target_os="linux", target_os="android")))]
    {let _=(src,dst);Err(io::Error::from_raw_os_error(libc::ENOSYS))}
}
fn publish(src:&Path,dst:&Path)->Result<()> {
    match rename_noreplace(src,dst){
        Ok(())=>return Ok(()),
        Err(err) if matches!(err.raw_os_error(),Some(libc::ENOSYS|libc::EINVAL|libc::EOPNOTSUPP|libc::EACCES|libc::EPERM))=>{},
        Err(err)=>return Err(err.into()),
    }
    // Only completed, app-owned staging objects reach this fallback. Never
    // overwrite a target, and never recursively remove a live user source.
    if not_link(src)?.is_dir(){
        fs::create_dir(dst)?;
        for entry in fs::read_dir(src)?{
            let entry=entry?;let name=entry.file_name();
            if let Err(e)=publish(&entry.path(),&dst.join(name)){
                return Err(io::Error::other(format!("Some staged output was published; check {} before retrying: {e}",dst.display())).into());
            }
        }
        fs::remove_dir(src)?;return Ok(());
    }
    copy_completed_archive(src,dst)?;
    fs::remove_file(src)?;Ok(())
}
// Android shared storage may reject hard links and RENAME_NOREPLACE with
// EACCES/EPERM. A completed archive can still be safely published by exclusive
// creation, without ever replacing an existing destination or leaving partial
// bytes after an I/O failure. The caller's tempfile owns stage cleanup.
fn copy_completed_archive(src:&Path,dst:&Path)->Result<()> {
    let mut input=File::open(src)?;
    let mut out=new_file(dst)?;
    let result=io::copy(&mut input,&mut out).and_then(|_|out.sync_all());
    if let Err(err)=result {drop(out);let _=fs::remove_file(dst);return Err(err.into());}
    drop(out);
    if hash_file(src)?!=hash_file(dst)?{return Err(invalid("Published output failed checksum verification; inspect destination before retrying"));}
    Ok(())
}
fn publish_completed_archive(src:&Path,dst:&Path)->Result<()> {
    match publish(src,dst) {
        Ok(())=>Ok(()),
        Err(err) if err.downcast_ref::<io::Error>().is_some_and(|e|matches!(e.raw_os_error(),Some(libc::EACCES|libc::EPERM)))=>{
            copy_completed_archive(src,dst)
        },
        Err(err)=>Err(err),
    }
}
#[cfg(test)]
mod completed_archive_tests {
    use super::*;
    #[test]
    fn exclusive_fallback_preserves_bytes_and_never_overwrites() {
        let tmp=tempfile::tempdir().unwrap();
        let src=tmp.path().join("stage");let dst=tmp.path().join("archive.zip");
        fs::write(&src,b"complete archive").unwrap();
        copy_completed_archive(&src,&dst).unwrap();
        assert_eq!(fs::read(&dst).unwrap(),b"complete archive");
        fs::write(&src,b"different").unwrap();
        assert!(copy_completed_archive(&src,&dst).is_err());
        assert_eq!(fs::read(&dst).unwrap(),b"complete archive");
        let missing=tmp.path().join("missing");let target=tmp.path().join("not_created.zip");
        assert!(copy_completed_archive(&missing,&target).is_err());
        assert!(!target.exists());
    }
}
fn remove(p:&Path)->Result<()> {
    let m = fs::symlink_metadata(p)?;
    if m.is_dir() && !m.file_type().is_symlink() {fs::remove_dir_all(p)?;} else {fs::remove_file(p)?;}
    Ok(())
}
fn archive_format(p:&Path)->Result<&'static str> {
    let n = p.to_string_lossy().to_lowercase();
    for (suffix,kind) in [(".tar.gz","tgz"),(".tgz","tgz"),(".tar.bz2","tbz2"),(".tbz2","tbz2"),(".tar.xz","txz"),(".txz","txz"),
       (".zip","zip"),(".apk","zip"),(".apks","zip"),(".jar","zip"),(".7z","7z"),(".rar","rar"),(".tar","tar"),(".gz","gz"),(".bz2","bz2"),(".xz","xz")] {
        if n.ends_with(suffix) {return Ok(kind);}
    }
    Err(invalid("Unsupported archive type"))
}
fn safe_member(name:&str)->Result<PathBuf> {
    let name=name.replace('\\',"/");
    if name.starts_with('/') || name.contains('\0') || name.contains(':') || name.split('/').any(|s|s=="..") {
        return Err(invalid("Unsafe archive path"));
    }
    let mut p=PathBuf::new();
    for c in Path::new(&name).components() {
        match c {Component::Normal(x)=>p.push(x),Component::CurDir=>{},_=>return Err(invalid("Unsafe archive path"))}
    }
    if p.as_os_str().is_empty() || p.components().count()>100 {return Err(invalid("Invalid archive member"));}
    Ok(p)
}
struct Extraction<'a> {
    root:Option<&'a Path>,
    bytes:u64,
    count:usize,
    seen:HashSet<PathBuf>,
    selection:Vec<PathBuf>,
    matched:HashSet<PathBuf>,
}
impl<'a> Extraction<'a> {
    fn new(root:Option<&'a Path>)->Self{Self{root,bytes:0,count:0,seen:HashSet::new(),selection:Vec::new(),matched:HashSet::new()}}
    fn claim(&mut self,name:&str,size:u64,dir:bool)->Result<Option<PathBuf>> {
        let relative=safe_member(name)?;
        self.count+=1;
        self.bytes=self.bytes.checked_add(size).ok_or_else(||invalid("Archive expands too far"))?;
        if self.count>MAX_ENTRIES || self.bytes>MAX_EXPANDED {return Err(invalid("Archive exceeds safety limits (50,000 entries / 16 GiB)"));}
        if !self.seen.insert(relative.clone()) {return Err(invalid("Duplicate archive members"));}
        if !self.selection.is_empty() {
            let mut include=false;
            for selected in &self.selection {if relative.starts_with(selected) {self.matched.insert(selected.clone());include=true;}}
            if !include {return Ok(None);}
        }
        if let Some(root)=self.root {
            let p=root.join(relative);
            if dir {fs::create_dir_all(&p)?;return Ok(None);}
            fs::create_dir_all(p.parent().unwrap())?;
            return Ok(Some(p));
        }
        Ok(None)
    }
    fn stream(&mut self,name:&str,size:u64,dir:bool,input:&mut dyn Read)->Result<()> {
        if dir && (name=="." || name=="./") {return Ok(());}
        let target=self.claim(name,size,dir)?;
        if dir {return Ok(());}
        let mut limited=input.take(size.saturating_add(1));
        let actual=if let Some(p)=target {io::copy(&mut limited,&mut new_file(&p)?)?} else {io::copy(&mut limited,&mut io::sink())?};
        if actual!=size {return Err(invalid("Archive member size or integrity mismatch"));}
        Ok(())
    }
}
fn tar_reader(p:&Path,kind:&str)->Result<Box<dyn Read>> {
    let f=File::open(p)?;
    Ok(match kind {
        "tgz"|"gz"=>Box::new(flate2::read::MultiGzDecoder::new(f)),
        "tbz2"|"bz2"=>Box::new(bzip2::read::MultiBzDecoder::new(f)),
        "txz"|"xz"=>Box::new(xz2::read::XzDecoder::new_multi_decoder(f)),
        _=>Box::new(f),
    })
}
fn member(name:&str,size:u64,dir:bool,encrypted:bool)->Value {json!({"name":name,"size":size,"directory":dir,"encrypted":encrypted})}
fn raw_name(p:&Path)->String {
    p.file_stem().unwrap_or_default().to_string_lossy().to_string()
}
fn archive_members(p:&Path,password:&str)->Result<Vec<Value>> {
    let kind=archive_format(p)?;
    let mut rows=Vec::new();
    match kind {
        "zip"=>{
            let mut z=zip::ZipArchive::new(File::open(p)?)?;
            if z.len()>MAX_ENTRIES{return Err(invalid("Too many archive members"));}
            for i in 0..z.len() {
                let f=z.by_index_raw(i)?;
                rows.push(member(f.name(),f.size(),f.is_dir(),f.encrypted()));
            }
        },
        "7z"=>{
            let sr=sevenz_rust::SevenZReader::open(p,password.into())?;
            let archive=sr.archive();
            for (i,e) in archive.files.iter().enumerate() {
                if rows.len()>=MAX_ENTRIES{return Err(invalid("Too many archive members"));}
                let encrypted=archive.stream_map.file_folder_index.get(i).and_then(|i|*i)
                    .and_then(|i|archive.folders.get(i)).is_some_and(|f|f.coders.iter().any(|c|c.decompression_method_id()==sevenz_rust::SevenZMethod::ID_AES256SHA256));
                rows.push(member(e.name(),e.size(),e.is_directory(),encrypted));
            }
        },
        "rar"=>{
            for e in unrar::Archive::with_password(p,&password.as_bytes()).open_for_listing()? {
                let e=e?;
                if rows.len()>=MAX_ENTRIES{return Err(invalid("Too many archive members"));}
                rows.push(member(&e.filename.to_string_lossy(),e.unpacked_size,e.is_directory(),e.is_encrypted()));
            }
        },
        "gz"|"xz"|"bz2"=>rows.push(member(&raw_name(p),0,false,false)),
        _=>{
            let mut ar=tar::Archive::new(tar_reader(p,kind)?);
            for e in ar.entries()? {
                let e=e?;
                if rows.len()>=MAX_ENTRIES{return Err(invalid("Too many archive members"));}
                rows.push(member(&e.path()?.to_string_lossy(),e.size(),e.header().entry_type().is_dir(),false));
            }
        }
    }
    Ok(rows)
}
fn list_archive(p:&Path,password:&str,v:&Value)->Result<Value>{Ok(page(archive_members(p,password)?,v))}
fn read_archive(p:&Path,password:&str,root:Option<&Path>)->Result<()> {
    read_archive_selected(p,password,root,Vec::new())
}
fn read_archive_selected(p:&Path,password:&str,root:Option<&Path>,selection:Vec<PathBuf>)->Result<()> {
    let mut ex=Extraction::new(root);
    ex.selection=selection;
    match archive_format(p)? {
        "zip"=>{
            let mut z=zip::ZipArchive::new(File::open(p)?)?;
            for i in 0..z.len() {
                let enc=z.by_index_raw(i)?.encrypted();
                let mut f=if enc {z.by_index_decrypt(i,password.as_bytes())?} else {z.by_index(i)?};
                if f.is_symlink(){return Err(invalid("Archive contains a symbolic link"));}
                let (name,size,dir)=(f.name().to_owned(),f.size(),f.is_dir());
                ex.stream(&name,size,dir,&mut f)?;
            }
        },
        "7z"=>{
            let mut sr=sevenz_rust::SevenZReader::open(p,password.into())?;
            sr.for_each_entries(|e,r| {
                if e.is_anti_item() {return Err(sevenz_rust::Error::other("7z anti-items are unsupported"));}
                ex.stream(e.name(),e.size(),e.is_directory(),r).map_err(|e|sevenz_rust::Error::other(e.to_string()))?;
                Ok(true)
            })?;
        },
        "rar"=>{
            let mut archive=unrar::Archive::with_password(p,&password.as_bytes()).open_for_processing()?;
            while let Some(header)=archive.read_header()? {
                let e=header.entry();
                let (name,size,dir)=(e.filename.to_string_lossy().into_owned(),e.unpacked_size,e.is_directory());
                let target=ex.claim(&name,size,dir)?;
                if dir {archive=header.skip()?;}
                else if let Some(target)=target {
                    // Stream through UnRAR's test callback, with an exact output bound.
                    // The decoder never creates paths, links or files itself.
                    let (written,next)=header.read_to(&mut new_file(&target)?,size)?;
                    if written!=size{return Err(invalid("RAR member size mismatch"));}
                    archive=next;
                } else {let (written,next)=header.read_to(&mut io::sink(),size)?;if written!=size{return Err(invalid("RAR member size mismatch"));}archive=next;}
            }
        },
        kind @ ("gz"|"bz2"|"xz")=>{
            let mut input=tar_reader(p,kind)?.take(MAX_EXPANDED+1);
            let target=ex.claim(&raw_name(p),0,false)?;
            let n=if let Some(t)=target{io::copy(&mut input,&mut new_file(&t)?)?}else{io::copy(&mut input,&mut io::sink())?};
            if n>MAX_EXPANDED{return Err(invalid("Archive expands past 16 GiB"));}
        },
        kind=>{
            let mut tar=tar::Archive::new(tar_reader(p,kind)?);
            for e in tar.entries()? {
                let mut e=e?;
                let t=e.header().entry_type();
                if !t.is_file() && !t.is_dir(){return Err(invalid("Links and special archive members are not supported"));}
                let (name,size,dir)=(e.path()?.to_string_lossy().into_owned(),e.size(),t.is_dir());
                ex.stream(&name,size,dir,&mut e)?;
            }
            // Read through compressed stream footer for format checksums.
            io::copy(&mut tar.into_inner(), &mut io::sink())?;
        }
    }
    if ex.selection.iter().any(|p|!ex.matched.contains(p)){return Err(invalid("Selected archive member not found"));}
    Ok(())
}
fn tar_write<W:Write>(output:W,tree:&[(PathBuf,PathBuf,Metadata)])->Result<W> {
    let mut tar=tar::Builder::new(output);
    tar.follow_symlinks(false);
    for (p,r,m) in tree {
        if m.is_dir(){tar.append_dir(r,p)?;} else {tar.append_path_with_name(p,r)?;}
    }
    Ok(tar.into_inner()?)
}
fn create_archive(dst:&Path,src:&[PathBuf],password:&str,level:i64)->Result<()> {
    create_archive_with_header(dst,src,password,level,!password.is_empty())
}
fn create_archive_with_header(dst:&Path,src:&[PathBuf],password:&str,level:i64,encrypt_header:bool)->Result<()> {
    if src.iter().any(|p|dst.starts_with(p)){return Err(invalid("Archive cannot be created inside a selected folder"));}
    let kind=archive_format(dst)?;
    if !password.is_empty() && kind!="zip" && kind!="7z" {return Err(invalid("Password protection is available for ZIP and 7z"));}
    let tree=entries(src)?;
    let mut stage=tempfile::Builder::new().prefix(".rift-archive-").tempfile_in(dst.parent().unwrap())?;
    let f=stage.as_file_mut();
    match kind {
        "zip"=>{
            let mut z=zip::ZipWriter::new(f);
            let compression=if level==0{zip::CompressionMethod::Stored}else{zip::CompressionMethod::Deflated};
            for (p,r,m) in &tree {
                let name=r.to_str().ok_or_else(||invalid("Filename is not valid UTF-8"))?;
                let opts=zip::write::SimpleFileOptions::default().compression_method(compression).compression_level(if level==0 {None} else {Some(level.clamp(1,9))}).large_file(m.len()>u32::MAX as u64);
                if m.is_dir() {z.add_directory(name,opts)?;} else {
                    if password.is_empty(){z.start_file(name,opts)?;}else{z.start_file(name,opts.with_aes_encryption(zip::AesMode::Aes256,password))?;}
                    io::copy(&mut File::open(p)?,&mut z)?;
                }
            }
            z.finish()?;
        },
        "7z"=>{
            let mut z=sevenz_rust::SevenZWriter::new(f)?;
            z.set_encrypt_header(encrypt_header&&!password.is_empty());
            // Limit the LZMA2 preset on Android-sized heaps; 7z stores the
            // actual dictionary in the header. The UI exposes Fast / Balanced / High.
            let preset=match level {0..=2=>1,3..=6=>3,_=>5};
            let method=sevenz_rust::lzma::LZMA2Options::with_preset(preset).into();
            let methods=if password.is_empty(){vec![method]}else{vec![sevenz_rust::AesEncoderOptions::new(password.into()).into(),method]};
            z.set_content_methods(methods);
            for (p,r,m) in &tree {
                let e=sevenz_rust::SevenZArchiveEntry::from_path(p,r.to_string_lossy().into_owned());
                if m.is_dir() {z.push_archive_entry::<File>(e,None)?;}else{z.push_archive_entry(e,Some(File::open(p)?))?;}
            }
            z.finish()?;
        },
        "tar"=>{tar_write(f,&tree)?;},
        "tgz"=>{tar_write(flate2::write::GzEncoder::new(f,flate2::Compression::new(level.clamp(0,9) as u32)),&tree)?.finish()?;},
        "tbz2"=>{tar_write(bzip2::write::BzEncoder::new(f,bzip2::Compression::new(level.clamp(1,9) as u32)),&tree)?.finish()?;},
        "txz"=>{tar_write(xz2::write::XzEncoder::new(f,level.clamp(0,6) as u32),&tree)?.finish()?;},
        kind @ ("gz"|"bz2"|"xz")=>{
            if tree.len()!=1 || !tree[0].2.is_file(){return Err(invalid("Single-stream formats require exactly one regular file"));}
            let mut input=File::open(&tree[0].0)?;
            match kind {
                "gz"=>{let mut w=flate2::write::GzEncoder::new(f,flate2::Compression::new(level.clamp(1,9) as u32));io::copy(&mut input,&mut w)?;w.finish()?;},
                "bz2"=>{let mut w=bzip2::write::BzEncoder::new(f,bzip2::Compression::new(level.clamp(1,9) as u32));io::copy(&mut input,&mut w)?;w.finish()?;},
                _=>{let mut w=xz2::write::XzEncoder::new(f,level.clamp(1,6) as u32);io::copy(&mut input,&mut w)?;w.finish()?;},
            }
        },
        _=>return Err(invalid("Choose ZIP, 7z, TAR, TAR.GZ, TAR.BZ2, TAR.XZ, GZ, BZ2 or XZ")),
    }
    stage.as_file().sync_all()?;
    publish_completed_archive(stage.path(),dst).map_err(|e|io::Error::other(format!("Publish completed archive: {e}")))?;
    Ok(())
}
fn execute(v:&Value,elevated:bool)->Result<Value> {
    match string(v,"op")? {
        "index_warm"=>search_index::warm(v,elevated),
        "index_invalidate"=>{search_index::invalidate();Ok(json!({}))},
        "search_tree"=>advanced::search_tree(v,elevated),
        "snapshot_page"=>listing::page(v,elevated),
        "snapshot_cancel"=>listing::cancel(v,elevated),
        "archive_browse"=>advanced::browse(v,elevated),
        "archive_edit"=>advanced::edit(v,elevated),
        "split"=>advanced::split(v,elevated),
        "join"=>advanced::join(v,elevated),
        "read_text"|"write_text"=>advanced::text_file(v,elevated),
        "list"=>list(&required_path(v,"path",elevated)?,v,elevated),
        "stat"=>{let p=required_path(v,"path",elevated)?;Ok(info(&p,&fs::metadata(&p)?))},
        "open"=>{let p=required_path(v,"path",elevated)?;if !p.is_file(){return Err(invalid("Select a file"));}Ok(json!({"path":p}))},
        "mkdir"|"touch"=>{
            let parent=required_path(v,"path",elevated)?;
            let p=safe_target(&parent,string(v,"name")?)?;
            if v["op"]=="mkdir"{fs::create_dir(p)?;} else {new_file(&p)?;}
            Ok(json!({}))
        },
        "rename"=>{
            let p=required_path(v,"path",elevated)?;
            mutable_path(&p,elevated)?;
            let target=safe_target(p.parent().unwrap(),string(v,"name")?)?;
            rename_noreplace(&p,&target).map_err(|e|io::Error::other(format!("Cannot safely rename without an atomic no-replace operation: {e}")))?;
            Ok(json!({}))
        },
        "delete"=>{
            let src=collapse_paths(paths(v,elevated)?);
            for p in &src{mutable_path(p,elevated)?;}
            let mut committed=Vec::new();let mut failures=Vec::new();
            for p in &src{
                match remove(p){Ok(())=>committed.push(p),Err(e)=>failures.push(json!({"path":p,"error":e.to_string()}))}
            }
            Ok(json!({"count":committed.len(),"committed":committed,"failures":failures}))
        },
        "copy"|"move"=>{
            let dst=required_path(v,"path",elevated)?;
            let src=collapse_paths(paths(v,elevated)?);
            let mut plan=Vec::new();
            let mut names=HashSet::new();
            for p in &src {
                if v["op"]=="move" {mutable_path(p,elevated)?;}
                let name=p.file_name().and_then(|s|s.to_str()).ok_or_else(||invalid("Invalid source name"))?;
                if !names.insert(name){return Err(invalid("Duplicate source name"));}
                let dest=safe_target(&dst,name)?;
                if dest.starts_with(p){return Err(invalid("Cannot copy or move into itself"));}
                plan.push((p,dest));
            }
            let mut committed=Vec::new();let mut retained=Vec::new();let mut failures=Vec::new();
            for (p,d) in plan {
                let result=if v["op"]=="move" {
                    match rename_noreplace(p,&d){
                        Ok(())=>Ok(false),
                        // No atomic move available: preserve the original even
                        // after a verified copy. Another writer may still hold
                        // the original open; deleting it cannot be made safe.
                        Err(e) if matches!(e.raw_os_error(),Some(libc::EXDEV|libc::ENOSYS|libc::EINVAL|libc::EOPNOTSUPP|libc::EACCES|libc::EPERM))=>
                            copy_tree(p,&d,true).map(|_|true),
                        Err(e)=>Err(e.into()),
                    }
                } else {copy_one(p,&d).map(|_|false)};
                match result{
                    Ok(keep)=>{committed.push(p);if keep{retained.push(p);}},
                    Err(e)=>failures.push(json!({"path":p,"error":e.to_string()})),
                }
            }
            Ok(json!({"count":committed.len(),"committed":committed,"retained":retained,"failures":failures}))
        },
        "archive_list"=>list_archive(&required_path(v,"path",elevated)?,optional(v,"password"),v),
        "archive_test"=>{read_archive(&required_path(v,"path",elevated)?,optional(v,"password"),None)?;Ok(json!({}))},
        "archive_create"=>{
            let parent=required_path(v,"path",elevated)?;
            let dst=safe_target(&parent,string(v,"name")?)?;
            create_archive(&dst,&collapse_paths(paths(v,elevated)?),optional(v,"password"),v["level"].as_i64().unwrap_or(6))?;
            Ok(json!({"path":dst}))
        },
        "archive_extract"=>{
            let p=required_path(v,"path",elevated)?;
            let parent=required_path(v,"destination",elevated)?;
            let dst=safe_target(&parent,string(v,"name")?)?;
            let stage=tempfile::Builder::new().prefix(".rift-extract-").tempdir_in(&parent)?;
            read_archive_selected(&p,optional(v,"password"),Some(stage.path()),advanced::member_selection(v)?)?;
            publish(stage.path(),&dst)?;
            Ok(json!({"path":dst}))
        },
        _=>Err(invalid("Unknown file operation")),
    }
}
pub fn dispatch(request:&str,elevated:bool)->String {
    let result=std::panic::catch_unwind(|| -> Result<String> {
        let v:Value=serde_json::from_str(request)?;
        let op=optional(&v,"op");
        // Picker pages return a typed, directly serialized envelope. Other
        // operations retain their existing Value-based response contract.
        if matches!(op,"picker_begin"|"picker_page"|"picker_cancel"|"picker_validate"){return picker::dispatch(&v,elevated);}
        let result=execute(&v,elevated);
        if matches!(op,"mkdir"|"touch"|"rename"|"delete"|"copy"|"move"|"archive_create"|"archive_extract"|"archive_edit"|"split"|"join"|"write_text"){search_index::invalidate();}
        result.map(|data|json!({"ok":true,"data":data}).to_string())
    });
    match result {
        Ok(Ok(v))=>v,
        Ok(Err(e))=>json!({"ok":false,"error":e.to_string()}).to_string(),
        Err(_)=>json!({"ok":false,"error":"Native operation failed unexpectedly"}).to_string()
    }
}
#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_rift_archive_NativeCore_execute(
    mut env:jni::JNIEnv, _class:jni::objects::JClass, request:jni::objects::JString,elevated:jni::sys::jboolean
)->jni::sys::jstring {
    let response=match env.get_string(&request){
        Ok(s)=>dispatch(&String::from(s),elevated!=0),
        Err(_)=>json!({"ok":false,"error":"Invalid JNI request"}).to_string(),
    };
    env.new_string(response).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_rift_archive_NativeCore_stageFile(
    mut env:jni::JNIEnv, _class:jni::objects::JClass, fd:jni::sys::jint, destination:jni::objects::JString
)->jni::sys::jstring {
    use std::os::fd::FromRawFd;
    // fd ownership is transferred by ParcelFileDescriptor.detachFd().
    let mut source=unsafe{File::from_raw_fd(fd)};
    let result=(||->Result<Value>{
        let dest=PathBuf::from(String::from(env.get_string(&destination)?));
        if !dest.is_absolute(){return Err(invalid("Invalid handoff destination"));}
        let mut target=new_file(&dest)?;
        if let Err(e)=io::copy(&mut source,&mut target){let _=fs::remove_file(&dest);return Err(e.into());}
        Ok(json!({"path":dest}))
    })();
    let value=match result{Ok(v)=>json!({"ok":true,"data":v}),Err(e)=>json!({"ok":false,"error":e.to_string()})};
    env.new_string(value.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_rift_archive_NativeCore_copyFd(
    env:jni::JNIEnv, _class:jni::objects::JClass, source:jni::sys::jint, destination:jni::sys::jint
)->jni::sys::jstring {
    use std::os::fd::FromRawFd;
    // Both descriptor owners are transferred by detachFd; close even on error.
    let mut input=unsafe{File::from_raw_fd(source)};
    let mut output=unsafe{File::from_raw_fd(destination)};
    let value=match (|| -> Result<Value>{
        use sha2::{Digest,Sha256};
        let mut digest=Sha256::new();let mut bytes=0u64;let mut buf=[0u8;128*1024];
        loop{let n=input.read(&mut buf)?;if n==0{break;}output.write_all(&buf[..n])?;digest.update(&buf[..n]);bytes+=n as u64;}
        output.flush()?;
        Ok(json!({"ok":true,"data":{"bytes":bytes,"sha256":format!("{:x}",digest.finalize())}}))
    })(){Ok(v)=>v,Err(e)=>json!({"ok":false,"error":e.to_string()})};
    env.new_string(value.to_string()).map(|s|s.into_raw()).unwrap_or(std::ptr::null_mut())
}

/// Open a regular file or directory from / without following symlinks.
/// Anchored openat descriptors close the pathname-check/open race.
#[cfg(any(target_os="android",all(test,target_os="linux")))]
fn open_path_nofollow(path:&Path,directory:bool)->Result<File>{
    use std::{ffi::CString,os::fd::{AsRawFd,FromRawFd},os::unix::ffi::OsStrExt};
    if !path.is_absolute(){return Err(invalid("Expected absolute file path"));}
    let components:Vec<_>=path.components().collect();
    if components.len()<2||components[0]!=Component::RootDir{return Err(invalid("Invalid file path"));}
    let fd=unsafe{libc::open(c"/".as_ptr(),libc::O_PATH|libc::O_DIRECTORY|libc::O_CLOEXEC)};
    if fd<0{return Err(io::Error::last_os_error().into());}
    let mut dir=unsafe{File::from_raw_fd(fd)};
    for (i,c) in components.iter().enumerate().skip(1){
        let Component::Normal(name)=c else{return Err(invalid("Unsafe file path"));};
        let name=CString::new(name.as_bytes())?;
        let last=i==components.len()-1;
        let flags=if last{libc::O_RDONLY|libc::O_NONBLOCK|libc::O_NOFOLLOW|libc::O_CLOEXEC|if directory{libc::O_DIRECTORY}else{0}}else{libc::O_PATH|libc::O_DIRECTORY|libc::O_NOFOLLOW|libc::O_CLOEXEC};
        let fd=unsafe{libc::openat(dir.as_raw_fd(),name.as_ptr(),flags)};
        if fd<0{return Err(io::Error::last_os_error().into());}
        dir=unsafe{File::from_raw_fd(fd)};
    }
    let metadata=dir.metadata()?;
    if directory&&!metadata.is_dir(){return Err(invalid("Expected a directory"));}
    if !directory&&!metadata.is_file(){return Err(invalid("Expected a regular file"));}
    Ok(dir)
}
#[cfg(any(target_os="android",all(test,target_os="linux")))]
fn open_regular_nofollow(path:&Path)->Result<File>{open_path_nofollow(path,false)}
#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_rift_archive_NativeCore_openReadFd(
    mut env:jni::JNIEnv, _class:jni::objects::JClass, path:jni::objects::JString
)->jni::sys::jint{
    use std::os::fd::IntoRawFd;
    let result=(||->Result<File>{let path=String::from(env.get_string(&path)?);open_regular_nofollow(Path::new(&path))})();
    match result{Ok(f)=>f.into_raw_fd(),Err(e)=>{let _=env.throw_new("java/io/IOException",e.to_string());-1}}
}
#[cfg(target_os="android")]
#[no_mangle]
pub extern "system" fn Java_dev_rift_archive_NativeCore_openDirectoryFd(
    mut env:jni::JNIEnv, _class:jni::objects::JClass, path:jni::objects::JString
)->jni::sys::jint{
    use std::os::fd::IntoRawFd;
    let result=(||->Result<File>{let path=String::from(env.get_string(&path)?);open_path_nofollow(Path::new(&path),true)})();
    match result{Ok(f)=>f.into_raw_fd(),Err(e)=>{let _=env.throw_new("java/io/IOException",e.to_string());-1}}
}
#[cfg(all(test,target_os="linux"))]
mod secure_open_tests{
    use super::*;
    #[test]
    fn rejects_link_components(){
        let dir=tempfile::tempdir().unwrap();let p=dir.path();fs::create_dir(p.join("real")).unwrap();fs::write(p.join("real/data"),b"ok").unwrap();
        std::os::unix::fs::symlink(p.join("real"),p.join("alias")).unwrap();
        std::os::unix::fs::symlink(p.join("real/data"),p.join("link")).unwrap();
        assert!(open_regular_nofollow(&p.join("real/data")).is_ok());assert!(open_regular_nofollow(&p.join("alias/data")).is_err());assert!(open_regular_nofollow(&p.join("link")).is_err());
        assert!(open_path_nofollow(&p.join("real"),true).is_ok());
        assert!(open_path_nofollow(&p.join("alias"),true).is_err());
        assert!(open_path_nofollow(&p.join("real/data"),true).is_err());
        assert!(open_regular_nofollow(&p.join("real")).is_err());
    }
}
