<template>
  <div class="read-layout">
    <header class="read-header" :class="{ hidden: toolbarVisible }">
      <button class="btn-back" @click="goBack">‹ 返回</button>
      <div class="header-title">
        <span class="file-name" :title="currentChapter?.name">{{ currentChapter?.name || 'Loading...' }}</span>
        <span class="page-indicator" v-if="pdfDoc">{{ currentPage }} / {{ numPages }} 页</span>
      </div>
      <div class="header-right" v-if="chapters.length > 1">
        <span class="chapter-pos">章 {{ chapterIndex + 1 }}/{{ chapters.length }}</span>
      </div>
    </header>

    <div
      class="reader"
      ref="readerRef"
      @mousemove="onReaderMouseMove"
      @mouseleave="onReaderMouseLeave"
      @touchstart.passive="onTouchStart"
      @touchend.passive="onTouchEnd"
    >
      <!-- Loading / Error -->
      <div v-if="loading" class="center-msg">Loading PDF...</div>
      <div v-else-if="loadError" class="center-msg error">{{ loadError }}</div>

      <!-- Scroll mode: continuous pages -->
      <div
        v-else-if="mode === 'scroll'"
        class="scroll-container"
        ref="scrollRef"
        @click="onScrollClick"
      >
        <div
          v-for="n in numPages"
          :key="n"
          class="page-slot"
          :data-page="n"
          :ref="el => setSlot(n, el)"
          :style="{ minHeight: slotHeight + 'px' }"
        >
          <canvas v-if="canvasPages.has(n)" :ref="el => setCanvas(n, el)"></canvas>
        </div>
      </div>

      <!-- Page mode: single page -->
      <div
        v-else
        class="page-container"
        ref="pageRef"
      >
        <canvas ref="singleCanvasRef"></canvas>
      </div>

      <!-- Hot zones (page mode only): left 28% / center 44% / right 28% -->
      <template v-if="!loading && !loadError && mode === 'page'">
        <div class="hotzone hotzone-left" @click.stop="prevPage"></div>
        <div class="hotzone hotzone-center" @click.stop="toggleToolbar"></div>
        <div class="hotzone hotzone-right" @click.stop="nextPage"></div>
      </template>

      <!-- Floating toolbar -->
      <div
        class="toolbar"
        :class="{ show: toolbarVisible }"
        @mouseenter="onToolbarEnter"
        @mouseleave="onToolbarLeave"
      >
        <button class="tb-btn" :disabled="chapterIndex <= 0" @click="switchChapter(-1)" title="上一章">‹ 上一章</button>
        <span class="tb-sep"></span>
        <button class="tb-btn" @click="toggleMode" :title="mode === 'page' ? '切换到滚动阅读' : '切换到翻页阅读'">
          {{ mode === 'page' ? '滚动' : '翻页' }}
        </button>
        <button class="tb-btn" :disabled="chapterIndex >= chapters.length - 1" @click="switchChapter(1)" title="下一章">下一章 ›</button>
        <span class="tb-sep"></span>
        <button class="tb-btn tb-icon" @click="zoomBy(-0.1)" title="缩小">−</button>
        <span class="tb-scale" @click="fitTo('none')" title="重置缩放">{{ Math.round(scale * 100) }}%</span>
        <button class="tb-btn tb-icon" @click="zoomBy(0.1)" title="放大">+</button>
        <span class="tb-sep"></span>
        <button class="tb-btn" :class="{ active: fitMode === 'width' }" @click="fitTo('width')">适合页宽</button>
        <button class="tb-btn" :class="{ active: fitMode === 'height' }" @click="fitTo('height')">适合页高</button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, shallowRef, computed, watch, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
// Vendored pdf.js (web/vendor/pdfjs) with local patches for on-demand
// loading of large flat page trees; types still come from pdfjs-dist
import * as pdfjs from '../../vendor/pdfjs/pdf.mjs'
import type { PDFDocumentProxy, RenderTask } from 'pdfjs-dist'
import { getFolder, getReadHistory, updateReadHistory, getPreviewUrl } from '../api'

