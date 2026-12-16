export interface NavItem {
  path: string
  label: string
  emptyTitle: string
  emptyHint: string
}

/** Paths whose page has real content (T17+), so the shell empty state is not expected there. */
export const REAL_PAGE_PATHS: readonly string[] = ['/connections', '/organisations', '/data-objects']

export const NAV_ITEMS: readonly NavItem[] = [
  { path: '/', label: 'Dashboard', emptyTitle: 'No activity yet', emptyHint: 'Run an archive to see a summary here.' },
  { path: '/connections', label: 'Connections', emptyTitle: 'No connections', emptyHint: 'Connections are loaded from config/connections.yml.' },
  { path: '/organisations', label: 'Organisations', emptyTitle: 'No organisations synced', emptyHint: 'Run an organisation sync for an environment.' },
  { path: '/data-objects', label: 'Data objects', emptyTitle: 'No data objects registered', emptyHint: 'Register a table or collection from a source connection.' },
  { path: '/configurations', label: 'Configurations', emptyTitle: 'No archive configurations', emptyHint: 'Create a configuration to start archiving.' },
  { path: '/executions', label: 'Executions', emptyTitle: 'No executions', emptyHint: 'Executions appear after a configuration runs.' },
  { path: '/archives', label: 'Archives', emptyTitle: 'No archives', emptyHint: 'Verified archives appear here.' },
  { path: '/restores', label: 'Restores', emptyTitle: 'No restores', emptyHint: 'Start a restore from an archive.' },
]
