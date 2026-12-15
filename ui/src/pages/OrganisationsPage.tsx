import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { orgApi, type BusinessNode, type CustomerNode, type SiteNode, type SyncRun } from '@/api/org'
import { DataTable } from '@/components/DataTable'
import { EmptyState } from '@/components/EmptyState'
import { ErrorAlert } from '@/components/ErrorAlert'
import { StatusChip } from '@/components/StatusChip'
import { EnvironmentSelect } from '@/features/environment/EnvironmentSelect'
import { useSelectedEnvironment } from '@/features/environment/useSelectedEnvironment'
import { describeTag } from '@/lib/orgTags'

function Tags({ tags }: { tags: readonly string[] | undefined }) {
  return (
    <>
      {(tags ?? []).map((tag) => {
        const { label, tone } = describeTag(tag)
        return <StatusChip key={tag} status={label} tone={tone} />
      })}
    </>
  )
}

function Site({ site }: { site: SiteNode }) {
  return (
    <li className="flex flex-wrap items-center gap-2 py-0.5">
      <span>{site.name}</span>
      {site.regionName && <span className="text-xs text-slate-600">Region: {site.regionName}</span>}
      {site.timeZone && <span className="text-xs text-slate-600">Time zone: {site.timeZone}</span>}
      <Tags tags={site.tags} />
    </li>
  )
}

function Business({ business }: { business: BusinessNode }) {
  return (
    <li className="py-0.5">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-medium">{business.name}</span>
        <Tags tags={business.tags} />
      </div>
      <ul className="ml-6 border-l pl-3">
        {(business.sites ?? []).map((s) => (
          <Site key={s.id} site={s} />
        ))}
      </ul>
    </li>
  )
}

function Customer({ customer }: { customer: CustomerNode }) {
  return (
    <li className="py-1">
      <div className="flex flex-wrap items-center gap-2">
        <span className="text-base font-semibold">{customer.name}</span>
        <Tags tags={customer.tags} />
      </div>
      <ul className="ml-6 border-l pl-3">
        {(customer.businesses ?? []).map((b) => (
          <Business key={b.id} business={b} />
        ))}
      </ul>
    </li>
  )
}

function formatTime(iso: string | undefined) {
  return iso ? new Date(iso).toLocaleString() : '-'
}

function SyncSummary({ run }: { run: SyncRun }) {
  const rows = Object.entries(run.counts ?? {})
  return (
    <div className="space-y-2 rounded border p-3 text-sm" aria-label="Last sync result" aria-live="polite">
      <p className="flex items-center gap-2">
        <span className="font-medium">Run {run.id}</span>
        <StatusChip status={run.status ?? 'UNKNOWN'} />
        <span className="font-medium">{(run.totalChanges ?? 0) === 0 ? 'No changes' : `${run.totalChanges} changes`}</span>
        {(run.orphans ?? 0) > 0 && <span className="text-amber-800">{run.orphans} orphaned rows left out of the tree</span>}
      </p>
      {rows.length > 0 && (
        <DataTable
          columns={[
            { header: 'Entity', cell: ([name]) => name },
            { header: 'Inserted', cell: ([, c]) => c.inserted ?? 0 },
            { header: 'Updated', cell: ([, c]) => c.updated ?? 0 },
            { header: 'Deactivated', cell: ([, c]) => c.deactivated ?? 0 },
            { header: 'Reactivated', cell: ([, c]) => c.reactivated ?? 0 },
            { header: 'Unchanged', cell: ([, c]) => c.unchanged ?? 0 },
          ]}
          rows={rows}
          rowKey={([name]) => name}
          emptyTitle="No counts"
        />
      )}
    </div>
  )
}

export function OrganisationsPage() {
  const env = useSelectedEnvironment()
  const envId = env.selected?.id
  const queryClient = useQueryClient()
  const tree = useQuery({ queryKey: ['org-tree', envId], queryFn: () => orgApi.tree(envId as number), enabled: envId !== undefined })
  const runs = useQuery({ queryKey: ['org-runs', envId], queryFn: () => orgApi.runs(envId as number), enabled: envId !== undefined })
  // The environment id travels with the mutation, so a result or a reload always belongs to the
  // environment that was synced, even if another one is selected by the time it finishes.
  const sync = useMutation({
    mutationFn: (environmentId: number) => orgApi.sync(environmentId),
    onSettled: (_data, _error, environmentId) => {
      void queryClient.invalidateQueries({ queryKey: ['org-tree', environmentId] })
      void queryClient.invalidateQueries({ queryKey: ['org-runs', environmentId] })
    },
  })
  const syncShown = sync.variables === envId
  const syncing = sync.isPending && syncShown
  const customers = tree.data?.customers ?? []

  return (
    <section className="space-y-4">
      <h1 className="text-2xl font-semibold">Organisations</h1>
      <div className="flex flex-wrap items-center gap-4">
        <EnvironmentSelect environments={env.environments} selected={env.selected} onSelect={env.select} />
        <button
          type="button"
          className="rounded bg-slate-900 px-3 py-1 text-sm text-white hover:bg-slate-700 disabled:opacity-50"
          disabled={envId === undefined || sync.isPending}
          onClick={() => envId !== undefined && sync.mutate(envId)}
        >
          {syncing ? 'Syncing...' : 'Sync'}
        </button>
        {tree.data?.lastSuccessfulSyncAt && (
          <span className="text-sm text-slate-600">Last successful sync: {formatTime(tree.data.lastSuccessfulSyncAt)}</span>
        )}
      </div>
      {env.error && <ErrorAlert error={env.error} />}
      {syncShown && sync.isError && <ErrorAlert error={sync.error} />}
      {syncShown && sync.data && <SyncSummary run={sync.data} />}
      {tree.error && <ErrorAlert error={tree.error} />}
      {(env.isLoading || tree.isLoading) && <p className="text-sm text-slate-500">Loading...</p>}
      {tree.data &&
        (customers.length === 0 ? (
          <EmptyState title="No organisations synced">Run an organisation sync for an environment.</EmptyState>
        ) : (
          <ul aria-label="Organisation tree">
            {customers.map((c) => (
              <Customer key={c.id} customer={c} />
            ))}
          </ul>
        ))}
      <div>
        <h2 className="mb-2 text-lg font-medium">Recent syncs</h2>
        {runs.error && <ErrorAlert error={runs.error} />}
        {runs.data && (
          <DataTable
            columns={[
              { header: 'Run', cell: (r) => r.id },
              { header: 'Status', cell: (r) => <StatusChip status={r.status ?? 'UNKNOWN'} /> },
              { header: 'Started', cell: (r) => formatTime(r.startedAt) },
              { header: 'Changes', cell: (r) => r.totalChanges ?? 0 },
              { header: 'Orphans', cell: (r) => r.orphans ?? 0 },
              { header: 'Error', cell: (r) => r.error ?? '' },
            ]}
            rows={runs.data}
            rowKey={(r) => String(r.id)}
            emptyTitle="No syncs yet"
          />
        )}
      </div>
    </section>
  )
}