pdfjs.GlobalWorkerOptions.workerSrc = new URL(
  '../../vendor/pdfjs/pdf.worker.mjs',
  import.meta.url
).toString()

const route = useRoute()
const router = useRouter()

const folderId = computed(() => route.params.folderId as string)
const fileId = computed(() => route.params.fileId as string)

// Chapters (PDFs in folder, sorted by name)
interface Chapter { id: string; name: string }
const chapters = ref<Chapter[]>([])
const chapterIndex = computed(() => chapters.value.findIndex(c => c.id === fileId.value))
const currentChapter = computed(() => chapters.value.find(c => c.id === fileId.value))

// PDF state
// shallowRef (not ref): pdf.js objects use private class fields which break
// when accessed through Vue's reactive Proxy ("Cannot read from private field")
const pdfDoc = shallowRef<PDFDocumentProxy | null>(null)
const numPages = ref(0)
const loading = ref(true)
const loadError = ref('')

// View mode / scale
type FitMode = 'none' | 'width' | 'height'
const mode = ref<'page' | 'scroll'>((localStorage.getItem('kiftd-read-mode') as 'page' | 'scroll') || 'page')
const scale = ref(1)
const fitMode = ref<FitMode>('none')
const currentPage = ref(1)
const baseW = ref(595)
const baseH = ref(842)

// Toolbar
const toolbarVisible = ref(false)
let hideTimer: number | undefined

// DOM refs
const readerRef = ref<HTMLElement | null>(null)
const scrollRef = ref<HTMLElement | null>(null)
const pageRef = ref<HTMLElement | null>(null)
const singleCanvasRef = ref<HTMLCanvasElement | null>(null)
const slotEls = new Map<number, HTMLElement>()
const canvasEls = new Map<number, HTMLCanvasElement>()
// Scroll mode: pages allowed to own a <canvas>. Slots exist for all pages,
// but canvases are created only near the viewport — an 8000-page PDF would
// otherwise allocate ~8000 default 300x150 bitmaps (~1.5GB) and freeze phones.
const canvasPages = ref(new Set<number>())

const slotHeight = computed(() => Math.floor(baseH.value * scale.value))

// Rendering bookkeeping
let renderGen = 0
let singleTask: RenderTask | null = null
const pageTasks = new Map<number, RenderTask>()
let observer: IntersectionObserver | null = null
const visibleRatios = new Map<number, number>()

// Progress reporting
let reportTimer: number | undefined
let queryTimer: number | undefined
let destroyed = false

const MIN_SCALE = 0.2
const MAX_SCALE = 4.0

function getExt(name: string): string {
  const dot = name.lastIndexOf('.')
  return dot >= 0 ? name.substring(dot + 1).toLowerCase() : ''
}

// ---------- Toolbar visibility ----------

function showToolbar() {
  toolbarVisible.value = true
  resetHideTimer()
}

function hideToolbar() {
  toolbarVisible.value = false
}

function toggleToolbar() {
  if (toolbarVisible.value) hideToolbar()
  else showToolbar()
}

function resetHideTimer() {
  if (hideTimer) window.clearTimeout(hideTimer)
  hideTimer = window.setTimeout(hideToolbar, 2500)
}

function onToolbarEnter() {
  if (hideTimer) window.clearTimeout(hideTimer)
}

function onToolbarLeave() {
  resetHideTimer()
}

function onReaderMouseMove(e: MouseEvent) {
  const el = readerRef.value
  if (!el) return
  const rect = el.getBoundingClientRect()
  const x = e.clientX - rect.left
  const inCenter = x >= rect.width * 0.28 && x <= rect.width * 0.72
  if (inCenter) showToolbar()
  else if (toolbarVisible.value) resetHideTimer()
}

function onReaderMouseLeave() {
  if (toolbarVisible.value) resetHideTimer()
}

// ---------- Navigation ----------

function goBack() {
  router.push(`/folder/${folderId.value}`)
}

