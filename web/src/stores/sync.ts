import { defineStore } from 'pinia'
import { ref } from 'vue'

export interface SyncMessage {
  t: string
  fid?: string
  sid?: string
  pos?: number
  playing?: boolean
  n?: number
}

export const useSyncStore = defineStore('sync', () => {
  const connected = ref(false)
  const active = ref(false)
  const memberCount = ref(0)
  const fileId = ref<string | null>(null)
  const folderId = ref<string | null>(null)
  const position = ref(0)
  const playing = ref(false)

  // Callback invoked when a remote message arrives (set by PlayView)
  let onRemote: ((msg: SyncMessage) => void) | null = null
  let ws: WebSocket | null = null
  let reconnectTimer: number | null = null

  function wsUrl(): string {
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
    return `${proto}//${location.host}/api/sync`
  }

  function handleMessage(raw: string) {
    let msg: SyncMessage
    try {
      msg = JSON.parse(raw)
    } catch {
      return
    }
    if (!msg || typeof msg.t !== 'string') return

    if (msg.t === 'state') {
      // Initial state on join (or re-sync)
      memberCount.value = msg.n ?? 1
      fileId.value = msg.fid || null
      folderId.value = msg.sid || null
      position.value = msg.pos ?? 0
      playing.value = msg.playing ?? false
      // Notify PlayView so it can jump to the right video
      onRemote?.(msg)
      return
    }

    // Broadcast operation from another client
    memberCount.value = msg.n ?? memberCount.value
    if (msg.t === 'play') {
      fileId.value = msg.fid || null
      folderId.value = msg.sid || null
      position.value = msg.pos ?? 0
      playing.value = true
    } else if (msg.t === 'pause') {
      position.value = msg.pos ?? position.value
      playing.value = false
    } else if (msg.t === 'resume') {
      position.value = msg.pos ?? position.value
      playing.value = true
    } else if (msg.t === 'seek' || msg.t === 'sync') {
      position.value = msg.pos ?? position.value
    }
    onRemote?.(msg)
  }

  function join() {
    if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) {
      return
    }
    ws = new WebSocket(wsUrl())

    ws.onopen = () => {
      connected.value = true
      active.value = true
      if (reconnectTimer) {
        clearTimeout(reconnectTimer)
        reconnectTimer = null
      }
    }

    ws.onmessage = (ev) => {
      if (typeof ev.data === 'string') handleMessage(ev.data)
    }

    ws.onclose = () => {
      connected.value = false
      active.value = false
      memberCount.value = 0
      fileId.value = null
      folderId.value = null
      position.value = 0
      playing.value = false
      ws = null
    }

    ws.onerror = () => {
      // onclose will fire afterwards
    }
  }

  function leave() {
    if (reconnectTimer) {
      clearTimeout(reconnectTimer)
      reconnectTimer = null
    }
    if (ws) {
      ws.close()
      ws = null
    }
    connected.value = false
    active.value = false
    memberCount.value = 0
    fileId.value = null
    folderId.value = null
    position.value = 0
    playing.value = false
  }

  function send(obj: Record<string, unknown>) {
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(obj))
    }
  }

  function sendPlay(fid: string, sid: string, pos: number) {
    send({ t: 'play', fid, sid, pos })
  }

  function sendPause(pos: number) {
    send({ t: 'pause', pos })
  }

  function sendResume(pos: number) {
    send({ t: 'resume', pos })
  }

  function sendSeek(pos: number) {
    send({ t: 'seek', pos })
  }

  function sendSync(pos: number) {
    send({ t: 'sync', pos })
  }

  function setRemoteHandler(fn: ((msg: SyncMessage) => void) | null) {
    onRemote = fn
  }

  return {
    connected,
    active,
    memberCount,
    fileId,
    folderId,
    position,
    playing,
    join,
    leave,
    sendPlay,
    sendPause,
    sendResume,
    sendSeek,
    sendSync,
    setRemoteHandler,
  }
})
