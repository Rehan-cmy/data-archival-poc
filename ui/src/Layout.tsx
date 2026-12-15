import { NavLink, Outlet } from 'react-router-dom'
import { NAV_ITEMS } from '@/nav'
import { cn } from '@/lib/utils'

export function Layout() {
  return (
    <div className="flex min-h-screen">
      <nav aria-label="Main" className="w-56 shrink-0 border-r bg-slate-50 p-4">
        <p className="mb-4 font-semibold">Data Archival POC</p>
        <ul className="space-y-1">
          {NAV_ITEMS.map((item) => (
            <li key={item.path}>
              <NavLink
                to={item.path}
                end={item.path === '/'}
                className={({ isActive }) =>
                  cn('block rounded px-2 py-1 text-sm', isActive ? 'bg-slate-900 text-white' : 'hover:bg-slate-200')
                }
              >
                {item.label}
              </NavLink>
            </li>
          ))}
        </ul>
      </nav>
      <main className="flex-1 p-6">
        <Outlet />
      </main>
    </div>
  )
}
