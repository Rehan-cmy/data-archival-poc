import { describe, expect, it } from 'vitest'
import { readStructure } from './schemaDefinition'

function shown(definition: string): string {
  const structure = readStructure({ kind: 'POSTGRESQL', indexes: [{ name: 'ix', definition }] }, {})
  if (structure.kind !== 'table') throw new Error('not a table')
  return structure.indexes[0].description
}

const on = 'CREATE INDEX ix ON public.t USING btree'

describe('PostgreSQL index text', () => {
  it('shows uniqueness, method and columns', () => {
    expect(shown('CREATE UNIQUE INDEX t_pkey ON public.t USING btree (id)')).toBe('unique · btree (id)')
    expect(shown('CREATE INDEX "odd USING (x)" ON ONLY public."My Table" USING gin (tags)')).toBe('gin (tags)')
  })

  it('leaves out the WHERE clause, INCLUDE and storage options', () => {
    expect(shown(`${on} (business_id, created_at DESC) WHERE ((name)::text = 'SECRET'::text)`)).toBe('btree (business_id, created_at DESC) (partial)')
    expect(shown(`${on} (id) INCLUDE (name) WITH (fillfactor='70') WHERE (id > 4111)`)).toBe('btree (id) (partial)')
  })

  it('marks an index as partial only when it has a WHERE clause', () => {
    expect(shown(`CREATE UNIQUE INDEX ix ON public.t USING btree (id) WHERE (name = 'SECRET'::text)`)).toBe('unique · btree (id) (partial)')
    expect(shown(`${on} ("a WHERE b") WITH (note=' WHERE ')`)).toBe('btree ("a WHERE b")')
  })

  it('replaces an expression that holds a quoted literal', () => {
    expect(shown(`${on} (id, ((payload ->> 'SECRET'::text)))`)).toBe('btree (id, (expression))')
    expect(shown(`${on} (COALESCE(note, 'a), SECRET''s'::text), id)`)).toBe('btree ((expression), id)')
  })

  it('replaces an expression that holds a numeric literal', () => {
    expect(shown(`${on} (((amount * 4111)), id)`)).toBe('btree ((expression), id)')
  })

  it('keeps expressions and names that hold no literal', () => {
    expect(shown(`${on} (lower((name)::text), address_2, "Col 9's")`)).toBe(`btree (lower((name)::text), address_2, "Col 9's")`)
  })

  it('shows nothing from a definition it cannot read', () => {
    expect(shown(`${on} (lower('SECRET`)).toBe('definition not shown')
    expect(shown(`${on} (replace(name, E'\\', SECRET, '::text, ''))`)).toBe('definition not shown')
    expect(shown('SECRET')).toBe('definition not shown')
  })
})
