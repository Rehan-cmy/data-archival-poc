import { render, screen } from '@testing-library/react'
import { ErrorAlert } from './ErrorAlert'

describe('ErrorAlert', () => {
  it('renders a problem-details error', () => {
    render(
      <ErrorAlert
        error={{ type: 'about:blank', title: 'Not Found', status: 404, detail: 'No such connection' }}
      />,
    )
    const alert = screen.getByRole('alert')
    expect(alert).toHaveTextContent('Not Found')
    expect(alert).toHaveTextContent('No such connection')
    expect(alert).toHaveTextContent('404')
  })
})
