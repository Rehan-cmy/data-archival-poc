import type { ReactNode } from 'react'
import { EmptyState } from './EmptyState'

export interface Column<T> {
  header: string
  cell: (row: T) => ReactNode
}

interface Props<T> {
  columns: Column<T>[]
  rows: readonly T[]
  rowKey: (row: T) => string
  emptyTitle: string
  emptyHint?: string
}

export function DataTable<T>({ columns, rows, rowKey, emptyTitle, emptyHint }: Props<T>) {
  if (rows.length === 0) return <EmptyState title={emptyTitle}>{emptyHint}</EmptyState>
  return (
    <table className="w-full text-left text-sm">
      <thead className="border-b text-slate-600">
        <tr>
          {columns.map((c) => (
            <th key={c.header} scope="col" className="px-2 py-1 font-medium">
              {c.header}
            </th>
          ))}
        </tr>
      </thead>
      <tbody>
        {rows.map((r) => (
          <tr key={rowKey(r)} className="border-b">
            {columns.map((c) => (
              <td key={c.header} className="px-2 py-1">
                {c.cell(r)}
              </td>
            ))}
          </tr>
        ))}
      </tbody>
    </table>
  )
}
