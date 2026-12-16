import { expect, test } from '@playwright/test'

test('browser reaches the database through the same-origin API', async ({ page }) => {
  await page.goto('/')
  await expect(page.getByRole('status')).toHaveText('PostgreSQL connected')
  await page.getByRole('button', { name: 'Check again' }).click()
  await expect(page.getByRole('status')).toHaveText('PostgreSQL connected')
})

test('connection loss is visible and retry recovers', async ({ page }) => {
  await page.route('**/api/v1/environment', route => route.fulfill({ status: 503 }))
  await page.goto('/')
  await expect(page.getByRole('status')).toHaveText('Connection unavailable')
  await page.unroute('**/api/v1/environment')
  await page.getByRole('button', { name: 'Check again' }).click()
  await expect(page.getByRole('status')).toHaveText('PostgreSQL connected')
})
