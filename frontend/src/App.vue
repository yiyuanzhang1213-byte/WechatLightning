<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { Code2, Eye, FileText, Loader2, RefreshCw, Send, Sparkles } from 'lucide-vue-next'
import {
  ApiError,
  generateArticle,
  getApiKey,
  getArticle,
  getHealth,
  listArticles,
  setSessionApiKey,
  type ArticleStatus,
  type ArticleTask,
  type GenerateArticlePayload,
  type SystemHealth
} from './api'

const POLL_INTERVAL_MS = 700
const SELECTION_STORAGE_KEY = 'wl-selected-task-id'
const MAX_POLL_FAILURES = 3

const topic = ref('')
const digest = ref('AI Agent automatically generated article content')
const tasks = ref<ArticleTask[]>([])
const selectedTaskId = ref<number | null>(null)
const loading = ref(false)
const refreshing = ref(false)
const errorMessage = ref('')
const startupNotice = ref('')
const contentMode = ref<'preview' | 'html'>('preview')
const health = ref<SystemHealth | null>(null)
const healthError = ref(false)
const needsApiKey = ref(false)
const apiKeyInput = ref('')
const apiKeySaved = ref(false)

let pollTimer: number | undefined
let startupRetryTimer: number | undefined
let polling = false
let pollFailures = 0
let pendingRequest: { requestId: string; topic: string; digest: string } | null = null

const statusText: Record<ArticleStatus, string> = {
  PENDING: '已受理',
  GENERATING: '生成中',
  UPLOADING: '上传中',
  SAVED: '已保存',
  FAILED: '失败'
}

const selectedTask = computed<ArticleTask | null>(
  () => tasks.value.find(task => task.id === selectedTaskId.value) ?? null
)
const canGenerate = computed(() => topic.value.trim().length > 0 && !loading.value)
const htmlPreview = computed(() => selectedTask.value?.contentPreviewHtml ?? selectedTask.value?.contentHtml ?? '')
const htmlSource = computed(() => selectedTask.value?.contentHtml ?? '')
const activeTaskCount = computed(() => tasks.value.filter(task => isActiveStatus(task.status)).length)
const selectedTaskPosition = computed(() => {
  if (selectedTaskId.value === null) return 0
  const index = tasks.value.findIndex(task => task.id === selectedTaskId.value)
  return index >= 0 ? index + 1 : 0
})
const currentStageLabel = computed(() => {
  const task = selectedTask.value
  if (!task) return ''
  const demo = task.generationMode === 'DEMO'
  switch (task.status) {
    case 'PENDING':
      return '已受理，等待工作线程'
    case 'GENERATING':
      return demo ? '正在本地生成演示内容' : '正在生成封面与正文'
    case 'UPLOADING':
      return demo ? '正在写入演示草稿' : '正在上传素材并保存草稿'
    case 'SAVED':
      return demo ? '演示草稿已完成（未上传到微信）' : '已保存到微信草稿箱'
    case 'FAILED':
      return '生成失败'
    default:
      return ''
  }
})

function isActiveStatus(status: ArticleStatus): boolean {
  return status === 'PENDING' || status === 'GENERATING' || status === 'UPLOADING'
}

function stagesFor(task: ArticleTask): string[] {
  if (task.generationMode === 'DEMO') {
    return ['已受理', '本地生成内容', '写入演示草稿', '演示草稿完成']
  }
  return ['已受理', '生成封面与正文', '上传素材 / 保存草稿', '已保存到微信']
}

function stageIndex(task: ArticleTask): number {
  switch (task.status) {
    case 'PENDING':
      return 0
    case 'GENERATING':
      return 1
    case 'UPLOADING':
      return 2
    case 'SAVED':
      return 3
    default:
      return -1
  }
}

function stateClass(task: ArticleTask): Record<string, boolean> {
  return {
    active: isActiveStatus(task.status),
    saved: task.status === 'SAVED',
    failed: task.status === 'FAILED'
  }
}

function createRequestId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  // 非安全上下文的极简兜底：RFC 4122 v4 形态。
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, char => {
    const random = (Math.random() * 16) | 0
    const value = char === 'x' ? random : (random & 0x3) | 0x8
    return value.toString(16)
  })
}

