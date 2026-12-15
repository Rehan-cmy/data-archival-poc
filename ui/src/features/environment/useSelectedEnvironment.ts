import { useQuery } from '@tanstack/react-query'
import { useSearchParams } from 'react-router-dom'
import { registryApi, type EnvironmentView } from '@/api/registry'

export const DEFAULT_ENVIRONMENT_CODE = 'local'

/**
 * The environments list plus the selected one. The selection lives in the "env" URL parameter
 * (an environment code) and defaults to "local", then to the first environment.
 */
export function useSelectedEnvironment() {
  const [params, setParams] = useSearchParams()
  const query = useQuery({ queryKey: ['environments'], queryFn: registryApi.environments })
  const environments: readonly EnvironmentView[] = query.data ?? []
  const wanted = params.get('env') ?? DEFAULT_ENVIRONMENT_CODE
  const selected = environments.find((e) => e.code === wanted) ?? environments.find((e) => e.code === DEFAULT_ENVIRONMENT_CODE) ?? environments[0]
  const select = (code: string) =>
    setParams((prev) => {
      const next = new URLSearchParams(prev)
      next.set('env', code)
      return next
    })
  return { environments, selected, select, isLoading: query.isLoading, error: query.error }
}
