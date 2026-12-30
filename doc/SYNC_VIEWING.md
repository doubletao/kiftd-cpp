# 同步观看（Sync Viewing）设计文档

## 1. 需求概述

同一账号在多设备同时登录后，可进入"共同观看"模式：所有加入的客户端实时同步播放状态——任何一端的播放、暂停、跳转进度等操作，其他端自动跟随。

### 设计原则

- **电视机-遥控器模型**：服务器按用户维护唯一一份房间状态（电视机），同一账号的客户端均为对等遥控器；不同账号的房间互相隔离
- **纯内存态**：不持久化、不落库，服务器重启即失效
- **零侵入**：仅新增模块，不修改现有播放/存储逻辑
- **操作以服务器为准**：先到先得，无冲突仲裁

## 2. 架构设计

```
┌──────────────────────────────────────────────────────┐
│             服务器（每个用户一个房间/电视机）            │
│  ┌─────────────────────────────────────────────────┐ │
│  │ RoomState: { fid, sid, pos, playing }           │ │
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
| 客户端连接 | 校验 Cookie/`kiftd_user` 鉴权 → 加入对应用户房间的 Members → 单发当前 `RoomState`，并向其他成员广播 `members`（人数） |
| 收到操作指令 | 校验参数与 `fid` → 更新 `RoomState` → 广播给除发送者外的所有成员 |
| 客户端断开 | 从 Members 移除；若 Members 非空，向剩余成员广播 `members`；若 Users 房间为空，删除该房间 |
| 服务器重启 | 内存态丢失，所有客户端连接断开，需重新加入 |

## 3. 消息协议

基于 WebSocket 文本帧，JSON 格式；单帧上限 4096 字节。所有消息均含 `t` 字段。

### 3.1 客户端 → 服务器

| 消息 | 字段 | 说明 |
|------|------|------|
| `{"t":"play","fid":"...","sid":"...","pos":0}` | fid: fileId, sid: folderId, pos: 起始位置 | 播放/打开视频；房间为空时用于声明当前视频 |
| `{"t":"pause","fid":"...","pos":12.5}` | fid: 必须为房间当前视频, pos: 当前进度 | 暂停 |
| `{"t":"resume","fid":"...","pos":12.5}` | 同上 | 继续播放 |
| `{"t":"seek","fid":"...","pos":45.0}` | 同上 | 拖动进度条 |
| `{"t":"sync","fid":"...","pos":13.0}` | 同上 | 5秒心跳同步 |

> 非 `play` 指令若 `fid` 缺失或与房间当前 `file_id` 不同，服务器直接忽略，防止不同视频的客户端互相覆盖进度。

### 3.2 服务器 → 客户端

| 消息 | 触发时机 | 字段说明 |
|------|----------|----------|
| `{"t":"state","fid":"...","sid":"...","pos":12.5,"playing":true,"n":2}` | 客户端加入时单发 | 当前房间状态；`fid` 为空表示房间尚未确定视频 |
| `{"t":"members","n":3}` | 成员加入/离开时广播 | 当前房间成员总数（含本人） |
| `{"t":"play","fid":"...","sid":"...","pos":0,"n":2}` | 收到 `play` 指令 | 广播给其他成员 |
| `{"t":"pause","fid":"...","sid":"...","pos":12.5,"n":2}` | 收到 `pause` 指令 | 广播给其他成员 |
| `{"t":"resume","fid":"...","sid":"...","pos":12.5,"n":2}` | 收到 `resume` 指令 | 广播给其他成员 |
| `{"t":"seek","fid":"...","sid":"...","pos":45.0,"n":2}` | 收到 `seek` 指令 | 广播给其他成员 |
| `{"t":"sync","fid":"...","sid":"...","pos":13.0,"n":2}` | 收到 `sync` 指令 | 广播给其他成员 |

> 所有广播消息均携带房间当前 `fid`/`sid`/`pos`/`n`，客户端收到后仅对 `fid` 等于当前播放文件的消息生效。
> 服务器不回显给发送者，发送端本地同步更新 store 中的房间状态（`fid`/`pos`/`playing`）。

### 3.3 协议约定

- 服务器广播不包含 `from` 字段；客户端通过"不接收自己的消息 + 本地状态镜像"维护状态
- 客户端收到 `state` 消息时，若 `fid` 非空且不是当前视频，则自动跳转到对应视频并定位进度
- 本地视频操作在远端操作后的 600ms 窗口内被抑制，避免回显
- `live`（边转边播）模式使用本地 HLS 时间轴，位置口径与其它模式不同，不参与同步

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

    std::unordered_map<std::string, Room> g_rooms; // 按用户名分房间
    std::mutex g_room_mutex;
}
```

### 4.3 WebSocket 路由

