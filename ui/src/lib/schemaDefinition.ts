/**
 * The generated types leave SchemaView.definition and .stats untyped, so they are read here with runtime
 * checks. This is an allow-list of structure (names, types, keys, indexes): anything else the server sends
 * is dropped. The server does the same and never sends defaults, filters or index text.
 */
export interface Column {
  name: string
  type: string
  nullable: boolean | undefined
}
export interface ForeignKey {
  name: string
  columns: string[]
  refTable: string
  refColumns: string[]
}
export interface Index {
  name: string
  description: string
}
export interface DocumentPath {
  path: string
  types: string[]
  presencePercent: number | undefined
}
export type Structure =
  | { kind: 'table'; columns: Column[]; primaryKey: string[]; foreignKeys: ForeignKey[]; indexes: Index[]; rowEstimate: number | undefined }
  | { kind: 'collection'; paths: DocumentPath[]; indexes: Index[]; sampledDocuments: number | undefined; sampleLimit: number | undefined }
  | { kind: 'unknown' }

type Json = Record<string, unknown>

const object = (v: unknown): Json => (typeof v === 'object' && v !== null && !Array.isArray(v) ? (v as Json) : {})
const objects = (v: unknown): Json[] => (Array.isArray(v) ? v.map(object) : [])
const text = (v: unknown): string => (typeof v === 'string' ? v : '')
const texts = (v: unknown): string[] => (Array.isArray(v) ? v.filter((x): x is string => typeof x === 'string') : [])
const number = (v: unknown): number | undefined => (typeof v === 'number' ? v : undefined)

/** Only what the server read from the index: uniqueness, method, key columns and the partial flag. */
function sqlIndex(ix: Json): Index {
  const method = text(ix.method)
  const columns = texts(ix.columns)
  let description = 'definition not shown'
  if (method && columns.length > 0) {
    const partial = ix.partial === true ? ' (partial)' : ''
    description = `${ix.unique === true ? 'unique · ' : ''}${method} (${columns.join(', ')})${partial}`
  }
  return { name: text(ix.name), description }
}

function mongoIndex(ix: Json): Index {
  const keys = objects(ix.key).map((k) => `${text(k.field)}: ${text(k.direction)}`)
  const flags = [ix.unique === true && 'unique', ix.sparse === true && 'sparse', ix.expireAfterSeconds && 'TTL', ix.partial === true && 'partial']
  return { name: text(ix.name), description: [keys.join(', '), ...flags.filter(Boolean)].join(' · ') }
}

export function readStructure(definition: unknown, stats: unknown): Structure {
  const d = object(definition)
  const s = object(stats)
  if (d.kind === 'POSTGRESQL') {
    return {
      kind: 'table',
      columns: objects(d.columns).map((c) => ({ name: text(c.name), type: text(c.type), nullable: typeof c.nullable === 'boolean' ? c.nullable : undefined })),
      primaryKey: texts(d.primaryKey),
      foreignKeys: objects(d.foreignKeys).map((f) => ({ name: text(f.name), columns: texts(f.columns), refTable: text(f.refTable), refColumns: texts(f.refColumns) })),
      indexes: objects(d.indexes).map(sqlIndex),
      rowEstimate: number(s.rowEstimate),
    }
  }
  if (d.kind === 'MONGODB') {
    const presence = object(s.presencePercent)
    return {
      kind: 'collection',
      paths: objects(d.paths).map((p) => ({ path: text(p.path), types: texts(p.types), presencePercent: number(presence[text(p.path)]) })),
      indexes: objects(d.indexes).map(mongoIndex),
      sampledDocuments: number(s.sampledDocuments),
      sampleLimit: number(s.sampleLimit),
    }
  }
  return { kind: 'unknown' }
}
