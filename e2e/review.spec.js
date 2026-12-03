const { test, expect } = require('@playwright/test');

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


async function toReview(page, n = 6, cats = 'a, b') {
  await mockApi(page);
  await setup(page, imgs(n));
  await throughPrivacy(page);
  await page.getByLabel('Your categories (optional)').fill(cats);
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#plan .col').first()).toBeVisible();
}
const heads = (page) => page.locator('#plan h3').allTextContents();

test('rendersOneColumnPerFolderWithCounts', async ({ page }) => {
  await toReview(page);
  expect(await heads(page)).toEqual(['A (3)', 'B (3)']);
  await expect(page.locator('#plan .thumb')).toHaveCount(6);
  await expect(page.getByRole('button', { name: 'Apply: move 6 images into 2 folders' })).toBeVisible();
  await expect(page.locator('#step-plan')).toContainText('Nothing has been moved yet.');
});

test('applyLabelUsesSingularForms', async ({ page }) => {
  await toReview(page, 1, 'a');
  await expect(page.getByRole('button', { name: 'Apply: move 1 image into 1 folder' })).toBeVisible();
});

test('renameMergesIntoExistingFolder', async ({ page }) => {
  await toReview(page);
  await page.getByRole('button', { name: 'Rename A' }).click();
  await page.getByLabel('New name for A').fill('  b ');
  await page.getByRole('button', { name: 'Save' }).click();
  expect(await heads(page)).toEqual(['B (6)']);
  await expect(page.getByRole('button', { name: 'Apply: move 6 images into 1 folder' })).toBeVisible();
});

test('renameIsCleanedAndEmptyNameIsRejected', async ({ page }) => {
  await toReview(page);
  await page.getByRole('button', { name: 'Rename A' }).click();
  await page.getByLabel('New name for A').fill('///');
  await page.getByLabel('New name for A').press('Enter');
  await expect(page.locator('.err')).toContainText('The name stays "A"');
  await page.getByLabel('New name for A').fill('my/trip: 2020');
  await page.getByLabel('New name for A').press('Enter');
  expect(await heads(page)).toEqual(['My Trip 2020 (3)', 'B (3)']);
});

test('emptiedFolderDisappearsAndIsNotCreatedOnApply', async ({ page }) => {
  await toReview(page);
  const before = await page.evaluate(() => window.__tree());
  for (let i = 0; i < 3; i++) {
    await page.locator('.col[data-folder="A"] .thumb select').first().selectOption('B');
  }
  expect(await heads(page)).toEqual(['B (6)']);
  await expect(page.locator('.col[data-folder="A"]')).toHaveCount(0);
  expect(await page.evaluate(() => window.__tree())).toEqual(before); // nothing moved yet
  await page.getByRole('button', { name: /^Apply/ }).click();
  await expect(page.locator('.done .big')).toHaveText('6 images sorted into 1 folder');
  expect(await page.evaluate(() => window.__tree())).toEqual(['B/']);
});

test('dragAndKeyboardMoveAnImage', async ({ page }) => {
  await toReview(page);
  await page.locator('.col[data-folder="A"] .thumb').first().dragTo(page.locator('.col[data-folder="B"]'));
  expect(await heads(page)).toEqual(['A (2)', 'B (4)']);
  // keyboard alternative: focus the "Move to…" menu of an image and choose a folder
  const sel = page.getByLabel('Move p03.png to…');
  await sel.focus();
  await sel.selectOption('A');
  expect(await heads(page)).toEqual(['A (3)', 'B (3)']);
  await expect(page.locator('.col[data-folder="A"] .thumb[data-name="p03.png"]')).toBeVisible();
});

test('applyShowsDateNoticeThenMovesFiles', async ({ page }) => {
  await toReview(page);
  await expect(page.locator('#date-note')).toHaveText("Moved files keep their photo data, but their 'date modified' becomes today.");
  await page.getByRole('button', { name: /^Apply/ }).click();
  await expect(page.locator('.done .big')).toHaveText('6 images sorted into 2 folders');
  expect(await page.evaluate(() => window.__tree())).toEqual(['A/', 'B/']);
  const inA = await page.evaluate(async () => {
    const d = await (await navigator.storage.getDirectory()).getDirectoryHandle('picked');
    const a = await d.getDirectoryHandle('A');
    const out = []; for await (const n of a.keys()) out.push(n); return out.sort();
  });
  expect(inA).toEqual(['p00.png', 'p02.png', 'p04.png']);
});

