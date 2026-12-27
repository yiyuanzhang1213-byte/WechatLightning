import { expect, test, type Page } from '@playwright/test'
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const currentDir = path.dirname(fileURLToPath(import.meta.url))
const screenshotsDir = path.resolve(currentDir, '../../docs/screenshots')

function ensureScreenshotsDir(): void {
  fs.mkdirSync(screenshotsDir, { recursive: true })
}

async function submitTopic(page: Page, topic: string) {
  await page.getByTestId('topic-input').fill(topic)
  const [response] = await Promise.all([
    page.waitForResponse(
      res => res.url().endsWith('/api/articles/generate') && res.request().method() === 'POST'
    ),
    page.getByTestId('submit-button').click()
  ])
  const body = await response.json()
  return { status: response.status(), body }
}

async function waitForTerminal(page: Page, timeoutMs = 25_000) {
  const pairs: Array<{ status: string | null; percent: string | null }> = []
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    // 一次 evaluate 内同时读取状态与百分比，避免两次 DOM 读取之间跨过一次轮询渲染。
    const snapshot = await page.evaluate(() => {
      const panel = document.querySelector('[data-testid="task-progress"]')
      const percent = document.querySelector('[data-testid="progress-percent"]')
      return {
        status: panel?.getAttribute('data-status') ?? null,
        percent: percent?.textContent?.trim() ?? null
      }
    })
    if (!snapshot.status) {
      await page.waitForTimeout(120)
      continue
    }
    pairs.push(snapshot)
    if (snapshot.status === 'SAVED' || snapshot.status === 'FAILED') {
      return pairs
    }
    await page.waitForTimeout(120)
  }
  throw new Error(`Task did not reach a terminal state. Observed: ${JSON.stringify(pairs.slice(-5))}`)
}

