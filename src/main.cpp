#include <crow.h>
#include <iostream>
#include <filesystem>
#include <cstring>

#include "config.h"
#include "database.h"
#include "auth.h"
#include "filestore.h"
#include "transcode_manager.h"
#include "live_segmenter.h"
#include "controllers/auth_controller.h"
#include "controllers/folder_controller.h"
#include "controllers/file_controller.h"
#include "controllers/share_controller.h"
#include "controllers/transcode_controller.h"
#include "controllers/play_history_controller.h"
#include "controllers/admin_controller.h"
#include "controllers/user_controller.h"
#include "controllers/sync_controller.h"
#include "utils/sha256.h"

namespace fs = std::filesystem;
using namespace kiftd;

// Clean up orphaned temp files from previous crashed/interrupted uploads
static void cleanup_stale_upload_temps(const std::string& temp_dir) {
    fs::path dir(temp_dir);
    if (!fs::exists(dir)) return;
    int removed = 0;
    std::error_code ec;
    for (auto& entry : fs::directory_iterator(dir, ec)) {
        if (!entry.is_regular_file()) continue;
        auto ext = entry.path().extension().string();
        if (ext == ".crow_stream" || ext == ".upload_data") {
            std::error_code rm_ec;
            fs::remove(entry.path(), rm_ec);
            if (!rm_ec) removed++;
        }
    }
    if (removed > 0) {
        std::cout << "Cleaned up " << removed << " stale upload temp file(s)" << std::endl;
    }
}

static bool validate_protocol_config(const Config& cfg) {
    if (cfg.protocol == "http") return true;
    if (cfg.protocol != "https") {
        std::cerr << "Invalid protocol \"" << cfg.protocol << "\", expected \"http\" or \"https\"" << std::endl;
        return false;
    }
#ifndef CROW_ENABLE_SSL
    std::cerr << "protocol is \"https\" but this build has no SSL support "
              << "(rebuild with -DKIFTD_ENABLE_SSL=ON)" << std::endl;
    return false;
#else
    if (cfg.ssl_cert.empty() || cfg.ssl_key.empty()) {
        std::cerr << "protocol is \"https\" but ssl_cert or ssl_key is not configured" << std::endl;
        return false;
    }
    for (const auto& path : {cfg.ssl_cert, cfg.ssl_key}) {
        if (!fs::is_regular_file(path)) {
            std::cerr << "SSL file not found: " << path << std::endl;
            return false;
        }
    }
    return true;
#endif
}

static void print_usage() {
    std::cout << "kiftd-cpp - lightweight file server\n"
              << "Usage: kiftd [options]\n"
              << "  -p <port>       Server port (default: 8080)\n"
              << "  -d <dir>        Data directory (default: data)\n"
              << "  -w <dir>        Web dist directory (default: web/dist)\n"
              << "  -h              Show this help\n";
}

