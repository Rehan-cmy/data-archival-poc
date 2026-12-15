import { render, screen, waitFor, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import App from './App'
import { NAV_ITEMS, REAL_PAGE_PATHS } from './nav'
import { mockApi } from './test/mockApi'

describe('App shell', () => {
  it('lists all eight navigation items', () => {
    render(
      <MemoryRouter>
        <App />
      </MemoryRouter>,
    )
    const nav = screen.getByRole('navigation', { name: 'Main' })
    expect(within(nav).getAllByRole('link')).toHaveLength(NAV_ITEMS.length)
    expect(NAV_ITEMS.map((i) => i.label)).toEqual(['Dashboard', 'Connections', 'Organisations', 'Data objects', 'Configurations', 'Executions', 'Archives', 'Restores'])
  })

  it.each(NAV_ITEMS.filter((i) => !REAL_PAGE_PATHS.includes(i.path)).map((i) => [i.label, i.path, i.emptyTitle]))('%s shows its empty state', (label, path, empty) => {
    render(
      <MemoryRouter initialEntries={[path]}>
        <App />
      </MemoryRouter>,
    )
    expect(screen.getByRole('heading', { name: label })).toBeInTheDocument()
    expect(screen.getByText(empty)).toBeInTheDocument()
  })

  it.each(NAV_ITEMS.filter((i) => REAL_PAGE_PATHS.includes(i.path)).map((i) => [i.label, i.path]))('%s opens its real page', async (label, path) => {
    mockApi({ 'GET /api/v1/environments': { data: [] } })
    render(
      <MemoryRouter initialEntries={[path]}>
        <App />
      </MemoryRouter>,
    )
    expect(screen.getByRole('heading', { name: label })).toBeInTheDocument()
    await waitFor(() => expect(screen.queryByText('Loading...')).toBeNull())
  })
})
