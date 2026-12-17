import axios from 'axios'
import { sha256 } from '../utils/sha256'

const api = axios.create({
  baseURL: '/api',
  timeout: 30000
})

// Auth
export async function login(username: string, password: string) {
  const hashed = await sha256(password)
  return api.post('/auth/login', { username, password: hashed })
}

export const logout = () => api.post('/auth/logout')

export const getMe = () => api.get('/auth/me')

// Admin - User Management
export const getUsers = () => api.get('/users')

export async function createUser(username: string, password: string) {
  const hashed = await sha256(password)
  return api.post('/users', { username, password: hashed })
}

export const deleteUser = (username: string) => api.delete(`/users/${username}`)

export async function resetPassword(username: string, password: string) {
  const hashed = await sha256(password)
  return api.put(`/users/${username}/password`, { password: hashed })
}

// User - Self Service
export async function changePassword(oldPassword: string, newPassword: string) {
  const oldHashed = await sha256(oldPassword)
  const newHashed = await sha256(newPassword)
  return api.put('/users/me/password', { old_password: oldHashed, new_password: newHashed })
}

export const deleteMyAccount = () => api.delete('/users/me')

// Folders
export const getFolder = (id: string, pageSize?: number) =>
  api.get(`/folders/${id}`, { params: pageSize ? { page_size: pageSize } : undefined })

export const createFolder = (name: string, parentId: string) =>
  api.post('/folders', { name, parent_id: parentId })

export const mvFolder = (id: string, name: string, parentId: string) =>
  api.put(`/folders/${id}`, { name, parent_id: parentId })

export const setFolderSkip = (folderId: string, skipIntro: number, skipOutro: number) =>
  api.put(`/folders/${folderId}/skip`, { skip_intro: skipIntro, skip_outro: skipOutro })

export const deleteFolder = (id: string) => api.delete(`/folders/${id}`)

// Files
const uploadFileOnce = (folderId: string, file: File, onProgress: (loaded: number, total: number) => void,
                        signal: AbortSignal, uploadId: string) => {
  const form = new FormData()
  form.append('folder_id', folderId)
  form.append('file', file)
  return api.post('/files/upload', form, {
    headers: { 'Content-Type': 'multipart/form-data', 'X-Upload-Id': uploadId },
    timeout: 0,
    signal,
    onUploadProgress: (e) => onProgress(e.loaded, e.total || 0)
  })
}

// 不依赖 crypto.randomUUID()：局域网 IP 的 http 页面不是 secure context，该 API 不可用
function genUploadId() {
  return `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}-${Math.random().toString(36).slice(2, 10)}`
}

const UPLOAD_RETRY_BASE_MS = 1000
const UPLOAD_RETRY_MAX_MS = 30000
// 上传过程中连续这么久没有新数据，就认为连接已静默断开，主动中断并重试。
// 浏览器在 TCP 静默断开时可能几分钟都不报错，只靠它自己发现太慢。
const UPLOAD_STALL_TIMEOUT_MS = 60000

// 只有"连接层面"的失败值得重试：没有响应（连接被重置/中断/超时）或服务端 5xx。
// 4xx 属于请求本身的问题（401 会话失效、400 文件非法、404 目录不存在），重试无意义。
function isRetryableUploadError(err: any): boolean {
  if (!err?.isAxiosError) return false
  // 主动取消（页面关闭、组件卸载等）不再重试
  if (err.code === 'ERR_CANCELED') return false
  const status: number | undefined = err.response?.status
  if (status === undefined) return true
  return status >= 500 || status === 408 || status === 429
}

function sleep(ms: number) {
  return new Promise<void>(resolve => setTimeout(resolve, ms))
}

export interface UploadCallbacks {
  onProgress?: (p: number) => void
  /** 每次自动重试前回调：attempt 从 1 开始，delayMs 为本次等待时长 */
  onRetry?: (attempt: number, delayMs: number) => void
}

/**
 * 上传单个文件。连接中断 / 静默卡死 / 服务端 5xx 会以指数退避（1s→30s，带抖动）
 * 无限重试，直到成功或遇到不可重试的错误（4xx）。
 * 不做断点续传，每次重试重新发送整个文件；但同一文件的所有重试携带同一个
 * upload_id，服务端据此去重，不会因"已入库但响应丢失"产生重复文件。
 */