function readStoredSelection(): number | null {
  try {
    const raw = window.localStorage.getItem(SELECTION_STORAGE_KEY)
    const parsed = raw ? Number(raw) : NaN
    return Number.isFinite(parsed) ? parsed : null
  } catch {
    return null
  }
}

function storeSelection(id: number | null): void {
  try {
    if (id === null) {
      window.localStorage.removeItem(SELECTION_STORAGE_KEY)
    } else {
      window.localStorage.setItem(SELECTION_STORAGE_KEY, String(id))
    }
  } catch {
    // localStorage 不可用时仅失去“刷新后保持选中”的便利。
  }
}

function selectTask(id: number): void {
  selectedTaskId.value = id
}

function toggleContentMode(): void {
  contentMode.value = contentMode.value === 'preview' ? 'html' : 'preview'
}

function formatDate(value?: string): string {
  if (!value) return '-'
  return new Intl.DateTimeFormat('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit'
  }).format(new Date(value))
}

function describeError(error: unknown): string {
  if (error instanceof Error && error.message) return error.message
  return '请求失败，请稍后重试'
}

function handleError(error: unknown): void {
  if (error instanceof ApiError && error.status === 401) {
    needsApiKey.value = true
    errorMessage.value = '服务端已启用访问密钥（APP_API_KEY），请在左侧填写 X-API-Key 后重试。'
    return
  }
  errorMessage.value = describeError(error)
}

function isTransientStartupError(error: unknown): boolean {
  if (error instanceof ApiError) {
    return error.status === 0 || error.status >= 500
  }
  return false
}

function sleep(ms: number): Promise<void> {
  return new Promise(resolve => window.setTimeout(resolve, ms))
}

async function listArticlesWithRetry(maxAttempts: number): Promise<ArticleTask[]> {
  let lastError: unknown
  for (let attempt = 1; attempt <= maxAttempts; attempt += 1) {
    try {
      return await listArticles()
    } catch (error) {
      lastError = error
      if (!isTransientStartupError(error) || attempt === maxAttempts) break
      await sleep(900)
    }
  }
  throw lastError
}

function upsertTask(task: ArticleTask): void {
  const index = tasks.value.findIndex(item => item.id === task.id)
  if (index >= 0) {
    tasks.value.splice(index, 1, task)
  } else {
    tasks.value.push(task)
  }
  tasks.value.sort((a, b) => {
    const byTime = new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime()
    return byTime !== 0 ? byTime : b.id - a.id
  })
}

async function loadHealth(): Promise<void> {
  try {
    const result = await getHealth()
    health.value = result
    healthError.value = false
    if (result.apiKeyRequired && !getApiKey()) {
      needsApiKey.value = true
    }
  } catch {
    healthError.value = true
  }
}

async function loadTasks(options: { startup?: boolean } = {}): Promise<void> {
  refreshing.value = true
  if (!options.startup) startupNotice.value = ''
  try {
    const list = await listArticlesWithRetry(options.startup ? 6 : 1)
    tasks.value = list
    startupNotice.value = ''
    errorMessage.value = ''
    const currentIsValid = selectedTaskId.value !== null && list.some(task => task.id === selectedTaskId.value)
    if (!currentIsValid) {
      const stored = readStoredSelection()
      selectedTaskId.value = stored !== null && list.some(task => task.id === stored)
        ? stored
        : (list[0]?.id ?? null)
    }
    if (!health.value) {
      void loadHealth()
    }
    ensurePolling()
  } catch (error) {
    if (options.startup && isTransientStartupError(error)) {
      startupNotice.value = '后端服务正在启动，任务列表稍后自动刷新。'
      if (startupRetryTimer !== undefined) window.clearTimeout(startupRetryTimer)
      startupRetryTimer = window.setTimeout(() => loadTasks({ startup: true }), 1800)
    } else {
      handleError(error)
    }
  } finally {
    refreshing.value = false
  }
}

async function refreshAll(): Promise<void> {
  await Promise.allSettled([loadHealth(), loadTasks()])
}