```cpp
void register_sync_routes(crow::SimpleApp& app, const std::string& secret_key) {
    CROW_WEBSOCKET_ROUTE(app, "/api/sync")
        .max_payload(4096)
        .onaccept(...)   // 从 Cookie 验证身份
        .onopen(...)     // 加入对应用户房间，发送 state + 广播 members
        .onmessage(...)  // try/catch 解析 JSON，校验字段类型与 fid，更新状态并广播
        .onclose(...);   // 离开房间，房间为空时销毁；否则广播 members
}
```

### 4.4 线程安全

Crow 的 WebSocket handler 在 Asio io_context 线程池中执行，需用 `std::mutex` 保护 `g_rooms` 的读写。状态更新、构造广播消息与发送在同一个临界区内完成，保证顺序一致。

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
  fileId: string | null   // 房间当前视频
  folderId: string | null
  position: number
  playing: boolean
}

// Actions
join()                    // 连接 WebSocket（旧 socket 的关闭事件不会污染新连接）
leave()                   // 断开连接并清空状态
sendPlay(fid, sid, pos)   // 发送播放指令并本地镜像状态
sendPause(fid, pos)       // 发送暂停指令
sendResume(fid, pos)      // 发送继续指令
sendSeek(fid, pos)        // 发送跳转指令
sendSync(fid, pos)        // 发送心跳
```

### 5.3 PlayView.vue 改动

| 位置 | 改动 |
|------|------|
| `onVideoPlay/onVideoPause/onVideoSeeked` | 仅当房间为空或房间视频与当前视频一致、且非 live 模式时发送 |
| 5 秒心跳 | 仅当视频已加载（`readyState >= 1`）且当前文件等于房间 `fileId` 时发送 |
| store 消息回调 | 收到 `play/pause/seek/sync` 时校验 `fid` 后执行；`state` 收到后跨视频跳转 |
| 顶栏 | 显示同步状态/人数，提供"退出同步"按钮 |
| 挂载时 | 若在 HomeView 已加入同步，用 store 中缓存的房间状态对齐当前播放 |

### 5.4 Android 端（`SyncClient.kt` / `PlayerScreen.kt`）

| 位置 | 改动 |
|------|------|
| `SyncClient` | 通过 `serverUrlProvider` 动态读取服务器地址；状态更新统一在主线程；URL 为空/非法时给出错误提示 |
| `PlayerScreen` | 所有远端操作校验 `fid == currentFid`；自动切集发送 `play`；心跳仅在房间视频一致时发送；退出登录时断开同步 |
| 限制 | Android 播放器不支持跨视频导航；房间播放其他视频时，本端不发送操作也不应用远端定位 |

### 5.5 HomeView.vue 改动

导航栏新增"Watch Together"按钮：
- 点击 → `sync.join()`，显示房间状态（成员数）
- 再次点击 → `sync.leave()`
- 退出登录时自动断开同步

## 6. 边界情况

| 场景 | 处理 |
|------|------|
| 服务器重启 | 内存态丢失，客户端 WebSocket 断开 → 复位同步状态并提示错误 |
| 某个成员断开 | 其余成员收到 `members` 更新；房间继续存在 |
| 所有成员断开 | 删除对应用户的房间 |
| 被控手动操作 | 正常广播给其他人，以服务器收到顺序为准 |
| 不同视频的客户端 | 非 `play` 指令按 `fid` 过滤；不会互相拉偏进度 |
| 网络延迟 | 5秒 `sync` 心跳兜底，修正进度偏差（>2s） |
| 未登录用户连接 | `onaccept` 校验 `kiftd_user` Cookie，失败则拒绝握手 |
| 畸形 JSON / 非文本字段 | 解析异常捕获并丢弃，不会导致进程崩溃 |
| 超大帧 | 超过 4096 字节断开连接 |
| 重复加入 | 同一连接重复 `join` 幂等处理 |
| live 模式 | 不参与同步（位置口径不同） |

## 7. 改动清单

| 文件 | 类型 | 说明 |
|------|------|------|
| `src/controllers/sync_controller.h` | 新增 | 路由声明 |
| `src/controllers/sync_controller.cpp` | 新增 | WebSocket 实现（按用户分房间、异常防护） |
| `src/main.cpp` | 修改 | +1 行注册路由 |
| `web/src/stores/sync.ts` | 新增 | 同步状态管理 |
| `web/src/views/PlayView.vue` | 修改 | 事件挂接与远端处理 |
| `web/src/views/HomeView.vue` | 修改 | 菜单按钮与登出清理 |
| `android/.../SyncClient.kt` | 新增 | Android WebSocket 客户端 |
| `android/.../PlayerScreen.kt` | 修改 | 播放器同步挂接 |
| `android/.../KiftdApp.kt` / `Models.kt` / `MainActivity.kt` | 修改 | 初始化、模型与登出清理 |
