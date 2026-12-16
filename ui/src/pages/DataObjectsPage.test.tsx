import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { mockApi, type Reply, type Route } from '@/test/mockApi'
import { renderPage } from '@/test/render'
import { DataObjectsPage } from './DataObjectsPage'

const environments = [{ id: 1, code: 'local', name: 'Local fixtures', active: true }]
const databases = [{ id: 10, environmentId: 1, name: 'ipd-service', role: 'SOURCE', type: 'POSTGRESQL', active: true }]
const availableRow = { schemaName: 'public', name: 'activity_audit', estimatedRows: 200000, registered: false }

afterEach(() => vi.restoreAllMocks())

describe('DataObjectsPage register', () => {
  it('posts the selected database and the object name', async () => {
    const bodies: unknown[] = []
    mockApi({
      'GET /api/v1/environments': { data: environments },
      'GET /api/v1/environments/{id}/databases': { data: databases },
      'GET /api/v1/environments/{environmentId}/available-objects': { data: [availableRow] },
      'GET /api/v1/environments/{environmentId}/data-objects': { data: [] },
      'POST /api/v1/environments/{environmentId}/data-objects': ({ body }) => {
        bodies.push(body)
        return { data: { id: 1, objectName: 'activity_audit' } }
      },
    })
    renderPage(<DataObjectsPage />)
    fireEvent.click(await screen.findByRole('button', { name: 'Register activity_audit' }))
    await waitFor(() => expect(bodies).toEqual([{ databaseId: 10, objectName: 'activity_audit' }]))
  })
})

const LIST = 'GET /api/v1/environments/{environmentId}/data-objects'
const AVAILABLE = 'GET /api/v1/environments/{environmentId}/available-objects'
const REGISTER = 'POST /api/v1/environments/{environmentId}/data-objects'
const DETAIL = 'GET /api/v1/data-objects/{objectId}'
const SCHEMA = 'GET /api/v1/data-objects/{objectId}/schema'
const REFRESH = 'POST /api/v1/data-objects/{objectId}/schema-refresh'

const audit = { id: 1, databaseId: 10, objectName: 'activity_audit', kind: 'POSTGRESQL_TABLE', keyColumn: 'id', currentVersion: 1 }
const change = { ...audit, id: 2, objectName: 'activity_audit_change' }
const relation = {
  id: 5, parentObjectId: 1, parentName: 'activity_audit', childObjectId: 2, childName: 'activity_audit_change',
  constraintName: 'activity_audit_change_audit_id_fkey', childColumns: ['audit_id'], parentColumns: ['id'],
}

// The server sends none of the SECRET values. They are added here so the page is shown to drop them if one arrives.
const tableSchema = {
  objectId: 2, version: 1,
  definition: {
    kind: 'POSTGRESQL', primaryKey: ['id'], sample: 'SECRET-SAMPLE',
    columns: [
      { name: 'id', type: 'bigint', nullable: false, default: 'SECRET-DEFAULT' },
      { name: 'audit_id', type: 'bigint', nullable: true },
    ],
    foreignKeys: [{ name: 'activity_audit_change_audit_id_fkey', columns: ['audit_id'], refTable: 'activity_audit', refColumns: ['id'] }],
    indexes: [{ name: 'ix_partial', unique: false, method: 'btree', columns: ['id'], partial: true, definition: 'SECRET-FILTER' }],
  },
  stats: { rowEstimate: 90000 },
}
const collectionSchema = {
  objectId: 1, version: 1,
  definition: {
    kind: 'MONGODB', paths: [{ path: 'customerBusinessId', types: ['int', 'long'], values: ['SECRET-VALUE'] }],
    indexes: [{ name: 'patient_1', key: [{ field: 'patientId', direction: '1' }], unique: false, sparse: false, partial: true }],
  },
  stats: { sampledDocuments: 500, sampleLimit: 500, presencePercent: { customerBusinessId: 99 }, min: 'SECRET-MIN' },
}

const auditSchema = {
  objectId: 1, version: 1,
  definition: { kind: 'POSTGRESQL', primaryKey: ['id'], columns: [{ name: 'created_at', type: 'timestamp', nullable: false }], foreignKeys: [], indexes: [] },
  stats: { rowEstimate: 200000 },
}

/** Answers for the object id the page asked about; any other id is a 404, as on the server. */
const byId = (replies: Record<number, Reply>): Route => ({ path }) =>
  replies[path.objectId as number] ?? problem(404, `Data object ${String(path.objectId)} not found`)

