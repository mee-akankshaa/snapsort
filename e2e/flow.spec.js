const { test, expect } = require('@playwright/test');

// The "folder" is an OPFS subdirectory handed to the app through window.__pickFolder.
// The API is mocked with page.route; `api` records what the app sent.
let api;

async function mockApi(page, { remaining = 300, failClassifyOn = null } = {}) {
  api = { classify: [], group: [], limits: 0 };
  await page.route('**/api/limits', (r) => { api.limits++; r.fulfill({ json: { remainingToday: remaining } }); });
  await page.route('**/api/classify', (r) => {
    const body = r.request().postDataJSON();
    api.classify.push(body);
    if (failClassifyOn === api.classify.length) {
      return r.fulfill({
        status: 429, headers: { 'Retry-After': '3600' },
        json: { title: 'Too Many Requests', status: 429, kind: 'VISITOR_DAILY', detail: 'cap' },
      });
    }
    const items = body.images.map((im, n) => ({
      id: im.id,
      value: body.mode === 'CATEGORIES' ? body.categories[n % body.categories.length] : `label${n % 3}`,
      confidence: 0.9,
    }));
    r.fulfill({ json: { items, remainingToday: remaining } });
  });
  await page.route('**/api/group', (r) => {
    const body = r.request().postDataJSON();
    api.group.push(body);
    const map = {};
    body.labels.forEach((l, i) => { map[l.label] = i % 2 ? 'Beta' : 'Alpha'; });
    r.fulfill({ json: { folders: ['Alpha', 'Beta'], labelToFolder: map } });
  });
}

// Fresh OPFS folder per test; `files` = {name: 'img' | 'text'}.
async function setup(page, files) {
  await page.goto('/');
  await page.evaluate(async (files) => {
    const root = await navigator.storage.getDirectory();
    for await (const name of root.keys()) await root.removeEntry(name, { recursive: true });
    const dir = await root.getDirectoryHandle('picked', { create: true });
    for (const [name, kind] of Object.entries(files)) {
      const fh = await dir.getFileHandle(name, { create: true });
      const w = await fh.createWritable();
      if (kind === 'img') {
        const c = new OffscreenCanvas(64, 48);
        const g = c.getContext('2d');
        g.fillStyle = '#c33'; g.fillRect(0, 0, 64, 48);
        await w.write(await c.convertToBlob({ type: 'image/png' }));
      } else await w.write('not an image');
      await w.close();
    }
    window.__pickFolder = async () => dir;
    window.__tree = async () => {
      const out = [];
      for await (const [n, h] of dir.entries()) out.push(h.kind === 'directory' ? n + '/' : n);
      return out.sort();
    };
  }, files);
}

const imgs = (n) => Object.fromEntries(Array.from({ length: n }, (_, i) => [`p${String(i).padStart(2, '0')}.png`, 'img']));

async function throughPrivacy(page) {
  await page.getByRole('button', { name: 'Choose folder' }).click();
  await page.getByRole('button', { name: 'Continue' }).click();
}

test('unsupportedBrowserShowsSampleOnly', async ({ page }) => {
  await page.addInitScript(() => { delete window.showDirectoryPicker; });
  await page.goto('/');
  await expect(page.getByRole('button', { name: 'Choose folder' })).toBeHidden();
  await expect(page.getByRole('button', { name: 'Try sample photos' })).toBeVisible();
  await expect(page.locator('#unsupported')).toContainText('Chrome');
  await expect(page.locator('#unsupported')).toContainText('Edge');
});

test('privacyNoteShownBeforeAnyRequest', async ({ page }) => {
  await mockApi(page);
  await setup(page, imgs(3));
  await page.getByRole('button', { name: 'Choose folder' }).click();
  const note = page.locator('#step-privacy');
  await expect(note).toContainText('not the originals');
  await expect(note).toContainText('Google Gemini');
  await expect(note).toContainText('improve');
  expect(api.classify.length).toBe(0);
  expect(api.group.length).toBe(0);
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.getByLabel('Your categories (optional)')).toBeVisible();
  expect(api.classify.length).toBe(0); // still nothing until the visitor asks to sort
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#step-plan')).toBeVisible();
  expect(api.classify.length).toBe(1);
});

