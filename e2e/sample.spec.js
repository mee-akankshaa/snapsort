const { test, expect } = require('@playwright/test');

// The sample demo: photos are copied into the private file system (snapsort-demo/) and sorted there.
// `api` records what the app sent to the (mocked) server.
let api;

async function mockApi(page, { classifyStatus = 200, limit = 300 } = {}) {
  api = { classify: [], group: [], other: 0 };
  await page.route('**/api/limits', (r) => { api.other++; r.fulfill({ json: { remainingToday: limit } }); });
  await page.route('**/api/classify', (r) => {
    const body = r.request().postDataJSON();
    api.classify.push(body);
    if (classifyStatus !== 200) {
      return r.fulfill({
        status: classifyStatus, headers: { 'Retry-After': '3600' },
        json: { title: 'Too Many Requests', status: classifyStatus, kind: 'GLOBAL_DAILY', detail: 'quota' },
      });
    }
    r.fulfill({
      json: {
        items: body.images.map((im, n) => ({ id: im.id, value: body.categories[n % body.categories.length], confidence: 0.9 })),
        remainingToday: limit,
      },
    });
  });
  await page.route('**/api/group', (r) => { api.group.push(1); r.fulfill({ status: 500, json: {} }); });
}

async function openSamples(page) {
  await page.goto('/');
  await page.getByRole('button', { name: 'Try sample photos' }).click();
  await expect(page.getByLabel('Your categories (optional)')).toBeVisible();
}

const stored = (page) => page.getByRole('button', { name: 'Show the stored example' });
const demoTree = (page) => page.evaluate(async () => {
  const root = await navigator.storage.getDirectory();
  const dir = await root.getDirectoryHandle('snapsort-demo');
  const out = {};
  let files = 0;
  for await (const [n, h] of dir.entries()) {
    if (h.kind === 'directory') { out[n] = 0; for await (const _ of h.values()) out[n]++; } else files++;
  }
  return { folders: out, files };
});

test('sampleAutoModeMakesNoAiCalls', async ({ page }) => {
  await mockApi(page);
  await page.route('**/api/**', (r) => r.abort()); // anything under /api that is not mocked first must not be needed
  const calls = [];
  page.on('request', (r) => { if (new URL(r.url()).pathname.startsWith('/api/')) calls.push(r.url()); });
  await openSamples(page);
  await stored(page).click();
  await expect(page.locator('#step-plan')).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Your sorting plan' })).toBeVisible();
  const manifest = await (await page.request.get('/samples/manifest.json')).json();
  expect(manifest.length).toBeGreaterThanOrEqual(30);
  expect(manifest.length).toBeLessThanOrEqual(40);
  await expect(page.locator('#plan .thumb')).toHaveCount(manifest.length);
  const cols = await page.locator('#plan .col').count();
  expect(cols).toBeGreaterThanOrEqual(3);
  expect(cols).toBeLessThanOrEqual(9);
  expect(calls).toEqual([]);
  expect((await demoTree(page)).files).toBe(manifest.length);
});

test('sampleCustomCategoriesCallsClassify', async ({ page }) => {
  await mockApi(page);
  await openSamples(page);
  await expect(page.locator('#step-categories')).toContainText('not the originals');
  await expect(page.locator('#step-categories')).toContainText('Google Gemini');
  expect(api.classify.length).toBe(0);
  await page.getByLabel('Your categories (optional)').fill('Food, Pets');
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#plan .col')).toHaveCount(2);
  expect(api.classify.length).toBeGreaterThanOrEqual(3);
  for (const b of api.classify) {
    expect(b.mode).toBe('CATEGORIES');
    expect(b.categories).toEqual(['Food', 'Pets']);
    expect(b.images.length).toBeLessThanOrEqual(12);
  }
  expect(api.group.length).toBe(0);
});

for (const status of [429, 503]) {
  test(`sampleCustomCategoriesFallsBackToStoredRunWhenQuotaIsOut (${status})`, async ({ page }) => {
    await mockApi(page, { classifyStatus: status });
    await openSamples(page);
    await page.getByLabel('Your categories (optional)').fill('Food, Pets');
    await page.getByRole('button', { name: 'Sort my images' }).click();
    const err = page.locator('#sort-error');
    await expect(err).toBeVisible();
    await expect(err).toContainText('daily limit');
    await expect(err).toContainText('stored example');
    await expect(page.locator('#step-plan')).toBeHidden();
    await stored(page).click();
    await expect(page.locator('#step-plan')).toBeVisible();
    await expect(page.locator('#plan .thumb').first()).toBeVisible();
    expect(api.group.length).toBe(0);
  });
}

test('sampleApplyBuildsTreeInPrivateStorageAndShowsIt', async ({ page }) => {
  await mockApi(page);
  await openSamples(page);
  await stored(page).click();
  await expect(page.locator('#plan .col').first()).toBeVisible();
  const heads = await page.locator('#plan h3').allTextContents();
  await page.getByRole('button', { name: /^Apply/ }).click();
  await expect(page.locator('#plan .big')).toContainText('sorted into');
  const tree = page.locator('#tree');
  await expect(tree).toBeVisible();
  const shown = await tree.locator('li').allTextContents();
  expect(shown.map((s) => s.replace(/\s+/g, ' ').trim()).sort()).toEqual(heads.map((h) => h.replace(/\s+/g, ' ').trim()).sort());
  const real = await demoTree(page);
  expect(real.files).toBe(0);
  expect(Object.keys(real.folders).length).toBe(heads.length);
  expect(Object.values(real.folders).reduce((a, b) => a + b, 0)).toBe(heads.reduce((s, h) => s + Number(/\((\d+)\)/.exec(h)[1]), 0));

  await page.getByRole('button', { name: 'Undo', exact: true }).click();
  await expect(page.locator('#plan')).toContainText('back where they were');
  const after = await demoTree(page);
  expect(Object.keys(after.folders).length).toBe(0);
  expect(after.files).toBeGreaterThanOrEqual(30);

  // Starting the sample again resets the private folder.
  await page.getByRole('button', { name: 'Start over' }).click();
  await page.getByRole('button', { name: 'Try sample photos' }).click();
  await stored(page).click();
  await page.getByRole('button', { name: /^Apply/ }).click();
  await expect(tree).toBeVisible();
  await page.getByRole('button', { name: 'Start over (ends Undo)' }).click();
  await page.getByRole('button', { name: 'Try sample photos' }).click();
  await expect(stored(page)).toBeVisible();
  expect(await demoTree(page)).toEqual({ folders: {}, files: after.files });
});

test('sampleWorksAt390px', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await mockApi(page);
  const noHScroll = async () => expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  await page.addInitScript(() => { delete window.showDirectoryPicker; });
  await page.goto('/');
  await expect(page.getByRole('button', { name: 'Choose folder' })).toBeHidden();
  await noHScroll();
  await page.getByRole('button', { name: 'Try sample photos' }).click();
  await expect(stored(page)).toBeVisible();
  await noHScroll();
  await stored(page).click();
  await expect(page.locator('#plan .col').first()).toBeVisible();
  await noHScroll();
  const apply = page.getByRole('button', { name: /^Apply/ });
  await apply.scrollIntoViewIfNeeded();
  await apply.click();
  await expect(page.locator('#tree')).toBeVisible();
  await noHScroll();
  const undo = page.getByRole('button', { name: 'Undo', exact: true });
  await undo.scrollIntoViewIfNeeded();
  await expect(undo).toBeInViewport();
  await undo.click();
  await expect(page.locator('#plan')).toContainText('back where they were');
  await noHScroll();
});