int main(int argc, char* argv[]) {
    auto& cfg = Config::instance();

    // Parse command line
    for (int i = 1; i < argc; ++i) {
        if (strcmp(argv[i], "-p") == 0 && i + 1 < argc) {
            cfg.port = std::atoi(argv[++i]);
        } else if (strcmp(argv[i], "-d") == 0 && i + 1 < argc) {
            cfg.data_dir = argv[++i];
        } else if (strcmp(argv[i], "-w") == 0 && i + 1 < argc) {
            cfg.web_dir = argv[++i];
        } else if (strcmp(argv[i], "-h") == 0) {
            print_usage();
            return 0;
        }
    }

    if (cfg.web_dir.empty()) {
        cfg.web_dir = "web/dist";
    }

    cfg.load(cfg.data_dir + "/config.json");
    if (!validate_protocol_config(cfg)) {
        return 1;
    }

    // Initialize database
    Database db;
    if (!db.open(cfg.db_path)) {
        std::cerr << "Failed to open database: " << cfg.db_path << std::endl;
        return 1;
    }
    if (!db.init_schema()) {
        std::cerr << "Failed to initialize database schema" << std::endl;
        return 1;
    }

    // Ensure root folder exists
    if (db.get_folder("").id.empty()) {
        Folder root;
        root.id = "";
        root.name = "ROOT";
        root.parent_id = "";
        root.creator = "system";
        db.create_folder(root);
    }

    // Initialize accounts
    Auth auth(db);
    if (!auth.init_from_config(cfg.accounts)) {
        std::cerr << "Failed to initialize accounts" << std::endl;
        return 1;
    }
    for (auto& acc : cfg.accounts) {
        std::cout << "Admin account ready: " << acc.username << std::endl;
    }

    // Initialize file store
    FileStore file_store(cfg.files_dir);

    // Generate secret key if not provided
    if (cfg.secret_key.empty()) {
        cfg.secret_key = generate_salt(64);
        std::cout << "Warning: No secret_key configured, using random key (sessions will be lost on restart)" << std::endl;
    }

    // Initialize transcode manager (also runs folder zip jobs)
    TranscodeManager transcode_mgr(cfg, db, file_store);
    LiveSegmenter live_segmenter(cfg);
    transcode_mgr.start();  // zip jobs need it even when ffmpeg is not configured
    if (!cfg.ffmpeg_path.empty()) {
        std::cout << "Transcode enabled: " << cfg.ffmpeg_path
                  << " (concurrency: " << cfg.transcode_concurrency << ")" << std::endl;
    }

    // Setup Crow app
    crow::SimpleApp app;

    // Register API routes
    register_auth_routes(app, db, auth, cfg);
    register_admin_routes(app, db, auth, cfg.secret_key);
    register_user_routes(app, db, auth, cfg.secret_key);
    register_folder_routes(app, db, file_store, transcode_mgr, cfg, cfg.secret_key);
    register_file_routes(app, db, file_store, cfg);
    register_share_routes(app, db, file_store, cfg.secret_key);
    register_transcode_routes(app, db, file_store, transcode_mgr, live_segmenter, cfg);
    register_play_history_routes(app, db, cfg, cfg.secret_key);
    register_sync_routes(app, cfg.secret_key);

    // Static file serving + SPA fallback
    CROW_ROUTE(app, "/<path>")
        .methods("GET"_method)
    ([&cfg](const crow::request& req, const std::string& path) {
        // Don't serve static for API routes or share links
        if (path.find("api/") == 0 || path.find("s/") == 0) {
            return crow::response(404);
        }

        std::string file_path = cfg.web_dir + "/" + path;
        if (fs::exists(file_path) && fs::is_regular_file(file_path)) {
            crow::response res;
            res.set_static_file_info(file_path);
            return res;
        }

        // SPA fallback: serve index.html
        std::string index = cfg.web_dir + "/index.html";
        if (fs::exists(index)) {
            crow::response res;
            res.set_static_file_info(index);
            return res;
        }

        return crow::response(404, "Not Found");
    });

    // Root route
    CROW_ROUTE(app, "/")
        .methods("GET"_method)
    ([&cfg](const crow::request& req) {
        std::string index = cfg.web_dir + "/index.html";
        if (fs::exists(index)) {
            crow::response res;
            res.set_static_file_info(index);
            return res;
        }
        return crow::response(200, "kiftd-cpp is running. Place web files in " + cfg.web_dir);
    });

    std::cout << "Starting kiftd-cpp on " << cfg.protocol << " port " << cfg.port << std::endl;
    std::cout << "Data directory: " << cfg.data_dir << std::endl;
    std::cout << "Web directory: " << cfg.web_dir << std::endl;
    if (cfg.max_upload_size > 0)
        std::cout << "Max upload size: " << (cfg.max_upload_size / (1024*1024)) << " MB" << std::endl;
    else
        std::cout << "Max upload size: unlimited" << std::endl;
    std::cout << "Upload stream threshold: " << (cfg.upload_stream_threshold / (1024*1024)) << " MB" << std::endl;

    // Enable streaming for large uploads (body written to temp file instead of memory)
    crow::streaming_threshold = cfg.upload_stream_threshold;
    crow::streaming_temp_dir = cfg.temp_dir + "/";
    fs::create_directories(cfg.temp_dir);
    cleanup_stale_upload_temps(cfg.temp_dir);

    // Crow's default idle timeout is 5s. The timer resets on every socket read,
    // so mid-upload it fires only when data stops flowing; but on Wi-Fi / hairpin
    // NAT a stall can easily exceed 5s, and the server then closes the connection
    // without a word -- which the browser reports as a failed upload. Give big
    // transfers more margin. The same timer also bounds keep-alive idle time, so
    // idle connections now linger up to 120s before being reaped.
    // (timeout_ is a uint8_t, so 255s is the hard ceiling.)
    const std::uint8_t idle_timeout_sec = 120;
    app.port(cfg.port).multithreaded().timeout(idle_timeout_sec);
#ifdef CROW_ENABLE_SSL
    if (cfg.protocol == "https") {
        try {
            app.ssl_file(cfg.ssl_cert, cfg.ssl_key);
        } catch (const std::exception& e) {
            std::cerr << "Failed to load SSL certificate/key: " << e.what() << std::endl;
            return 1;
        }
    }
#endif
    app.run();

    return 0;
}
