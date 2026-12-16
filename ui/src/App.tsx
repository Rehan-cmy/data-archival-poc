import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import type { ReactElement } from 'react'
import { Route, Routes } from 'react-router-dom'
import { Layout } from './Layout'
import { NAV_ITEMS } from './nav'
import { ConnectionsPage } from './pages/ConnectionsPage'
import { DataObjectsPage } from './pages/DataObjectsPage'
import { OrganisationsPage } from './pages/OrganisationsPage'
import { Page } from './pages/Page'

/** Pages that have real content; every other nav item still shows the T16 empty-state shell. */
const REAL_PAGES: Record<string, ReactElement> = {
  '/connections': <ConnectionsPage />,
  '/organisations': <OrganisationsPage />,
  '/data-objects': <DataObjectsPage />,
}

export const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: 1, refetchOnWindowFocus: false } },
})

export default function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <Routes>
        <Route element={<Layout />}>
          {NAV_ITEMS.map((item) => (
            <Route key={item.path} path={item.path} element={REAL_PAGES[item.path] ?? <Page item={item} />} />
          ))}
        </Route>
      </Routes>
    </QueryClientProvider>
  )
}
