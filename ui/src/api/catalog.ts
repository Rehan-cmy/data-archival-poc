import { api, unwrap } from './client'
import type { components } from './schema'

export type AvailableObject = components['schemas']['AvailableView']
export type DataObject = components['schemas']['ObjectView']
export type ObjectRelation = components['schemas']['RelationView']

export const catalogApi = {
  available: async (environmentId: number, databaseId: number) =>
    unwrap(await api.GET('/api/v1/environments/{environmentId}/available-objects', { params: { path: { environmentId }, query: { databaseId } } })),
  registered: async (environmentId: number, databaseId: number) =>
    unwrap(await api.GET('/api/v1/environments/{environmentId}/data-objects', { params: { path: { environmentId }, query: { databaseId } } })),
  register: async (environmentId: number, databaseId: number, objectName: string) =>
    unwrap(await api.POST('/api/v1/environments/{environmentId}/data-objects', { params: { path: { environmentId } }, body: { databaseId, objectName } })),
  detail: async (objectId: number) =>
    unwrap(await api.GET('/api/v1/data-objects/{objectId}', { params: { path: { objectId } } })),
  schema: async (objectId: number) =>
    unwrap(await api.GET('/api/v1/data-objects/{objectId}/schema', { params: { path: { objectId } } })),
  refresh: async (objectId: number) =>
    unwrap(await api.POST('/api/v1/data-objects/{objectId}/schema-refresh', { params: { path: { objectId } } })),
}
