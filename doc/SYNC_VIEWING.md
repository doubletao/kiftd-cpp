# 同步观看（Sync Viewing）设计文档

## 1. 需求概述

多设备登录同一账号后，可进入"共同观看"模式：所有加入的客户端实时同步播放状态——任何一端的播放、暂停、跳转进度等操作，其他端自动跟随。

### 设计原则

- **电视机-遥控器模型**：服务器维护唯一一份房间状态（电视机），所有客户端均为对等遥控器
- **纯内存态**：不持久化、不落库，服务器重启即失效
- **零侵入**：仅新增模块，不修改任何现有逻辑
- **操作以服务器为准**：先到先得，无冲突仲裁

## 2. 架构设计

```
┌──────────────────────────────────────────────────────┐
│                    服务器（电视机）                     │
│  ┌─────────────────────────────────────────────────┐ │
│  │ RoomState: { fid, sid, pos, playing, updated }  │ │
│  │ Members:   [conn1, conn2, ...]                  │ │
│  └─────────────────────────────────────────────────┘ │
│         ↑ 收到指令更新状态          ↓ 广播给其他成员    │
└──────────────────────────────────────────────────────┘
        ↑↓                              ↑↓
   ┌─────────┐                    ┌─────────┐
   │ 客户端A  │   ←── WebSocket ──→ │ 客户端B  │
   │ (遥控器) │                    │ (遥控器) │
   └─────────┘                    └─────────┘
```

### 核心行为

| 事件 | 服务器行为 |
|------|-----------|
| 客户端连接 | 校验 Cookie → 加入 Members → 单发当前 `RoomState` |
| 收到操作指令 | 更新 `RoomState` → 广播给除发送者外的所有成员 |
| 客户端断开 | 从 Members 移除；若 Members 为空，清空 `RoomState` |
| 服务器重启 | 内存态丢失，所有客户端连接断开，需重新加入 |

## 3. 消息协议

基于 WebSocket 文本帧，JSON 格式。

### 3.1 客户端 → 服务器

| 消息 | 字段 | 说明 |
|------|------|------|
| `{"t":"play","fid":"...","sid":"...","pos":0}` | fid: fileId, sid: folderId, pos: 起始位置 | 播放/打开视频 |
| `{"t":"pause","pos":12.5}` | pos: 当前进度 | 暂停 |
| `{"t":"resume","pos":12.5}` | pos: 当前进度 | 继续播放 |
| `{"t":"seek","pos":45.0}` | pos: 目标进度 | 拖动进度条 |
| `{"t":"sync","pos":13.0}` | pos: 当前进度 | 5秒心跳同步 |

### 3.2 服务器 → 客户端

| 消息 | 触发时机 | 字段说明 |
|------|----------|----------|
| `{"t":"state","fid":"...","sid":"...","pos":12.5,"playing":true,"n":2}` | 客户端加入时单发 | 当前房间状态；fid/sid 为空表示无播放 |
| `{"t":"play","fid":"...","sid":"...","pos":0,"n":2}` | 收到 play 指令 | 广播给其他成员 |
| `{"t":"pause","pos":12.5,"n":2}` | 收到 pause 指令 | 广播给其他成员 |
| `{"t":"resume","pos":12.5,"n":2}` | 收到 resume 指令 | 广播给其他成员 |
| `{"t":"seek","pos":45.0,"n":2}` | 收到 seek 指令 | 广播给其他成员 |
| `{"t":"sync","pos":13.0,"n":2}` | 收到 sync 指令 | 广播给其他成员 |

> `n` 为当前房间成员总数（含发送者），供 UI 显示在线人数。

### 3.3 协议约定

- 所有消息均含 `t` 字段标识类型
- 服务器广播时附加 `from` 字段（发送者 connection id），客户端忽略自己发出的消息
- 客户端收到 `state` 消息时，若 `fid` 非空则自动跳转到对应视频并定位进度

## 4. 后端实现

### 4.1 新增文件

```
src/controllers/sync_controller.h    # 声明 register_sync_routes
src/controllers/sync_controller.cpp  # 实现
```

### 4.2 核心数据结构

