import { useQuery } from '@tanstack/react-query'
import { catalogApi, type DataObject, type ObjectRelation } from '@/api/catalog'
import { DataTable } from '@/components/DataTable'
import { ErrorAlert } from '@/components/ErrorAlert'
import { readStructure, type Index, type Structure } from '@/lib/schemaDefinition'

function Indexes({ indexes }: { indexes: Index[] }) {
  return (
    <div>
      <h3 className="font-medium">Indexes</h3>
      <DataTable
        columns={[
          { header: 'Index', cell: (i) => i.name },
          { header: 'Definition', cell: (i) => <span className="break-all">{i.description}</span> },
        ]}
        rows={indexes}
        rowKey={(i) => i.name}
        emptyTitle="No indexes"
      />
    </div>
  )
}

function Schema({ structure }: { structure: Structure }) {
  if (structure.kind === 'unknown') return <p className="text-sm text-slate-600">This schema has a format the page does not know.</p>
  if (structure.kind === 'table') {
    return (
      <div className="space-y-3">
        <p className="text-sm text-slate-600">
          Primary key: {structure.primaryKey.join(', ') || 'none'} · Row estimate: {structure.rowEstimate?.toLocaleString('en-US') ?? 'unknown'}
        </p>
        <DataTable
          columns={[
            { header: 'Column', cell: (c) => c.name },
            { header: 'Type', cell: (c) => c.type },
            { header: 'Nullable', cell: (c) => (c.nullable === undefined ? '-' : c.nullable ? 'yes' : 'no') },
          ]}
          rows={structure.columns}
          rowKey={(c) => c.name}
          emptyTitle="No columns"
        />
        <div>
          <h3 className="font-medium">Foreign keys</h3>
          <DataTable
            columns={[
              { header: 'Constraint', cell: (f) => f.name },
              { header: 'Columns', cell: (f) => f.columns.join(', ') },
              { header: 'References', cell: (f) => `${f.refTable} (${f.refColumns.join(', ')})` },
            ]}
            rows={structure.foreignKeys}
            rowKey={(f) => f.name}
            emptyTitle="No foreign keys"
          />
        </div>
        <Indexes indexes={structure.indexes} />
      </div>
    )
  }
  return (
    <div className="space-y-3">
      <p className="text-sm text-slate-600">
        Read from the first {structure.sampleLimit ?? 500} documents by _id ({structure.sampledDocuments ?? 'unknown'} sampled). A field that only appears later is not listed.
      </p>
      <DataTable
        columns={[
          { header: 'Path', cell: (p) => p.path },
          { header: 'Types', cell: (p) => p.types.join(', ') },
          { header: 'Presence', cell: (p) => (p.presencePercent === undefined ? '-' : `${p.presencePercent}%`) },
        ]}
        rows={structure.paths}
        rowKey={(p) => p.path}
        emptyTitle="No fields"
      />
      <Indexes indexes={structure.indexes} />
    </div>
  )
}

function RelationList({ title, relations, other }: { title: string; relations: ObjectRelation[]; other: (r: ObjectRelation) => string | undefined }) {
  return (
    <div>
      <h3 className="font-medium">{title}</h3>
      {relations.length === 0 ? (
        <p className="text-sm text-slate-600">None</p>
      ) : (
        <ul aria-label={title} className="text-sm">
          {relations.map((r) => (
            <li key={r.id}>
              <span className="font-medium">{other(r)}</span> — {r.childName} ({r.childColumns?.join(', ')}) → {r.parentName} ({r.parentColumns?.join(', ')})
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}

export function ObjectDetail({ object }: { object: DataObject }) {
  const objectId = object.id as number
  const detail = useQuery({ queryKey: ['object-detail', objectId], queryFn: () => catalogApi.detail(objectId) })
  // Reduced to structure before it is cached, so nothing else the server sends is kept by the page.
  const schema = useQuery({
    queryKey: ['object-schema', objectId],
    queryFn: async () => {
      const { version, definition, stats } = await catalogApi.schema(objectId)
      return { version, structure: readStructure(definition, stats) }
    },
  })
  const relations = detail.data?.relations ?? []

  return (
    <section aria-label="Object details" className="space-y-3 rounded border p-3">
      <h2 className="text-lg font-medium">{object.objectName}</h2>
      {(detail.isLoading || schema.isLoading) && <p className="text-sm text-slate-500">Loading...</p>}
      {detail.error && <ErrorAlert error={detail.error} />}
      {schema.error && <ErrorAlert error={schema.error} />}
      {detail.data && (
        <div className="space-y-2">
          <RelationList title="Parents" relations={relations.filter((r) => r.childObjectId === objectId)} other={(r) => r.parentName} />
          <RelationList title="Children" relations={relations.filter((r) => r.parentObjectId === objectId)} other={(r) => r.childName} />
          <p className="text-xs text-slate-500">A relation appears only when both ends are registered.</p>
        </div>
      )}
      {schema.data && (
        <>
          <p className="text-sm text-slate-600">Schema version {schema.data.version}</p>
          <Schema structure={schema.data.structure} />
        </>
      )}
    </section>
  )
}
