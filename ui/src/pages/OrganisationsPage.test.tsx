import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { mockApi, type Reply } from '@/test/mockApi'
import { renderPage } from '@/test/render'
import { OrganisationsPage } from './OrganisationsPage'

const environments = [{ id: 1, code: 'local', name: 'Local fixtures', active: true }]

// Shape of GET org-tree after the P-AC-03 sync: 2 customers / 2 businesses / 4 sites.
const tree = {
  environmentId: 1,
  lastSuccessfulSyncAt: '2026-12-15T08:00:00Z',
  customers: [
    {
      id: 1, name: 'Customer One', active: true, tags: [],
      businesses: [
        {
          id: 11, name: 'Business Eleven', active: true, tags: [],
          sites: [
            { id: 111, name: 'Site 111', active: true, regionId: 501, regionName: 'Region A', timeZone: 'Asia/Dubai', tags: [] },
            { id: 112, name: 'Site 112', active: true, tags: ['NO_REGION'], timeZone: 'Asia/Dubai' },
            { id: 113, name: 'Site 113', active: true, regionId: 502, regionName: 'Region B', tags: ['NO_TIME_ZONE'] },
          ],
        },
      ],
    },
    {
      id: 2, name: 'Customer Two', active: true, tags: [],
      businesses: [
        {
          id: 21, name: 'Business Twenty-one', active: true, tags: [],
          sites: [{ id: 211, name: 'Site 211', active: true, regionId: 501, regionName: 'Region A', timeZone: 'Asia/Dubai', tags: [] }],
        },
      ],
    },
  ],
}

const run = (over: Record<string, unknown> = {}) => ({
  id: 7, environmentId: 1, status: 'SUCCEEDED', startedAt: '2026-12-15T08:00:00Z', finishedAt: '2026-12-15T08:00:01Z',
  counts: { customer: { inserted: 2, updated: 0, deactivated: 0, reactivated: 0, unchanged: 0 } },
  totalChanges: 8, orphans: 0, ...over,
})

function siteRow(name: string) {
  return screen.getByText(name).closest('li') as HTMLElement
}

afterEach(() => vi.restoreAllMocks())

describe('OrganisationsPage tree', () => {
  it('shows the tags the API returns on the sites that carry them, and only there', async () => {
    mockApi({
      'GET /api/v1/environments': { data: environments },
      'GET /api/v1/environments/{environmentId}/org-tree': { data: tree },
      'GET /api/v1/environments/{environmentId}/org-sync-runs': { data: [] },
    })
    renderPage(<OrganisationsPage />)
    await screen.findByText('Site 112')
    expect(within(siteRow('Site 112')).getByText('no region')).toBeInTheDocument()
    expect(within(siteRow('Site 113')).getByText('no time zone')).toBeInTheDocument()
    expect(within(siteRow('Site 111')).queryByText('no region')).toBeNull()
    expect(within(siteRow('Site 111')).queryByText('no time zone')).toBeNull()
    expect(screen.getAllByText('no region')).toHaveLength(1)
    expect(screen.getAllByText('no time zone')).toHaveLength(1)
    // hierarchy: customers and businesses are shown, sites sit under their business
    expect(screen.getByText('Customer One')).toBeInTheDocument()
    expect(screen.getByText('Business Twenty-one')).toBeInTheDocument()
    expect(screen.getAllByText(/^Site \d+$/)).toHaveLength(4)
  })
})

function setup(overrides: Record<string, unknown> = {}) {
  let currentTree: unknown = { environmentId: 1, customers: [] }
  let currentRuns: unknown[] = []
  let syncReply: Reply = { data: run() }
  const calls = mockApi({
    'GET /api/v1/environments': { data: environments },
    'GET /api/v1/environments/{environmentId}/org-tree': () => ({ data: currentTree }),
    'GET /api/v1/environments/{environmentId}/org-sync-runs': () => ({ data: currentRuns }),
    'POST /api/v1/environments/{environmentId}/org-sync': () => syncReply,
    ...overrides,
  })
  return {
    calls,
    setTree: (t: unknown) => (currentTree = t),
    setRuns: (r: unknown[]) => (currentRuns = r),
    setSync: (r: Reply) => (syncReply = r),
  }
}

