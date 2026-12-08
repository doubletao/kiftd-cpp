#pragma once
#include <string>
#include <vector>
#include <functional>

namespace kiftd {

// One archive entry. Directory entries carry an entry_name ending with '/'.
struct ZipEntry {
    std::string source_path;   // absolute path on disk (ignored for directories)
    std::string entry_name;    // UTF-8, '/' separated, relative to the archive root
    bool is_dir = false;
};

// Writes `entries` to `output_path` as a STORE-method (uncompressed) ZIP.
// ZIP64 records are emitted automatically when sizes/offsets require them.
// Data is written to output_path + ".part" and renamed only on success.
// `should_cancel` is polled while copying; returning true aborts with an error.
bool write_zip_archive(const std::string& output_path,
                       const std::vector<ZipEntry>& entries,
                       const std::function<bool()>& should_cancel,
                       std::string& error);

} // namespace kiftd