function setCurrentPage(n: number) {
  const clamped = Math.min(Math.max(1, n), numPages.value || 1)
  if (clamped === currentPage.value) return
  currentPage.value = clamped
  scheduleReport()
  syncQuery()
}

function prevPage() {
  if (mode.value === 'page') {
    if (currentPage.value > 1) {
      setCurrentPage(currentPage.value - 1)
      renderSingle()
    }
  } else {
    scrollToPage(currentPage.value - 1)
  }
}

function nextPage() {
  if (mode.value === 'page') {
    if (currentPage.value < numPages.value) {
      setCurrentPage(currentPage.value + 1)
      renderSingle()
    }
  } else {
    scrollToPage(currentPage.value + 1)
  }
}

function scrollToPage(n: number) {
  const target = Math.min(Math.max(1, n), numPages.value)
  const slot = slotEls.get(target)
  const container = scrollRef.value
  if (!slot || !container) return
  setCurrentPage(target)
  container.scrollTo({ top: slot.offsetTop - 8, behavior: 'smooth' })
  renderPage(target)
}

async function switchChapter(dir: number) {
  const idx = chapterIndex.value
  const target = chapters.value[idx + dir]
  if (!target) return
  reportNow() // flush current progress before leaving
  router.push({ path: `/read/${folderId.value}/${target.id}`, query: { page: '1' } })
}

// ---------- Mode / zoom / fit ----------

function toggleMode() {
  mode.value = mode.value === 'page' ? 'scroll' : 'page'
  localStorage.setItem('kiftd-read-mode', mode.value)
  hideToolbar()
  void enterMode()
}

async function enterMode() {
  if (!pdfDoc.value) return
  cleanupObservers()
  // Cancel pending renders from previous mode
  pageTasks.forEach(t => { try { t.cancel() } catch { /* noop */ } })
  pageTasks.clear()
  canvasPages.value.clear()
  if (singleTask) { try { singleTask.cancel() } catch { /* noop */ } singleTask = null }
  if (mode.value === 'page') {
    await nextTick()
    renderSingle()
  } else {
    await nextTick()
    setupObserver()
    await renderWindow(currentPage.value)
    // Restore scroll position to current page
    const slot = slotEls.get(currentPage.value)
    if (slot && scrollRef.value) scrollRef.value.scrollTop = slot.offsetTop - 8
  }
}

function zoomBy(delta: number) {
  fitMode.value = 'none'
  scale.value = Math.min(MAX_SCALE, Math.max(MIN_SCALE, Math.round((scale.value + delta) * 10) / 10))
  applyScale()
}

function fitTo(kind: FitMode) {
  if (kind === 'none') {
    fitMode.value = 'none'
    scale.value = 1
  } else {
    fitMode.value = kind
    const el = mode.value === 'page' ? pageRef.value : scrollRef.value
    if (!el) return
    const pad = mode.value === 'page' ? 24 : 16
    const w = el.clientWidth - pad * 2
    const h = el.clientHeight - pad * 2
    const s = kind === 'width' ? w / baseW.value : h / baseH.value
    scale.value = Math.min(MAX_SCALE, Math.max(MIN_SCALE, Math.round(s * 100) / 100))
  }
  applyScale()
}

function applyScale() {
  if (mode.value === 'page') {
    renderSingle()
  } else {
    // Resize slots and re-render visible pages
    for (const [, canvas] of canvasEls) {
      canvas.width = 0
      canvas.height = 0
    }
    pageTasks.forEach(t => { try { t.cancel() } catch { /* noop */ } })
    pageTasks.clear()
    renderGen++
    void renderVisible()
  }
}

// ---------- Rendering ----------

function setSlot(n: number, el: any) {
  if (el) slotEls.set(n, el as HTMLElement)
  else slotEls.delete(n)
}

function setCanvas(n: number, el: any) {
  if (el) canvasEls.set(n, el as HTMLCanvasElement)
  else canvasEls.delete(n)
}

