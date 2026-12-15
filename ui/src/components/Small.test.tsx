import { fireEvent, render, screen } from '@testing-library/react'
import { ConfirmDialog } from './ConfirmDialog'
import { StageTimeline } from './StageTimeline'
import { StatusChip, toneFor } from './StatusChip'

describe('StatusChip', () => {
  it('maps server statuses to tones', () => {
    expect(toneFor('ARCHIVED_VERIFIED')).toBe('success')
    expect(toneFor('VERIFICATION_FAILED')).toBe('danger')
    expect(toneFor('SOMETHING_NEW')).toBe('neutral')
  })
  it('shows the status text', () => {
    render(<StatusChip status="RUNNING" />)
    expect(screen.getByText('RUNNING')).toBeInTheDocument()
  })
})

describe('StageTimeline', () => {
  it('lists stages with their state', () => {
    render(<StageTimeline stages={[{ name: 'extract', state: 'done' }, { name: 'verify', state: 'current' }]} />)
    expect(screen.getAllByRole('listitem').map((li) => li.getAttribute('data-state'))).toEqual(['done', 'current'])
  })
})

describe('ConfirmDialog', () => {
  it('renders nothing when closed', () => {
    render(<ConfirmDialog open={false} title="Cancel run" onConfirm={() => {}} onCancel={() => {}} />)
    expect(screen.queryByRole('dialog')).toBeNull()
  })
  it('calls confirm and cancel', () => {
    const onConfirm = vi.fn()
    const onCancel = vi.fn()
    render(<ConfirmDialog open title="Cancel run" confirmLabel="Yes" onConfirm={onConfirm} onCancel={onCancel} />)
    fireEvent.click(screen.getByRole('button', { name: 'Yes' }))
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(onConfirm).toHaveBeenCalledOnce()
    expect(onCancel).toHaveBeenCalledOnce()
  })
})
