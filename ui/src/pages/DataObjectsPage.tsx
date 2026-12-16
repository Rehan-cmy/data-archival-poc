import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useSearchParams } from 'react-router-dom'
import { catalogApi, type AvailableObject, type DataObject } from '@/api/catalog'
import { registryApi } from '@/api/registry'
import { DataTable } from '@/components/DataTable'
import { EmptyState } from '@/components/EmptyState'
import { ErrorAlert } from '@/components/ErrorAlert'
import { StatusChip } from '@/components/StatusChip'
import { ObjectDetail } from '@/features/catalog/ObjectDetail'
import { EnvironmentSelect } from '@/features/environment/EnvironmentSelect'
import { useSelectedEnvironment } from '@/features/environment/useSelectedEnvironment'

const button = 'rounded border border-slate-300 px-2 py-0.5 text-sm hover:bg-slate-100 disabled:opacity-50'

interface RegisterProps {
  environmentId: number
  databaseId: number
  row: AvailableObject
  onView: (objectId: number) => void
}

function RegisterCell({ environmentId, databaseId, row, onView }: RegisterProps) {
  const queryClient = useQueryClient()
  const name = row.name ?? ''
  const register = useMutation({
    mutationFn: () => catalogApi.register(environmentId, databaseId, name),
    // Returned so the button stays disabled until the lists show the new state. Relations are rebuilt too.
    onSuccess: () =>
      Promise.all(
        ['available-objects', 'data-objects', 'object-detail'].map((key) => queryClient.invalidateQueries({ queryKey: [key] })),
      ),
  })

  if (row.registered) {
    return (
      <div className="flex items-center gap-2">
        <StatusChip status="Registered" tone="success" />
        {row.objectId !== undefined && (
          <button type="button" className={button} aria-label={`View ${name}`} onClick={() => onView(row.objectId as number)}>
            View
          </button>
        )}
      </div>
    )
  }
  return (
    <div className="space-y-1">
      <button type="button" className={button} aria-label={`Register ${name}`} disabled={register.isPending} onClick={() => register.mutate()}>
        {register.isPending ? 'Registering...' : 'Register'}
      </button>
      {register.isError && <ErrorAlert error={register.error} />}
    </div>
  )
}

function RegisteredActions({ object, onView }: { object: DataObject; onView: (objectId: number) => void }) {
  const queryClient = useQueryClient()
  const objectId = object.id as number
  const refresh = useMutation({
    mutationFn: () => catalogApi.refresh(objectId),
    onSuccess: () =>
      Promise.all(
        ['data-objects', 'object-detail', 'object-schema'].map((key) => queryClient.invalidateQueries({ queryKey: [key] })),
      ),
  })
  const version = refresh.data?.object?.currentVersion

  return (
    <div className="space-y-1">
      <div className="flex gap-2">
        <button type="button" className={button} aria-label={`View ${object.objectName}`} onClick={() => onView(objectId)}>
          View
        </button>
        <button type="button" className={button} aria-label={`Refresh ${object.objectName}`} disabled={refresh.isPending} onClick={() => refresh.mutate()}>
          {refresh.isPending ? 'Refreshing...' : 'Refresh schema'}
        </button>
      </div>
      {refresh.data && !refresh.isPending && (
        <p role="status" className="text-xs text-slate-700">
          {refresh.data.changed ? `New version ${version}` : `No change, version ${version}`}
        </p>
      )}
      {refresh.isError && <ErrorAlert error={refresh.error} />}
    </div>
  )
}