function setupCanvas(canvas: HTMLCanvasElement, vw: number, vh: number) {
  const dpr = window.devicePixelRatio || 1
  canvas.width = Math.floor(vw * dpr)
  canvas.height = Math.floor(vh * dpr)
  canvas.style.width = Math.floor(vw) + 'px'
  canvas.style.height = Math.floor(vh) + 'px'
  return dpr
}

async function renderSingle() {
  const doc = pdfDoc.value
  const canvas = singleCanvasRef.value
  if (!doc || !canvas || mode.value !== 'page') return

  const gen = ++renderGen
  if (singleTask) {
    try { singleTask.cancel() } catch { /* noop */ }
    singleTask = null
  }

  try {
    const page = await doc.getPage(currentPage.value)
    if (gen !== renderGen || destroyed) return
    const viewport = page.getViewport({ scale: scale.value })
    const dpr = setupCanvas(canvas, viewport.width, viewport.height)
    const ctx = canvas.getContext('2d')
    if (!ctx) return
    singleTask = page.render({
      canvasContext: ctx,
      viewport,
      transform: dpr !== 1 ? [dpr, 0, 0, dpr, 0, 0] : undefined
    })
    await singleTask.promise
  } catch (e: any) {
    if (e?.name !== 'RenderingCancelledException') console.error(e)
  } finally {
    singleTask = null
  }
}

async function renderPage(n: number) {
  const doc = pdfDoc.value
  if (!doc || mode.value !== 'scroll') return

  // Canvas may not exist yet (created on demand via v-if) — mount it first
  if (!canvasPages.value.has(n)) canvasPages.value.add(n)
  await nextTick()
  const canvas = canvasEls.get(n)
  if (!canvas || mode.value !== 'scroll') return
  if (pageTasks.has(n)) return // already rendering

  try {
    const page = await doc.getPage(n)
    if (destroyed || mode.value !== 'scroll') return
    const viewport = page.getViewport({ scale: scale.value })
    const dpr = setupCanvas(canvas, viewport.width, viewport.height)
    const ctx = canvas.getContext('2d')
    if (!ctx) return
    const task = page.render({
      canvasContext: ctx,
      viewport,
      transform: dpr !== 1 ? [dpr, 0, 0, dpr, 0, 0] : undefined
    })
    pageTasks.set(n, task)
    await task.promise
  } catch (e: any) {
    if (e?.name !== 'RenderingCancelledException') console.error(e)
  } finally {
    pageTasks.delete(n)
  }
}

async function renderWindow(center: number) {
  const start = Math.max(1, center - 1)
  const end = Math.min(numPages.value, center + 2)
  const jobs: Promise<void>[] = []
  for (let n = start; n <= end; n++) jobs.push(renderPage(n))
  await Promise.all(jobs)
}

async function renderVisible() {
  const jobs: Promise<void>[] = []
  for (const n of visibleRatios.keys()) jobs.push(renderPage(n))
  if (jobs.length === 0 && currentPage.value) jobs.push(renderPage(currentPage.value))
  await Promise.all(jobs)
}

function setupObserver() {
  const container = scrollRef.value
  if (!container) return
  observer = new IntersectionObserver(
    entries => {
      for (const e of entries) {
        const n = Number((e.target as HTMLElement).dataset.page)
        if (!n) continue
        if (e.isIntersecting) {
          visibleRatios.set(n, e.intersectionRatio)
          void renderPage(n)
        } else {
          visibleRatios.delete(n)
          // Drop the canvas once the slot is far off-screen (rootMargin 500px)
          // to release its bitmap memory
          canvasPages.value.delete(n)
        }
      }
      // Track most visible page as current
      let best = 0
      let bestR = 0
      visibleRatios.forEach((r, n) => {
        if (r > bestR) { bestR = r; best = n }
      })
      if (best > 0) setCurrentPage(best)
    },
    { root: container, rootMargin: '500px 0px', threshold: [0, 0.1, 0.25, 0.5, 0.75, 1] }
  )
  for (const [, el] of slotEls) observer.observe(el)
}

function cleanupObservers() {
  if (observer) {
    observer.disconnect()
    observer = null
  }
  visibleRatios.clear()
}

