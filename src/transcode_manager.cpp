#include "transcode_manager.h"
#include "utils/common.h"
#include "utils/zip_writer.h"
#include <filesystem>
#include <iostream>
#include <algorithm>

#ifdef _WIN32
#include <windows.h>
#include <vector>
#include <stringapiset.h>
#else
#include <cstdlib>
#include <csignal>
#include <unistd.h>
#endif

namespace fs = std::filesystem;

namespace kiftd {

static std::string zip_task_key(const std::string& folder_id) {
    return "zip:" + folder_id;
}

// Recursively build archive entries for a folder subtree.
// `rel_prefix` is the path inside the archive ("" for the top folder itself).
static void collect_entries(Database& db, FileStore& store,
                            const std::string& folder_id, const std::string& rel_prefix,
                            std::vector<ZipEntry>& entries) {
    for (auto& f : db.get_files_in_folder(folder_id)) {
        ZipEntry e;
        e.source_path = store.get_path(f.disk_name);
        e.entry_name = rel_prefix + "/" + f.name;
        entries.push_back(std::move(e));
    }

    for (auto& sub : db.get_subfolders(folder_id)) {
        std::string sub_prefix = rel_prefix + "/" + sub.name;
        ZipEntry dir;
        dir.is_dir = true;
        dir.entry_name = sub_prefix + "/";
        entries.push_back(std::move(dir));
        collect_entries(db, store, sub.id, sub_prefix, entries);
    }
}

TranscodeManager::TranscodeManager(const Config& cfg, Database& db, FileStore& store)
    : cfg_(cfg), db_(db), store_(store) {}

TranscodeManager::~TranscodeManager() {
    stop();
}

void TranscodeManager::start() {
    if (running_) return;
    running_ = true;
    int n = cfg_.transcode_concurrency;
    if (n < 1) n = 1;
    for (int i = 0; i < n; i++) {
        workers_.emplace_back(&TranscodeManager::worker_loop, this);
    }
}

void TranscodeManager::stop() {
    running_ = false;
    cv_.notify_all();
    for (auto& w : workers_) {
        if (w.joinable()) w.join();
    }
    workers_.clear();
}

bool TranscodeManager::submit(const std::string& file_id, const std::string& input_path,
                               const std::string& cache_path, const std::string& preset,
                               int audio_index, int subtitle_index,
                               const std::string& external_subtitle_path) {
    std::lock_guard<std::mutex> lock(mutex_);

    auto it = tasks_.find(file_id);
    if (it != tasks_.end()) {
        auto s = it->second.status;
        if (s == TaskStatus::Pending || s == TaskStatus::Transcoding) {
            return false;
        }
        tasks_.erase(it);
    }

    TranscodeTask task;
    task.kind = TaskKind::Video;
    task.key = file_id;
    task.file_id = file_id;
    task.input_path = input_path;
    task.cache_path = cache_path;
    task.preset = preset;
    task.audio_index = audio_index;
    task.subtitle_index = subtitle_index;
    task.external_subtitle_path = external_subtitle_path;
    task.status = TaskStatus::Pending;

    tasks_[file_id] = task;
    queue_.push_back(task);
    cv_.notify_one();
    return true;
}

bool TranscodeManager::submit_zip(const std::string& folder_id, const std::string& folder_name,
                                  const std::string& archive_path) {
    std::lock_guard<std::mutex> lock(mutex_);

    std::string key = zip_task_key(folder_id);
    auto it = tasks_.find(key);
    if (it != tasks_.end()) {
        auto s = it->second.status;
        if (s == TaskStatus::Pending || s == TaskStatus::Transcoding) {
            return false;
        }
        tasks_.erase(it);
    }

    TranscodeTask task;
    task.kind = TaskKind::Zip;
    task.key = key;
    task.folder_id = folder_id;
    task.folder_name = folder_name;
    task.cache_path = archive_path;
    task.status = TaskStatus::Pending;

    tasks_[key] = task;
    queue_.push_back(task);
    cv_.notify_one();
    return true;
}

std::string TranscodeManager::get_status(const std::string& file_id) const {
    std::lock_guard<std::mutex> lock(mutex_);
    auto it = tasks_.find(file_id);
    if (it != tasks_.end()) {
        switch (it->second.status) {
            case TaskStatus::Pending: return "pending";
            case TaskStatus::Transcoding: return "transcoding";
            case TaskStatus::Done: return "done";
            case TaskStatus::Failed: return "failed";
        }
    }
    return "none";
}

std::string TranscodeManager::get_zip_status(const std::string& folder_id) const {
    std::lock_guard<std::mutex> lock(mutex_);
    auto it = tasks_.find(zip_task_key(folder_id));
    if (it != tasks_.end()) {
        switch (it->second.status) {
            case TaskStatus::Pending: return "pending";
            case TaskStatus::Transcoding: return "transcoding";
            case TaskStatus::Done: return "done";
            case TaskStatus::Failed: return "failed";
        }
    }
    return "none";
}

bool TranscodeManager::cancel(const std::string& file_id) {
    std::lock_guard<std::mutex> lock(mutex_);

    auto it = tasks_.find(file_id);
    if (it == tasks_.end()) return false;

    auto status = it->second.status;
    if (status != TaskStatus::Pending && status != TaskStatus::Transcoding) {
        return false;
    }

    std::string cache_path = it->second.cache_path;

    // Mark as cancelled — worker_loop will skip pending, run_task will clean up transcoding
    cancelled_.insert(file_id);

    // Kill ffmpeg process if running
    auto pit = processes_.find(file_id);
    if (pit != processes_.end()) {
#ifdef _WIN32
        TerminateProcess(pit->second, 1);
#else
        kill(pit->second, SIGKILL);
#endif
    }

    // Remove from tasks
    tasks_.erase(it);

    // Clean up cache directory
    std::error_code ec;
    fs::remove_all(fs::path(cache_path).parent_path(), ec);

    return true;
}

bool TranscodeManager::cancel_zip(const std::string& folder_id) {
    std::lock_guard<std::mutex> lock(mutex_);

    std::string key = zip_task_key(folder_id);
    auto it = tasks_.find(key);
    if (it == tasks_.end()) return false;

    auto status = it->second.status;
    if (status != TaskStatus::Pending && status != TaskStatus::Transcoding) {
        return false;
    }

    std::string archive_path = it->second.cache_path;
    cancelled_.insert(key);
    tasks_.erase(it);

    // A zipping worker notices the flag between 64 KB chunks and removes the .part file
    std::error_code ec;
    fs::remove(archive_path + ".part", ec);
    fs::remove(archive_path, ec);
    return true;
}

bool TranscodeManager::delete_zip_cache(const std::string& folder_id, const std::string& archive_path) {
    {
        std::lock_guard<std::mutex> lock(mutex_);
        std::string key = zip_task_key(folder_id);
        auto it = tasks_.find(key);
        if (it != tasks_.end() &&
            (it->second.status == TaskStatus::Pending || it->second.status == TaskStatus::Transcoding)) {
            return false;
        }
        tasks_.erase(key);
    }
    std::error_code ec;
    fs::remove(archive_path, ec);
    fs::remove(archive_path + ".part", ec);
    return true;
}

bool TranscodeManager::delete_cache(const std::string& cache_path) {
    std::error_code ec;
    return fs::remove_all(fs::path(cache_path).parent_path(), ec) > 0;
}

bool TranscodeManager::cache_exists(const std::string& cache_path) {
    return fs::exists(cache_path) && fs::file_size(cache_path) > 0;
}

std::vector<TranscodeTask> TranscodeManager::get_all_tasks() const {
    std::lock_guard<std::mutex> lock(mutex_);

    // Pending tasks from queue (in order)
    std::vector<TranscodeTask> result;
    for (auto& t : queue_) {
        result.push_back(t);
    }

    // Active and completed tasks from map (not already in queue)
    for (auto& [id, t] : tasks_) {
        if (t.status != TaskStatus::Pending) {
            result.push_back(t);
        }
    }
    return result;
}

bool TranscodeManager::reorder_task(const std::string& task_key, int direction) {
    std::lock_guard<std::mutex> lock(mutex_);

    // Find the task in the queue
    auto it = std::find_if(queue_.begin(), queue_.end(),
        [&](const TranscodeTask& t) { return t.key == task_key; });

    if (it == queue_.end()) return false;

    if (direction < 0) {
        // Move up: swap with previous element
        if (it == queue_.begin()) return false;
        std::iter_swap(it, std::prev(it));
    } else {
        // Move down: swap with next element
        auto next_it = std::next(it);
        if (next_it == queue_.end()) return false;
        std::iter_swap(it, next_it);
    }
    return true;
}

void TranscodeManager::worker_loop() {
    while (running_) {
        TranscodeTask task;
        {
            std::unique_lock<std::mutex> lock(mutex_);
            cv_.wait(lock, [this] { return !queue_.empty() || !running_; });
            if (!running_ && queue_.empty()) return;
            if (queue_.empty()) continue;
            task = std::move(queue_.front());
            queue_.pop_front();

            // Skip cancelled tasks
            if (cancelled_.count(task.key)) {
                cancelled_.erase(task.key);
                continue;
            }
        }

        {
            std::lock_guard<std::mutex> lock(mutex_);
            tasks_[task.key].status = TaskStatus::Transcoding;
        }

        if (task.kind == TaskKind::Zip) {
            run_zip_task(task);
        } else {
            run_task(task);
        }

        {
            std::lock_guard<std::mutex> lock(mutex_);
            // If cancelled during execution, don't update task status
            if (cancelled_.count(task.key)) {
                cancelled_.erase(task.key);
            } else {
                tasks_[task.key] = task;
            }
        }
    }
}

bool TranscodeManager::is_cancelled(const std::string& key) {
    std::lock_guard<std::mutex> lock(mutex_);
    return cancelled_.count(key) > 0;
}

void TranscodeManager::run_zip_task(TranscodeTask& task) {
    std::vector<ZipEntry> entries;
    std::string root_name = task.folder_name.empty() ? "root" : task.folder_name;
    if (task.folder_id.empty()) {
        collect_entries(db_, store_, "", root_name, entries);
    } else {
        // Include the folder itself as the archive root
        ZipEntry dir;
        dir.is_dir = true;
        dir.entry_name = root_name + "/";
        entries.push_back(std::move(dir));
        collect_entries(db_, store_, task.folder_id, root_name, entries);
    }

    std::cout << "[Zip] " << task.key << " (" << entries.size() << " entries) -> "
              << task.cache_path << std::endl;

    std::string error;
    bool ok = write_zip_archive(task.cache_path, entries,
                                [this, &task] { return is_cancelled(task.key); }, error);

    if (!ok) {
        task.status = TaskStatus::Failed;
        task.error = error == "cancelled" ? "cancelled" : error;
        std::cerr << "[Zip] " << task.key << " FAILED: " << error << std::endl;
    } else {
        task.status = TaskStatus::Done;
        std::cout << "[Zip] " << task.key << " DONE" << std::endl;
    }
}

void TranscodeManager::run_task(TranscodeTask& task) {
    // Ensure output directory exists
    fs::create_directories(fs::path(task.cache_path).parent_path());

    std::string cmd = build_ffmpeg_cmd(task);
    std::cout << "[Transcode] " << task.file_id << ": " << cmd << std::endl;

#ifdef _WIN32
    STARTUPINFOW si = {};
    si.cb = sizeof(si);
    si.dwFlags = STARTF_USESHOWWINDOW;
    si.wShowWindow = SW_HIDE;
    PROCESS_INFORMATION pi = {};

    std::wstring wcmd = utf8_to_wide(cmd);
    std::vector<wchar_t> cmd_buf(wcmd.begin(), wcmd.end());
    cmd_buf.push_back(L'\0');

    BOOL ok = CreateProcessW(
        nullptr, cmd_buf.data(), nullptr, nullptr,
        FALSE, CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi);

    if (!ok) {
        task.status = TaskStatus::Failed;
        task.error = "Failed to start ffmpeg (CreateProcess failed)";
        return;
    }

    CloseHandle(pi.hThread);

    {
        std::lock_guard<std::mutex> lock(mutex_);
        processes_[task.key] = pi.hProcess;
    }

    WaitForSingleObject(pi.hProcess, INFINITE);

    {
        std::lock_guard<std::mutex> lock(mutex_);
        processes_.erase(task.key);
    }

    DWORD exit_code = 0;
    GetExitCodeProcess(pi.hProcess, &exit_code);
    CloseHandle(pi.hProcess);

    if (exit_code != 0) {
        task.status = TaskStatus::Failed;
        task.error = "ffmpeg exited with code " + std::to_string(exit_code);
        std::cerr << "[Transcode] " << task.file_id << " FAILED: exit code " << exit_code << std::endl;
        std::error_code ec;
        fs::remove_all(fs::path(task.cache_path).parent_path(), ec);
    } else {
        task.status = TaskStatus::Done;
        std::cout << "[Transcode] " << task.file_id << " DONE" << std::endl;
    }
#else
    int ret = std::system(cmd.c_str());
    if (ret != 0) {
        task.status = TaskStatus::Failed;
        task.error = "ffmpeg exited with code " + std::to_string(ret);
        std::error_code ec;
        fs::remove_all(fs::path(task.cache_path).parent_path(), ec);
    } else {
        task.status = TaskStatus::Done;
    }
#endif
}

static std::string replace_all(std::string str, const std::string& from, const std::string& to) {
    size_t pos = 0;
    while ((pos = str.find(from, pos)) != std::string::npos) {
        str.replace(pos, from.size(), to);
        pos += to.size();
    }
    return str;
}

// Detect if profile uses hardware encoding (needs hwdownload/hwupload for CPU filters)
static bool is_hw_profile(const std::string& profile_name) {
    return profile_name == "nvenc" || profile_name == "qsv" || profile_name == "amf";
}

std::string TranscodeManager::build_ffmpeg_cmd(const TranscodeTask& task) {
    auto it = cfg_.transcode_presets.find(task.preset);
    TranscodePreset preset;
    if (it != cfg_.transcode_presets.end()) {
        preset = it->second;
    }

    // Build video filter chain
    std::string vf;
    if (preset.resolution > 0) {
        vf += "scale=-2:" + std::to_string(preset.resolution);
    }
    if (!task.external_subtitle_path.empty()) {
        if (!vf.empty()) vf += ",";
        vf += "subtitles=" + escape_vf_path(task.external_subtitle_path);
    } else if (task.subtitle_index >= 0) {
        if (!vf.empty()) vf += ",";
        vf += "subtitles=" + escape_vf_path(task.input_path) + ":si=" + std::to_string(task.subtitle_index);
    }

    // For hardware encoders with CPU filters, wrap with format conversion and hwupload
    if (!vf.empty() && is_hw_profile(cfg_.transcode_profile)) {
        std::string hw_pre = "format=nv12,";
        std::string hw_post = ",hwupload";
        vf = hw_pre + vf + hw_post;
    }

    std::string vf_args = vf.empty() ? "" : ("-vf \"" + vf + "\"");

    // Build audio map
    std::string audio_map;
    if (task.audio_index >= 0) {
        audio_map = "-map 0:a:" + std::to_string(task.audio_index);
    } else {
        audio_map = "-map 0:a:0?";
    }

    // Get profile template
    auto pit = cfg_.transcode_profiles.find(cfg_.transcode_profile);
    std::string cmd_template;
    if (pit != cfg_.transcode_profiles.end()) {
        cmd_template = pit->second.command;
    } else {
        cmd_template = "\"{ffmpeg}\" -y -i \"{input}\" {vf_args} -map 0:v:0 {audio_map} -c:v libx264 -crf {crf} -preset {preset} -c:a aac -b:a 128k -movflags +faststart \"{output}\"";
    }

    // Substitute placeholders
    std::string cmd = cmd_template;
    cmd = replace_all(cmd, "{ffmpeg}", cfg_.ffmpeg_path);
    cmd = replace_all(cmd, "{input}", task.input_path);
    cmd = replace_all(cmd, "{output}", task.cache_path);
    cmd = replace_all(cmd, "{vf_args}", vf_args);
    cmd = replace_all(cmd, "{audio_map}", audio_map);
    cmd = replace_all(cmd, "{crf}", std::to_string(preset.crf));
    cmd = replace_all(cmd, "{preset}", preset.preset);

    return cmd;
}

} // namespace kiftd
