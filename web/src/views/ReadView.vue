<template>
  <div class="read-layout">
    <header class="read-header" :class="{ hidden: toolbarVisible }">
      <button class="btn-back" @click="goBack">‹ 返回</button>
      <div class="header-title">
        <span class="file-name" :title="currentChapter?.name">{{ currentChapter?.name || 'Loading...' }}</span>
        <span
          class="page-indicator"
          v-if="numPages"
          title="点击跳转到指定页"
          @click.stop="openJump"
        >{{ currentPage }} / {{ numPages }} 页</span>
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

      <!-- Scroll mode: continuous pages (native lazy loading, no canvases) -->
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
          :style="{ minHeight: slotMinHeight(n) + 'px' }"
        >
          <img
            v-if="armed.has(n)"
            :src="getPdfPageUrl(fileId, n, baseW)"
            decoding="async"
            :style="{ width: displayWidth + 'px' }"
            @error="onImgError(n, $event)"
          />
        </div>
      </div>

      <!-- Page mode: single page -->
      <div v-else class="page-container" ref="pageRef">
        <img
          :src="getPdfPageUrl(fileId, currentPage, baseW)"
          :key="currentPage"
          class="page-img"
          :style="{ width: displayWidth + 'px' }"
          @error="onImgError(currentPage, $event)"
        />
      </div>

      <!-- Hot zones (page mode only): left 28% / center 44% / right 28% -->
      <template v-if="!loading && !loadError && mode === 'page'">
        <div class="hotzone hotzone-left" @click.stop="prevPage"></div>
        <div class="hotzone hotzone-center" @click.stop="toggleToolbar"></div>
        <div class="hotzone hotzone-right" @click.stop="nextPage"></div>
      </template>

      <!-- Persistent floating toggle: always reachable on touch devices -->
      <button
        v-if="!loading && !loadError"
        class="fab"
        :class="{ raised: toolbarVisible }"
        title="菜单"
        @click.stop="toggleToolbar"
      >☰</button>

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

      <!-- Page jump dialog -->
      <div v-if="jumpVisible" class="jump-mask" @click.self="jumpVisible = false">
        <div class="jump-dialog">
          <div class="jump-title">跳转到页面</div>
          <input
            ref="jumpInputRef"
            v-model="jumpText"
            class="jump-input"
            type="number"
            inputmode="numeric"
            :min="1"
            :max="numPages"
            @keydown.enter="confirmJump"
            @keydown.esc="jumpVisible = false"
          />
          <div class="jump-hint">共 {{ numPages }} 页</div>
          <div class="jump-actions">
            <button class="jump-btn" @click="jumpVisible = false">取消</button>
            <button class="jump-btn primary" @click="confirmJump">跳转</button>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch, onMounted, onBeforeUnmount, nextTick, reactive } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getFolder, getReadHistory, updateReadHistory, getPdfPages, getPdfPageUrl } from '../api'
import { naturalCompare } from '../utils/naturalCompare'

const route = useRoute()
const router = useRouter()

const folderId = computed(() => route.params.folderId as string)
const fileId = computed(() => route.params.fileId as string)

// Chapters (PDFs in folder, sorted by name)
interface Chapter { id: string; name: string }
const chapters = ref<Chapter[]>([])
const chapterIndex = computed(() => chapters.value.findIndex(c => c.id === fileId.value))
const currentChapter = computed(() => chapters.value.find(c => c.id === fileId.value))

// PDF state (server-rendered pages)
const numPages = ref(0)
const loading = ref(true)
const loadError = ref('')

// View mode / scale
type FitMode = 'none' | 'width' | 'height'
const mode = ref<'page' | 'scroll'>((localStorage.getItem('kiftd-read-mode') as 'page' | 'scroll') || 'page')
const scale = ref(1)
const fitMode = ref<FitMode>('none')
const currentPage = ref(1)
const baseW = ref(1400)  // rendered page width in px (from server meta)
const baseH = ref(1960)  // page-1 height at that width (fallback)
const pageHeights = ref<number[]>([])  // every page's height at baseW (may be empty)

// Toolbar
const toolbarVisible = ref(false)
let hideTimer: number | undefined

