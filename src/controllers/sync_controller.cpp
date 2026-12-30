#include "sync_controller.h"
#include "../utils/common.h"
#include <nlohmann/json.hpp>
#include <mutex>
#include <set>
#include <string>
#include <unordered_map>

namespace kiftd {

namespace {

struct RoomState {
    std::string file_id;
    std::string folder_id;
    double position = 0.0;
    bool playing = false;
};

struct Room {
    RoomState state;
    std::set<crow::websocket::connection*> members;
};

// One room per logged-in user, so different accounts never share playback state.
std::unordered_map<std::string, Room> g_rooms;
std::mutex g_room_mutex;

std::string build_state_msg(const RoomState& s, size_t n) {
    nlohmann::json j;
    j["t"] = "state";
    j["fid"] = s.file_id;
    j["sid"] = s.folder_id;
    j["pos"] = s.position;
    j["playing"] = s.playing;
    j["n"] = n;
    return j.dump();
}

std::string build_members_msg(size_t n) {
    nlohmann::json j;
    j["t"] = "members";
    j["n"] = n;
    return j.dump();
}

// Send to every member except `sender`; caller must hold g_room_mutex.
void broadcast_locked(const Room& room, crow::websocket::connection* sender,
                      const std::string& msg) {
    for (auto* c : room.members) {
        if (c != sender) {
            c->send_text(msg);
        }
    }
}

bool read_string(const nlohmann::json& j, const char* key, std::string& out) {
    if (!j.contains(key) || !j[key].is_string()) return false;
    out = j[key].get<std::string>();
    return true;
}

bool read_number(const nlohmann::json& j, const char* key, double& out) {
    if (!j.contains(key) || !j[key].is_number()) return false;
    out = j[key].get<double>();
    return true;
}

} // namespace

void register_sync_routes(crow::SimpleApp& app, const std::string& secret_key) {
    CROW_WEBSOCKET_ROUTE(app, "/api/sync")
        // Sync messages are tiny JSON objects; cap frames to avoid memory abuse.
        .max_payload(4096)
        .onaccept([secret_key](const crow::request& req, void** ud) -> bool {
            std::string user = get_user(req, secret_key);
            if (user.empty()) return false;
            *ud = new std::string(std::move(user));
            return true;
        })
        .onopen([&](crow::websocket::connection& conn) {
            auto* user = static_cast<std::string*>(conn.userdata());
            if (!user || user->empty()) return;

            std::lock_guard<std::mutex> lock(g_room_mutex);
            Room& room = g_rooms[*user];
            room.members.insert(&conn);

            // Send current room state to the newly joined client and notify
            // existing members of the updated member count.
            conn.send_text(build_state_msg(room.state, room.members.size()));
            broadcast_locked(room, &conn, build_members_msg(room.members.size()));
        })
        .onmessage([&](crow::websocket::connection& conn,
                       const std::string& data, bool is_binary) {
            if (is_binary) return;

            try {
                auto* user = static_cast<std::string*>(conn.userdata());
                if (!user || user->empty()) return;

                auto msg = nlohmann::json::parse(data, nullptr, false);
                if (msg.is_discarded() || !msg.is_object() ||
                    !msg.contains("t") || !msg["t"].is_string()) {
                    return;
                }

                std::string type = msg["t"].get<std::string>();
                std::string fid;
                bool has_fid = read_string(msg, "fid", fid);

                std::lock_guard<std::mutex> lock(g_room_mutex);
                auto it = g_rooms.find(*user);
                if (it == g_rooms.end()) return;
                Room& room = it->second;
                auto& st = room.state;

                if (type == "play") {
                    if (!has_fid || fid.empty()) return;
                    st.file_id = fid;
                    std::string sid;
                    if (read_string(msg, "sid", sid)) st.folder_id = sid;
                    double pos = 0.0;
                    read_number(msg, "pos", pos);
                    st.position = pos;
                    st.playing = true;
                } else if (type == "pause" || type == "resume" ||
                           type == "seek" || type == "sync") {
                    // All non-play operations must target the file currently
                    // broadcast by the room; ignores stale clients on another video.
                    if (!has_fid || st.file_id.empty() || fid != st.file_id) return;
                    double pos = st.position;
                    read_number(msg, "pos", pos);
                    st.position = pos;
                    if (type == "pause") st.playing = false;
                    else if (type == "resume") st.playing = true;
                } else {
                    return; // unknown type
                }

                nlohmann::json out_j;
                out_j["t"] = type;
                out_j["fid"] = st.file_id;
                out_j["sid"] = st.folder_id;
                out_j["pos"] = st.position;
                out_j["n"] = room.members.size();
                broadcast_locked(room, &conn, out_j.dump());
            } catch (const std::exception& e) {
                CROW_LOG_WARNING << "sync message error: " << e.what();
            } catch (...) {
                CROW_LOG_WARNING << "sync message error: unknown exception";
            }
        })
        .onclose([&](crow::websocket::connection& conn, const std::string& reason) {
            (void)reason;
            auto* user = static_cast<std::string*>(conn.userdata());
            std::string username = user ? *user : std::string();
            if (user) {
                delete user;
                conn.userdata(nullptr);
            }
            if (username.empty()) return;

            std::lock_guard<std::mutex> lock(g_room_mutex);
            auto it = g_rooms.find(username);
            if (it == g_rooms.end()) return;
            Room& room = it->second;
            room.members.erase(&conn);
            if (room.members.empty()) {
                g_rooms.erase(it);
                return;
            }
            broadcast_locked(room, nullptr, build_members_msg(room.members.size()));
        });
}

} // namespace kiftd
