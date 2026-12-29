Upstream: unrar 0.5.8 (crates.io), MIT/Apache-2.0. See upstream license files.
Rift adds read_to, a bounded streaming decoder through the official UnRAR data callback.
It prevents the decoder from independently creating filesystem paths and avoids buffering complete entries.