export function DataObjectsPage() {
  const env = useSelectedEnvironment()
  const envId = env.selected?.id
  const [params, setParams] = useSearchParams()
  const databases = useQuery({
    queryKey: ['databases', envId],
    queryFn: () => registryApi.databases(envId as number),
    enabled: envId !== undefined,
  })
  const sources = (databases.data ?? []).filter((d) => d.role === 'SOURCE' && d.active !== false)
  const source = sources.find((d) => d.name === params.get('source')) ?? sources[0]
  const databaseId = source?.id
  const enabled = envId !== undefined && databaseId !== undefined

  const available = useQuery({
    queryKey: ['available-objects', envId, databaseId],
    queryFn: () => catalogApi.available(envId as number, databaseId as number),
    enabled,
  })
  const registered = useQuery({
    queryKey: ['data-objects', envId, databaseId],
    queryFn: () => catalogApi.registered(envId as number, databaseId as number),
    enabled,
  })
  const wanted = params.get('object')
  const selected = registered.data?.find((o) => String(o.id) === wanted)
  // Not while the list is reloading: a just registered object may not be in it yet.
  const unknownObject = wanted !== null && registered.data !== undefined && !registered.isFetching && !selected

  const setParam = (key: 'source' | 'object', value: string) =>
    setParams((prev) => {
      const next = new URLSearchParams(prev)
      next.set(key, value)
      if (key === 'source') next.delete('object')
      return next
    })
  const view = (objectId: number) => setParam('object', String(objectId))

  return (
    <section className="space-y-4">
      <h1 className="text-2xl font-semibold">Data objects</h1>
      <div className="flex flex-wrap items-center gap-4">
        <EnvironmentSelect environments={env.environments} selected={env.selected} onSelect={env.select} />
        {sources.length > 0 && (
          <label className="flex items-center gap-2 text-sm">
            <span className="font-medium">Source</span>
            <select className="rounded border border-slate-300 bg-white px-2 py-1" value={source?.name ?? ''} onChange={(e) => setParam('source', e.target.value)}>
              {sources.map((d) => (
                <option key={d.id} value={d.name}>
                  {d.name}
                </option>
              ))}
            </select>
          </label>
        )}
      </div>
      {env.error && <ErrorAlert error={env.error} />}
      {!env.isLoading && !env.error && env.environments.length === 0 && (
        <EmptyState title="No environments">No environment is configured.</EmptyState>
      )}
      {databases.error && <ErrorAlert error={databases.error} />}
      {(env.isLoading || databases.isLoading) && <p className="text-sm text-slate-500">Loading...</p>}
      {databases.data && sources.length === 0 && (
        <EmptyState title="No source connections">This environment has no active SOURCE connection.</EmptyState>
      )}
      {enabled && (
        <>
          <section aria-label="Registered objects">
            <h2 className="mb-2 text-lg font-medium">Registered</h2>
            {registered.isLoading && <p className="text-sm text-slate-500">Loading...</p>}
            {registered.error && <ErrorAlert error={registered.error} />}
            {registered.data && (
              <DataTable
                columns={[
                  { header: 'Name', cell: (o) => <span className="font-medium">{o.objectName}</span> },
                  { header: 'Kind', cell: (o) => o.kind },
                  { header: 'Key', cell: (o) => o.keyColumn },
                  { header: 'Version', cell: (o) => o.currentVersion },
                  { header: 'Actions', cell: (o) => <RegisteredActions object={o} onView={view} /> },
                ]}
                rows={registered.data}
                rowKey={(o) => String(o.id)}
                emptyTitle="No data objects registered"
                emptyHint="Register a table or collection from the list below."
              />
            )}
          </section>
          {selected && <ObjectDetail key={selected.id} object={selected} />}
          {unknownObject && <EmptyState title="Unknown object">No registered object with id {wanted} in this source.</EmptyState>}
          <section aria-label="Available objects">
            <h2 className="mb-2 text-lg font-medium">Available in source</h2>
            {available.isLoading && <p className="text-sm text-slate-500">Loading...</p>}
            {available.error && <ErrorAlert error={available.error} />}
            {available.data && (
              <DataTable
                columns={[
                  { header: 'Name', cell: (o) => <span className="font-medium">{o.name}</span> },
                  { header: 'Schema', cell: (o) => o.schemaName || '-' },
                  { header: 'Estimated rows', cell: (o) => o.estimatedRows?.toLocaleString('en-US') ?? '-' },
                  { header: 'Registration', cell: (o) => <RegisterCell environmentId={envId} databaseId={databaseId} row={o} onView={view} /> },
                ]}
                rows={available.data}
                rowKey={(o) => `${databaseId}:${o.schemaName}.${o.name}`}
                emptyTitle="No tables or collections"
              />
            )}
          </section>
        </>
      )}
    </section>
  )
}
