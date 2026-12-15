import { useMutation, useQuery } from '@tanstack/react-query'
import { registryApi, type DatabaseView } from '@/api/registry'
import { DataTable } from '@/components/DataTable'
import { EmptyState } from '@/components/EmptyState'
import { ErrorAlert } from '@/components/ErrorAlert'
import { StatusChip } from '@/components/StatusChip'
import { EnvironmentSelect } from '@/features/environment/EnvironmentSelect'
import { useSelectedEnvironment } from '@/features/environment/useSelectedEnvironment'
import { describeWriteAccess } from '@/lib/writeAccess'

function OptionsText({ options }: { options: DatabaseView['options'] }) {
  const entries = Object.entries(options ?? {})
  if (entries.length === 0) return <span className="text-slate-500">-</span>
  return (
    <dl className="space-y-0.5 text-xs text-slate-600">
      {entries.map(([key, value]) => (
        <div key={key} className="flex gap-1">
          <dt className="font-medium">{key}:</dt>
          <dd className="break-all">{typeof value === 'string' ? value : JSON.stringify(value)}</dd>
        </div>
      ))}
    </dl>
  )
}

function TestCell({ database }: { database: DatabaseView }) {
  const id = database.id
  const test = useMutation({ mutationFn: (databaseId: number) => registryApi.testConnection(databaseId) })
  const result = test.data
  const access = result ? describeWriteAccess(database.role, result.canWrite) : undefined
  return (
    <div className="space-y-1">
      <button
        type="button"
        className="rounded border border-slate-300 px-2 py-0.5 text-sm hover:bg-slate-100 disabled:opacity-50"
        aria-label={`Test ${database.name ?? ''}`.trim()}
        disabled={id === undefined || test.isPending}
        onClick={() => id !== undefined && test.mutate(id)}
      >
        Test
      </button>
      {test.isPending && (
        <span className="ml-2 text-xs text-slate-500" role="status">
          Testing...
        </span>
      )}
      {test.isError && <ErrorAlert error={test.error} />}
      {result && access && (
        <div className="flex flex-wrap items-center gap-1">
          <StatusChip status={result.reachable ? 'Reachable' : 'Unreachable'} tone={result.reachable ? 'success' : 'danger'} />
          {result.serverVersion && <StatusChip status={result.serverVersion} tone="neutral" />}
          {result.replicaSet && <StatusChip status={`Replica set ${result.replicaSet}`} tone="neutral" />}
          <StatusChip status={access.label} tone={access.tone} />
          {result.reason && <span className="text-xs text-slate-600">{result.reason}</span>}
          {access.warn && (
            <p role="alert" className="w-full rounded border border-red-300 bg-red-50 p-2 text-xs text-red-900">
              This account can write to the database. A source connection must be read-only, so it cannot be used as a source.
            </p>
          )}
        </div>
      )}
    </div>
  )
}

export function ConnectionsPage() {
  const env = useSelectedEnvironment()
  const envId = env.selected?.id
  const databases = useQuery({
    queryKey: ['databases', envId],
    queryFn: () => registryApi.databases(envId as number),
    enabled: envId !== undefined,
  })

  return (
    <section className="space-y-4">
      <h1 className="text-2xl font-semibold">Connections</h1>
      <EnvironmentSelect environments={env.environments} selected={env.selected} onSelect={env.select} />
      {env.error && <ErrorAlert error={env.error} />}
      {databases.error && <ErrorAlert error={databases.error} />}
      {(env.isLoading || databases.isLoading) && <p className="text-sm text-slate-500">Loading...</p>}
      {env.selected && !databases.error && databases.data && (
        <DataTable
          columns={[
            { header: 'Name', cell: (d) => <span className="font-medium">{d.name}</span> },
            { header: 'Role', cell: (d) => d.role },
            { header: 'Type', cell: (d) => d.type },
            { header: 'Active', cell: (d) => (d.active === false ? <StatusChip status="Inactive" tone="neutral" /> : 'Yes') },
            { header: 'Settings', cell: (d) => <OptionsText options={d.options} /> },
            { header: 'Test', cell: (d) => <TestCell database={d} /> },
          ]}
          rows={databases.data}
          rowKey={(d) => String(d.id ?? d.name)}
          emptyTitle="No connections"
          emptyHint="Connections are loaded from config/connections.yml."
        />
      )}
      {!env.isLoading && !env.error && env.environments.length === 0 && (
        <EmptyState title="No connections">Connections are loaded from config/connections.yml.</EmptyState>
      )}
    </section>
  )
}