test('offline demo: real async progress, preview, HTML toggle, history and selection survive reload', async ({ page }) => {
  ensureScreenshotsDir()
  // 每次运行使用唯一主题，确保同一测试库反复执行时历史列表可区分（不清理已有任务）。
  const runTag = String(Date.now() % 1_000_000)
  const firstTopic = `AI 的发展 · ${runTag}`
  const secondTopic = `远程办公的效率边界 · ${runTag}`
  const consoleErrors: string[] = []
  const pageErrors: string[] = []
  const serverErrors: string[] = []
  page.on('console', message => {
    if (message.type() === 'error') consoleErrors.push(message.text())
  })
  page.on('pageerror', error => pageErrors.push(error.message))
  page.on('response', response => {
    if (response.status() >= 500) serverErrors.push(`${response.status()} ${response.url()}`)
  })

  await page.goto('/')
  // 离线演示模式标识必须显著可见。
  await expect(page.getByTestId('mode-banner')).toContainText('离线演示模式 · 未上传到微信')
  await expect(page.getByTestId('mode-badge')).toContainText('离线演示模式')
  await expect(page.getByTestId('task-list')).toBeVisible()
  // 同一测试库可能已有 API 行为用例创建的任务：以基线数量为准，保证重复运行不脆弱。
  await page.waitForTimeout(800)
  const initialTaskCount = await page.getByTestId('task-item').count()

  // 提交第一篇文章：202 只代表已受理，任务以真实 PENDING 状态返回。
  const first = await submitTopic(page, firstTopic)
  expect(first.status).toBe(202)
  expect(first.body.status).toBe('PENDING')
  expect(first.body.generationMode).toBe('DEMO')
  expect(first.body.progress).toBeLessThan(100)
  await expect(page.getByTestId('task-progress')).toHaveAttribute('data-status', 'PENDING')

  // 真实进度来自轮询：过程中出现非终态，100% 只与 SAVED 同时出现。
  const pairs = await waitForTerminal(page)
  const observed = new Set(pairs.map(pair => pair.status))
  expect(observed.has('FAILED')).toBe(false)
  expect(observed.has('SAVED')).toBe(true)
  expect([...observed].some(status => status === 'PENDING' || status === 'GENERATING' || status === 'UPLOADING')).toBe(true)
  for (const pair of pairs) {
    if (pair.percent === '100%') {
      expect(pair.status).toBe('SAVED')
    } else {
      expect(pair.status).not.toBe('SAVED')
    }
  }

  // 完成态：演示草稿编号、未上传提示、预览标题与本地图片。
  await expect(page.getByTestId('status-badge')).toHaveText('已保存')
  await expect(page.getByTestId('progress-percent')).toHaveText('100%')
  await expect(page.getByTestId('demo-result')).toContainText('未上传到微信')
  await expect(page.getByTestId('local-draft-id')).toHaveText(/^DEMO-\d{6}$/)
  await expect(page.getByTestId('demo-badge')).toHaveText('离线演示')
  const preview = page.getByTestId('preview-article')
  await expect(preview).toBeVisible()
  await expect(preview.locator('h1')).toHaveText(firstTopic)
  const previewImages = preview.locator('img')
  await expect(previewImages).toHaveCount(3)
  const imageSources = await previewImages.evaluateAll(images => images.map(image => image.getAttribute('src') ?? ''))
  expect(imageSources.every(src => src.startsWith('/demo/'))).toBe(true)
  await expect
    .poll(() => previewImages.evaluateAll(images => images.every(image => (image as HTMLImageElement).naturalWidth > 0)))
    .toBe(true)
  await page.screenshot({ path: path.join(screenshotsDir, 'demo-completed.png'), fullPage: true })

  // 切换 HTML：源码应包含清洗后的排版与本地图片，不包含脚本。
  await page.getByTestId('toggle-content-button').click()
  const source = page.getByTestId('html-source')
  await expect(source).toBeVisible()
  await expect(source).toContainText(`<h1>${firstTopic}</h1>`)
  await expect(source).toContainText('/demo/cover.svg')
  await expect(source).not.toContainText('<script')
  await page.screenshot({ path: path.join(screenshotsDir, 'demo-html-source.png'), fullPage: true })
  await page.getByTestId('toggle-content-button').click()
  await expect(preview).toBeVisible()

  // 创建第二篇：列表出现两条，进度同样真实完成。
  const second = await submitTopic(page, secondTopic)
  expect(second.status).toBe(202)
  expect(second.body.generationMode).toBe('DEMO')
  const secondPairs = await waitForTerminal(page)
  expect(secondPairs.some(pair => pair.status === 'SAVED')).toBe(true)
  await expect(page.getByTestId('task-item')).toHaveCount(initialTaskCount + 2)
  await expect(page.getByTestId('preview-article').locator('h1')).toHaveText(secondTopic)

  // 选中较早的任务后刷新：历史、选中项与预览都应保留。
  await page.getByTestId('task-item').filter({ hasText: firstTopic }).click()
  await expect(page.getByTestId('detail-title')).toHaveText(firstTopic)
  await page.reload()
  await expect(page.getByTestId('mode-banner')).toContainText('离线演示模式')
  await expect(page.getByTestId('task-item')).toHaveCount(initialTaskCount + 2)
  await expect(page.getByTestId('detail-title')).toHaveText(firstTopic)
  await expect(page.getByTestId('preview-article').locator('h1')).toHaveText(firstTopic)
  await expect(page.getByTestId('status-badge')).toHaveText('已保存')
  await expect(page.getByTestId('task-progress')).toHaveAttribute('data-status', 'SAVED')
  await page.screenshot({ path: path.join(screenshotsDir, 'demo-after-reload.png'), fullPage: true })

  expect(consoleErrors, `browser console errors: ${consoleErrors.join(' | ')}`).toEqual([])
  expect(pageErrors, `page errors: ${pageErrors.join(' | ')}`).toEqual([])
  expect(serverErrors, `5xx responses: ${serverErrors.join(' | ')}`).toEqual([])
})
