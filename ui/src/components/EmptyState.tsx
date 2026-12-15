import type { ReactNode } from 'react'

export function EmptyState({ title, children }: { title: string; children?: ReactNode }) {
  return (
    <div className="rounded border border-dashed border-slate-300 p-8 text-center text-slate-600">
      <p className="font-medium text-slate-800">{title}</p>
      {children && <p className="mt-1 text-sm">{children}</p>}
    </div>
  )
}