describe('OrganisationsPage states', () => {
  it('shows the empty state before any sync', async () => {
    setup()
    renderPage(<OrganisationsPage />)
    expect(await screen.findByText('No organisations synced')).toBeInTheDocument()
  })

  it('shows the inactive tag and any tag it does not know, exactly as the API sent it', async () => {
    const t = setup()
    t.setTree({
      environmentId: 1,
      customers: [{ id: 1, name: 'Customer One', active: false, tags: ['INACTIVE', 'SOMETHING_NEW'], businesses: [] }],
    })
    renderPage(<OrganisationsPage />)
    expect(await screen.findByText('inactive')).toBeInTheDocument()
    expect(screen.getByText('SOMETHING_NEW')).toBeInTheDocument()
  })

  it('does not decide tags itself: a site without a region name and without a tag shows no tag', async () => {
    const t = setup()
    t.setTree({
      environmentId: 1,
      customers: [{ id: 1, name: 'C', tags: [], businesses: [{ id: 11, name: 'B', tags: [], sites: [{ id: 111, name: 'Bare site', active: true, tags: [] }] }] }],
    })
    renderPage(<OrganisationsPage />)
    await screen.findByText('Bare site')
    expect(screen.queryByText('no region')).toBeNull()
    expect(screen.queryByText('no time zone')).toBeNull()
  })

  it('shows the time zone text exactly as stored', async () => {
    const t = setup()
    t.setTree(tree)
    renderPage(<OrganisationsPage />)
    await screen.findByText('Site 111')
    expect(within(siteRow('Site 111')).getByText('Time zone: Asia/Dubai')).toBeInTheDocument()
    expect(within(siteRow('Site 111')).getByText('Region: Region A')).toBeInTheDocument()
  })

  it('lists recent sync runs', async () => {
    const t = setup()
    t.setRuns([run({ id: 9, totalChanges: 0 }), run({ id: 8, status: 'FAILED', error: 'core DB unreachable', totalChanges: 0 })])
    renderPage(<OrganisationsPage />)
    expect(await screen.findByText('core DB unreachable')).toBeInTheDocument()
    expect(screen.getByRole('cell', { name: '9' })).toBeInTheDocument()
  })
})