// ---------- Touch: swipe to turn pages (page mode) ----------

let touchStartX = 0
let touchStartY = 0

function onTouchStart(e: TouchEvent) {
  if (mode.value !== 'page' || !e.touches.length) return
  touchStartX = e.touches[0].clientX
  touchStartY = e.touches[0].clientY
}

function onTouchEnd(e: TouchEvent) {
  if (mode.value !== 'page' || !e.changedTouches.length) return
  const dx = e.changedTouches[0].clientX - touchStartX
  const dy = e.changedTouches[0].clientY - touchStartY
  if (Math.abs(dx) > 60 && Math.abs(dx) > Math.abs(dy) * 1.5) {
    if (dx < 0) nextPage()
    else prevPage()
  }
}

// ---------- Click handlers ----------

function onScrollClick(e: MouseEvent) {
  // Scroll mode: only center band (44%) toggles toolbar
  const el = scrollRef.value
  if (!el) return
  const rect = el.getBoundingClientRect()
  const x = e.clientX - rect.left
  if (x >= rect.width * 0.28 && x <= rect.width * 0.72) toggleToolbar()
}

// ---------- Keyboard ----------

function onKeydown(e: KeyboardEvent) {
  if (loading.value || loadError.value) return
  if (e.key === 'ArrowLeft') {
    e.preventDefault()
    if (mode.value === 'page') prevPage()
    else scrollToPage(currentPage.value - 1)
  } else if (e.key === 'ArrowRight') {
    e.preventDefault()
    if (mode.value === 'page') nextPage()
    else scrollToPage(currentPage.value + 1)
  }
}

// ---------- Progress reporting ----------

function scheduleReport() {
  if (reportTimer) window.clearTimeout(reportTimer)
  reportTimer = window.setTimeout(reportNow, 1500)
}

function reportNow() {
  if (reportTimer) window.clearTimeout(reportTimer)
  reportTimer = undefined
  if (!pdfDoc.value || destroyed) return
  updateReadHistory(folderId.value, fileId.value, currentPage.value, numPages.value)
    .catch(() => { /* ignore */ })
}

function syncQuery() {
  if (queryTimer) window.clearTimeout(queryTimer)
  queryTimer = window.setTimeout(() => {
    router.replace({ query: { ...route.query, page: String(currentPage.value) } })
  }, 500)
}

// ---------- Loading ----------

async function loadChapters() {
  const res = await getFolder(folderId.value, 1000)
  const files: { id: string; name: string }[] = res.data.files || []
  chapters.value = files
    .filter(f => getExt(f.name) === 'pdf')
    .sort((a, b) => a.name.localeCompare(b.name))
}

async function loadRecordPage(): Promise<number> {
  const q = Number(route.query.page)
  if (q >= 1) return q
  try {
    const hRes = await getReadHistory()
    const rec = hRes.data.find((r: any) => r.folder_id === folderId.value && r.file_id === fileId.value)
    if (rec && rec.page >= 1) return rec.page
  } catch { /* ignore */ }
  return 1
}

