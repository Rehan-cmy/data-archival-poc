import { expect, test } from '@playwright/test'
import { NAV_ITEMS, REAL_PAGE_PATHS } from '../src/nav'

test('every nav item opens; the ones without a real page yet show their empty state', async ({ page }) => {
  await page.goto('/')
  for (const item of NAV_ITEMS) {
    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: item.label, exact: true }).click()
    await expect(page.getByRole('heading', { name: item.label })).toBeVisible()
    if (!REAL_PAGE_PATHS.includes(item.path)) await expect(page.getByText(item.emptyTitle)).toBeVisible()
  }
})
