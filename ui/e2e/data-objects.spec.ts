import { expect, test, type Page } from '@playwright/test'
import { requireBackend } from './backend'

test.beforeAll(requireBackend)

const OBJECTS = {
  'ipd-service': ['activity_audit', 'activity_audit_change', 'discount_item_transaction'],
  'ipd-clinical': ['api_audit_log'],
}

// The Available table sits under its own region; a row is identified by its exact name cell.
const availableRow = (page: Page, name: string) =>
  page.getByRole('region', { name: 'Available objects' }).getByRole('row').filter({ has: page.getByRole('cell', { name, exact: true }) })

async function openSource(page: Page, source: string) {
  await page.getByRole('combobox', { name: 'Source' }).selectOption(source)
  await expect(page.getByRole('region', { name: 'Available objects' }).getByRole('table')).toBeVisible()
}

/** How many of the four are not registered yet, asked of the API rather than of the page under test. */
async function countMissing(page: Page): Promise<number> {
  const get = async <T>(url: string): Promise<T> => {
    const response = await page.request.get(url)
    expect(response.ok(), `GET ${url}`).toBe(true)
    return (await response.json()) as T
  }
  const environments = await get<{ id: number; code: string }[]>('/api/v1/environments')
  const local = environments.find((e) => e.code === 'local')
  expect(local, 'environment "local"').toBeDefined()
  const registered = await get<{ databaseName: string; objectName: string }[]>(`/api/v1/environments/${local?.id}/data-objects`)
  return Object.entries(OBJECTS)
    .flatMap(([source, names]) => names.map((name) => ({ source, name })))
    .filter((o) => !registered.some((r) => r.databaseName === o.source && r.objectName === o.name)).length
}

// Registers whichever of the four are missing, so reruns pass. The number of clicks must equal the number
// missing at the start, so zero registrations passes only when all four were already registered.
// EXPECT_REGISTRATIONS=4 also makes a run fail unless the database started empty.
test('the 4 objects can be registered and are all registered', async ({ page }) => {
  const missing = await countMissing(page)
  const startedWith =
    missing === 0 ? 'all 4 already registered at the start, so the Register button was NOT exercised' : `${missing} of 4 missing at the start`
  await page.goto('/data-objects')
  await expect(page.getByRole('combobox', { name: 'Environment' })).toHaveValue('local')

  let registrations = 0
  for (const [source, names] of Object.entries(OBJECTS)) {
    await openSource(page, source)
    for (const name of names) {
      const row = availableRow(page, name)
      await expect(row).toHaveCount(1)
      const register = row.getByRole('button', { name: `Register ${name}`, exact: true })
      if ((await register.count()) > 0) {
        const posted = page.waitForResponse((r) => r.request().method() === 'POST' && r.url().endsWith('/data-objects'))
        await register.click()
        expect((await posted).status()).toBe(201)
        registrations++
      }
      await expect(row.getByText('Registered', { exact: true })).toBeVisible()
      await expect(row.getByRole('button', { name: `Register ${name}`, exact: true })).toHaveCount(0)
    }
  }
  process.stdout.write(`${startedWith}; registrations through the Register button: ${registrations}\n`)
  expect(registrations, startedWith).toBe(missing)
  if (process.env.EXPECT_REGISTRATIONS) expect(registrations).toBe(Number(process.env.EXPECT_REGISTRATIONS))

  const registered = page.getByRole('region', { name: 'Registered objects' })
  for (const [source, names] of Object.entries(OBJECTS)) {
    await openSource(page, source)
    for (const name of names) await expect(registered.getByRole('cell', { name, exact: true })).toBeVisible()
  }

  // schema viewer, relation and an unchanged refresh
  await openSource(page, 'ipd-service')
  await registered.getByRole('button', { name: 'View activity_audit_change', exact: true }).click()
  const details = page.getByRole('region', { name: 'Object details' })
  await expect(details.getByRole('cell', { name: 'audit_id', exact: true }).first()).toBeVisible()
  await expect(details.getByRole('list', { name: 'Parents' })).toContainText('activity_audit (id)')
  await registered.getByRole('button', { name: 'Refresh activity_audit_change', exact: true }).click()
  await expect(registered.getByRole('status')).toHaveText(/^No change, version \d+$/)
})
