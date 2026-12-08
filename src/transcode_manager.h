#pragma once
#include <string>
#include <map>
#include <deque>
#include <set>
#include <mutex>
#include <condition_variable>
#include <thread>
#include <vector>
#include <atomic>
#include "config.h"
#include "database.h"
#include "filestore.h"

namespace kiftd {

enum class TaskStatus { Pending, Transcoding, Done, Failed };

// Video transcodes and folder zips share one queue so a low-end machine never
// runs ffmpeg and zip I/O at the same time.
enum class TaskKind { Video, Zip };

struct TranscodeTask {
    TaskKind kind = TaskKind::Video;
    std::string key;          // unique key: file_id (video), "zip:" + folder_id (zip)
    // Video fields
    std::string file_id;
    std::string input_path;   // absolute path to source file
    std::string preset;       // fast/medium/high
    int audio_index = 0;
    int subtitle_index = -1;
    std::string external_subtitle_path;
    // Zip fields
    std::string folder_id;
    std::string folder_name;
    // Shared
    std::string cache_path;   // absolute output path
    TaskStatus status = TaskStatus::Pending;
    std::string error;
};

class TranscodeManager {
public:
    TranscodeManager(const Config& cfg, Database& db, FileStore& store);
    ~TranscodeManager();

    void start();
    void stop();

    // Submit a transcode task. Returns false if already running.
    bool submit(const std::string& file_id, const std::string& input_path,
                const std::string& cache_path, const std::string& preset,
                int audio_index, int subtitle_index,
                const std::string& external_subtitle_path = "");

    // Submit a folder zip task. Returns false if one is already queued/running.
    bool submit_zip(const std::string& folder_id, const std::string& folder_name,
                    const std::string& archive_path);

    // Query task status. Returns status from task map or checks disk.
    std::string get_status(const std::string& file_id) const;
    std::string get_zip_status(const std::string& folder_id) const;

    // Cancel a running/pending task. Kills ffmpeg if running, removes from queue, cleans cache.
    bool cancel(const std::string& file_id);
    bool cancel_zip(const std::string& folder_id);

    // Delete transcode cache file
    bool delete_cache(const std::string& cache_path);

    // Delete a finished zip archive and forget the task entry
    bool delete_zip_cache(const std::string& folder_id, const std::string& archive_path);

    // Check if cache exists on disk
    static bool cache_exists(const std::string& cache_path);

    // Get all tasks (for task list page)
    std::vector<TranscodeTask> get_all_tasks() const;

    // Move a pending task up or down in queue. direction: -1=up, 1=down
    bool reorder_task(const std::string& task_key, int direction);

private:
    void worker_loop();
    void run_task(TranscodeTask& task);
    void run_zip_task(TranscodeTask& task);
    std::string build_ffmpeg_cmd(const TranscodeTask& task);
    bool is_cancelled(const std::string& key);

    const Config& cfg_;
    Database& db_;
    FileStore& store_;

    mutable std::mutex mutex_;
    std::condition_variable cv_;
    std::deque<TranscodeTask> queue_;
    std::map<std::string, TranscodeTask> tasks_;  // key -> task
    std::set<std::string> cancelled_;             // task keys pending cancellation
    std::vector<std::thread> workers_;
    std::atomic<bool> running_{false};

#ifdef _WIN32
    std::map<std::string, void*> processes_;  // task key -> HANDLE
#else
    std::map<std::string, int> processes_;    // task key -> pid
#endif
};

} // namespace kiftd
