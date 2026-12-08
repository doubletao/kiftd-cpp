#include "utils/zip_writer.h"
#include <array>
#include <cstdint>
#include <ctime>
#include <filesystem>
#include <fstream>

namespace fs = std::filesystem;

namespace kiftd {
namespace {
// Store-mode sizes for single entries / offsets are 32-bit in the base format;
// anything at or above this value must move to the ZIP64 extra field.
constexpr uint64_t ZIP64_LIMIT = 0xFFFFFFFFull;

void put16(std::string& b, uint16_t v) {
    b.push_back(static_cast<char>(v & 0xFF));
    b.push_back(static_cast<char>((v >> 8) & 0xFF));
}

void put32(std::string& b, uint32_t v) {
    for (int i = 0; i < 4; ++i) b.push_back(static_cast<char>((v >> (8 * i)) & 0xFF));
}

void put64(std::string& b, uint64_t v) {
    for (int i = 0; i < 8; ++i) b.push_back(static_cast<char>((v >> (8 * i)) & 0xFF));
}

uint32_t crc32_update(uint32_t crc, const unsigned char* data, size_t n) {
    static const auto table = [] {
        std::array<uint32_t, 256> t{};
        for (uint32_t i = 0; i < 256; ++i) {
            uint32_t c = i;
            for (int k = 0; k < 8; ++k) c = (c & 1) ? (0xEDB88320u ^ (c >> 1)) : (c >> 1);
            t[i] = c;
        }
        return t;
    }();
    for (size_t i = 0; i < n; ++i) crc = table[(crc ^ data[i]) & 0xFF] ^ (crc >> 8);
    return crc;
}

void dos_datetime(uint16_t& dos_time, uint16_t& dos_date) {
    std::time_t now = std::time(nullptr);
    std::tm lt{};
#ifdef _WIN32
    localtime_s(&lt, &now);
#else
    localtime_r(&now, &lt);
#endif
    dos_time = static_cast<uint16_t>((lt.tm_hour << 11) | (lt.tm_min << 5) | (lt.tm_sec / 2));
    dos_date = static_cast<uint16_t>(((lt.tm_year - 80) << 9) | ((lt.tm_mon + 1) << 5) | lt.tm_mday);
}

// UTF-8 filename flag (general purpose bit 11)
constexpr uint16_t FLAG_UTF8 = 0x0800;

std::string build_local_header(const std::string& name, uint32_t crc, uint64_t size,
                               uint16_t dos_time, uint16_t dos_date) {
    bool need64 = size >= ZIP64_LIMIT;
    std::string extra;
    if (need64) {
        // ZIP64 extra: uncompressed size, compressed size (both 8 bytes)
        put16(extra, 0x0001);
        put16(extra, 16);
        put64(extra, size);
        put64(extra, size);
    }

    std::string h;
    put32(h, 0x04034b50);
    put16(h, need64 ? 45 : 20);  // version needed to extract
    put16(h, FLAG_UTF8);
    put16(h, 0);  // method: STORE
    put16(h, dos_time);
    put16(h, dos_date);
    put32(h, crc);
    put32(h, need64 ? static_cast<uint32_t>(ZIP64_LIMIT) : static_cast<uint32_t>(size));
    put32(h, need64 ? static_cast<uint32_t>(ZIP64_LIMIT) : static_cast<uint32_t>(size));
    put16(h, static_cast<uint16_t>(name.size()));
    put16(h, static_cast<uint16_t>(extra.size()));
    h += name;
    h += extra;
    return h;
}

struct CentralRecord {
    std::string name;
    uint32_t crc = 0;
    uint64_t size = 0;
    uint64_t local_offset = 0;
    bool is_dir = false;
    uint16_t dos_time = 0;
    uint16_t dos_date = 0;
};

std::string build_central_header(const CentralRecord& r) {
    std::string inner;
    if (r.size >= ZIP64_LIMIT) {
        put64(inner, r.size);  // uncompressed
        put64(inner, r.size);  // compressed (STORE)
    }
    if (r.local_offset >= ZIP64_LIMIT) {
        put64(inner, r.local_offset);
    }

    std::string extra;
    if (!inner.empty()) {
        put16(extra, 0x0001);
        put16(extra, static_cast<uint16_t>(inner.size()));
        extra += inner;
    }

    bool need64 = !inner.empty();
    std::string h;
    put32(h, 0x02014b50);
    put16(h, need64 ? 0x002D : 0x0014);  // version made by: MS-DOS host, 2.0 / 4.5 (zip64)
    put16(h, need64 ? 45 : 20);
    put16(h, FLAG_UTF8);
    put16(h, 0);  // STORE
    put16(h, r.dos_time);
    put16(h, r.dos_date);
    put32(h, r.crc);
    put32(h, r.size >= ZIP64_LIMIT ? static_cast<uint32_t>(ZIP64_LIMIT) : static_cast<uint32_t>(r.size));
    put32(h, r.size >= ZIP64_LIMIT ? static_cast<uint32_t>(ZIP64_LIMIT) : static_cast<uint32_t>(r.size));
    put16(h, static_cast<uint16_t>(r.name.size()));
    put16(h, static_cast<uint16_t>(extra.size()));
    put16(h, 0);  // comment length
    put16(h, 0);  // disk number start
    put16(h, 0);  // internal attributes
    put32(h, r.is_dir ? 0x10 : 0);  // external attributes (MS-DOS directory bit)
    put32(h, r.local_offset >= ZIP64_LIMIT ? static_cast<uint32_t>(ZIP64_LIMIT) : static_cast<uint32_t>(r.local_offset));
    h += r.name;
    h += extra;
    return h;
}

} // namespace

bool write_zip_archive(const std::string& output_path,
                       const std::vector<ZipEntry>& entries,
                       const std::function<bool()>& should_cancel,
                       std::string& error) {
    fs::path out_path(output_path);
    fs::path part_path = output_path + ".part";

    std::error_code ec;
    fs::create_directories(out_path.parent_path(), ec);
    if (ec) {
        error = "cannot create output directory: " + ec.message();
        return false;
    }

    std::ofstream out(part_path.string(), std::ios::out | std::ios::binary | std::ios::trunc);
    if (!out) {
        error = "cannot open output file";
        return false;
    }

    auto cancelled = [&should_cancel] { return should_cancel && should_cancel(); };
    auto fail = [&](const std::string& msg) {
        out.close();
        std::error_code rm_ec;
        fs::remove(part_path, rm_ec);
        error = msg;
        return false;
    };

    uint16_t dos_time = 0, dos_date = 0;
    dos_datetime(dos_time, dos_date);

    std::vector<CentralRecord> records;
    records.reserve(entries.size());

    for (const auto& entry : entries) {
        if (cancelled()) return fail("cancelled");

        CentralRecord rec;
        rec.name = entry.entry_name;
        rec.is_dir = entry.is_dir;
        rec.dos_time = dos_time;
        rec.dos_date = dos_date;

        if (!entry.is_dir && entry.entry_name.empty()) {
            return fail("empty entry name");
        }

        auto pos = out.tellp();
        if (pos < 0) return fail("cannot determine output offset");
        rec.local_offset = static_cast<uint64_t>(pos);

        if (entry.is_dir) {
            if (rec.name.empty() || rec.name.back() != '/') rec.name += '/';
            std::string header = build_local_header(rec.name, 0, 0, dos_time, dos_date);
            out.write(header.data(), static_cast<std::streamsize>(header.size()));
            records.push_back(std::move(rec));
            continue;
        }

        std::error_code size_ec;
        uint64_t size_hint = fs::file_size(entry.source_path, size_ec);
        if (size_ec) {
            return fail("missing file: " + entry.entry_name);
        }

        // Reserve the header layout now; CRC and the exact size are patched in
        // after the payload is copied, so the archive needs no data descriptors.
        std::string header = build_local_header(rec.name, 0, size_hint, dos_time, dos_date);
        out.write(header.data(), static_cast<std::streamsize>(header.size()));

        std::ifstream in(entry.source_path, std::ios::binary);
        if (!in) {
            return fail("cannot read file: " + entry.entry_name);
        }

        uint32_t crc = 0xFFFFFFFFu;
        uint64_t total = 0;
        char buf[65536];
        while (in) {
            in.read(buf, sizeof(buf));
            std::streamsize n = in.gcount();
            if (n <= 0) break;
            if (cancelled()) return fail("cancelled");
            crc = crc32_update(crc, reinterpret_cast<const unsigned char*>(buf), static_cast<size_t>(n));
            out.write(buf, n);
            total += static_cast<uint64_t>(n);
        }
        crc ^= 0xFFFFFFFFu;
        if (!in.eof()) {
            return fail("read error: " + entry.entry_name);
        }
        if (!out) {
            return fail("write error: " + entry.entry_name);
        }

        // If the file crossed the ZIP64 threshold while copying, the reserved
        // header layout would be wrong - refuse rather than emit a corrupt zip.
        if ((total >= ZIP64_LIMIT) != (size_hint >= ZIP64_LIMIT)) {
            return fail("file size changed during archiving: " + entry.entry_name);
        }

        rec.crc = crc;
        rec.size = total;
        records.push_back(std::move(rec));

        // Patch CRC and size in place; a STORE entry keeps the same layout.
        uint32_t size32 = static_cast<uint32_t>(total < ZIP64_LIMIT ? total : ZIP64_LIMIT);
        std::streamoff crc_off = static_cast<std::streamoff>(rec.local_offset) + 14;
        std::streamoff size_off = static_cast<std::streamoff>(rec.local_offset) + 18;
        out.seekp(crc_off, std::ios::beg);
        std::string crc_bytes;
        put32(crc_bytes, crc);
        out.write(crc_bytes.data(), 4);
        out.seekp(size_off, std::ios::beg);
        std::string size_bytes;
        put32(size_bytes, size32);
        out.write(size_bytes.data(), 4);
        out.write(size_bytes.data(), 4);  // compressed size == uncompressed (STORE)

        // ZIP64 entries also carry the real sizes in the extra field
        if (size_hint >= ZIP64_LIMIT) {
            // extra = ID(2) + data size(2) + uncompressed(8) + compressed(8)
            std::streamoff extra_data_off = static_cast<std::streamoff>(rec.local_offset) + 30 +
                                            static_cast<std::streamoff>(rec.name.size()) + 4;
            out.seekp(extra_data_off, std::ios::beg);
            std::string e;
            put64(e, total);
            put64(e, total);
            out.write(e.data(), static_cast<std::streamsize>(e.size()));
        }

        out.seekp(0, std::ios::end);
        if (!out) {
            return fail("cannot patch local header: " + entry.entry_name);
        }
    }

    if (cancelled()) return fail("cancelled");

    auto cd_pos = out.tellp();
    if (cd_pos < 0) return fail("cannot determine central directory offset");
    uint64_t cd_offset = static_cast<uint64_t>(cd_pos);

    std::string central;
    for (const auto& rec : records) {
        central += build_central_header(rec);
    }
    out.write(central.data(), static_cast<std::streamsize>(central.size()));
    uint64_t cd_size = static_cast<uint64_t>(central.size());

    uint64_t count = records.size();
    bool need64_eocd = count >= 0xFFFF || cd_offset >= ZIP64_LIMIT || cd_size >= ZIP64_LIMIT;

    if (need64_eocd) {
        uint64_t eocd64_offset = static_cast<uint64_t>(out.tellp());

        std::string e64;
        put32(e64, 0x06064b50);
        put64(e64, 44);  // size of remaining record
        put16(e64, 0x0014);
        put16(e64, 45);
        put32(e64, 0);  // this disk
        put32(e64, 0);  // disk with central directory
        put64(e64, count);
        put64(e64, count);
        put64(e64, cd_size);
        put64(e64, cd_offset);
        out.write(e64.data(), static_cast<std::streamsize>(e64.size()));

        std::string locator;
        put32(locator, 0x07064b50);
        put32(locator, 0);  // disk with EOCD64
        put64(locator, eocd64_offset);
        put32(locator, 1);  // total disks
        out.write(locator.data(), static_cast<std::streamsize>(locator.size()));
    }

    std::string eocd;
    put32(eocd, 0x06054b50);
    put16(eocd, 0);
    put16(eocd, 0);
    put16(eocd, count >= 0xFFFF ? 0xFFFF : static_cast<uint16_t>(count));
    put16(eocd, count >= 0xFFFF ? 0xFFFF : static_cast<uint16_t>(count));
    put32(eocd, cd_size >= ZIP64_LIMIT ? static_cast<uint32_t>(ZIP64_LIMIT) : static_cast<uint32_t>(cd_size));
    put32(eocd, cd_offset >= ZIP64_LIMIT ? static_cast<uint32_t>(ZIP64_LIMIT) : static_cast<uint32_t>(cd_offset));
    put16(eocd, 0);  // comment length
    out.write(eocd.data(), static_cast<std::streamsize>(eocd.size()));

    out.flush();
    if (!out) {
        return fail("write error while finalizing archive");
    }
    out.close();

    // Windows rename fails when the destination exists; drop any stale archive
    fs::remove(out_path, ec);
    fs::rename(part_path, out_path, ec);
    if (ec) {
        std::error_code rm_ec;
        fs::remove(part_path, rm_ec);
        error = "cannot finalize archive: " + ec.message();
        return false;
    }
    return true;
}

} // namespace kiftd