test('noSupportedImagesShowsMessage', async ({ page }) => {
  await mockApi(page);
  await setup(page, { 'a.heic': 'text', 'b.mp4': 'text' });
  await page.getByRole('button', { name: 'Choose folder' }).click();
  await expect(page.getByRole('heading', { name: 'No images we can sort here' })).toBeVisible();
  await expect(page.locator('#skipped')).toContainText('a.heic');
  await expect(page.locator('#skipped')).toContainText('.mp4');
  expect(api.classify.length + api.group.length + api.limits).toBe(0);
});

test('userCategoriesUseCategoriesMode', async ({ page }) => {
  await mockApi(page);
  await setup(page, imgs(14));
  await throughPrivacy(page);
  await page.getByLabel('Your categories (optional)').fill('food, pets');
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#plan .col')).toHaveCount(2);
  expect(api.classify.length).toBe(2);
  for (const b of api.classify) {
    expect(b.mode).toBe('CATEGORIES');
    expect(b.categories).toEqual(['Food', 'Pets']);
    expect(b.images.length).toBeLessThanOrEqual(12);
    for (const im of b.images) expect(im.id).toMatch(/^i\d{1,2}$/);
  }
  expect(api.group.length).toBe(0);
  await expect(page.locator('#plan h3').first()).toHaveText('Food (7)');
});

test('autoModeLabelsAllThenGroupsOnce', async ({ page }) => {
  await mockApi(page);
  await setup(page, imgs(30));
  await throughPrivacy(page);
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#plan .col').first()).toBeVisible();
  expect(api.classify.map((b) => b.mode)).toEqual(['LABELS', 'LABELS', 'LABELS']);
  expect(api.classify.map((b) => b.images.length)).toEqual([12, 12, 6]);
  expect(api.group.length).toBe(1);
  expect(api.group[0].labels.reduce((s, l) => s + l.count, 0)).toBe(30);
  const heads = await page.locator('#plan h3').allTextContents();
  expect(heads.join()).toMatch(/Alpha \(\d+\),Beta \(\d+\)/);
  // file names never leave the browser
  expect(JSON.stringify(api.classify)).not.toContain('.png');
});

test('truncatesToRemainingToday', async ({ page }) => {
  await mockApi(page, { remaining: 20 });
  await setup(page, imgs(30));
  await throughPrivacy(page);
  await page.getByLabel('Your categories (optional)').fill('a, b');
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#banner')).toContainText('10 images were left out');
  expect(api.classify.reduce((s, b) => s + b.images.length, 0)).toBe(20);
});

test('limitMidRunOffersContinueAndMovesNothing', async ({ page }) => {
  await mockApi(page, { failClassifyOn: 2 });
  await setup(page, imgs(30));
  const before = await page.evaluate(() => window.__tree());
  await throughPrivacy(page);
  await page.getByLabel('Your categories (optional)').fill('a, b');
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#stop')).toContainText('Daily demo limit reached. The sample photos still work, or run it locally with your own key.');
  const cont = page.getByRole('button', { name: 'Continue' });
  await expect(cont).toBeVisible();
  expect(await page.evaluate(() => window.__tree())).toEqual(before);
  // limit lifts: Continue finishes the remaining images without redoing the first batch
  await page.unroute('**/api/classify');
  await page.route('**/api/classify', (r) => {
    const body = r.request().postDataJSON();
    api.classify.push(body);
    r.fulfill({ json: { items: body.images.map((im) => ({ id: im.id, value: 'A', confidence: 1 })), remainingToday: 5 } });
  });
  await cont.click();
  await expect(page.locator('#step-plan')).toBeVisible();
  await expect(page.locator('#plan .thumbs img')).toHaveCount(30);
  await expect(page.locator('#continue')).toBeHidden();
  expect(api.classify.reduce((s, b) => s + b.images.length, 0)).toBe(12 + 12 + 18); // 12 ok, 12 refused, then 18 remaining
  expect(await page.evaluate(() => window.__tree())).toEqual(before);
});

