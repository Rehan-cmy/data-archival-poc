import { describe, expect, it } from 'vitest'
import { readStructure } from './schemaDefinition'

function shown(index: Record<string, unknown>): string {
  const structure = readStructure({ kind: 'POSTGRESQL', indexes: [{ name: 'ix', ...index }] }, {})
  if (structure.kind !== 'table') throw new Error('not a table')
  return structure.indexes[0].description
}

describe('PostgreSQL index fields', () => {
  it('shows uniqueness, method, columns and the partial flag', () => {
    expect(shown({ unique: true, method: 'btree', columns: ['id'], partial: false })).toBe('unique · btree (id)')
    expect(shown({ unique: false, method: 'gin', columns: ['tags', '(expression)'], partial: true })).toBe('gin (tags, (expression)) (partial)')
  })

  it('shows nothing without a method and columns, and never reads index text', () => {
    expect(shown({ partial: false })).toBe('definition not shown')
    expect(shown({ definition: 'CREATE INDEX ix ON public.t USING btree (SECRET)', partial: false })).toBe('definition not shown')
  })
})

describe('MongoDB index flags', () => {
  const shownMongo = (partial: boolean) => {
    const index = { name: 'patient_1', key: [{ field: 'patientId', direction: '1' }], unique: false, sparse: false, partial }
    const structure = readStructure({ kind: 'MONGODB', indexes: [index] }, {})
    if (structure.kind !== 'collection') throw new Error('not a collection')
    return structure.indexes[0].description
  }

  it('marks an index as partial when the server says so', () => {
    expect(shownMongo(true)).toBe('patientId: 1 · partial')
    expect(shownMongo(false)).toBe('patientId: 1')
  })
})
