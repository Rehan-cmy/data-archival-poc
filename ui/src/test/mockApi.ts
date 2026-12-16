import { vi } from 'vitest'
import { api } from '@/api/client'

export interface Reply {
  data?: unknown
  error?: unknown
}
export interface RouteInit {
  path: Record<string, unknown>
  query: Record<string, unknown>
  body: unknown
}
export type Route = Reply | ((init: RouteInit) => Reply | Promise<Reply>)

interface CallInit {
  body?: unknown
  params?: { path?: Record<string, unknown>; query?: Record<string, unknown> }
}

/**
 * Replaces api.GET / api.POST with a fake keyed by "METHOD /path/template".
 * Returns the list of calls made ("GET /api/v1/environments", ...) so a test can assert on them.
 * An unmocked call throws, so a page cannot silently reach a real server.
 */
export function mockApi(routes: Record<string, Route>): string[] {
  const calls: string[] = []
  const handle = (method: string) => async (url: string, init?: CallInit) => {
    const key = `${method} ${url}`
    calls.push(key)
    const route = routes[key]
    if (route === undefined) throw new Error(`Unmocked API call: ${key}`)
    const reply = typeof route === 'function' ? await route({ path: init?.params?.path ?? {}, query: init?.params?.query ?? {}, body: init?.body }) : route
    return { response: new Response(null), ...reply }
  }
  vi.spyOn(api, 'GET').mockImplementation(handle('GET') as never)
  vi.spyOn(api, 'POST').mockImplementation(handle('POST') as never)
  return calls
}
