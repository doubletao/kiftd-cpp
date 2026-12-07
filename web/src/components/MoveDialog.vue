<template>
  <div v-if="visible" class="dialog-overlay" @click.self="close">
    <div class="dialog">
      <div class="dialog-header">
        <h3>Move</h3>
        <button class="btn-close" @click="close">&times;</button>
      </div>

      <div class="dialog-body">
        <div class="field-group">
          <label class="field-label">Name</label>
          <input v-model="draftName" class="field-input" @keyup.enter="doMove" />
        </div>

        <div class="field-group">
          <label class="field-label">Destination</label>
          <div class="path-bar">
            <button class="btn-path" @click="navigate('root')">ROOT</button>
            <template v-for="bc in breadcrumb" :key="bc.id">
              <span class="path-sep">/</span>
              <button class="btn-path" @click="navigate(bc.id)">{{ bc.name }}</button>
            </template>
          </div>

          <div class="folder-list">
            <div v-if="loading" class="list-hint">Loading...</div>
            <template v-else>
              <div v-if="currentDirParentId" class="folder-item" @click="navigate(currentDirParentId)">
                <span class="folder-icon">&#128193;</span> ..
              </div>
              <div v-for="f in visibleSubfolders" :key="f.id" class="folder-item" @click="navigate(f.id)">
                <span class="folder-icon">&#128193;</span> {{ f.name }}
              </div>
              <div v-if="!visibleSubfolders.length" class="list-hint">No subfolders</div>
            </template>
          </div>

          <div class="dest-hint">
            Move to: <strong>{{ currentPath || 'ROOT' }}</strong>
          </div>
        </div>
      </div>

      <div class="dialog-actions">
        <button class="btn" @click="close">Cancel</button>
        <button class="btn btn-primary" :disabled="!canSubmit" @click="doMove">Move</button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { getFolder, mvFile, mvFolder } from '../api'

const props = defineProps<{
  visible: boolean
  kind: 'file' | 'folder'
  id: string
  name: string
  /** Parent id of the moved item; used to forbid moving a folder into itself */
  parentId: string
}>()

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'moved'): void
}>()

const draftName = ref('')
const targetId = ref('root')
const breadcrumb = ref<{ id: string; name: string }[]>([])
const subfolders = ref<any[]>([])
const loading = ref(false)

const currentPath = computed(() => {
  if (targetId.value === 'root') return ''
  return breadcrumb.value.map(b => b.name).join(' / ')
})

// Parent of the directory currently being browsed (".."), '' at root.
// breadcrumb includes the current folder as its last element.
const currentDirParentId = computed(() => {
  if (targetId.value === 'root') return ''
  if (breadcrumb.value.length <= 1) return 'root'
  return breadcrumb.value[breadcrumb.value.length - 2].id
})

// A folder cannot be moved into itself, so hide it from the listing
const visibleSubfolders = computed(() =>
  props.kind === 'folder' ? subfolders.value.filter(f => f.id !== props.id) : subfolders.value
)

const canSubmit = computed(() => {
  if (!draftName.value.trim()) return false
  // No-op: same name and same location
  if (draftName.value.trim() === props.name && targetId.value === props.parentId) return false
  return true
})

watch(() => props.visible, (v) => {
  if (!v) return
  draftName.value = props.name
  targetId.value = props.parentId || 'root'
  loadDir(targetId.value)
})

async function loadDir(id: string) {
  loading.value = true
  try {
    const res = await getFolder(id, 1000)
    subfolders.value = res.data.folders || []
    breadcrumb.value = res.data.breadcrumb || []
    // Root has no breadcrumb, keep parentId empty
    targetId.value = id
  } catch {
    subfolders.value = []
  } finally {
    loading.value = false
  }
}

function navigate(id: string) {
  loadDir(id)
}

async function doMove() {
  if (!canSubmit.value) return
  const name = draftName.value.trim()
  const parentId = targetId.value === 'root' ? '' : targetId.value
  try {
    if (props.kind === 'file') {
      await mvFile(props.id, name, parentId)
    } else {
      await mvFolder(props.id, name, parentId)
    }
    emit('moved')
    emit('close')
  } catch (e: any) {
    alert(e.response?.data?.error || 'Move failed')
  }
}

function close() {
  emit('close')
}
</script>

<style scoped>
.dialog-overlay {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.4);
  display: flex;
  justify-content: center;
  align-items: center;
  z-index: 50;
}
.dialog {
  background: white;
  border-radius: 10px;
  width: 460px;
  max-height: 80vh;
  display: flex;
  flex-direction: column;
  box-shadow: 0 10px 40px rgba(0, 0, 0, 0.2);
}
.dialog-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 1rem 1.5rem;
  border-bottom: 1px solid #eee;
}
.dialog-header h3 {
  margin: 0;
  font-size: 1.1rem;
}
.btn-close {
  background: none;
  border: none;
  font-size: 1.4rem;
  cursor: pointer;
  color: #999;
  padding: 0 0.25rem;
}
.btn-close:hover { color: #333; }
.dialog-body {
  padding: 1rem 1.5rem;
  overflow-y: auto;
}
.field-group {
  margin-bottom: 1rem;
}
.field-label {
  display: block;
  font-size: 0.85rem;
  font-weight: 600;
  color: #555;
  margin-bottom: 0.4rem;
}
.field-input {
  width: 100%;
  padding: 0.5rem 0.6rem;
  border: 1px solid #ddd;
  border-radius: 6px;
  font-size: 0.9rem;
  box-sizing: border-box;
}
.path-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  padding: 0.4rem 0.5rem;
  background: #f8f9fa;
  border: 1px solid #eee;
  border-radius: 6px;
  font-size: 0.85rem;
  margin-bottom: 0.5rem;
}
.btn-path {
  background: none;
  border: none;
  color: #667eea;
  cursor: pointer;
  padding: 0.1rem 0.2rem;
  font-size: 0.85rem;
}
.btn-path:hover { text-decoration: underline; }
.path-sep {
  color: #999;
  margin: 0 0.1rem;
}
.folder-list {
  border: 1px solid #eee;
  border-radius: 6px;
  max-height: 220px;
  min-height: 80px;
  overflow-y: auto;
}
.folder-item {
  display: flex;
  align-items: center;
  gap: 0.4rem;
  padding: 0.5rem 0.7rem;
  cursor: pointer;
  font-size: 0.9rem;
  border-bottom: 1px solid #f5f5f5;
}
.folder-item:last-child { border-bottom: none; }
.folder-item:hover { background: #f8f9ff; }
.folder-icon { font-size: 0.95rem; }
.list-hint {
  padding: 1.5rem;
  text-align: center;
  color: #999;
  font-size: 0.85rem;
}
.dest-hint {
  margin-top: 0.5rem;
  font-size: 0.8rem;
  color: #888;
}
.dialog-actions {
  display: flex;
  justify-content: flex-end;
  gap: 0.5rem;
  padding: 0.75rem 1.5rem;
  border-top: 1px solid #eee;
}
.btn {
  padding: 0.5rem 1rem;
  background: #667eea;
  color: white;
  border: none;
  border-radius: 6px;
  cursor: pointer;
  font-size: 0.9rem;
}
.btn:hover { background: #5a6fd6; }
.btn:disabled { opacity: 0.5; cursor: not-allowed; }
.btn-primary { background: #667eea; }
</style>
