#pragma once
#include <string>
#include <crow.h>

namespace kiftd {

// Cookie签名验证相关
std::string sign_cookie(const std::string& username, const std::string& secret_key, int expire_hours = 24);
std::string verify_cookie(const std::string& cookie_value, const std::string& secret_key);

// 从请求中提取用户名（已签名验证）
std::string get_user(const crow::request& req, const std::string& secret_key);

// MIME类型映射
std::string get_content_type(const std::string& filename);

// RFC 5987 Content-Disposition value for UTF-8 filenames
std::string content_disposition_attachment(const std::string& filename);

// Windows encoding conversion
#ifdef _WIN32
#include <windows.h>
std::wstring utf8_to_wide(const std::string& s);
#endif

// FFmpeg path escaping (for vf filter graph arguments)
std::string escape_vf_path(const std::string& path);

// Validate that a path is safe to pass to external processes (no shell metacharacters)
bool is_safe_path(const std::string& path);

// Return a copy of s that is valid UTF-8, replacing malformed sequences with
// U+FFFD. Uploaded file names arrive as raw multipart header bytes and a legacy
// client may send them in a local ANSI codepage; nlohmann::json::dump() throws
// on invalid UTF-8, which would turn an already-committed upload into a 500 and
// make every folder listing containing the file fail.
std::string ensure_utf8(const std::string& s);

} // namespace kiftd
