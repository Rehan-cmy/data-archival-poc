import { api, unwrap } from './client'
import type { components } from './schema'

export type EnvironmentView = components['schemas']['EnvironmentView']
export type DatabaseView = components['schemas']['DatabaseView']
export type ConnectionTestResult = components['schemas']['ConnectionTestResult']

export const registryApi = {
  environments: async () => unwrap(await api.GET('/api/v1/environments')),
  databases: async (environmentId: number) =>
    unwrap(await api.GET('/api/v1/environments/{id}/databases', { params: { path: { id: environmentId } } })),
  testConnection: async (databaseId: number) =>
    unwrap(await api.POST('/api/v1/databases/{id}/test', { params: { path: { id: databaseId } } })),
}
