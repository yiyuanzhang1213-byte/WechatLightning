import { expect, test } from '@playwright/test'

// 仅当同时提供 E2E_AUTH_BASE_URL（启用 APP_API_KEY 的后端所对应的前端地址）与 E2E_API_KEY 时运行。
// 运行方式见根目录 README 的“E2E”章节（需要同时运行启用 APP_API_KEY 的第二个后端）。
const authBaseUrl = process.env.E2E_AUTH_BASE_URL
const apiKey = process.env.E2E_API_KEY ?? ''

test.describe('optional API key gateway', () => {
  test.skip(!authBaseUrl || !apiKey, 'set E2E_AUTH_BASE_URL and E2E_API_KEY to run the API key E2E')

  test('rejects missing/wrong keys, allows health anonymously and lets the UI save the key for the session', async ({ page, request }) => {
    const base = (authBaseUrl ?? '').replace(/\/$/, '')

    // 直接 API 校验：受保护端点 401；正确 key 200；健康检查匿名 200。
    expect((await request.get(`${base}/api/articles`)).status()).toBe(401)
    expect((await request.get(`${base}/api/articles`, { headers: { 'X-API-Key': 'wrong-key' } })).status()).toBe(401)
    expect((await request.get(`${base}/api/articles`, { headers: { 'X-API-Key': apiKey } })).status()).toBe(200)
    expect((await request.get(`${base}/api/system/wechat`)).status()).toBe(401)
    const health = await request.get(`${base}/api/system/health`)
    expect(health.status()).toBe(200)
    const healthBody = await health.json()
    expect(healthBody.apiKeyRequired).toBe(true)
    expect(healthBody.demo).toBe(true)

    // 浏览器：无 key 时列表请求 401 → UI 提示输入访问密钥 → 保存到 sessionStorage 后重试成功。
    await page.goto(base)
    await expect(page.getByTestId('mode-banner')).toContainText('离线演示模式')
    await expect(page.getByTestId('auth-notice')).toBeVisible()
    await expect(page.getByTestId('auth-notice')).toContainText('APP_API_KEY')

    const topic = `密钥网关验证-${Date.now() % 1000000}`
    await page.getByTestId('api-key-input').fill(apiKey)
    await page.getByTestId('save-api-key-button').click()
    await expect(page.getByTestId('auth-notice')).toHaveCount(0)
    await expect(page.getByTestId('error-message')).toHaveCount(0)

    await page.getByTestId('topic-input').fill(topic)
    const [response] = await Promise.all([
      page.waitForResponse(
        res => res.url().endsWith('/api/articles/generate') && res.request().method() === 'POST'
      ),
      page.getByTestId('submit-button').click()
    ])
    expect(response.status()).toBe(202)
    expect(response.request().headers()['x-api-key']).toBe(apiKey)
    await expect(page.getByTestId('task-progress')).toHaveAttribute('data-status', 'SAVED', { timeout: 25_000 })
    await expect(page.getByTestId('detail-title')).toHaveText(topic)
    await expect(page.getByTestId('progress-percent')).toHaveText('100%')
  })
})
