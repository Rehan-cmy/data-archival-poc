import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { Route, Routes } from 'react-router-dom'
import { Layout } from './Layout'
import { NAV_ITEMS } from './nav'
import { Page } from './pages/Page'

export const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: 1, refetchOnWindowFocus: false } },
})

export default function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <Routes>
        <Route element={<Layout />}>
          {NAV_ITEMS.map((item) => (
            <Route key={item.path} path={item.path} element={<Page item={item} />} />
          ))}
        </Route>
      </Routes>
    </QueryClientProvider>
  )
}