async function loadPdf(initialPage: number) {
  loading.value = true
  loadError.value = ''

  // Destroy previous document
  if (pdfDoc.value) {
    try { await pdfDoc.value.destroy() } catch { /* noop */ }
    pdfDoc.value = null
  }
  cleanupObservers()
  pageTasks.forEach(t => { try { t.cancel() } catch { /* noop */ } })
  pageTasks.clear()
  slotEls.clear()
  canvasEls.clear()
  canvasPages.value.clear()

  try {
    const doc = await pdfjs.getDocument({
      url: getPreviewUrl(fileId.value),
      // Lazy-load large PDFs: fetch only the byte ranges needed for visible
      // pages (server returns 206). Both flags are required together —
      // disableAutoFetch only takes effect when streaming is off.
      disableStream: true,
      disableAutoFetch: true,
      rangeChunkSize: 262144, // 256KB per range request (default 64KB)
      cMapUrl: '/cmaps/',
      cMapPacked: true,
      standardFontDataUrl: '/standard_fonts/'
    }).promise
    if (destroyed) { await doc.destroy(); return }
    pdfDoc.value = doc
    numPages.value = doc.numPages
    currentPage.value = Math.min(Math.max(1, initialPage), doc.numPages)

    // Base dimensions from page 1
    const p1 = await doc.getPage(1)
    const v1 = p1.getViewport({ scale: 1 })
    baseW.value = v1.width
    baseH.value = v1.height
  } catch (e: any) {
    console.error('PDF load failed:', e)
    loadError.value = 'Failed to load PDF' + (e?.message ? `: ${e.message}` : '')
    loading.value = false
    return
  }

  // The reader containers are v-else-if'd on `loading` — flip the flag and
  // wait a tick BEFORE the first render, otherwise singleCanvasRef/scrollRef
  // are still null, renderSingle() silently no-ops and the user is left with
  // a blank default-sized canvas.
  loading.value = false
  await nextTick()
  try {
    if (fitMode.value !== 'none') {
      fitTo(fitMode.value)
    }
    if (mode.value === 'page') {
      await renderSingle()
    } else {
      setupObserver()
      await renderWindow(currentPage.value)
      // Restore scroll position to current page
      const slot = slotEls.get(currentPage.value)
      if (slot && scrollRef.value) scrollRef.value.scrollTop = slot.offsetTop - 8
    }
  } catch (e: any) {
    console.error('First render failed:', e)
  }
}

async function init() {
  loading.value = true
  try {
    await loadChapters()
    if (chapters.value.length === 0) {
      loadError.value = 'No PDF files in this folder'
      loading.value = false
      return
    }
    const page = await loadRecordPage()
    await loadPdf(page)
  } catch (e: any) {
    if (e.response?.status === 401) {
      router.push('/login')
      return
    }
    loadError.value = 'Failed to load folder'
    loading.value = false
  }
}

// Switch chapter (file) within same route
watch(() => route.params.fileId, async (newId, oldId) => {
  if (!newId || newId === oldId) return
  reportNow()
  const page = await loadRecordPage()
  await loadPdf(page)
})

function onUnload() {
  reportNow()
}

function onVisibilityChange() {
  if (document.hidden) reportNow()
}

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  window.addEventListener('pagehide', onUnload)
  document.addEventListener('visibilitychange', onVisibilityChange)
  void init()
})

onBeforeUnmount(() => {
  destroyed = true
  reportNow()
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('pagehide', onUnload)
  document.removeEventListener('visibilitychange', onVisibilityChange)
  if (hideTimer) window.clearTimeout(hideTimer)
  if (reportTimer) window.clearTimeout(reportTimer)
  if (queryTimer) window.clearTimeout(queryTimer)
  cleanupObservers()
  pageTasks.forEach(t => { try { t.cancel() } catch { /* noop */ } })
  if (singleTask) { try { singleTask.cancel() } catch { /* noop */ } }
  if (pdfDoc.value) { void pdfDoc.value.destroy().catch(() => {}) }
})
</script>

<style scoped>
.read-layout {
  position: fixed;
  inset: 0;
  display: flex;
  flex-direction: column;
  background: #525659;
  z-index: 100;
}

