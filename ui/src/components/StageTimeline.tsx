import { cn } from '@/lib/utils'

export interface Stage {
  name: string
  state: 'done' | 'current' | 'pending' | 'failed'
}

const dot: Record<Stage['state'], string> = {
  done: 'bg-green-500',
  current: 'bg-blue-500',
  pending: 'bg-slate-300',
  failed: 'bg-red-500',
}

export function StageTimeline({ stages }: { stages: Stage[] }) {
  return (
    <ol className="flex flex-wrap items-center gap-4" aria-label="Stages">
      {stages.map((s) => (
        <li key={s.name} className="flex items-center gap-2 text-sm" data-state={s.state}>
          <span className={cn('h-3 w-3 rounded-full', dot[s.state])} aria-hidden="true" />
          {s.name} <span className="sr-only">({s.state})</span>
        </li>
      ))}
    </ol>
  )
}
