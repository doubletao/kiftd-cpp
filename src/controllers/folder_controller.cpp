#include "controllers/folder_controller.h"
#include "utils/uuid.h"
#include "utils/common.h"
#include <nlohmann/json.hpp>
#include <filesystem>

namespace fs = std::filesystem;
namespace kiftd {

void register_folder_routes(crow::SimpleApp& app, Database& db, FileStore& store,
                            TranscodeManager& transcode_mgr, const Config& cfg,
                            const std::string& secret_key) {

    // GET /api/folders/<string> - get folder contents
    CROW_ROUTE(app, "/api/folders/<string>")
        .methods("GET"_method)
    ([&db, &secret_key](const crow::request& req, const std::string& folder_id) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        // Parse pagination params
        int page = 1, page_size = 100;
        auto url_params = req.url_params;
        auto page_str = url_params.get("page");
        auto page_size_str = url_params.get("page_size");
        if (page_str) {
            try { page = std::max(1, std::stoi(page_str)); } catch (...) {}
        }
        if (page_size_str) {
            try { page_size = std::clamp(std::stoi(page_size_str), 1, 1000); } catch (...) {}
        }

        Folder folder;
        if (folder_id == "root") {
            folder.id = "";
            folder.name = "ROOT";
        } else {
            folder = db.get_folder(folder_id);
            if (folder.id.empty()) return crow::response(404, R"({"error":"folder not found"})");
        }

        auto subfolders = db.get_subfolders(folder_id == "root" ? "" : folder_id);
        
        // Paginated file query
        int64_t total_files = 0;
        int offset = (page - 1) * page_size;
        auto files = db.get_files_in_folder(folder_id == "root" ? "" : folder_id, offset, page_size, total_files);

        // Build breadcrumb using recursive CTE
        nlohmann::json breadcrumb = nlohmann::json::array();
        if (folder_id != "root") {
            auto ancestors = db.get_folder_ancestors(folder_id);
            for (auto& a : ancestors) {
                breadcrumb.push_back({{"id", a.id}, {"name", a.name}});
            }
        }

        nlohmann::json folder_list = nlohmann::json::array();
        for (auto& f : subfolders) {
            folder_list.push_back({{"id", f.id}, {"name", f.name}, {"creator", f.creator}, {"created_at", f.created_at}});
        }

        nlohmann::json file_list = nlohmann::json::array();
        for (auto& f : files) {
            file_list.push_back({
                {"id", f.id}, {"name", f.name}, {"size", f.size},
                {"creator", f.creator}, {"created_at", f.created_at}
            });
        }

        int total_pages = (total_files + page_size - 1) / page_size;

        double skip_intro = 0, skip_outro = 0;
        db.get_folder_skip(folder_id, skip_intro, skip_outro);

        nlohmann::json result;
        result["folder"] = {{"id", folder_id == "root" ? "root" : folder.id}, {"name", folder.name}};
        result["breadcrumb"] = breadcrumb;
        result["folders"] = folder_list;
        result["files"] = file_list;
        result["skip_intro"] = skip_intro;
        result["skip_outro"] = skip_outro;
        result["pagination"] = {
            {"page", page},
            {"page_size", page_size},
            {"total_files", total_files},
            {"total_pages", total_pages}
        };
        return crow::response(200, result.dump());
    });

