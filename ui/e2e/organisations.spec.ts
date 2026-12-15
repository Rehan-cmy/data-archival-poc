import { expect, test } from '@playwright/test'
import { requireBackend } from './backend'

test.beforeAll(requireBackend)

// P-AC-03 through the UI. It does not matter whether a sync already ran: the first sync here may insert
// or change nothing; the second one always has to report "No changes".
test('sync shows the 4 sites with their tags, and a repeat sync reports no changes', async ({ page }) => {
  await page.goto('/organisations')
  await expect(page.getByRole('combobox', { name: 'Environment' })).toHaveValue('local')

  await page.getByRole('button', { name: 'Sync', exact: true }).click()
  await expect(page.getByLabel('Last sync result')).toBeVisible()
  await expect(page.getByLabel('Last sync result').getByText('SUCCEEDED')).toBeVisible()

  const tree = page.getByRole('list', { name: 'Organisation tree' })
  for (const site of ['Synthetic Site 111', 'Synthetic Site 112', 'Synthetic Site 113', 'Synthetic Site 211']) {
    await expect(tree.getByText(site, { exact: true })).toBeVisible()
  }
  // P-AC-03 counts: 2 customers, 2 businesses, 4 sites
  await expect(tree.locator(':scope > li')).toHaveCount(2)
  await expect(tree.getByText(/^Synthetic Business \d+$/)).toHaveCount(2)
  const siteItem = (name: string) => tree.getByRole('listitem').filter({ hasText: name }).last()
  await expect(siteItem('Synthetic Site 112').getByText('no region', { exact: true })).toBeVisible()
  await expect(siteItem('Synthetic Site 113').getByText('no time zone', { exact: true })).toBeVisible()
  await expect(siteItem('Synthetic Site 111').getByText(/^no (region|time zone)$/)).toHaveCount(0)
  await expect(siteItem('Synthetic Site 211').getByText(/^no (region|time zone)$/)).toHaveCount(0)
  await expect(tree.getByText('no region', { exact: true })).toHaveCount(1)
  await expect(tree.getByText('no time zone', { exact: true })).toHaveCount(1)

  // second sync: nothing changed in the source, so the result must say so. The run id proves it is a NEW run,
  // not the first result (which may itself say "No changes" when a sync had already run before this test).
  const firstRun = await page.getByLabel('Last sync result').getByText(/^Run \d+$/).innerText()
  await page.getByRole('button', { name: 'Sync', exact: true }).click()
  const result = page.getByLabel('Last sync result')
  const runLabel = result.getByText(/^Run \d+$/)
  // the old result disappears while the new one runs; poll until a DIFFERENT run id is shown
  await expect.poll(() => runLabel.textContent({ timeout: 200 }).catch(() => firstRun)).not.toBe(firstRun)
  await expect(result.getByText('No changes')).toBeVisible()
})