.read-header {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  padding: 0.5rem 1rem;
  background: rgba(32, 36, 38, 0.95);
  color: #ddd;
  height: 48px;
  box-sizing: border-box;
  z-index: 40;
  transition: transform 0.25s ease, opacity 0.25s ease;
}
.read-header.hidden {
  transform: translateY(-100%);
  opacity: 0;
  position: absolute;
  width: 100%;
}
.btn-back {
  background: none;
  border: 1px solid #555;
  color: #ccc;
  padding: 0.25rem 0.7rem;
  border-radius: 6px;
  cursor: pointer;
  font-size: 0.85rem;
  white-space: nowrap;
}
.btn-back:hover { background: #3a3e40; }
.header-title {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: baseline;
  gap: 0.75rem;
}
.file-name {
  font-size: 0.9rem;
  color: #eee;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.page-indicator {
  font-size: 0.8rem;
  color: #999;
  white-space: nowrap;
}
.header-right { font-size: 0.8rem; color: #999; white-space: nowrap; }

.reader {
  position: relative;
  flex: 1;
  min-height: 0;
  overflow: hidden;
}

.center-msg {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #aaa;
  font-size: 1rem;
}
.center-msg.error { color: #e08a8a; }

/* Scroll mode */
.scroll-container {
  position: absolute;
  inset: 0;
  overflow-y: auto;
  overflow-x: hidden;
  padding: 12px 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  scroll-behavior: auto;
}
.scroll-container::-webkit-scrollbar { width: 8px; }
.scroll-container::-webkit-scrollbar-thumb { background: #3a3e40; border-radius: 4px; }
.page-slot {
  position: relative;
  background: #fff;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.4);
  display: flex;
  align-items: center;
  justify-content: center;
}
.page-slot canvas { display: block; max-width: 100%; }

/* Page mode */
.page-container {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: auto;
  padding: 12px;
  box-sizing: border-box;
}
.page-container canvas {
  display: block;
  box-shadow: 0 2px 12px rgba(0, 0, 0, 0.45);
  background: #fff;
}

/* Hot zones */
.hotzone {
  position: absolute;
  top: 0;
  bottom: 0;
  z-index: 10;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
}
.hotzone-left { left: 0; width: 28%; }
.hotzone-center { left: 28%; width: 44%; }
.hotzone-right { left: 72%; width: 28%; }

/* Toolbar */
.toolbar {
  position: absolute;
  left: 50%;
  bottom: 24px;
  transform: translateX(-50%) translateY(16px);
  display: flex;
  align-items: center;
  gap: 0.25rem;
  padding: 0.4rem 0.6rem;
  background: rgba(28, 30, 32, 0.92);
  border: 1px solid #444;
  border-radius: 12px;
  box-shadow: 0 4px 16px rgba(0, 0, 0, 0.4);
  opacity: 0;
  visibility: hidden;
  transition: opacity 0.22s ease, transform 0.22s ease, visibility 0.22s;
  z-index: 30;
  max-width: calc(100vw - 24px);
  flex-wrap: wrap;
  justify-content: center;
}
.toolbar.show {
  opacity: 1;
  visibility: visible;
  transform: translateX(-50%) translateY(0);
}
.tb-btn {
  background: none;
  border: none;
  color: #ddd;
  padding: 0.4rem 0.6rem;
  border-radius: 8px;
  cursor: pointer;
  font-size: 0.85rem;
  white-space: nowrap;
  min-height: 40px;
  min-width: 40px;
}
.tb-btn:hover:not(:disabled) { background: #3a3e40; color: #fff; }
.tb-btn:disabled { color: #666; cursor: default; }
.tb-btn.active { background: #4a5fd6; color: #fff; }
.tb-icon { font-size: 1.1rem; font-weight: 600; padding: 0.3rem 0.7rem; }
.tb-scale {
  color: #bbb;
  font-size: 0.8rem;
  min-width: 44px;
  text-align: center;
  cursor: pointer;
  user-select: none;
  padding: 0.4rem 0.2rem;
}
.tb-scale:hover { color: #fff; }
.tb-sep {
  width: 1px;
  height: 22px;
  background: #555;
  margin: 0 0.2rem;
  flex-shrink: 0;
}

@media (max-width: 640px) {
  .read-header { padding: 0.4rem 0.6rem; height: 44px; }
  .file-name { font-size: 0.8rem; }
  .toolbar {
    bottom: 16px;
    padding: 0.3rem 0.4rem;
    gap: 0.1rem;
  }
  .tb-btn {
    font-size: 0.78rem;
    padding: 0.35rem 0.45rem;
    min-height: 40px;
    min-width: 36px;
  }
  .tb-scale { min-width: 38px; font-size: 0.75rem; }
  .tb-sep { margin: 0 0.1rem; }
}
</style>
