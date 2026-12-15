import { cn } from '@/lib/utils'

export type StatusTone = 'neutral' | 'success' | 'warning' | 'danger' | 'info'

const tones: Record<StatusTone, string> = {
  neutral: 'bg-slate-100 text-slate-700',
  success: 'bg-green-100 text-green-800',
  warning: 'bg-amber-100 text-amber-800',
  danger: 'bg-red-100 text-red-800',
  info: 'bg-blue-100 text-blue-800',
}

/** Maps a server status string to a tone; unknown statuses stay neutral. */
export function toneFor(status: string): StatusTone {
  if (/FAILED|ERROR|BLOCKED/.test(status)) return 'danger'
  if (/VERIFIED|COMPLETED|SUCCEEDED|ACTIVE/.test(status)) return 'success'
  if (/CANCEL|HELD|PAUSED/.test(status)) return 'warning'
  if (/RUNNING|EXTRACT|VERIFYING|PUBLISH|QUEUED/.test(status)) return 'info'
  return 'neutral'
}

export function StatusChip({ status, tone }: { status: string; tone?: StatusTone }) {
  return (
    <span className={cn('inline-block rounded-full px-2 py-0.5 text-xs font-medium', tones[tone ?? toneFor(status)])}>
      {status}
    </span>
  )
}
