/**
 * The generated types leave SchemaView.definition and .stats untyped, so they are read here with runtime
 * checks. This is an allow-list of structure (names, types, keys, indexes): anything else the server sends
 * is dropped, and index filter expressions and literals are removed because they can contain data values.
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

/** Everything up to the opening parenthesis of the key list, as pg_get_indexdef writes it. */
const NAME = String.raw`(?:"(?:[^"]|"")*"|[^\s."]+)`
const INDEX_HEAD = new RegExp(String.raw`^CREATE (UNIQUE )?INDEX ${NAME} ON (?:ONLY )?(?:${NAME}\.)?${NAME} USING (\w+) \(`)

/** Splits the key list that starts at `from`; undefined when it cannot be read with certainty. */
function keyList(definition: string, from: number): { elements: string[]; end: number } | undefined {
  const elements: string[] = []
  let start = from
  let depth = 0
  let quote = ''
  for (let i = from; i < definition.length; i++) {
    const c = definition[i]
    if (c === '\\') return undefined // escape strings are not parsed
    if (quote) {
      if (c === quote) quote = '' // a doubled quote reopens on the next character
    } else if (c === "'" || c === '"') quote = c
    else if (c === '(') depth++
    else if (c === ')' && depth > 0) depth--
    else if (depth === 0 && (c === ',' || c === ')')) {
      elements.push(definition.slice(start, i).trim())
      if (c === ')') return { elements, end: i + 1 }
      start = i + 1
    }
  }
  return undefined
}

/** A quote, or a digit that does not belong to a name. Quoted names are skipped. */
function hasLiteral(element: string): boolean {
  const tokens: string[] = element.match(/"(?:[^"]|"")*"|[\p{L}_][\p{L}\p{M}\p{N}_$]*|'|\p{N}/gu) ?? []
  return tokens.some((t) => t === "'" || /^\p{N}/u.test(t))
}

/** A WHERE keyword after the key list, not counting one inside quotes (a storage option or a name). */
function hasPredicate(rest: string): boolean {
  return /\sWHERE\s/.test(rest.replace(/'[^']*'|"[^"]*"/g, '""'))
}

/** Only uniqueness, method, key columns and whether it is partial; predicate, INCLUDE and storage options are never shown. */
function sqlIndex(ix: Json): Index {
  const definition = text(ix.definition)
  const head = INDEX_HEAD.exec(definition)
  const keys = head ? keyList(definition, head[0].length) : undefined
  let description = 'definition not shown'
  if (head && keys) {
    const columns = keys.elements.map((e) => (hasLiteral(e) ? '(expression)' : e)).join(', ')
    const partial = hasPredicate(definition.slice(keys.end)) ? ' (partial)' : ''
    description = `${head[1] ? 'unique · ' : ''}${head[2]} (${columns})${partial}`
  }
  return { name: text(ix.name), description }
}

function mongoIndex(ix: Json): Index {
  const keys = objects(ix.key).map((k) => `${text(k.field)}: ${text(k.direction)}`)
  const flags = [ix.unique === true && 'unique', ix.sparse === true && 'sparse', ix.expireAfterSeconds && 'TTL', ix.partialFilter && 'partial']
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
