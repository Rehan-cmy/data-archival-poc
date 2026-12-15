import { EmptyState } from '@/components/EmptyState'
import type { NavItem } from '@/nav'

/** Shell page: heading plus the empty state; the real content arrives in T17-T21. */
export function Page({ item }: { item: NavItem }) {
  return (
    <section>
      <h1 className="mb-4 text-2xl font-semibold">{item.label}</h1>
      <EmptyState title={item.emptyTitle}>{item.emptyHint}</EmptyState>
    </section>
  )
}
