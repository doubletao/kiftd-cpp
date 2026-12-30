#pragma once
#include <crow.h>
#include <string>

namespace kiftd {

void register_sync_routes(crow::SimpleApp& app, const std::string& secret_key);

} // namespace kiftd
