// Compare Cargo release profiles using the same deterministic filesystem fixture.
use serde_json::{json, Value};
use std::{fs, path::Path, time::Instant};

fn timed(request: Value) -> (f64, Value) {
    let request = request.to_string();
    let start = Instant::now();
    let response = rift_core::dispatch(&request, false);
    let elapsed = start.elapsed().as_secs_f64() * 1000.0;
    let response: Value = serde_json::from_str(&response).unwrap();
    assert_eq!(response["ok"], true, "{request}: {response}");
    (elapsed, response["data"].clone())
}

fn measure(label: &str, n: usize, warmup: usize, mut f: impl FnMut(usize) -> f64) {
    let mut times: Vec<_> = (0..n + warmup).map(&mut f).skip(warmup).collect();
    times.sort_by(f64::total_cmp);
    println!("{label},{:.4},{:.4},{n}", times[n / 2], times[(n * 95).div_ceil(100) - 1]);
}

fn main() {
    let arg = std::env::args().nth(1).expect("fixture path");
    let root = Path::new(&arg).canonicalize().unwrap();
    let search = root.join("search");
    let flat = root.join("flat");
    let source = root.join("source");
    let output = root.join("output");
    fs::create_dir(&output).unwrap();
    let query = |generation| json!({"op":"picker_begin","root":search,"path":search,
        "index_roots":[search],"session":"profilebench","generation":generation,
        "indexed":true,"scope_all":true,"recursive":true,"include_dirs":true,
        "query":"madan","mime_types":["*/*"],"sort":"name"});
    println!("workload,median_ms,p95_ms,samples");
    measure("cold_search_50k", 15, 3, |i| {
        timed(json!({"op":"index_invalidate"}));
        let (ms, result) = timed(query(i));
        assert_eq!(result["total"], 50);
        ms
    });
    measure("warm_search_50k", 100, 10, |i| {
        let (ms, result) = timed(query(i + 100));
        assert_eq!(result["total"], 50);
        ms
    });
    measure("directory_listing_5k", 40, 5, |_| {
        let (ms, result) = timed(json!({"op":"list","path":flat,"sort":"name"}));
        assert_eq!(result["total"], 5000);
        assert_eq!(result["items"].as_array().unwrap().len(), 180);
        ms
    });
    let archive = output.join("test.zip");
    let create = || json!({"op":"archive_create","path":output,"name":"test.zip",
        "paths":[source],"level":3});
    let extract = || json!({"op":"archive_extract","path":archive,"destination":output,"name":"expanded"});
    measure("zip_compress_8MiB", 10, 2, |_| {
        if archive.exists() { fs::remove_file(&archive).unwrap(); }
        let (ms, _) = timed(create());
        assert!(archive.is_file());
        ms
    });
    measure("zip_list_65_entries", 40, 5, |_| {
        let (ms, result) = timed(json!({"op":"archive_list","path":archive}));
        assert_eq!(result["total"], 65);
        ms
    });
    measure("zip_extract_8MiB", 10, 2, |_| {
        let expanded = output.join("expanded");
        if expanded.exists() { fs::remove_dir_all(&expanded).unwrap(); }
        let (ms, _) = timed(extract());
        for entry in fs::read_dir(&source).unwrap() {
            let entry = entry.unwrap();
            assert_eq!(fs::read(entry.path()).unwrap(),
                fs::read(expanded.join("source").join(entry.file_name())).unwrap());
        }
        ms
    });
    fs::remove_dir_all(output).unwrap();
}
