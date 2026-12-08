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

export const deleteFolder = (id: string) => api.delete(`/folders/${id}`)

// Files
export const uploadFile = (folderId: string, file: File, onProgress?: (p: number) => void) => {
  const form = new FormData()
  form.append('folder_id', folderId)
  form.append('file', file)
  return api.post('/files/upload', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    timeout: 0,
    onUploadProgress: onProgress ? (e) => onProgress(Math.round((e.loaded / (e.total || 1)) * 100)) : undefined
  })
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