async function submit(): Promise<void> {
  if (!canGenerate.value) return
  const trimmedTopic = topic.value.trim()
  const trimmedDigest = digest.value.trim()
  loading.value = true
  errorMessage.value = ''
  try {
    if (!pendingRequest || pendingRequest.topic !== trimmedTopic || pendingRequest.digest !== trimmedDigest) {
      pendingRequest = { requestId: createRequestId(), topic: trimmedTopic, digest: trimmedDigest }
    }
    const payload: GenerateArticlePayload = { topic: trimmedTopic, requestId: pendingRequest.requestId }
    if (trimmedDigest) payload.digest = trimmedDigest

    const task = await generateArticle(payload)
    pendingRequest = null
    upsertTask(task)
    selectedTaskId.value = task.id
    topic.value = ''
    startupNotice.value = ''
    ensurePolling()
  } catch (error) {
    handleError(error)
    // 4xx 是明确拒绝（未受理）：下次点击生成新的 requestId；网络错误 / 5xx 保留同一 key 供安全重试。
    if (error instanceof ApiError && error.status >= 400 && error.status < 500 && error.status !== 408) {
      pendingRequest = null
    }
  } finally {
    loading.value = false
  }
}

async function applyApiKey(): Promise<void> {
  setSessionApiKey(apiKeyInput.value)
  apiKeySaved.value = apiKeyInput.value.trim().length > 0
  apiKeyInput.value = ''
  needsApiKey.value = false
  errorMessage.value = ''
  await refreshAll()
}

function ensurePolling(): void {
  if (pollTimer !== undefined) return
  if (!tasks.value.some(task => isActiveStatus(task.status))) return
  pollTimer = window.setTimeout(() => {
    void pollTick()
  }, POLL_INTERVAL_MS)
}

async function pollTick(): Promise<void> {
  pollTimer = undefined
  if (polling) {
    ensurePolling()
    return
  }
  const activeIds = tasks.value.filter(task => isActiveStatus(task.status)).map(task => task.id)
  if (activeIds.length === 0) return

  polling = true
  try {
    const updated = await Promise.all(activeIds.map(id => getArticle(id)))
    for (const task of updated) upsertTask(task)
    pollFailures = 0
  } catch (error) {
    pollFailures += 1
    if (pollFailures >= MAX_POLL_FAILURES) {
      pollFailures = 0
      handleError(error)
      return
    }
  } finally {
    polling = false
  }
  ensurePolling()
}

watch(selectedTaskId, id => {
  storeSelection(id)
  contentMode.value = 'preview'
})

onMounted(() => {
  void loadHealth()
  void loadTasks({ startup: true })
})

onUnmounted(() => {
  if (pollTimer !== undefined) window.clearTimeout(pollTimer)
  if (startupRetryTimer !== undefined) window.clearTimeout(startupRetryTimer)
})
</script>