```cpp
// sync_controller.cpp 内部，匿名命名空间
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

    std::optional<Room> g_room;  // 全局唯一房间，空表示无人
    std::mutex g_room_mutex;     // 保护 g_room
}
```

### 4.3 WebSocket 路由

```cpp
void register_sync_routes(crow::SimpleApp& app, const std::string& secret_key) {
    CROW_WEBSOCKET_ROUTE(app, "/api/sync")
        .onopen([&](crow::websocket::connection& conn) {
            // 1. 从 Cookie 验证身份（复用 get_user 逻辑）
            // 2. 加入 g_room.members
            // 3. 单发当前 state 给该连接
        })
        .onmessage([&](crow::websocket::connection& conn,
                       const std::string& data, bool is_binary) {
            // 1. 解析 JSON
            // 2. 根据 t 字段更新 g_room.state
            // 3. 广播给 members 中除 conn 外的所有连接
        })
        .onclose([&](crow::websocket::connection& conn,
                     const std::string& reason) {
            // 1. 从 members 移除
            // 2. 若 members 为空，重置 g_room
        });
}
```

### 4.4 线程安全

Crow 的 WebSocket handler 在 Asio io_context 线程池中执行，需用 `std::mutex` 保护 `g_room` 的读写。

## 5. 前端实现

### 5.1 新增文件

```
web/src/stores/sync.ts   # Pinia store：连接管理 + 状态 + 操作方法
```

### 5.2 Store 设计

```typescript
// stores/sync.ts
interface SyncState {
  connected: boolean      // WebSocket 是否已连接
  active: boolean         // 是否在同步模式
  memberCount: number     // 房间成员数
  // 当前播放状态（服务器同步来的）
  fileId: string | null
  folderId: string | null
  position: number
  playing: boolean
}

// Actions
join()                    // 连接 WebSocket，发送加入
leave()                   // 断开连接
sendPlay(fid, sid, pos)   // 发送播放指令
sendPause(pos)            // 发送暂停指令
sendResume(pos)           // 发送继续指令
sendSeek(pos)             // 发送跳转指令
sendSync(pos)             // 发送心跳
```

### 5.3 PlayView.vue 改动

| 位置 | 改动 |
|------|------|
| `onPlay/onPause` 事件 | 若 `sync.active`，调用 `sendPlay/sendPause` |
| `onTimeUpdate` | 若 `sync.active`，每5秒调用 `sendSync` |
| `onSeek`（进度条拖动） | 若 `sync.active`，调用 `sendSeek` |
| store 消息回调 | 收到 `play/pause/seek/sync` 时执行对应 video 操作 |
| store `state` 消息 | 收到后 `router.push` 到对应视频并 seek |

### 5.4 HomeView.vue 改动

导航栏新增"共同观看"按钮：
- 点击 → `sync.join()`，显示房间状态（成员数）
- 再次点击 → `sync.leave()`

## 6. 边界情况

| 场景 | 处理 |
|------|------|
| 服务器重启 | 内存态丢失，客户端 WebSocket 断开 → 前端提示并退出同步模式 |
| 主控断开 | 其他成员收到 `state` 更新（或连接断开），房间继续存在 |
| 所有成员断开 | `g_room` 重置为空 |
| 被控手动操作 | 正常广播给其他人，以服务器收到顺序为准 |
| 网络延迟 | 5秒 `sync` 心跳兜底，修正进度偏差 |
| 未登录用户连接 | `onopen` 时校验 Cookie，失败则关闭连接 |
| 重复加入 | 同一 connection 重复 `join` 幂等处理 |

## 7. 改动清单

| 文件 | 类型 | 说明 |
|------|------|------|
| `src/controllers/sync_controller.h` | 新增 | 路由声明 |
| `src/controllers/sync_controller.cpp` | 新增 | WebSocket 实现 |
| `src/main.cpp` | 修改 | +1 行注册路由 |
| `web/src/stores/sync.ts` | 新增 | 同步状态管理 |
| `web/src/views/PlayView.vue` | 修改 | 事件挂接（~60行） |
| `web/src/views/HomeView.vue` | 修改 | 菜单按钮（~20行） |