    // PUT /api/folders/<string>/skip - set skip intro/outro seconds for this folder
    CROW_ROUTE(app, "/api/folders/<string>/skip")
        .methods("PUT"_method)
    ([&db, &secret_key](const crow::request& req, const std::string& folder_id) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        if (folder_id != "root") {
            auto folder = db.get_folder(folder_id);
            if (folder.id.empty()) return crow::response(404, R"({"error":"folder not found"})");
        }

        auto body = nlohmann::json::parse(req.body, nullptr, false);
        if (body.is_discarded() || !body.contains("skip_intro") || !body.contains("skip_outro")) {
            return crow::response(400, R"({"error":"invalid request"})");
        }
        double intro = 0, outro = 0;
        try {
            intro = std::max(0.0, body["skip_intro"].get<double>());
            outro = std::max(0.0, body["skip_outro"].get<double>());
        } catch (...) {
            return crow::response(400, R"({"error":"invalid request"})");
        }
        if (!db.set_folder_skip(folder_id, intro, outro)) {
            return crow::response(500, R"({"error":"save failed"})");
        }
        return crow::response(200, R"({"ok":true})");
    });

    // POST /api/folders - create folder
    CROW_ROUTE(app, "/api/folders")
        .methods("POST"_method)
    ([&db, &secret_key](const crow::request& req) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        auto body = nlohmann::json::parse(req.body, nullptr, false);
        if (body.is_discarded() || !body.contains("name") || !body.contains("parent_id")) {
            return crow::response(400, R"({"error":"invalid request"})");
        }

        std::string name = body["name"].get<std::string>();
        std::string parent_id = body["parent_id"].get<std::string>();

        if (name.empty()) return crow::response(400, R"({"error":"name required"})");

        // Check parent exists
        if (parent_id != "root") {
            auto parent = db.get_folder(parent_id);
            if (parent.id.empty()) return crow::response(404, R"({"error":"parent not found"})");
        }

        // Check duplicate name
        auto siblings = db.get_subfolders(parent_id == "root" ? "" : parent_id);
        for (auto& s : siblings) {
            if (s.name == name) {
                return crow::response(409, R"({"error":"folder name already exists"})");
            }
        }

        Folder f;
        f.id = generate_uuid();
        f.name = name;
        f.parent_id = parent_id == "root" ? "" : parent_id;
        f.creator = user;

        if (!db.create_folder(f)) {
            return crow::response(500, R"({"error":"create failed"})");
        }

        return crow::response(201, nlohmann::json{{"id", f.id}, {"name", f.name}}.dump());
    });

    // PUT /api/folders/<string> - rename and/or move folder
    CROW_ROUTE(app, "/api/folders/<string>")
        .methods("PUT"_method)
    ([&db, &secret_key](const crow::request& req, const std::string& folder_id) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        auto body = nlohmann::json::parse(req.body, nullptr, false);
        if (body.is_discarded() || (!body.contains("name") && !body.contains("parent_id"))) {
            return crow::response(400, R"({"error":"invalid request"})");
        }

        auto folder = db.get_folder(folder_id);
        if (folder.id.empty()) return crow::response(404, R"({"error":"folder not found"})");

        std::string new_name;
        if (body.contains("name")) {
            new_name = body["name"].get<std::string>();
            if (new_name.empty()) return crow::response(400, R"({"error":"name required"})");
        }

        // Validate target before touching any record
        bool has_target = body.contains("parent_id");
        std::string target;
        if (has_target) {
            target = body["parent_id"].get<std::string>();
            if (target == "root") target.clear();

            if (!target.empty()) {
                auto parent = db.get_folder(target);
                if (parent.id.empty()) return crow::response(404, R"({"error":"parent not found"})");
            }

            // Reject moving into itself or one of its descendants (cycle guard)
            if (!target.empty()) {
                auto ancestors = db.get_folder_ancestors(target);
                for (auto& a : ancestors) {
                    if (a.id == folder_id) {
                        return crow::response(400, R"({"error":"cannot move folder into itself"})");
                    }
                }
            }

            // Same duplicate-name rule as create_folder
            std::string effective_name = new_name.empty() ? folder.name : new_name;
            auto siblings = db.get_subfolders(target);
            for (auto& s : siblings) {
                if (s.name == effective_name && s.id != folder_id) {
                    return crow::response(409, R"({"error":"folder name already exists"})");
                }
            }
        }

        if (!new_name.empty() && !db.rename_folder(folder_id, new_name)) {
            return crow::response(500, R"({"error":"rename failed"})");
        }

        if (has_target && !db.move_folder(folder_id, target)) {
            return crow::response(500, R"({"error":"move failed"})");
        }

        return crow::response(200, R"({"ok":true})");
    });

    // DELETE /api/folders/<string> - delete folder
    CROW_ROUTE(app, "/api/folders/<string>")
        .methods("DELETE"_method)
    ([&db, &store, &transcode_mgr, &cfg, &secret_key](const crow::request& req, const std::string& folder_id) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        auto folder = db.get_folder(folder_id);
        if (folder.id.empty()) return crow::response(404, R"({"error":"folder not found"})");

        // Collect all disk_names and file_ids before deleting DB records
        auto disk_names = db.get_all_disk_names_in_folder(folder_id);
        auto file_ids = db.get_all_file_ids_in_folder(folder_id);

        // Remove play/read history before delete_folder (needs subfolder records to exist)
        db.delete_all_play_history_in_folder(folder_id);
        db.delete_all_read_history_in_folder(folder_id);
        db.delete_folder_settings(folder_id);

        if (!db.delete_folder(folder_id)) {
            return crow::response(500, R"({"error":"delete failed"})");
        }

        // Remove physical files from disk
        for (auto& dn : disk_names) {
            store.remove(dn);
        }

        // Remove transcode caches
        for (auto& fid : file_ids) {
            transcode_mgr.cancel(fid);
            std::string cache_dir = cfg.transcode_dir + "/" + fid;
            std::error_code ec;
            fs::remove_all(fs::path(cache_dir), ec);
            // Remove rendered-page caches too
            fs::remove_all(cfg.render_dir + "/" + fid, ec);
        }

        // Remove zip cache for this folder
        {
            transcode_mgr.cancel_zip(folder_id);
            std::error_code ec;
            fs::remove(cfg.zip_dir + "/" + folder_id + ".zip", ec);
        }

        return crow::response(200, R"({"ok":true})");
    });

    // POST /api/folders/<string>/zip - enqueue a folder archive job
    CROW_ROUTE(app, "/api/folders/<string>/zip")
        .methods("POST"_method)
    ([&db, &transcode_mgr, &cfg, &secret_key](const crow::request& req, const std::string& folder_id) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        std::string id = folder_id == "root" ? "" : folder_id;
        std::string name = "ROOT";
        if (!id.empty()) {
            auto folder = db.get_folder(id);
            if (folder.id.empty()) return crow::response(404, R"({"error":"folder not found"})");
            name = folder.name;
        }

        std::string archive_path = cfg.zip_dir + "/" + (id.empty() ? "root" : id) + ".zip";
        if (!transcode_mgr.submit_zip(id, name, archive_path)) {
            return crow::response(409, R"({"error":"zip task already queued"})");
        }
        return crow::response(201, R"({"ok":true})");
    });

    // GET /api/folders/<string>/zip/status
    CROW_ROUTE(app, "/api/folders/<string>/zip/status")
        .methods("GET"_method)
    ([&transcode_mgr, &cfg, &secret_key](const crow::request& req, const std::string& folder_id) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        std::string id = folder_id == "root" ? "" : folder_id;
        std::string status = transcode_mgr.get_zip_status(id);
        if (status == "none") {
            std::string archive_path = cfg.zip_dir + "/" + (id.empty() ? "root" : id) + ".zip";
            if (TranscodeManager::cache_exists(archive_path)) status = "done";
        }
        return crow::response(200, nlohmann::json{{"status", status}}.dump());
    });

    // GET /api/folders/<string>/zip/download
    CROW_ROUTE(app, "/api/folders/<string>/zip/download")
        .methods("GET"_method)
    ([&db, &transcode_mgr, &cfg, &secret_key](const crow::request& req, const std::string& folder_id) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        std::string id = folder_id == "root" ? "" : folder_id;
        std::string name = "ROOT";
        if (!id.empty()) {
            auto folder = db.get_folder(id);
            if (folder.id.empty()) return crow::response(404, R"({"error":"folder not found"})");
            name = folder.name;
        }

        std::string archive_path = cfg.zip_dir + "/" + (id.empty() ? "root" : id) + ".zip";
        if (!TranscodeManager::cache_exists(archive_path)) {
            return crow::response(404, R"({"error":"zip not ready"})");
        }

        std::string filename = name + ".zip";

        crow::response res;
        res.set_static_file_info(archive_path);
        res.set_header("Content-Disposition", content_disposition_attachment(filename));
        res.set_header("Content-Type", "application/zip");
        return res;
    });

    // DELETE /api/folders/<string>/zip - cancel task or delete cache
    CROW_ROUTE(app, "/api/folders/<string>/zip")
        .methods("DELETE"_method)
    ([&transcode_mgr, &cfg, &secret_key](const crow::request& req, const std::string& folder_id) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        std::string id = folder_id == "root" ? "" : folder_id;
        std::string archive_path = cfg.zip_dir + "/" + (id.empty() ? "root" : id) + ".zip";

        bool cancelled = transcode_mgr.cancel_zip(id);
        bool deleted = transcode_mgr.delete_zip_cache(id, archive_path);
        return crow::response(200, nlohmann::json{{"deleted", deleted}, {"cancelled", cancelled}}.dump());
    });
}

} // namespace kiftd
