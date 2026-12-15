import { request } from '@playwright/test'

/** The T17 specs run against the real backend and the compose fixtures; fail clearly (never skip) if they are not up. */
export async function requireBackend(): Promise<void> {
  const ctx = await request.newContext()
  try {
    const res = await ctx.get('http://127.0.0.1:8095/actuator/health', { timeout: 5000 })
    if (!res.ok()) throw new Error(`health returned ${res.status()}`)
  } catch (e) {
    throw new Error(
      `The backend is not reachable on 127.0.0.1:8095 (${(e as Error).message}). Start the fixtures (scripts/up.sh) and the backend (java -jar backend/target/darp.jar) first.`,
    )
  } finally {
    await ctx.dispose()
  }
}
