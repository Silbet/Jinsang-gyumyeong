export async function checkHealth(request = fetch) {
  try {
    const response = await request('/api/v1/health', {
      cache: 'no-store',
      signal: AbortSignal.timeout(6500),
    })
    const body = await response.json()
    if (response.status === 200 && body.status === 'UP' && body.database === 'UP') return 'ready'
    if (response.status === 503 && body.status === 'DOWN' && body.database === 'DOWN') return 'database'
  } catch {
    // Vite 프록시 오류, 타임아웃, 잘못된 JSON은 API 미확인 상태다.
  }
  return 'api'
}
