#include "controllers/play_history_controller.h"
#include "database.h"
#include "config.h"
#include "utils/common.h"
#include <nlohmann/json.hpp>

namespace kiftd {

namespace {

// Full play-history list as JSON (shared by GET and sync responses)
nlohmann::json build_play_history_json(Database& db) {
    std::vector<std::pair<std::string, std::string>> names;
    auto records = db.get_play_history_with_names(names);
    nlohmann::json arr = nlohmann::json::array();
    for (size_t i = 0; i < records.size(); ++i) {
        auto& r = records[i];
        nlohmann::json j;
        j["folder_id"] = r.folder_id;
        j["folder_name"] = names[i].first;
        j["file_id"] = r.file_id;
        j["file_name"] = names[i].second;
        j["position"] = r.position;
        j["duration"] = r.duration;
        j["updated_at"] = r.updated_at;
        if (!r.preset.empty()) {
            j["preset"] = r.preset;
            j["audio_index"] = r.audio_index;
            j["subtitle_index"] = r.subtitle_index;
            if (!r.external_subtitle_path.empty()) {
                j["external_subtitle_path"] = r.external_subtitle_path;
            }
        }
        arr.push_back(j);
    }
    return arr;
}

// Full read-history list as JSON (shared by GET and sync responses)
nlohmann::json build_read_history_json(Database& db) {
    std::vector<std::pair<std::string, std::string>> names;
    auto records = db.get_read_history_with_names(names);
    nlohmann::json arr = nlohmann::json::array();
    for (size_t i = 0; i < records.size(); ++i) {
        auto& r = records[i];
        nlohmann::json j;
        j["folder_id"] = r.folder_id;
        j["folder_name"] = names[i].first;
        j["file_id"] = r.file_id;
        j["file_name"] = names[i].second;
        j["page"] = r.page;
        j["total_pages"] = r.total_pages;
        j["updated_at"] = r.updated_at;
        arr.push_back(j);
    }
    return arr;
}

// Accepts UTC timestamps in "YYYY-MM-DD HH:MM:SS" (lexicographic order == time order)
bool valid_timestamp(const std::string& s) {
    if (s.size() != 19) return false;
    for (size_t i = 0; i < s.size(); ++i) {
        char c = s[i];
        if (i == 4 || i == 7 || i == 13 || i == 16) {
            if (c != '-' && c != ':' && c != ' ') return false;
        } else if (i == 10) {
            if (c != ' ') return false;
        } else if (c < '0' || c > '9') return false;
    }
    return true;
}

} // namespace

void register_play_history_routes(crow::SimpleApp& app, Database& db, const Config& cfg, const std::string& secret_key) {

    // GET /api/play-history
    CROW_ROUTE(app, "/api/play-history")
        .methods("GET"_method)
    ([&db, &secret_key](const crow::request& req) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");
        return crow::response(200, build_play_history_json(db).dump());
    });

