import { render, screen } from '@testing-library/react'
import { DataTable } from './DataTable'

const columns = [{ header: 'Name', cell: (r: { n: string }) => r.n }]

describe('DataTable', () => {
  it('shows the empty state when there are no rows', () => {
    render(<DataTable columns={columns} rows={[]} rowKey={(r) => r.n} emptyTitle="Nothing yet" />)
    expect(screen.getByText('Nothing yet')).toBeInTheDocument()
  })
  it('renders rows', () => {
    render(<DataTable columns={columns} rows={[{ n: 'alpha' }]} rowKey={(r) => r.n} emptyTitle="x" />)
    expect(screen.getByRole('cell', { name: 'alpha' })).toBeInTheDocument()
  })
})
