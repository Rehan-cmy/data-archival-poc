import { expect, test } from '@playwright/test'
import { NAV_ITEMS } from '../src/nav'

test('every nav item opens and shows its empty state', async ({ page }) => {
  await page.goto('/')
  for (const item of NAV_ITEMS) {
    await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: item.label, exact: true }).click()
    await expect(page.getByRole('heading', { name: item.label })).toBeVisible()
    await expect(page.getByText(item.emptyTitle)).toBeVisible()
  }
})
