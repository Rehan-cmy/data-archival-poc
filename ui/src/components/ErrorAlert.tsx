import { toProblem } from '@/api/problem'

export function ErrorAlert({ error }: { error: unknown }) {
  const problem = toProblem(error)
  return (
    <div role="alert" className="rounded border border-red-300 bg-red-50 p-3 text-sm text-red-900">
      <p className="font-semibold">
        {problem.title ?? 'Error'}
        {problem.status !== undefined && <span className="ml-2 font-normal">({problem.status})</span>}
      </p>
      {problem.detail && <p className="mt-1">{problem.detail}</p>}
    </div>
  )
}