function setup(routes: Record<string, Route> = {}, route = '/') {
  const calls = mockApi({
    'GET /api/v1/environments': { data: environments },
    'GET /api/v1/environments/{id}/databases': { data: databases },
    [AVAILABLE]: { data: [availableRow] },
    [LIST]: { data: [] },
    [DETAIL]: byId({ 1: { data: { object: audit, relations: [] } }, 2: { data: { object: change, relations: [relation] } } }),
    [SCHEMA]: byId({ 1: { data: auditSchema }, 2: { data: tableSchema } }),
    ...routes,
  })
  renderPage(<DataObjectsPage />, route)
  return calls
}

const problem = (status: number, detail: string): Reply => ({ error: { title: 'Problem', status, detail } })
const rowIn = (region: string, name: string) =>
  within(screen.getByRole('region', { name: region })).getByRole('row', { name: new RegExp(`^${name} `) })
const never = () => new Promise<Reply>(() => undefined)

describe('DataObjectsPage states', () => {
  it('shows loading while the lists are on their way', async () => {
    setup({ [AVAILABLE]: never, [LIST]: never })
    const registered = await screen.findByRole('region', { name: 'Registered objects' })
    expect(within(registered).getByText('Loading...')).toBeInTheDocument()
    expect(within(screen.getByRole('region', { name: 'Available objects' })).getByText('Loading...')).toBeInTheDocument()
  })

  it('shows the empty states when nothing is registered and the source has no tables', async () => {
    setup({ [AVAILABLE]: { data: [] } })
    expect(await screen.findByText('No data objects registered')).toBeInTheDocument()
    expect(await screen.findByText('No tables or collections')).toBeInTheDocument()
  })

  it('shows an empty state and asks nothing of the catalog when there is no SOURCE connection', async () => {
    const calls = setup({
      'GET /api/v1/environments/{id}/databases': { data: [{ id: 12, name: 'ipd-restore', role: 'RESTORE_TARGET', active: true }] },
    })
    expect(await screen.findByText('No source connections')).toBeInTheDocument()
    expect(calls).not.toContain(AVAILABLE)
  })

  it('shows the API problem when the source cannot be read', async () => {
    setup({ [AVAILABLE]: problem(502, 'source database could not be read') })
    expect(await screen.findByRole('alert')).toHaveTextContent('source database could not be read')
  })

  it('shows a registered row as Registered, with no Register button', async () => {
    setup({ [AVAILABLE]: { data: [{ ...availableRow, registered: true, objectId: 1 }] }, [LIST]: { data: [audit] } })
    await screen.findByRole('region', { name: 'Available objects' })
    await waitFor(() => expect(within(rowIn('Available objects', 'activity_audit')).getByText('Registered')).toBeInTheDocument())
    expect(screen.queryByRole('button', { name: 'Register activity_audit' })).toBeNull()
    expect(within(rowIn('Available objects', 'activity_audit')).getByRole('button', { name: 'View activity_audit' })).toBeInTheDocument()
  })

  it('asks for the source chosen in the dropdown and registers against it', async () => {
    const asked: unknown[] = []
    const bodies: unknown[] = []
    setup({
      'GET /api/v1/environments/{id}/databases': {
        data: [...databases, { id: 20, name: 'ipd-clinical', role: 'SOURCE', type: 'MONGODB', active: true }],
      },
      [AVAILABLE]: ({ query }) => {
        asked.push(query.databaseId)
        return { data: [{ schemaName: '', name: query.databaseId === 20 ? 'api_audit_log' : 'activity_audit', registered: false }] }
      },
      [REGISTER]: ({ body }) => {
        bodies.push(body)
        return { data: { id: 4 } }
      },
    })
    await screen.findByRole('button', { name: 'Register activity_audit' })
    fireEvent.change(screen.getByRole('combobox', { name: 'Source' }), { target: { value: 'ipd-clinical' } })
    fireEvent.click(await screen.findByRole('button', { name: 'Register api_audit_log' }))
    await waitFor(() => expect(bodies).toEqual([{ databaseId: 20, objectName: 'api_audit_log' }]))
    expect(asked).toContain(20)
  })
})