export async function uploadFile(folderId: string, file: File, callbacks: UploadCallbacks = {}) {
  const { onProgress, onRetry } = callbacks
  const uploadId = genUploadId()
  for (let attempt = 0; ; attempt++) {
    const controller = new AbortController()
    let lastLoaded = -1
    let lastActive = Date.now()
    let stalled = false
    let bodySent = false

    const watchdog = setInterval(() => {
      // 请求体全部发出后不再有 progress 事件，服务端可能正在慢速落盘，
      // 此时不能按卡死处理（误杀会中止一次正常的上传），交给 axios 自行检测连接错误
      if (!bodySent && Date.now() - lastActive >= UPLOAD_STALL_TIMEOUT_MS) {
        stalled = true
        controller.abort()
      }
    }, 5000)

    try {
      return await uploadFileOnce(folderId, file, (loaded, total) => {
        if (loaded !== lastLoaded) {
          lastLoaded = loaded
          lastActive = Date.now()
        }
        if (total > 0 && loaded >= total) bodySent = true
        onProgress?.(Math.round((loaded / (total || 1)) * 100))
      }, controller.signal, uploadId)
    } catch (err: any) {
      // HTTP 状态优先：4xx 不因 stalled 而被误判为可重试
      if (err?.code === 'ERR_CANCELED') {
        // 卡死触发的 abort 视为可重试；其余取消（页面关闭等）直接放弃
        if (!stalled) throw err
      } else if (!isRetryableUploadError(err)) {
        throw err
      }
    } finally {
      clearInterval(watchdog)
    }

    // 指数退避: 1s, 2s, 4s, 8s, 16s, 30s, 30s, ...
    const backoff = Math.min(UPLOAD_RETRY_BASE_MS * 2 ** Math.min(attempt, 5), UPLOAD_RETRY_MAX_MS)
    // ±20% 抖动，避免多个文件同时重试撞在一起
    const delay = Math.round(backoff * (0.8 + Math.random() * 0.4))
    onRetry?.(attempt + 1, delay)
    onProgress?.(0)
    await sleep(delay)
  }
}

export const downloadFile = (id: string, name: string) => {
  const a = document.createElement('a')
  a.href = `/api/files/${id}/download`
  a.download = name
  a.click()
}

export const mvFile = (id: string, name: string, folderId: string) =>
  api.put(`/files/${id}`, { name, folder_id: folderId })

export const deleteFile = (id: string) => api.delete(`/files/${id}`)

export const getPreviewUrl = (id: string) => `/api/files/${id}/preview`

// Shares
export const createShare = (fileId: string, expireAt?: string) =>
  api.post('/shares', { file_id: fileId, expire_at: expireAt || null })

export const getMyShares = () => api.get('/shares/mine')

export const deleteShare = (id: string) => api.delete(`/shares/${id}`)

// Transcode
export const getTranscodeConfig = () => api.get('/config/transcode')

export const probeFile = (id: string) => api.post(`/files/${id}/probe`)

export const submitTranscode = (id: string, preset: string, audioIndex: number, subtitleIndex?: number, externalSubtitlePath?: string) =>
  api.post(`/files/${id}/transcode`, { preset, audio_index: audioIndex, subtitle_index: subtitleIndex ?? -1, external_subtitle_path: externalSubtitlePath || '' })

export const getTranscodeStatus = (id: string) => api.get(`/files/${id}/transcode/status`)

export const deleteTranscode = (id: string) => api.delete(`/files/${id}/transcode`)

export const getTranscodeStreamUrl = (id: string) => `/api/files/${id}/transcode/stream`

export const getLivePlaylistUrl = (id: string, startSegment?: number) => {
  const params = startSegment && startSegment > 0 ? `?start=${startSegment}` : ''
  return `/api/files/${id}/live.m3u8${params}`
}

export const getTranscodeTasks = () => api.get('/transcode/tasks')

export const reorderTranscodeTask = (key: string, direction: number) =>
  api.put('/transcode/tasks/reorder', { key, direction })

// Folder zip
export const submitFolderZip = (folderId: string) => api.post(`/folders/${folderId}/zip`)

export const getFolderZipStatus = (folderId: string) => api.get(`/folders/${folderId}/zip/status`)

export const getFolderZipUrl = (folderId: string) => `/api/folders/${folderId}/zip/download`

export const deleteFolderZip = (folderId: string) => api.delete(`/folders/${folderId}/zip`)

// Play History
export const getPlayHistory = () => api.get('/play-history')

export const updatePlayHistory = (folderId: string, fileId: string, position: number, duration: number,
  preset?: string, audioIndex?: number, subtitleIndex?: number, externalSubtitlePath?: string) =>
  api.put('/play-history', {
    folder_id: folderId, file_id: fileId, position, duration,
    ...(preset !== undefined ? { preset, audio_index: audioIndex ?? 0, subtitle_index: subtitleIndex ?? -1, external_subtitle_path: externalSubtitlePath ?? '' } : {})
  })

export const deletePlayHistory = (folderId: string) => api.delete(`/play-history/${folderId}`)

// Read History (PDF)
export const getReadHistory = () => api.get('/read-history')

export const updateReadHistory = (folderId: string, fileId: string, page: number, totalPages: number) =>
  api.put('/read-history', { folder_id: folderId, file_id: fileId, page, total_pages: totalPages })

export const deleteReadHistory = (folderId: string) => api.delete(`/read-history/${folderId}`)

// Server-rendered PDF pages (image-based reader)
export const getPdfPages = (id: string) => api.get(`/files/${id}/pages`)

export const getPdfPageUrl = (id: string, page: number, width?: number) =>
  `/api/files/${id}/page/${page}${width ? `?w=${width}` : ''}`
