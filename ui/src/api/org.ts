import { api, unwrap } from './client'
import type { components } from './schema'

export type OrgTree = components['schemas']['TreeView']
export type CustomerNode = components['schemas']['CustomerNode']
export type BusinessNode = components['schemas']['BusinessNode']
export type SiteNode = components['schemas']['SiteNode']
export type SyncRun = components['schemas']['RunView']
export type EntityCounts = components['schemas']['EntityCounts']

export const orgApi = {
  tree: async (environmentId: number) =>
    unwrap(await api.GET('/api/v1/environments/{environmentId}/org-tree', { params: { path: { environmentId } } })),
  runs: async (environmentId: number, limit = 10) =>
    unwrap(await api.GET('/api/v1/environments/{environmentId}/org-sync-runs', { params: { path: { environmentId }, query: { limit } } })),
  sync: async (environmentId: number) =>
    unwrap(await api.POST('/api/v1/environments/{environmentId}/org-sync', { params: { path: { environmentId } } })),
}