test('visitorRateLimitWaitsAndRetriesTheSameBatchAutomatically', async ({ page }) => {
  await mockApi(page);
  await setup(page, imgs(5));
  let calls = 0;
  await page.unroute('**/api/classify');
  await page.route('**/api/classify', (r) => {
    const body = r.request().postDataJSON();
    api.classify.push(body);
    if (++calls === 1) {
      return r.fulfill({
        status: 429, headers: { 'Retry-After': '1' },
        json: { title: 'Too Many Requests', status: 429, kind: 'VISITOR_RATE', detail: 'slow down' },
      });
    }
    r.fulfill({ json: { items: body.images.map((im) => ({ id: im.id, value: 'A', confidence: 1 })), remainingToday: 5 } });
  });
  await throughPrivacy(page);
  await page.getByLabel('Your categories (optional)').fill('a, b');
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#progress')).toContainText('Waiting a few seconds for the free AI limit');
  await expect(page.locator('#step-plan')).toBeVisible({ timeout: 10000 });
  await expect(page.locator('#plan .thumbs img')).toHaveCount(5);
  expect(calls).toBe(2);
  expect(api.classify[1].images.map((i) => i.id)).toEqual(api.classify[0].images.map((i) => i.id));
});

test('onlyOtherAsCategoryMeansAiChosenMode', async ({ page }) => {
  await mockApi(page);
  await setup(page, imgs(3));
  await throughPrivacy(page);
  await page.getByLabel('Your categories (optional)').fill(' other , OTHER');
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#step-plan')).toBeVisible();
  expect(api.classify[0].mode).toBe('LABELS');
  expect(api.group.length).toBe(1);
});

test('moreThanTwentyCategoriesIsExplainedInTheBrowser', async ({ page }) => {
  await mockApi(page);
  await setup(page, imgs(3));
  await throughPrivacy(page);
  await page.getByLabel('Your categories (optional)').fill(Array.from({ length: 21 }, (_, i) => `c${i}`).join(', '));
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#sort-error')).toContainText('at most 20 categories');
  expect(api.classify.length).toBe(0);
});

test('undecodableImageIsSkippedNotACrash', async ({ page }) => {
  await mockApi(page);
  await setup(page, { ...imgs(2), 'broken.jpg': 'text' });
  await throughPrivacy(page);
  await page.getByLabel('Your categories (optional)').fill('x');
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#plan-skipped')).toContainText("broken.jpg: couldn't read this image");
  expect(api.classify[0].images.length).toBe(2);
});

test('continueRecoversWhenGroupReplyIsMalformed', async ({ page }) => {
  await mockApi(page);
  await setup(page, imgs(14));
  await page.unroute('**/api/group');
  let calls = 0;
  await page.route('**/api/group', (r) => {
    calls++;
    if (calls === 1) return r.fulfill({ json: { folders: ['A'] } }); // no labelToFolder
    const body = r.request().postDataJSON();
    r.fulfill({ json: { folders: ['Alpha'], labelToFolder: Object.fromEntries(body.labels.map((l) => [l.label, 'Alpha'])) } });
  });
  await throughPrivacy(page);
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#stop')).toBeVisible();
  const cont = page.getByRole('button', { name: 'Continue' });
  await expect(cont).toBeEnabled();
  await cont.click();
  await expect(page.locator('#plan h3')).toHaveText('Alpha (14)');
  expect(calls).toBe(2);
});

test('folderReadErrorIsShown', async ({ page }) => {
  await mockApi(page);
  await setup(page, imgs(1));
  await page.evaluate(() => { window.__pickFolder = async () => ({ kind: 'directory', values() { throw new Error('boom'); } }); });
  await page.getByRole('button', { name: 'Choose folder' }).click();
  await expect(page.locator('#message')).toContainText("Couldn't read that folder");
  await expect(page.getByRole('button', { name: 'Choose folder' })).toBeVisible();
});

test('labelsModeStopShowsProgressNotAnEmptyPlan', async ({ page }) => {
  await mockApi(page, { failClassifyOn: 2 });
  await setup(page, imgs(30));
  await throughPrivacy(page);
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#stop')).toBeVisible();
  await expect(page.locator('#plan')).toContainText('12 of 30 images looked at');
  await expect(page.locator('#plan')).toContainText('nothing has been moved');
  await expect(page.locator('#plan .col')).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Continue' })).toBeVisible();
  expect(api.group.length).toBe(0);
});

test('limitsWithoutANumberIsAnError', async ({ page }) => {
  await mockApi(page);
  await setup(page, imgs(2));
  await page.unroute('**/api/limits');
  await page.route('**/api/limits', (r) => r.fulfill({ json: { remainingToday: 'lots' } }));
  await throughPrivacy(page);
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#sort-error')).toBeVisible();
  await expect(page.locator('#stop')).toBeHidden();
});
