import { useRef } from 'react'
import { useQuery, type QueryKey } from '@tanstack/react-query'
import { pollInterval } from '@/api/polling'

/** A query that re-polls every 3 s, slowing to 15 s while the data stays the same. */
export function usePolledQuery<T>(queryKey: QueryKey, queryFn: () => Promise<T>) {
  const unchanged = useRef(0)
  const last = useRef<T | undefined>(undefined)
  return useQuery({
    queryKey,
    queryFn,
    refetchInterval: (query) => {
      const data = query.state.data
      if (data === undefined) return pollInterval(0)
      unchanged.current = data === last.current ? unchanged.current + 1 : 0
      last.current = data
      return pollInterval(unchanged.current)
    },
  })
}