describe('OrganisationsPage sync', () => {
  it('syncs, shows the counts, and reloads the tree and the run list', async () => {
    const t = setup()
    renderPage(<OrganisationsPage />)
    await screen.findByText('No organisations synced')
    t.setTree(tree)
    t.setRuns([run()])
    t.setSync({
      data: run({
        counts: {
          customers: { inserted: 2, updated: 0, deactivated: 0, reactivated: 0, unchanged: 0 },
          sites: { inserted: 4, updated: 0, deactivated: 0, reactivated: 0, unchanged: 0 },
        },
      }),
    })
    fireEvent.click(screen.getByRole('button', { name: 'Sync' }))
    const summary = await screen.findByLabelText('Last sync result')
    expect(within(summary).getByText('Run 7')).toBeInTheDocument()
    expect(within(summary).getByText('8 changes')).toBeInTheDocument()
    expect(within(summary).getByRole('row', { name: /sites 4 0 0 0 0/ })).toBeInTheDocument()
    expect(await screen.findByText('Site 112')).toBeInTheDocument()
    expect(t.calls.filter((c) => c === 'POST /api/v1/environments/{environmentId}/org-sync')).toHaveLength(1)
  })

  it('says "No changes" when a repeat sync changes nothing', async () => {
    const t = setup()
    t.setTree(tree)
    t.setSync({ data: run({ totalChanges: 0, counts: { sites: { inserted: 0, updated: 0, deactivated: 0, reactivated: 0, unchanged: 4 } } }) })
    renderPage(<OrganisationsPage />)
    await screen.findByText('Site 112')
    fireEvent.click(screen.getByRole('button', { name: 'Sync' }))
    expect(await within(await screen.findByLabelText('Last sync result')).findByText('No changes')).toBeInTheDocument()
  })

  it('shows the problem when a sync is already running (409)', async () => {
    const t = setup()
    t.setSync({ error: { title: 'Conflict', status: 409, detail: 'An organisation sync is already running for this environment' } })
    renderPage(<OrganisationsPage />)
    await screen.findByText('No organisations synced')
    fireEvent.click(screen.getByRole('button', { name: 'Sync' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('already running')
  })

  it('shows the problem when the core database cannot be reached (502)', async () => {
    const t = setup()
    t.setSync({ error: { title: 'Org sync failed', status: 502, detail: 'core database unreachable', runId: 12 } })
    renderPage(<OrganisationsPage />)
    await screen.findByText('No organisations synced')
    fireEvent.click(screen.getByRole('button', { name: 'Sync' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('core database unreachable')
  })

  it('disables the button while a sync is running', async () => {
    let release: (r: Reply) => void = () => undefined
    setup({ 'POST /api/v1/environments/{environmentId}/org-sync': () => new Promise<Reply>((resolve) => (release = resolve)) })
    renderPage(<OrganisationsPage />)
    await screen.findByText('No organisations synced')
    fireEvent.click(screen.getByRole('button', { name: 'Sync' }))
    const busy = await screen.findByRole('button', { name: 'Syncing...' })
    expect(busy).toBeDisabled()
    release({ data: run() })
    await waitFor(() => expect(screen.getByRole('button', { name: 'Sync' })).toBeEnabled())
  })

  it('syncs the selected environment', async () => {
    const syncedIds: unknown[] = []
    mockApi({
      'GET /api/v1/environments': { data: [{ id: 5, code: 'local', name: 'L', active: true }] },
      'GET /api/v1/environments/{environmentId}/org-tree': ({ path }) => ({ data: { environmentId: path.environmentId, customers: [] } }),
      'GET /api/v1/environments/{environmentId}/org-sync-runs': { data: [] },
      'POST /api/v1/environments/{environmentId}/org-sync': ({ path }) => {
        syncedIds.push(path.environmentId)
        return { data: run({ environmentId: path.environmentId }) }
      },
    })
    renderPage(<OrganisationsPage />)
    await screen.findByText('No organisations synced')
    fireEvent.click(screen.getByRole('button', { name: 'Sync' }))
    await screen.findByLabelText('Last sync result')
    expect(syncedIds).toEqual([5])
  })

  it('does not show one environment\'s sync result after switching to another environment', async () => {
    const syncedIds: unknown[] = []
    mockApi({
      'GET /api/v1/environments': { data: [{ id: 1, code: 'local', name: 'Local', active: true }, { id: 2, code: 'qa', name: 'QA', active: true }] },
      'GET /api/v1/environments/{environmentId}/org-tree': ({ path }) => ({ data: { environmentId: path.environmentId, customers: [] } }),
      'GET /api/v1/environments/{environmentId}/org-sync-runs': { data: [] },
      'POST /api/v1/environments/{environmentId}/org-sync': ({ path }) => {
        syncedIds.push(path.environmentId)
        return { data: run({ id: 41, environmentId: path.environmentId }) }
      },
    })
    renderPage(<OrganisationsPage />)
    await screen.findByText('No organisations synced')
    fireEvent.click(screen.getByRole('button', { name: 'Sync' }))
    await screen.findByText('Run 41')
    fireEvent.change(screen.getByRole('combobox', { name: 'Environment' }), { target: { value: 'qa' } })
    await waitFor(() => expect(screen.queryByText('Run 41')).toBeNull())
    expect(syncedIds).toEqual([1])
  })

  it('does not reload the selected environment when a sync of another environment finishes', async () => {
    let release: (r: Reply) => void = () => undefined
    const treeCalls: unknown[] = []
    mockApi({
      'GET /api/v1/environments': { data: [{ id: 1, code: 'local', name: 'Local', active: true }, { id: 2, code: 'qa', name: 'QA', active: true }] },
      'GET /api/v1/environments/{environmentId}/org-tree': ({ path }) => {
        treeCalls.push(path.environmentId)
        return { data: { environmentId: path.environmentId, customers: [] } }
      },
      'GET /api/v1/environments/{environmentId}/org-sync-runs': { data: [] },
      'POST /api/v1/environments/{environmentId}/org-sync': () => new Promise<Reply>((resolve) => (release = resolve)),
    })
    renderPage(<OrganisationsPage />)
    await screen.findByText('No organisations synced')
    fireEvent.click(screen.getByRole('button', { name: 'Sync' }))
    await screen.findByRole('button', { name: 'Syncing...' })
    fireEvent.change(screen.getByRole('combobox', { name: 'Environment' }), { target: { value: 'qa' } })
    await waitFor(() => expect(treeCalls).toContain(2))
    await screen.findByText('No organisations synced')
    const before = treeCalls.filter((id) => id === 2).length
    release({ data: run({ environmentId: 1 }) })
    await waitFor(() => expect(screen.getByRole('button', { name: 'Sync' })).toBeEnabled())
    await new Promise((resolve) => setTimeout(resolve, 50))
    expect(treeCalls.filter((id) => id === 2).length).toBe(before)
  })

  it('does not print "undefined changes" when the API omits totalChanges', async () => {
    const t = setup()
    t.setSync({ data: { id: 3, environmentId: 1, status: 'SUCCEEDED' } })
    renderPage(<OrganisationsPage />)
    await screen.findByText('No organisations synced')
    fireEvent.click(screen.getByRole('button', { name: 'Sync' }))
    const summary = await screen.findByLabelText('Last sync result')
    expect(summary).not.toHaveTextContent('undefined')
    expect(within(summary).getByText('No changes')).toBeInTheDocument()
  })
})
