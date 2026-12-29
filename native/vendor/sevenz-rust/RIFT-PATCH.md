Upstream: sevenz-rust 0.6.1 (crates.io), see LICENSE.
Rift patch: in write_file_anti_items, write anti flags only for actual anti-items.
The upstream inversion set anti flags on normal empty-stream entries, including directories.
This change makes created archives interoperable rather than relying on a reader-side workaround.
