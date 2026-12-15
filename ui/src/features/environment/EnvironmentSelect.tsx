import type { EnvironmentView } from '@/api/registry'

interface Props {
  environments: readonly EnvironmentView[]
  selected: EnvironmentView | undefined
  onSelect: (code: string) => void
}

export function EnvironmentSelect({ environments, selected, onSelect }: Props) {
  return (
    <label className="flex items-center gap-2 text-sm">
      <span className="font-medium">Environment</span>
      <select
        className="rounded border border-slate-300 bg-white px-2 py-1"
        value={selected?.code ?? ''}
        onChange={(e) => onSelect(e.target.value)}
      >
        {environments.map((e) => (
          <option key={e.id} value={e.code}>
            {e.name ?? e.code}
            {e.active === false ? ' (inactive)' : ''}
          </option>
        ))}
      </select>
    </label>
  )
}
