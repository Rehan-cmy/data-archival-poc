import createClient from 'openapi-fetch'
import type { paths } from './schema'
import { toProblem, type ProblemDetails } from './problem'

/** Same-origin base URL: Vite proxies /api and /v3 to 127.0.0.1:8095 (never "localhost"). */
export const api = createClient<paths>({ baseUrl: '' })

/** Unwraps an openapi-fetch result: returns data, or throws the problem-details body. */
export function unwrap<T>(result: { data?: T; error?: unknown }): T {
  if (result.error !== undefined) throw toProblem(result.error)
  if (result.data === undefined) throw { title: 'Empty response', detail: 'The server returned no body.' } as ProblemDetails
  return result.data
}
