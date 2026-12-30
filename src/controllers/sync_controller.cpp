#include "sync_controller.h"
#include "../utils/common.h"
#include <nlohmann/json.hpp>
#include <mutex>
#include <optional>
#include <set>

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

std::optional<Room> g_room;
std::mutex g_room_mutex;

// Build the "state" message sent to a newly joined client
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

// Broadcast a message to all members except the sender
void broadcast(crow::websocket::connection* sender, const std::string& msg) {
    std::lock_guard<std::mutex> lock(g_room_mutex);
    if (!g_room) return;
    for (auto* c : g_room->members) {
        if (c != sender) {
            c->send_text(msg);
        }
    }
}

} // namespace

void register_sync_routes(crow::SimpleApp& app, const std::string& secret_key) {
    CROW_WEBSOCKET_ROUTE(app, "/api/sync")
        .onaccept([&secret_key](const crow::request& req, void** ud) -> bool {
            std::string user = get_user(req, secret_key);
            if (user.empty()) return false;
            *ud = new std::string(std::move(user));
            return true;
        })
        .onopen([&](crow::websocket::connection& conn) {
            std::lock_guard<std::mutex> lock(g_room_mutex);
            if (!g_room) g_room = Room{};
            g_room->members.insert(&conn);

            // Send current room state to the newly joined client
            auto* user = static_cast<std::string*>(conn.userdata());
            (void)user;
            conn.send_text(build_state_msg(g_room->state, g_room->members.size()));
        })
        .onmessage([&](crow::websocket::connection& conn,
                       const std::string& data, bool is_binary) {
            if (is_binary) return;

            auto msg = nlohmann::json::parse(data, nullptr, false);
            if (msg.is_discarded() || !msg.contains("t")) return;

            std::string type = msg["t"].get<std::string>();

            std::string out;
            size_t member_count = 0;
            {
                std::lock_guard<std::mutex> lock(g_room_mutex);
                if (!g_room) return;

                auto& st = g_room->state;
                auto& members = g_room->members;
                member_count = members.size();

                if (type == "play") {
                    st.file_id = msg.value("fid", "");
                    st.folder_id = msg.value("sid", "");
                    st.position = msg.value("pos", 0.0);
                    st.playing = true;
                } else if (type == "pause") {
                    st.position = msg.value("pos", st.position);
                    st.playing = false;
                } else if (type == "resume") {
                    st.position = msg.value("pos", st.position);
                    st.playing = true;
                } else if (type == "seek") {
                    st.position = msg.value("pos", st.position);
                } else if (type == "sync") {
                    st.position = msg.value("pos", st.position);
                } else {
                    return; // unknown type
                }

                // Build broadcast message: original type + n, no 'from' needed
                // (clients ignore their own echo via the send loop below)
                nlohmann::json out_j;
                out_j["t"] = type;
                if (type == "play") {
                    out_j["fid"] = st.file_id;
                    out_j["sid"] = st.folder_id;
                }
                out_j["pos"] = st.position;
                out_j["n"] = member_count;
                out = out_j.dump();
            }

            // Broadcast to everyone except sender
            broadcast(&conn, out);
        })
        .onclose([&](crow::websocket::connection& conn, const std::string& reason) {
            // Free userdata
            auto* user = static_cast<std::string*>(conn.userdata());
            delete user;
            conn.userdata(nullptr);

            std::lock_guard<std::mutex> lock(g_room_mutex);
            if (!g_room) return;
            g_room->members.erase(&conn);
            if (g_room->members.empty()) {
                g_room.reset(); // last member left, reset room
            }
        });
}

} // namespace kiftd
