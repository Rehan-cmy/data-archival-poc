import { expect, test } from '@playwright/test'
import { requireBackend } from './backend'

test.beforeAll(requireBackend)

// P-AC-02: sources show read-only, targets writable, and the writer-test account is flagged "can write".
// The number of connections is not hard-coded: every row is read from the page.
test('sources test as read-only and ipd-writer-test shows the can-write warning', async ({ page }) => {
  await page.goto('/connections')
  await expect(page.getByRole('combobox', { name: 'Environment' })).toHaveValue('local')
  const rows = page.getByRole('row').filter({ has: page.getByRole('button', { name: /^Test / }) })
  await expect(rows.first()).toBeVisible()
  const count = await rows.count()
  expect(count).toBeGreaterThan(0)

  const seen: { name: string; role: string }[] = []
  for (let i = 0; i < count; i++) {
    const row = rows.nth(i)
    const name = (await row.getByRole('cell').nth(0).innerText()).trim()
    const role = (await row.getByRole('cell').nth(1).innerText()).trim()
    seen.push({ name, role })
    await row.getByRole('button', { name: /^Test / }).click()
    await expect(row.getByText(/^(Reachable|Unreachable)$/)).toBeVisible()
    if (role === 'SOURCE' && name === 'ipd-writer-test') {
      await expect(row.getByText('Can write', { exact: true })).toBeVisible()
      await expect(row.getByRole('alert')).toContainText('cannot be used as a source')
    } else if (role === 'SOURCE') {
      await expect(row.getByText('Read-only', { exact: true })).toBeVisible()
      await expect(row.getByRole('alert')).toHaveCount(0)
    } else if (role === 'CORE_ORG') {
      await expect(row.getByRole('alert')).toHaveCount(0)
    } else if (role === 'RESTORE_TARGET') {
      await expect(row.getByText('Can write', { exact: true })).toBeVisible()
      await expect(row.getByRole('alert')).toHaveCount(0)
    }
  }
  expect(seen.some((s) => s.name === 'ipd-writer-test' && s.role === 'SOURCE')).toBe(true)
  expect(seen.some((s) => s.role === 'SOURCE' && s.name !== 'ipd-writer-test')).toBe(true)
})