// Page jump dialog
const jumpVisible = ref(false)
const jumpText = ref('')
const jumpInputRef = ref<HTMLInputElement | null>(null)

// DOM refs
const readerRef = ref<HTMLElement | null>(null)
const scrollRef = ref<HTMLElement | null>(null)
const pageRef = ref<HTMLElement | null>(null)
const slotEls = new Map<number, HTMLElement>()

const slotMinHeight = (n: number): number => {
  const h = pageHeights.value[n - 1] || baseH.value
  // <img> is clamped to the container width (max-width:100% +
  // overflow-x:hidden) — mirror that clamp so zooming past fit-width
  // doesn't leave an empty strip below each page
  const avail = scrollRef.value?.clientWidth || 0
  const eff = avail > 0 ? Math.min(scale.value, avail / baseW.value) : scale.value
  return Math.floor(h * eff)
}
const displayWidth = computed(() => Math.floor(baseW.value * scale.value))

// Progress reporting
let reportTimer: number | undefined
let queryTimer: number | undefined
let destroyed = false

const MIN_SCALE = 0.1
const MAX_SCALE = 4.0
// Chrome caps a scroll container at 2^25 px — content beyond that is
// unreachable ("missing" pages). Keep total scroll height under the cap.
const MAX_SCROLL_PX = 33554432 - 8000

function clampScale(s: number): number {
  const n = numPages.value
  if (n <= 0 || !baseH.value) return s
  const overhead = 12 * n + 124 // inter-slot gaps + container padding
  // Prefer the real sum of per-page heights; mixed-height documents otherwise
  // get mis-clamped by the page-1-height approximation
  const totalH = pageHeights.value.length === n
    ? pageHeights.value.reduce((a, b) => a + b, 0)
    : baseH.value * n
  const byBudget = (MAX_SCROLL_PX - overhead) / totalH
  return Math.min(s, Math.max(MIN_SCALE, byBudget))
}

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
  // Touch taps synthesize a mousemove before their click — without this
  // guard the synthetic move shows the toolbar and the following click
  // toggles it straight back off (toolbar never appears on phones).
  if (Date.now() - lastTouchTs < 800) return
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
    if (currentPage.value > 1) setCurrentPage(currentPage.value - 1)
  } else {
    scrollByPage(-1)
  }
}

function nextPage() {
  if (mode.value === 'page') {
    if (currentPage.value < numPages.value) setCurrentPage(currentPage.value + 1)
  } else {
    scrollByPage(1)
  }
}

function scrollToPage(n: number, instant = false) {
  const target = Math.min(Math.max(1, n), numPages.value)
  const slot = slotEls.get(target)
  const container = scrollRef.value
  if (!slot || !container) return
  setCurrentPage(target)
  // Arm the target (and neighbours) immediately so a far jump starts
  // fetching the destination pages instead of loading en route
  armed.add(target)
  if (target > 1) armed.add(target - 1)
  if (target < numPages.value) armed.add(target + 1)
  container.scrollTo({ top: slot.offsetTop - 8, behavior: instant ? 'auto' : 'smooth' })
}

function scrollByPage(dir: 1 | -1) {
  const container = scrollRef.value
  if (!container) return
  const h = slotEls.get(currentPage.value)?.offsetHeight ?? slotMinHeight(currentPage.value)
  container.scrollBy({ top: dir * h, behavior: 'smooth' })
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
  if (!numPages.value) return
  cleanupObservers()
  await nextTick()
  if (mode.value === 'scroll') {
    setupObserver()
    const slot = slotEls.get(currentPage.value)
    if (slot && scrollRef.value) scrollRef.value.scrollTop = slot.offsetTop - 8
  }
}

// Zoom reflows every slot (minHeight + img width) while the browser keeps
// scrollTop at the same absolute px — that px then points at different
// content, so the observer recomputes a bogus currentPage and the reading
// position jumps. Anchor to the current page and restore its normalized
// offset once the new layout is applied (all within one microtask, so the
// IntersectionObserver only ever sees the final state).
async function changeScale(mutate: () => void) {
  const container = mode.value === 'scroll' ? scrollRef.value : pageRef.value
  const anchor = mode.value === 'scroll'
    ? slotEls.get(currentPage.value) ?? null
    : (container?.querySelector('.page-img') as HTMLElement | null)
  if (!container || !anchor) {
    mutate()
    return
  }
  const frac = (container.scrollTop - anchor.offsetTop) / (anchor.offsetHeight || 1)
  mutate()
  await nextTick()
  container.scrollTop = anchor.offsetTop + frac * (anchor.offsetHeight || 1)
}

