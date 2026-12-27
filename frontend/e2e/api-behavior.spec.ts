import { expect, test } from '@playwright/test'
import { randomUUID } from 'node:crypto'

test('requestId is idempotent, conflicting reuse is rejected and model HTML is sanitized', async ({ request }) => {
  const requestId = randomUUID()
  const payload = { topic: '幂等与清洗验证', digest: 'API E2E', requestId }

  const first = await request.post('/api/articles/generate', { data: payload })
  expect(first.status()).toBe(202)
  const firstBody = await first.json()
  expect(firstBody.status).toBe('PENDING')
  expect(firstBody.generationMode).toBe('DEMO')
  expect(firstBody.progress).toBe(10)

  // 重放：200 + 同一个任务，不新建任务。
  const replay = await request.post('/api/articles/generate', { data: payload })
  expect(replay.status()).toBe(200)
  const replayBody = await replay.json()
  expect(replayBody.id).toBe(firstBody.id)

  // 同一个 requestId 换 payload → 409；非法 requestId → 400。
  const conflict = await request.post('/api/articles/generate', { data: { topic: '另一个主题', requestId } })
  expect(conflict.status()).toBe(409)
  expect((await conflict.json()).message).toContain('requestId')
  const invalid = await request.post('/api/articles/generate', { data: { topic: 'x', requestId: 'not-a-uuid' } })
  expect(invalid.status()).toBe(400)

  await expect
    .poll(async () => {
      const response = await request.get(`/api/articles/${firstBody.id}`)
      return (await response.json()).status
    }, { timeout: 25_000, intervals: [150, 250, 400] })
    .toBe('SAVED')
  const done = await (await request.get(`/api/articles/${firstBody.id}`)).json()
  expect(done.progress).toBe(100)
  expect(done.localDraftId).toMatch(/^DEMO-\d{6}$/)
  expect(done.thumbMediaId).toBeUndefined()
  expect(done.draftMediaId).toBeUndefined()
  expect(done.contentHtml).toContain('/demo/cover.svg')

  // 恶意主题：服务端应转义并清洗，响应中不能出现可执行标签/事件属性。
  const xssRequestId = randomUUID()
  const xss = await request.post('/api/articles/generate', {
    data: { topic: '<script>alert(1)</script><img src=x onerror=alert(2)>', requestId: xssRequestId }
  })
  expect(xss.status()).toBe(202)
  const xssTask = await xss.json()
  await expect
    .poll(async () => {
      const response = await request.get(`/api/articles/${xssTask.id}`)
      return (await response.json()).status
    }, { timeout: 25_000, intervals: [150, 250, 400] })
    .toBe('SAVED')
  const xssDone = await (await request.get(`/api/articles/${xssTask.id}`)).json()
  expect(xssDone.contentHtml).not.toContain('<script')
  expect(xssDone.contentHtml).not.toContain('<img src=x')
  expect(xssDone.contentPreviewHtml).not.toContain('<script')
  expect(xssDone.contentPreviewHtml).not.toContain('<img src=x')
  expect(xssDone.contentHtml).toContain('&lt;script&gt;')
})