describe('DataObjectsPage register result', () => {
  it('reloads the lists, so the row turns into Registered', async () => {
    let done = false
    setup({
      [AVAILABLE]: () => ({ data: [{ ...availableRow, registered: done, objectId: done ? 1 : undefined }] }),
      [LIST]: () => ({ data: done ? [audit] : [] }),
      [REGISTER]: () => {
        done = true
        return { data: audit }
      },
    })
    fireEvent.click(await screen.findByRole('button', { name: 'Register activity_audit' }))
    expect(await screen.findByRole('button', { name: 'Refresh activity_audit' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Register activity_audit' })).toBeNull()
  })

  it("shows the API's problem text on the row that was rejected, and only there", async () => {
    setup({
      [AVAILABLE]: { data: [availableRow, { schemaName: 'public', name: 'link_table', registered: false }] },
      [REGISTER]: problem(422, 'composite primary key (2 columns) is not supported'),
    })
    fireEvent.click(await screen.findByRole('button', { name: 'Register link_table' }))
    const alert = await within(rowIn('Available objects', 'link_table')).findByRole('alert')
    expect(alert).toHaveTextContent('composite primary key (2 columns) is not supported')
    expect(within(rowIn('Available objects', 'activity_audit')).queryByRole('alert')).toBeNull()
  })
})

describe('DataObjectsPage refresh', () => {
  async function refreshWith(reply: Reply) {
    setup({ [LIST]: { data: [audit] }, [REFRESH]: byId({ 1: reply }) })
    fireEvent.click(await screen.findByRole('button', { name: 'Refresh activity_audit' }))
  }

  it('says "No change" when the version stays', async () => {
    await refreshWith({ data: { object: audit, changed: false, previousVersion: 1 } })
    expect(await screen.findByRole('status')).toHaveTextContent('No change, version 1')
  })

  it('says "New version" when the schema changed', async () => {
    await refreshWith({ data: { object: { ...audit, currentVersion: 2 }, changed: true, previousVersion: 1 } })
    expect(await screen.findByRole('status')).toHaveTextContent('New version 2')
  })

  it("shows the API's problem text on the row when refresh is rejected", async () => {
    await refreshWith(problem(409, 'The object no longer exists in the source database'))
    expect(await within(rowIn('Registered objects', 'activity_audit')).findByRole('alert')).toHaveTextContent(
      'The object no longer exists in the source database',
    )
  })
})

describe('DataObjectsPage details', () => {
  it('shows columns, keys, indexes and the parent relation, and no data values', async () => {
    setup({ [LIST]: { data: [audit, change] } })
    fireEvent.click(await screen.findByRole('button', { name: 'View activity_audit_change' }))
    const panel = await screen.findByRole('region', { name: 'Object details' })
    expect(await within(panel).findByRole('row', { name: /^audit_id bigint yes$/ })).toBeInTheDocument()
    expect(within(panel).getByRole('row', { name: /^id bigint no$/ })).toBeInTheDocument()
    expect(panel).toHaveTextContent('Primary key: id · Row estimate: 90,000')
    expect(within(panel).getByRole('row', { name: /audit_id_fkey audit_id activity_audit \(id\)/ })).toBeInTheDocument()
    expect(within(panel).getByRole('row', { name: /^ix_partial btree \(id\) \(partial\)$/ })).toBeInTheDocument()
    expect(await within(panel).findByRole('list', { name: 'Parents' })).toHaveTextContent('activity_audit (id)')
    expect(within(panel).queryByRole('list', { name: 'Children' })).toBeNull()
    expect(panel).toHaveTextContent('A relation appears only when both ends are registered')
    expect(document.body.innerHTML).not.toContain('SECRET-DEFAULT')
    expect(document.body.innerHTML).not.toContain('SECRET')
  })

  it('shows paths, types, presence and the sampling note for a collection, and no data values', async () => {
    setup({ [LIST]: { data: [audit] }, [SCHEMA]: byId({ 1: { data: collectionSchema } }) }, '/?object=1')
    const panel = await screen.findByRole('region', { name: 'Object details' })
    expect(await within(panel).findByRole('row', { name: /^customerBusinessId int, long 99%$/ })).toBeInTheDocument()
    expect(panel).toHaveTextContent('first 500 documents by _id')
    expect(within(panel).getByRole('row', { name: /^patient_1 patientId: 1 · partial$/ })).toBeInTheDocument()
    expect(document.body.innerHTML).not.toContain('SECRET')
  })

  it('shows the API problem when the schema cannot be loaded', async () => {
    setup({ [LIST]: { data: [audit] }, [SCHEMA]: byId({}) }, '/?object=1')
    expect(await screen.findByRole('alert')).toHaveTextContent('Data object 1 not found')
  })
})

const versionCell = (name: string) => within(rowIn('Registered objects', name)).getAllByRole('cell')[3]

describe('DataObjectsPage selection', () => {
  it('lists a registered child under Children', async () => {
    setup({ [LIST]: { data: [audit, change] }, [DETAIL]: byId({ 1: { data: { object: audit, relations: [relation] } } }) }, '/?object=1')
    const children = await screen.findByRole('list', { name: 'Children' })
    expect(within(children).getByText('activity_audit_change', { selector: 'span' })).toBeInTheDocument()
    expect(screen.queryByRole('list', { name: 'Parents' })).toBeNull()
  })

  it('opens the details from the View button in the Available table', async () => {
    setup({ [AVAILABLE]: { data: [{ ...availableRow, registered: true, objectId: 1 }] }, [LIST]: { data: [audit] } })
    const available = await screen.findByRole('region', { name: 'Available objects' })
    fireEvent.click(await within(available).findByRole('button', { name: 'View activity_audit' }))
    const panel = await screen.findByRole('region', { name: 'Object details' })
    expect(within(panel).getByRole('heading', { name: 'activity_audit' })).toBeInTheDocument()
    expect(await within(panel).findByRole('row', { name: /^created_at timestamp no$/ })).toBeInTheDocument()
  })

  it('says so when ?object= names an object that is not registered here', async () => {
    setup({ [LIST]: { data: [audit] } }, '/?object=99')
    expect(await screen.findByText('Unknown object')).toBeInTheDocument()
    expect(screen.getByText('No registered object with id 99 in this source.')).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: 'Object details' })).toBeNull()
  })

  it('shows an empty state when there is no environment', async () => {
    setup({ 'GET /api/v1/environments': { data: [] } })
    expect(await screen.findByText('No environments')).toBeInTheDocument()
  })
})