function zoomBy(delta: number) {
  void changeScale(() => {
    fitMode.value = 'none'
    scale.value = clampScale(Math.min(MAX_SCALE, Math.max(MIN_SCALE, Math.round((scale.value + delta) * 10) / 10)))
  })
}

function fitTo(kind: FitMode) {
  void changeScale(() => {
    if (kind === 'none') {
      fitMode.value = 'none'
      scale.value = clampScale(1)
    } else {
      fitMode.value = kind
      const el = mode.value === 'page' ? pageRef.value : scrollRef.value
      if (!el) return
      const pad = mode.value === 'page' ? 24 : 16
      const w = el.clientWidth - pad * 2
      const h = el.clientHeight - pad * 2
      // Fit the page being viewed, not page 1 — documents can mix heights
      const baseHFit = pageHeights.value[currentPage.value - 1] || baseH.value
      const s = kind === 'width' ? w / baseW.value : h / baseHFit
      scale.value = clampScale(Math.min(MAX_SCALE, Math.max(MIN_SCALE, Math.round(s * 100) / 100)))
    }
  })
}

// ---------- Scroll mode page tracking ----------

function setSlot(n: number, el: any) {
  if (el) slotEls.set(n, el as HTMLElement)
  else slotEls.delete(n)
}

function setupObserver() {
  const container = scrollRef.value
  if (!container) return
  setupArmObserver()
  observer = new IntersectionObserver(
    entries => {
      for (const e of entries) {
        const n = Number((e.target as HTMLElement).dataset.page)
        if (!n) continue
        if (e.isIntersecting) {
          visibleRatios.set(n, e.intersectionRatio)
        } else {
          visibleRatios.delete(n)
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
    { root: container, rootMargin: '200px 0px', threshold: [0, 0.25, 0.5, 1] }
  )
  for (const [, el] of slotEls) observer.observe(el)
}

let observer: IntersectionObserver | null = null
const visibleRatios = new Map<number, number>()

// Scroll mode prefetch: mount <img> for slots near the viewport (2 screens
// ahead) instead of native lazy loading, so pages start rendering before
// they scroll into view — the server needs ~0.5s per cold page.
const armed = reactive(new Set<number>())
let armObserver: IntersectionObserver | null = null
const imgRetried = new Set<number>()

function setupArmObserver() {
  const container = scrollRef.value
  if (!container) return
  armObserver = new IntersectionObserver(
    entries => {
      for (const e of entries) {
        if (!e.isIntersecting) continue
        const n = Number((e.target as HTMLElement).dataset.page)
        if (n && !armed.has(n)) armed.add(n)
      }
    },
    { root: container, rootMargin: '200% 0px', threshold: 0 }
  )
  for (const [, el] of slotEls) armObserver.observe(el)
}

// Retry a failed page render once (transient server/network errors)
function onImgError(n: number, e: Event) {
  const img = e.target as HTMLImageElement
  if (imgRetried.has(n)) return
  imgRetried.add(n)
  window.setTimeout(() => {
    const url = getPdfPageUrl(fileId.value, n, baseW.value)
    img.src = url + (url.includes('?') ? '&' : '?') + 'retry=' + Date.now()
  }, 800)
}

function cleanupObservers() {
  if (observer) {
    observer.disconnect()
    observer = null
  }
  if (armObserver) {
    armObserver.disconnect()
    armObserver = null
  }
  visibleRatios.clear()
}

// ---------- Touch: swipe to turn pages (page mode) ----------

let touchStartX = 0
let touchStartY = 0
let lastTouchTs = 0

function onTouchStart(e: TouchEvent) {
  lastTouchTs = Date.now()
  if (mode.value !== 'page' || !e.touches.length) return
  touchStartX = e.touches[0].clientX
  touchStartY = e.touches[0].clientY
}

function onTouchEnd(e: TouchEvent) {
  lastTouchTs = Date.now()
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

// ---------- Page jump ----------

function openJump() {
  if (!numPages.value) return
  jumpText.value = String(currentPage.value)
  jumpVisible.value = true
  nextTick(() => {
    jumpInputRef.value?.focus()
    jumpInputRef.value?.select()
  })
}

function confirmJump() {
  const n = Math.round(Number(jumpText.value))
  jumpVisible.value = false
  if (!Number.isFinite(n) || numPages.value < 1) return
  const target = Math.min(Math.max(1, n), numPages.value)
  if (mode.value === 'page') {
    setCurrentPage(target)
  } else {
    scrollToPage(target, true) // instant: no smooth-scroll loading en route
  }
}

// ---------- Keyboard ----------

const ARROW_SCROLL_STEP = 16 // px — one Windows scrollbar line

function onKeydown(e: KeyboardEvent) {
  if (jumpVisible.value) {
    if (e.key === 'Escape') jumpVisible.value = false
    return
  }
  if (loading.value || loadError.value) return
  if (e.ctrlKey || e.altKey || e.metaKey) return // 保留浏览器快捷键（Alt+← 后退等）
  if (e.key === 'ArrowUp' || e.key === 'ArrowDown') {
    e.preventDefault()
    // 翻页模式不响应上下键；滚动模式按固定步长小幅滚动
    if (mode.value !== 'scroll') return
    const dir = e.key === 'ArrowDown' ? 1 : -1
    scrollRef.value?.scrollBy({ top: dir * ARROW_SCROLL_STEP })
  } else if (e.key === 'ArrowLeft') {
    e.preventDefault()
    prevPage()
  } else if (e.key === 'ArrowRight') {
    e.preventDefault()
    nextPage()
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
  if (!numPages.value || destroyed) return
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
    .sort((a, b) => naturalCompare(a.name, b.name))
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
  cleanupObservers()
  slotEls.clear()
  armed.clear()
  imgRetried.clear()
  pageHeights.value = []

  try {
    const res = await getPdfPages(fileId.value)
    const meta = res.data as { pages: number; width: number; height: number; heights?: number[] }
    if (destroyed) return
    numPages.value = meta.pages
    baseW.value = meta.width
    baseH.value = meta.height || Math.round(meta.width * 1.4)
    pageHeights.value = Array.isArray(meta.heights) && meta.heights.length === meta.pages
      ? meta.heights
      : []
    currentPage.value = Math.min(Math.max(1, initialPage), numPages.value)

    // Containers are v-else-if'd on `loading` — flip the flag and wait a
    // tick before measuring the viewport for fit-to-width
    loading.value = false
    await nextTick()

    // Default to fit-width so phones show the full page immediately
    if (fitMode.value === 'none' || fitMode.value === 'width') fitTo('width')
    scale.value = clampScale(scale.value)
    // Scale changed → minHeight styles need a re-render before offsetTop
    // measurements, otherwise the initial jump lands on the pre-fit layout.
    await nextTick()
    if (mode.value === 'scroll') {
      setupObserver()
      const slot = slotEls.get(currentPage.value)
      if (slot && scrollRef.value) scrollRef.value.scrollTop = slot.offsetTop - 8
    }
  } catch (e: any) {
    if (e.response?.status === 401) {
      router.push('/login')
      return
    }
    console.error('PDF load failed:', e)
    loadError.value = 'Failed to load PDF' + (e?.response?.data?.error ? `: ${e.response.data.error}` : '')
    loading.value = false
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
  padding: 0.5rem 0.9rem;
  background: #2a2d2f;
  border-bottom: 1px solid #3a3e40;
  transition: opacity 0.2s;
}
.read-header.hidden { opacity: 0; }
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
  cursor: pointer;
  padding: 0.15rem 0.4rem;
  border: 1px solid #555;
  border-radius: 6px;
}
.page-indicator:hover { color: #7ab8ff; border-color: #7ab8ff; }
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
  flex-shrink: 0;
  background: #fff;
  box-shadow: 0 2px 8px rgba(0, 0, 0, 0.4);
  display: flex;
  align-items: center;
  justify-content: center;
}
.page-slot img { display: block; max-width: 100%; height: auto; }

/* Page mode */
.page-container {
  position: absolute;
  inset: 0;
  /* column + flex-start: vertical centering (align-items on a row flex /
     justify-content: center) makes the overflowing start edge unreachable,
     silently cutting the top/bottom of tall pages */
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: flex-start;
  overflow: auto;
  padding: 12px;
  box-sizing: border-box;
}
.page-container .page-img {
  display: block;
  box-shadow: 0 2px 12px rgba(0, 0, 0, 0.45);
  background: #fff;
  height: auto;
  flex-shrink: 0;
}

/* Hot zones */
.hotzone {
  position: absolute;
  top: 0;
  bottom: 0;
  z-index: 10;
  cursor: pointer;
  touch-action: manipulation;
  -webkit-tap-highlight-color: transparent;
}
.hotzone-left { left: 0; width: 28%; }
.hotzone-center { left: 28%; width: 44%; }
.hotzone-right { left: 72%; width: 28%; }

/* Persistent floating toggle (bottom-left) */
.fab {
  position: absolute;
  left: 14px;
  bottom: 16px;
  width: 44px;
  height: 44px;
  border-radius: 50%;
  background: rgba(28, 30, 32, 0.75);
  border: 1px solid #5a5f61;
  color: #ddd;
  font-size: 18px;
  line-height: 1;
  cursor: pointer;
  z-index: 40;
  touch-action: manipulation;
  -webkit-tap-highlight-color: transparent;
  transition: bottom 0.2s ease, background 0.2s;
}
.fab:hover { background: rgba(50, 53, 55, 0.9); }
.fab:active { background: rgba(70, 74, 76, 0.95); }
.fab.raised { bottom: 84px; }
@media (max-width: 640px) {
  .fab.raised { bottom: 136px; }
}

/* Page jump dialog */
.jump-mask {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.45);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 200;
}
.jump-dialog {
  background: #2a2d2f;
  border: 1px solid #4a4e50;
  border-radius: 12px;
  padding: 1rem 1.2rem;
  width: 240px;
  box-shadow: 0 8px 32px rgba(0, 0, 0, 0.5);
  text-align: center;
}
.jump-title { color: #eee; font-size: 0.95rem; margin-bottom: 0.7rem; }
.jump-input {
  width: 100%;
  box-sizing: border-box;
  padding: 0.45rem 0.5rem;
  font-size: 1.1rem;
  text-align: center;
  background: #1b1d1f;
  border: 1px solid #555;
  border-radius: 8px;
  color: #fff;
  outline: none;
}
.jump-input:focus { border-color: #7ab8ff; }
.jump-hint { color: #888; font-size: 0.78rem; margin-top: 0.45rem; }
.jump-actions { display: flex; gap: 0.5rem; margin-top: 0.8rem; }
.jump-btn {
  flex: 1;
  padding: 0.4rem 0;
  border-radius: 8px;
  border: 1px solid #555;
  background: #3a3e40;
  color: #ddd;
  font-size: 0.85rem;
  cursor: pointer;
}
.jump-btn:hover { background: #454a4c; }
.jump-btn.primary { background: #2f6fb3; border-color: #2f6fb3; color: #fff; }
.jump-btn.primary:hover { background: #3a7dc4; }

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
  padding: 0.3rem 0.55rem;
  border-radius: 6px;
  cursor: pointer;
  font-size: 0.8rem;
  white-space: nowrap;
  touch-action: manipulation;
  -webkit-tap-highlight-color: transparent;
}
.tb-btn:hover { background: #3a3e40; }
.tb-btn.active { color: #7ab8ff; }
.tb-btn:disabled { opacity: 0.35; cursor: default; }
.tb-btn:disabled:hover { background: none; }
.tb-icon { font-size: 1rem; font-weight: bold; }
.tb-scale {
  font-size: 0.78rem;
  color: #aaa;
  min-width: 3.2rem;
  text-align: center;
  cursor: pointer;
}
.tb-sep {
  width: 1px;
  height: 1.1rem;
  background: #4a4e50;
}
</style>
