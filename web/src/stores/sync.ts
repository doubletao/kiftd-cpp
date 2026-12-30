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

  function wsUrl(): string {
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:'
    return `${proto}//${location.host}/api/sync`
  }

  function resetState() {
    connected.value = false
    active.value = false
    memberCount.value = 0
    fileId.value = null
    folderId.value = null
    position.value = 0
    playing.value = false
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
      // Initial state on join
      memberCount.value = msg.n ?? 1
      fileId.value = msg.fid || null
      folderId.value = msg.sid || null
      position.value = msg.pos ?? 0
      playing.value = msg.playing ?? false
      // Notify PlayView so it can jump to the right video
      onRemote?.(msg)
      return
    }

    if (msg.t === 'members') {
      memberCount.value = msg.n ?? memberCount.value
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
    const sock = new WebSocket(wsUrl())
    ws = sock

    // Every handler checks that `sock` is still the active socket, so a close
    // event from a replaced socket cannot wipe the new connection's state.
    sock.onopen = () => {
      if (ws !== sock) return
      connected.value = true
      active.value = true
    }

    sock.onmessage = (ev) => {
      if (ws !== sock) return
      if (typeof ev.data === 'string') handleMessage(ev.data)
    }

    sock.onclose = () => {
      if (ws !== sock) return
      ws = null
      resetState()
    }

    sock.onerror = () => {
      // onclose will fire afterwards
    }
  }

  function leave() {
    if (ws) {
      const sock = ws
      ws = null
      sock.close()
    }
    resetState()
  }

  function send(obj: Record<string, unknown>) {
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(obj))
    }
  }

  // Local sends also mirror the server room state: the server does not echo
  // messages back to their sender, so this client would otherwise never learn
  // which file the room is playing or its own latest position.
  function sendPlay(fid: string, sid: string, pos: number) {
    fileId.value = fid
    folderId.value = sid
    position.value = pos
    playing.value = true
    send({ t: 'play', fid, sid, pos })
  }

  function sendPause(fid: string, pos: number) {
    if (fileId.value !== fid) return
    position.value = pos
    playing.value = false
    send({ t: 'pause', fid, pos })
  }

  function sendResume(fid: string, pos: number) {
    if (fileId.value !== fid) return
    position.value = pos
    playing.value = true
    send({ t: 'resume', fid, pos })
  }

  function sendSeek(fid: string, pos: number) {
    if (fileId.value !== fid) return
    position.value = pos
    send({ t: 'seek', fid, pos })
  }

  function sendSync(fid: string, pos: number) {
    if (fileId.value !== fid) return
    position.value = pos
    send({ t: 'sync', fid, pos })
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