describe('DataObjectsPage after a refresh', () => {
  it('reloads the version column, the schema viewer and the relations', async () => {
    let refreshed = false
    const added = { name: 'added_column', type: 'text', nullable: true }
    setup(
      {
        [LIST]: () => ({ data: [{ ...audit, currentVersion: refreshed ? 2 : 1 }] }),
        [DETAIL]: () => ({ data: { object: audit, relations: refreshed ? [relation] : [] } }),
        [SCHEMA]: () => ({
          data: refreshed
            ? { ...auditSchema, version: 2, definition: { ...auditSchema.definition, columns: [...auditSchema.definition.columns, added] } }
            : auditSchema,
        }),
        [REFRESH]: () => {
          refreshed = true
          return { data: { object: { ...audit, currentVersion: 2 }, changed: true, previousVersion: 1 } }
        },
      },
      '/?object=1',
    )
    const panel = await screen.findByRole('region', { name: 'Object details' })
    expect(await within(panel).findByText('Schema version 1')).toBeInTheDocument()
    expect(versionCell('activity_audit')).toHaveTextContent(/^1$/)

    fireEvent.click(screen.getByRole('button', { name: 'Refresh activity_audit' }))

    await waitFor(() => expect(versionCell('activity_audit')).toHaveTextContent(/^2$/))
    expect(await within(panel).findByText('Schema version 2')).toBeInTheDocument()
    expect(within(panel).getByRole('row', { name: /^added_column text yes$/ })).toBeInTheDocument()
    expect(await within(panel).findByRole('list', { name: 'Children' })).toHaveTextContent('activity_audit_change')
  })

  it('refreshes only the object whose button was clicked', async () => {
    const refreshed: unknown[] = []
    const version = (id: number) => (refreshed.includes(id) ? 2 : 1)
    setup({
      [LIST]: () => ({ data: [{ ...audit, currentVersion: version(1) }, { ...change, currentVersion: version(2) }] }),
      [REFRESH]: ({ path }) => {
        refreshed.push(path.objectId)
        return { data: { object: { ...change, currentVersion: 2 }, changed: true, previousVersion: 1 } }
      },
    })
    fireEvent.click(await screen.findByRole('button', { name: 'Refresh activity_audit_change' }))
    await waitFor(() => expect(versionCell('activity_audit_change')).toHaveTextContent(/^2$/))
    expect(refreshed).toEqual([2])
    expect(versionCell('activity_audit')).toHaveTextContent(/^1$/)
    expect(within(rowIn('Registered objects', 'activity_audit')).queryByRole('status')).toBeNull()
  })
})
