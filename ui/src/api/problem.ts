/** RFC 7807 problem-details body the backend returns for every error. */
export interface ProblemDetails {
  type?: string
  title?: string
  status?: number
  detail?: string
  instance?: string
}

export function isProblemDetails(value: unknown): value is ProblemDetails {
  return typeof value === 'object' && value !== null && ('title' in value || 'detail' in value || 'status' in value)
}

/** Turns anything thrown or returned by the API layer into a displayable problem. */
export function toProblem(error: unknown): ProblemDetails {
  if (isProblemDetails(error)) return error
  if (error instanceof Error) return { title: 'Request failed', detail: error.message }
  return { title: 'Request failed' }
}