    // PUT /api/play-history
    CROW_ROUTE(app, "/api/play-history")
        .methods("PUT"_method)
    ([&db, &cfg, &secret_key](const crow::request& req) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        auto body = nlohmann::json::parse(req.body, nullptr, false);
        if (body.is_discarded() || !body.contains("folder_id") || !body.contains("file_id")
            || !body.contains("position") || !body.contains("duration")) {
            return crow::response(400, R"({"error":"missing fields"})");
        }

        std::string folder_id = body["folder_id"].get<std::string>();
        std::string file_id = body["file_id"].get<std::string>();
        double position = body["position"].get<double>();
        double duration = body["duration"].get<double>();

        // Optional transcode params (present when saving from manual transcode)
        std::string preset;
        int audio_index = 0;
        int subtitle_index = -1;
        std::string external_subtitle_path;
        if (body.contains("preset")) preset = body["preset"].get<std::string>();
        if (body.contains("audio_index")) audio_index = body["audio_index"].get<int>();
        if (body.contains("subtitle_index")) subtitle_index = body["subtitle_index"].get<int>();
        if (body.contains("external_subtitle_path")) external_subtitle_path = body["external_subtitle_path"].get<std::string>();

        if (!db.upsert_play_history(folder_id, file_id, position, duration, preset, audio_index, subtitle_index, external_subtitle_path)) {
            return crow::response(500, R"({"error":"save failed"})");
        }

        return crow::response(200, R"({"ok":true})");
    });

    // POST /api/play-history/sync - batch progress sync for mobile clients.
    // Body: { "records": [{folder_id, file_id, position, duration, updated_at}, ...] }
    // Each record is applied with LWW semantics (incoming updated_at must be newer to win);
    // the response is the full server-side list so the client can pull in one round trip.
    // All timestamps across server (datetime('now')) and clients must be UTC
    // "YYYY-MM-DD HH:MM:SS" so lexicographic comparison is timezone-consistent.
    CROW_ROUTE(app, "/api/play-history/sync")
        .methods("POST"_method)
    ([&db, &secret_key](const crow::request& req) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        auto body = nlohmann::json::parse(req.body, nullptr, false);
        if (body.is_discarded() || !body.contains("records") || !body["records"].is_array()) {
            return crow::response(400, R"({"error":"missing records"})");
        }

        for (size_t i = 0; i < body["records"].size(); ++i) {
            auto& r = body["records"][i];
            if (!r.is_object() || !r.contains("folder_id") || !r.contains("file_id")
                || !r.contains("position") || !r.contains("duration") || !r.contains("updated_at")
                || !r["folder_id"].is_string() || !r["file_id"].is_string()
                || !r["position"].is_number() || !r["duration"].is_number()
                || !r["updated_at"].is_string()) {
                return crow::response(400, R"({"error":"bad record"})");
            }
            std::string updated_at = r["updated_at"].get<std::string>();
            if (!valid_timestamp(updated_at)) {
                return crow::response(400, R"({"error":"updated_at must be UTC YYYY-MM-DD HH:MM:SS"})");
            }
            double position = r["position"].get<double>();
            double duration = r["duration"].get<double>();
            if (position < 0 || duration < 0) {
                return crow::response(400, R"({"error":"negative position/duration"})");
            }
            db.upsert_play_history_lww(r["folder_id"].get<std::string>(), r["file_id"].get<std::string>(),
                                       position, duration, updated_at);
        }

        return crow::response(200, build_play_history_json(db).dump());
    });

    // DELETE /api/play-history/<string>
    CROW_ROUTE(app, "/api/play-history/<string>")
        .methods("DELETE"_method)
    ([&db, &secret_key](const crow::request& req, const std::string& folder_id) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        if (!db.delete_play_history(folder_id)) {
            return crow::response(500, R"({"error":"delete failed"})");
        }

        return crow::response(200, R"({"ok":true})");
    });

    // GET /api/read-history
    CROW_ROUTE(app, "/api/read-history")
        .methods("GET"_method)
    ([&db, &secret_key](const crow::request& req) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");
        return crow::response(200, build_read_history_json(db).dump());
    });

    // PUT /api/read-history
    CROW_ROUTE(app, "/api/read-history")
        .methods("PUT"_method)
    ([&db, &secret_key](const crow::request& req) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        auto body = nlohmann::json::parse(req.body, nullptr, false);
        if (body.is_discarded() || !body.contains("folder_id") || !body.contains("file_id")
            || !body.contains("page") || !body.contains("total_pages")) {
            return crow::response(400, R"({"error":"missing fields"})");
        }

        std::string folder_id = body["folder_id"].get<std::string>();
        std::string file_id = body["file_id"].get<std::string>();
        int page = body["page"].get<int>();
        int total_pages = body["total_pages"].get<int>();

        if (page < 1) page = 1;
        if (total_pages < 0) total_pages = 0;

        if (!db.upsert_read_history(folder_id, file_id, page, total_pages)) {
            return crow::response(500, R"({"error":"save failed"})");
        }

        return crow::response(200, R"({"ok":true})");
    });

    // POST /api/read-history/sync - batch reading-progress sync for mobile clients.
    // Body: { "records": [{folder_id, file_id, page, total_pages, updated_at}, ...] }
    // LWW semantics (incoming updated_at must be newer to win); the response is
    // the full server-side list so the client can pull in one round trip.
    CROW_ROUTE(app, "/api/read-history/sync")
        .methods("POST"_method)
    ([&db, &secret_key](const crow::request& req) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        auto body = nlohmann::json::parse(req.body, nullptr, false);
        if (body.is_discarded() || !body.contains("records") || !body["records"].is_array()) {
            return crow::response(400, R"({"error":"missing records"})");
        }

        for (size_t i = 0; i < body["records"].size(); ++i) {
            auto& r = body["records"][i];
            if (!r.is_object() || !r.contains("folder_id") || !r.contains("file_id")
                || !r.contains("page") || !r.contains("total_pages") || !r.contains("updated_at")
                || !r["folder_id"].is_string() || !r["file_id"].is_string()
                || !r["page"].is_number() || !r["total_pages"].is_number()
                || !r["updated_at"].is_string()) {
                return crow::response(400, R"({"error":"bad record"})");
            }
            std::string updated_at = r["updated_at"].get<std::string>();
            if (!valid_timestamp(updated_at)) {
                return crow::response(400, R"({"error":"updated_at must be UTC YYYY-MM-DD HH:MM:SS"})");
            }
            int page = r["page"].get<int>();
            int total_pages = r["total_pages"].get<int>();
            if (page < 1) page = 1;
            if (total_pages < 0) total_pages = 0;
            db.upsert_read_history_lww(r["folder_id"].get<std::string>(), r["file_id"].get<std::string>(),
                                       page, total_pages, updated_at);
        }

        return crow::response(200, build_read_history_json(db).dump());
    });

    // DELETE /api/read-history/<string>
    CROW_ROUTE(app, "/api/read-history/<string>")
        .methods("DELETE"_method)
    ([&db, &secret_key](const crow::request& req, const std::string& folder_id) {
        std::string user = get_user(req, secret_key);
        if (user.empty()) return crow::response(401, R"({"error":"not logged in"})");

        if (!db.delete_read_history(folder_id)) {
            return crow::response(500, R"({"error":"delete failed"})");
        }

        return crow::response(200, R"({"ok":true})");
    });
}

} // namespace kiftd