<template>
  <main class="app-shell">
    <header class="topbar">
      <div class="brand">
        <p class="eyebrow">Wechat Lightning</p>
        <h1>公众号草稿工作台</h1>
      </div>
      <div class="topbar-actions">
        <span
          v-if="health"
          class="mode-badge"
          :class="health.demo ? 'demo' : 'live'"
          data-testid="mode-badge"
        >
          {{ health.demo ? '离线演示模式 · 未上传到微信' : '在线模式 · 真实外部服务' }}
        </span>
        <span v-else-if="healthError" class="mode-badge unknown">后端状态未知</span>
        <span v-if="activeTaskCount > 0" class="active-count" data-testid="active-count">
          {{ activeTaskCount }} 个任务执行中
        </span>
        <button class="icon-button" type="button" title="刷新任务" aria-label="刷新任务" data-testid="refresh-button" @click="refreshAll">
          <RefreshCw :class="{ spin: refreshing }" :size="18" />
        </button>
      </div>
    </header>

    <div v-if="health?.demo" class="mode-banner" data-testid="mode-banner" role="status">
      <Sparkles :size="18" />
      <div>
        <strong>离线演示模式 · 未上传到微信</strong>
        <p>零外网请求：本地模板与本地 SVG 图片；任务仍写入真实 MySQL，并按 PENDING → GENERATING → UPLOADING → SAVED 异步推进。</p>
      </div>
    </div>
    <div v-else-if="health" class="live-banner" data-testid="live-banner" role="status">
      <strong>在线模式</strong>
      <span>APP_DEMO_MODE=false：将真实调用通义千问与微信公众号 API，需要配置 DashScope 与公众号凭据。</span>
    </div>

    <p v-if="startupNotice" class="notice" role="status">{{ startupNotice }}</p>
    <p v-if="errorMessage" class="error-message global-error" role="alert" data-testid="error-message">{{ errorMessage }}</p>

    <section class="workspace">
      <aside class="task-panel" aria-label="任务历史">
        <div class="panel-head">
          <div>
            <p class="eyebrow">新建任务</p>
            <h2>输入主题，异步生成</h2>
          </div>
        </div>

        <form class="generator-form" @submit.prevent="submit">
          <label>
            <span>文章主题</span>
            <input
              v-model="topic"
              data-testid="topic-input"
              maxlength="255"
              placeholder="例如：AI 的发展"
              :disabled="loading"
            />
          </label>
          <label>
            <span>摘要</span>
            <textarea v-model="digest" data-testid="digest-input" maxlength="120" rows="3" :disabled="loading" />
          </label>
          <button class="primary-button" type="submit" data-testid="submit-button" :disabled="!canGenerate">
            <Loader2 v-if="loading" class="spin" :size="18" />
            <Sparkles v-else :size="18" />
            <span>{{ loading ? '正在提交…' : '生成草稿' }}</span>
          </button>
          <p class="form-hint">提交后立即返回任务编号（HTTP 202），进度来自服务端持久化状态，不使用定时器假进度。</p>
        </form>

        <p v-if="needsApiKey" class="auth-notice" data-testid="auth-notice">
          服务端启用了 APP_API_KEY 访问密钥，请输入 X-API-Key 后再操作。
        </p>
        <section class="api-key-box" aria-label="访问密钥" data-testid="api-key-panel">
          <label for="api-key-input">访问密钥（可选）</label>
          <div class="api-key-row">
            <input
              id="api-key-input"
              v-model="apiKeyInput"
              type="password"
              autocomplete="off"
              data-testid="api-key-input"
              placeholder="服务端启用 APP_API_KEY 时填写"
              @keydown.enter.prevent="applyApiKey"
            />
            <button class="secondary-button" type="button" data-testid="save-api-key-button" @click="applyApiKey">保存</button>
          </div>
          <p class="api-key-hint">
            {{ apiKeySaved ? '已保存到本会话 sessionStorage（仅当前标签页会话有效）。' : '仅保存在当前标签页会话，不会写入代码仓库。' }}
          </p>
        </section>

        <div class="task-section-head">
          <h3>任务历史</h3>
          <span>{{ tasks.length }} 条</span>
        </div>
        <div class="task-list" data-testid="task-list">
          <button
            v-for="task in tasks"
            :key="task.id"
            class="task-item"
            :class="{ active: task.id === selectedTaskId }"
            type="button"
            :data-task-id="task.id"
            data-testid="task-item"
            @click="selectTask(task.id)"
          >
            <span class="task-title">{{ task.title || task.topic }}</span>
            <span class="task-meta">
              <span :class="['status-pill', task.status.toLowerCase()]" data-testid="task-status">{{ statusText[task.status] }}</span>
              <span v-if="task.generationMode === 'DEMO'" class="demo-chip">演示</span>
              <time>{{ formatDate(task.createdAt) }}</time>
            </span>
          </button>
          <p v-if="tasks.length === 0 && !refreshing" class="empty-list">暂无任务，填写主题生成第一篇草稿。</p>
        </div>
      </aside>

      <section class="detail-panel" aria-label="草稿详情">
        <template v-if="selectedTask">
          <div class="detail-head">
            <div>
              <p class="eyebrow">草稿 {{ selectedTaskPosition }} / {{ tasks.length }} · ID #{{ selectedTask.id }}</p>
              <h2 data-testid="detail-title">{{ selectedTask.title || selectedTask.topic }}</h2>
            </div>
            <div class="detail-tags">
              <span :class="['status-pill', selectedTask.status.toLowerCase(), 'large']" data-testid="status-badge">{{ statusText[selectedTask.status] }}</span>
              <span v-if="selectedTask.generationMode === 'DEMO'" class="demo-chip large" data-testid="demo-badge">离线演示</span>
            </div>
          </div>

          <section
            class="task-state-panel"
            :class="stateClass(selectedTask)"
            data-testid="task-progress"
            :data-status="selectedTask.status"
            :data-progress="selectedTask.progress"
            role="status"
            aria-live="polite"
          >
            <div class="progress-head">
              <div class="state-copy">
                <span class="state-label" data-testid="progress-stage">{{ currentStageLabel }}</span>
                <span v-if="isActiveStatus(selectedTask.status)" class="state-sub">每 700ms 轮询服务端真实状态</span>
              </div>
              <strong v-if="selectedTask.status === 'FAILED'" class="state-value failed-value" data-testid="fail-label">失败</strong>
              <strong v-else class="state-value" data-testid="progress-percent">{{ selectedTask.progress }}%</strong>
            </div>
            <div v-if="selectedTask.status !== 'FAILED'" class="progress-track" aria-hidden="true">
              <div class="progress-fill" :style="{ width: `${selectedTask.progress}%` }" />
            </div>
            <ol v-if="selectedTask.status !== 'FAILED'" class="progress-steps">
              <li
                v-for="(step, index) in stagesFor(selectedTask)"
                :key="step"
                :class="{ active: index <= stageIndex(selectedTask), done: index < stageIndex(selectedTask) }"
              >
                {{ step }}
              </li>
            </ol>
            <p v-if="selectedTask.status === 'FAILED'" class="error-message" data-testid="task-error">
              {{ selectedTask.errorMessage || '任务执行失败（未返回具体原因）' }}
            </p>
            <p v-else-if="selectedTask.status === 'SAVED' && selectedTask.generationMode === 'DEMO'" class="demo-result" data-testid="demo-result">
              离线演示模式 · 未上传到微信；本地草稿编号 {{ selectedTask.localDraftId || '—' }}。
            </p>
            <p v-else-if="selectedTask.status === 'SAVED'" class="live-result">已保存到微信草稿箱。</p>
          </section>

          <div class="meta-grid">
            <div>
              <span>状态</span>
              <strong>{{ statusText[selectedTask.status] }}</strong>
            </div>
            <div>
              <span>生成模式</span>
              <strong>{{ selectedTask.generationMode === 'DEMO' ? '离线演示 DEMO' : '在线 LIVE' }}</strong>
            </div>
            <template v-if="selectedTask.generationMode === 'DEMO'">
              <div>
                <span>本地草稿编号</span>
                <strong data-testid="local-draft-id">{{ selectedTask.localDraftId || '生成中…' }}</strong>
              </div>
            </template>
            <template v-else>
              <div>
                <span>封面素材</span>
                <strong>{{ selectedTask.thumbMediaId || '—' }}</strong>
              </div>
              <div>
                <span>草稿 Media ID</span>
                <strong>{{ selectedTask.draftMediaId || '—' }}</strong>
              </div>
            </template>
            <div>
              <span>更新时间</span>
              <strong>{{ formatDate(selectedTask.updatedAt) }}</strong>
            </div>
          </div>

          <div class="content-toolbar">
            <div>
              <p class="eyebrow">草稿内容</p>
              <h3>{{ contentMode === 'preview' ? '完整预览' : 'HTML 内容' }}</h3>
            </div>
            <button
              class="secondary-button"
              type="button"
              data-testid="toggle-content-button"
              :disabled="!selectedTask.contentHtml"
              @click="toggleContentMode"
            >
              <Code2 v-if="contentMode === 'preview'" :size="18" />
              <Eye v-else :size="18" />
              <span>{{ contentMode === 'preview' ? '查看 HTML' : '查看草稿' }}</span>
            </button>
          </div>

          <div class="content-panel">
            <template v-if="selectedTask.contentHtml">
              <article v-if="contentMode === 'preview'" class="html-preview" data-testid="preview-article" v-html="htmlPreview" />
              <pre v-else class="html-source" data-testid="html-source">{{ htmlSource }}</pre>
            </template>
            <div v-else class="content-placeholder" data-testid="content-placeholder">
              <Loader2 v-if="isActiveStatus(selectedTask.status)" class="spin" :size="22" />
              <FileText v-else :size="22" />
              <span>{{ isActiveStatus(selectedTask.status) ? '内容生成中，完成后会在这里出现预览。' : '暂无 HTML 内容' }}</span>
            </div>
          </div>
        </template>

        <div v-else class="empty-state">
          <FileText :size="42" />
          <h2>暂无草稿任务</h2>
          <p>在左侧输入主题并提交，任务会异步生成；刷新页面后仍可继续看到进行中的任务。</p>
          <button class="primary-button" type="button" @click="submit" :disabled="!canGenerate">
            <Send :size="18" />
            <span>开始生成</span>
          </button>
        </div>
      </section>
    </section>
  </main>
</template>
