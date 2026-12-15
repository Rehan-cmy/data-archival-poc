import type { StatusTone } from '@/components/StatusChip'

export interface WriteAccess {
  label: string
  tone: StatusTone
  /** True only for a SOURCE whose account can write: that connection cannot be used as a source. */
  warn: boolean
}

/**
 * How the "can write" result of a connection test is shown.
 * Only a SOURCE with canWrite=true is a warning; any other role gets a neutral badge;
 * null/undefined means the server could not tell ("unknown").
 */
export function describeWriteAccess(role: string | undefined, canWrite: boolean | null | undefined): WriteAccess {
  if (canWrite === null || canWrite === undefined) return { label: 'Write access unknown', tone: 'neutral', warn: false }
  if (canWrite) {
    return role === 'SOURCE'
      ? { label: 'Can write', tone: 'danger', warn: true }
      : { label: 'Can write', tone: 'neutral', warn: false }
  }
  return { label: 'Read-only', tone: role === 'SOURCE' ? 'success' : 'neutral', warn: false }
}
