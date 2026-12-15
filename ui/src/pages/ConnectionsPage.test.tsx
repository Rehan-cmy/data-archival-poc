import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { mockApi } from '@/test/mockApi'
import { renderPage } from '@/test/render'
import { ConnectionsPage } from './ConnectionsPage'

const environments = [{ id: 1, code: 'local', name: 'Local fixtures', active: true }]
const databases = [
  { id: 10, environmentId: 1, name: 'ipd-service', role: 'SOURCE', type: 'POSTGRESQL', active: true, options: { url: 'jdbc:postgresql://127.0.0.1:55433/ipd', username: 'darp_reader' } },
  { id: 11, environmentId: 1, name: 'ipd-writer-test', role: 'SOURCE', type: 'POSTGRESQL', active: true, options: { url: 'jdbc:postgresql://127.0.0.1:55433/ipd', username: 'darp_writer_test' } },
  { id: 12, environmentId: 1, name: 'ipd-restore', role: 'RESTORE_TARGET', type: 'POSTGRESQL', active: true, options: { url: 'jdbc:postgresql://127.0.0.1:55434/ipd_restore', username: 'darp_restorer' } },
]

function rowOf(name: string) {
  return screen.getByRole('row', { name: new RegExp(name) })
}

afterEach(() => vi.restoreAllMocks())

describe('ConnectionsPage', () => {
  it('shows the "can write" warning on a SOURCE connection whose account can write', async () => {
    mockApi({
      'GET /api/v1/environments': { data: environments },
      'GET /api/v1/environments/{id}/databases': { data: databases },
      'POST /api/v1/databases/{id}/test': ({ path }) => ({
        data: { reachable: true, serverVersion: 'PostgreSQL 16.4', canWrite: path.id === 11 },
      }),
    })
    renderPage(<ConnectionsPage />)
    await screen.findByText('ipd-writer-test')
    fireEvent.click(within(rowOf('ipd-writer-test')).getByRole('button', { name: /^Test / }))
    expect(await within(rowOf('ipd-writer-test')).findByText('Can write')).toBeInTheDocument()
    expect(within(rowOf('ipd-writer-test')).getByRole('alert')).toHaveTextContent(/source/i)
  })

  function setup(testReply: (id: unknown) => { data?: unknown; error?: unknown }, envs = environments) {
    return mockApi({
      'GET /api/v1/environments': { data: envs },
      'GET /api/v1/environments/{id}/databases': ({ path }) => ({ data: path.id === 2 ? [databases[0]] : databases }),
      'POST /api/v1/databases/{id}/test': ({ path }) => testReply(path.id),
    })
  }

  async function testRow(name: string) {
    await screen.findByText(name)
    fireEvent.click(within(rowOf(name)).getByRole('button', { name: /^Test / }))
  }

  it('shows a read-only SOURCE as Read-only with no warning, plus version and replica set', async () => {
    setup(() => ({ data: { reachable: true, serverVersion: '7.0.14', replicaSet: 'rs0', canWrite: false } }))
    renderPage(<ConnectionsPage />)
    await testRow('ipd-service')
    const row = rowOf('ipd-service')
    expect(await within(row).findByText('Read-only')).toBeInTheDocument()
    expect(within(row).getByText('Reachable')).toBeInTheDocument()
    expect(within(row).getByText('7.0.14')).toBeInTheDocument()
    expect(within(row).getByText('Replica set rs0')).toBeInTheDocument()
    expect(within(row).queryByRole('alert')).toBeNull()
  })

  it('shows a writable RESTORE_TARGET with a neutral badge and no warning', async () => {
    setup(() => ({ data: { reachable: true, serverVersion: 'PostgreSQL 16.4', canWrite: true } }))
    renderPage(<ConnectionsPage />)
    await testRow('ipd-restore')
    const row = rowOf('ipd-restore')
    expect(await within(row).findByText('Can write')).toBeInTheDocument()
    expect(within(row).queryByRole('alert')).toBeNull()
  })

  it('shows unknown write access with the reason next to it when canWrite is null', async () => {
    setup(() => ({ data: { reachable: false, canWrite: null, reason: 'password variable LOCAL_SOURCE_PG_PASSWORD is not set' } }))
    renderPage(<ConnectionsPage />)
    await testRow('ipd-service')
    const row = rowOf('ipd-service')
    expect(await within(row).findByText('Write access unknown')).toBeInTheDocument()
    expect(within(row).getByText('Unreachable')).toBeInTheDocument()
    expect(within(row).getByText(/LOCAL_SOURCE_PG_PASSWORD is not set/)).toBeInTheDocument()
    expect(within(row).queryByText('Read-only')).toBeNull()
    expect(within(row).queryByRole('alert')).toBeNull()
  })

  it('shows the problem details when the test request itself fails', async () => {
    setup(() => ({ error: { title: 'Not Found', status: 404, detail: 'No such connection' } }))
    renderPage(<ConnectionsPage />)
    await testRow('ipd-service')
    expect(await within(rowOf('ipd-service')).findByRole('alert')).toHaveTextContent('No such connection')
  })

  it('defaults to the "local" environment and loads another one when selected', async () => {
    const two = [
      { id: 2, code: 'qa', name: 'QA', active: true },
      { id: 1, code: 'local', name: 'Local fixtures', active: true },
    ]
    setup(() => ({ data: {} }), two)
    renderPage(<ConnectionsPage />)
    await screen.findByText('ipd-writer-test')
    expect(screen.getByRole('combobox', { name: 'Environment' })).toHaveValue('local')
    fireEvent.change(screen.getByRole('combobox', { name: 'Environment' }), { target: { value: 'qa' } })
    await waitFor(() => expect(screen.queryByText('ipd-writer-test')).toBeNull())
    expect(await screen.findByText('ipd-service')).toBeInTheDocument()
    expect(screen.queryByText('ipd-writer-test')).toBeNull()
  })

  it('shows an empty state when the environment has no connections', async () => {
    mockApi({
      'GET /api/v1/environments': { data: environments },
      'GET /api/v1/environments/{id}/databases': { data: [] },
    })
    renderPage(<ConnectionsPage />)
    expect(await screen.findByText('No connections')).toBeInTheDocument()
  })

  it('shows the problem details when the environments cannot be loaded', async () => {
    mockApi({ 'GET /api/v1/environments': { error: { title: 'Internal Server Error', status: 500, detail: 'Unexpected server error' } } })
    renderPage(<ConnectionsPage />)
    expect(await screen.findByRole('alert')).toHaveTextContent('Unexpected server error')
  })

  it('gives each Test button a name that includes the connection, and disables it when the row has no id', async () => {
    mockApi({
      'GET /api/v1/environments': { data: environments },
      'GET /api/v1/environments/{id}/databases': { data: [databases[0], { name: 'no-id', role: 'SOURCE', type: 'POSTGRESQL', active: true }] },
    })
    renderPage(<ConnectionsPage />)
    await screen.findByText('no-id')
    expect(screen.getByRole('button', { name: 'Test ipd-service' })).toBeEnabled()
    expect(screen.getByRole('button', { name: 'Test no-id' })).toBeDisabled()
  })
})