test('undoPutsEverythingBack', async ({ page }) => {
  await toReview(page);
  const before = await page.evaluate(() => window.__tree());
  await page.getByRole('button', { name: /^Apply/ }).click();
  await page.getByRole('button', { name: 'Undo', exact: true }).click();
  await expect(page.locator('.done')).toContainText('6 images are back where they were.');
  expect(await page.evaluate(() => window.__tree())).toEqual(before);
  await expect(page.getByRole('button', { name: 'Undo', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Start over' }).click();
  await expect(page.getByRole('button', { name: 'Choose folder' })).toBeVisible();
});

test('applyReportsPerFileErrors', async ({ page }) => {
  await toReview(page);
  await page.evaluate(async () => {
    const d = await (await navigator.storage.getDirectory()).getDirectoryHandle('picked');
    await d.removeEntry('p01.png');
  });
  await page.getByRole('button', { name: /^Apply/ }).click();
  await expect(page.locator('.done .big')).toHaveText('5 images sorted into 2 folders');
  await expect(page.locator('.fails')).toContainText('p01.png');
  await page.getByRole('button', { name: 'Undo', exact: true }).click();
  await expect(page.locator('.done')).toContainText('5 images are back where they were.');
  expect(await page.evaluate(() => window.__tree())).toEqual(['p00.png', 'p02.png', 'p03.png', 'p04.png', 'p05.png']);
});

test('editingAndStartOverAreDisabledWhileApplying', async ({ page }) => {
  await toReview(page);
  await page.evaluate(() => {
    // slow every move so the busy state can be observed
    const orig = FileSystemFileHandle.prototype.getFile;
    FileSystemFileHandle.prototype.getFile = async function (...a) { await new Promise((r) => setTimeout(r, 150)); return orig.apply(this, a); };
  });
  await page.getByRole('button', { name: /^Apply/ }).click();
  await expect(page.getByRole('button', { name: 'Start over' })).toBeDisabled();
  await expect(page.getByRole('button', { name: 'Rename A' })).toBeDisabled();
  await expect(page.getByLabel('Move p00.png to…')).toBeDisabled();
  await expect(page.locator('#apply-bar')).toBeVisible();
  await expect(page.locator('.done .big')).toBeVisible();
});

test('continueCatchShowsErrorAndKeepsContinueAvailable', async ({ page }) => {
  await mockApi(page, { failClassifyOn: 2 });
  await setup(page, imgs(30));
  await throughPrivacy(page);
  await page.getByLabel('Your categories (optional)').fill('a, b');
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#stop')).toBeVisible();
  await page.unroute('**/api/classify');
  await page.route('**/api/classify', (r) => r.fulfill({ json: {} })); // no items -> resume() throws
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.locator('#stop')).toBeVisible();
  await expect(page.locator('#stop')).toContainText('Nothing has been moved');
  await expect(page.getByRole('button', { name: 'Continue' })).toBeEnabled();
});

test('openRenameBlocksApply', async ({ page }) => {
  await toReview(page);
  const apply = page.getByRole('button', { name: /^Apply/ });
  await page.getByRole('button', { name: 'Rename A' }).click();
  await expect(apply).toBeDisabled();
  await expect(page.locator('#rename-hint')).toHaveText('Save or cancel the rename first.');
  await page.getByRole('button', { name: 'Cancel' }).click();
  await expect(apply).toBeEnabled();
  await expect(page.locator('#rename-hint')).toHaveCount(0);
});

test('progressKeepsUpdatingAfterARerender', async ({ page }) => {
  await toReview(page);
  await page.evaluate(() => {
    const orig = FileSystemFileHandle.prototype.getFile;
    FileSystemFileHandle.prototype.getFile = async function (...a) { await new Promise((r) => setTimeout(r, 200)); return orig.apply(this, a); };
  });
  await page.getByRole('button', { name: /^Apply/ }).click();
  await expect(page.locator('#apply-text')).toHaveText(/^Moved [1-5] of 6$/);
  await expect(page.locator('.done .big')).toBeVisible();
});

test('startOverLabelAdmitsItEndsUndo', async ({ page }) => {
  await toReview(page);
  const before = await page.evaluate(() => window.__tree());
  await page.getByRole('button', { name: /^Apply/ }).click();
  await expect(page.getByRole('button', { name: 'Start over (ends Undo)' })).toBeVisible();
  await expect(page.locator('.review')).toContainText('Undo stays available until you start over or close this tab.');
  await page.getByRole('button', { name: 'Undo', exact: true }).click();
  await expect(page.locator('.done')).toContainText('6 images are back');
  expect(await page.evaluate(() => window.__tree())).toEqual(before);
});

async function toStopped(page) {
  await mockApi(page, { failClassifyOn: 2 });
  await setup(page, imgs(30));
  await throughPrivacy(page);
  await page.getByLabel('Your categories (optional)').fill('a, b');
  await page.getByRole('button', { name: 'Sort my images' }).click();
  await expect(page.locator('#stop')).toBeVisible();
}

test('stoppedCategoriesPlanCanApplyWhatIsSorted', async ({ page }) => {
  await toStopped(page);
  await expect(page.getByRole('button', { name: 'Apply: move 12 images into 2 folders' })).toBeVisible();
  await page.getByRole('button', { name: /^Apply/ }).click();
  await expect(page.locator('.done .big')).toHaveText('12 images sorted into 2 folders');
  const tree = await page.evaluate(() => window.__tree());
  expect(tree.filter((n) => n.endsWith('/'))).toEqual(['A/', 'B/']);
  expect(tree.filter((n) => !n.endsWith('/')).length).toBe(18);
});

test('continueKeepsEditsMadeSoFar', async ({ page }) => {
  await toStopped(page);
  await page.getByRole('button', { name: 'Rename A' }).click();
  await page.getByLabel('New name for A').fill('Zed');
  await page.getByLabel('New name for A').press('Enter');
  await page.getByLabel('Move p01.png to…').selectOption('Zed');
  await page.unroute('**/api/classify');
  await page.route('**/api/classify', (r) => {
    const body = r.request().postDataJSON();
    r.fulfill({ json: { items: body.images.map((im) => ({ id: im.id, value: 'A', confidence: 1 })), remainingToday: 5 } });
  });
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.locator('#plan .thumb')).toHaveCount(30);
  const h = await heads(page);
  expect(h.map((x) => x.replace(/ \(\d+\)/, ''))).toEqual(['Zed', 'B']);
  await expect(page.locator('.col[data-folder="Zed"] .thumb[data-name="p01.png"]')).toBeVisible();
});

test('continueAfterMergeSendsLaterItemsToTheMergedFolder', async ({ page }) => {
  await toStopped(page);
  await page.getByRole('button', { name: 'Rename A' }).click();
  await page.getByLabel('New name for A').fill('b');
  await page.getByLabel('New name for A').press('Enter');
  await page.unroute('**/api/classify');
  await page.route('**/api/classify', (r) => {
    const body = r.request().postDataJSON();
    r.fulfill({ json: { items: body.images.map((im, n) => ({ id: im.id, value: n % 2 ? 'A' : 'B', confidence: 1 })), remainingToday: 5 } });
  });
  await page.getByRole('button', { name: 'Continue' }).click();
  await expect(page.locator('#plan .thumb')).toHaveCount(30);
  expect(await heads(page)).toEqual(['B (30)']);
});

test('cleanupProblemsAreCounted', async ({ page }) => {
  await toReview(page);
  await page.evaluate(() => {
    const orig = FileSystemDirectoryHandle.prototype.values;
    let n = 0;
    FileSystemDirectoryHandle.prototype.values = function (...a) { if (++n > 6) throw new Error('boom'); return orig.apply(this, a); };
  });
  await page.getByRole('button', { name: /^Apply/ }).click();
  await expect(page.locator('.done')).toContainText('6 images sorted into 2 folders');
  await expect(page.locator('.done')).toContainText('2 folders could not be tidied up');
});
