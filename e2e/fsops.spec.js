const { test, expect } = require('@playwright/test');

// Chromium defines move() on FileSystemFileHandle.prototype, so that is what the tests stub.
// Fresh OPFS subdirectory per test is the "folder". Helpers live on window.__t.
test.beforeEach(async ({ page }) => {
  await page.goto('/js/fsops.js');
  await page.evaluate(async () => {
    const m = await import('/js/fsops.js');
    const root = await navigator.storage.getDirectory();
    for await (const name of root.keys()) await root.removeEntry(name, { recursive: true });
    const dir = await root.getDirectoryHandle('picked', { create: true });
    const put = async (path, text = path) => {
      const parts = path.split('/');
      let d = dir;
      for (const p of parts.slice(0, -1)) d = await d.getDirectoryHandle(p, { create: true });
      const fh = await d.getFileHandle(parts.at(-1), { create: true });
      const w = await fh.createWritable();
      await w.write(text);
      await w.close();
    };
    const tree = async (d = dir, prefix = '') => {
      const out = [];
      for await (const [name, h] of d.entries()) {
        if (h.kind === 'directory') {
          out.push(`${prefix}${name}/`, ...(await tree(h, `${prefix}${name}/`)));
        } else out.push(prefix + name);
      }
      return out.sort();
    };
    const read = async (path) => {
      let d = dir;
      const parts = path.split('/');
      for (const p of parts.slice(0, -1)) d = await d.getDirectoryHandle(p);
      return (await (await d.getFileHandle(parts.at(-1))).getFile()).text();
    };
    window.__t = { m, dir, put, tree, read };
  });
});

test('cleanFolderName parity table (same cases as FolderNamesTest.java)', async ({ page }) => {
  const rows = [
    ['  food/drinks ', 'Food Drinks'], ['pets: dogs?', 'Pets Dogs'], ['RECEIPTS', 'Receipts'],
    ['trip\\back', 'Trip Back'], ['a<b>c', 'A B C'], ['a"b', 'A B'],
    ['many    spaces here', 'Many Spaces Here'],
    ['', 'Other'], ['  ', 'Other'], ['***', 'Other'], ['/\\:*?"<>|', 'Other'], ['\t\n', 'Other'],
    ['..', 'Other'], ['.', 'Other'], ['...hidden...', 'Hidden'], ['. . a . .', 'A'],
    ['café', 'Café'], ['aux.photos', 'Aux.photos Files'], ['Con.TXT', 'Con.txt Files'], ['nul .x', 'Nul .x Files'],
    ['lpt1.a.b', 'Lpt1.a.b Files'], ['con.', 'Con Files'], ['x.con', 'X.con'], ['console.txt', 'Console.txt'],
    ['con', 'Con Files'], ['CON', 'Con Files'], ['LPT1', 'Lpt1 Files'],
    ['com9', 'Com9 Files'], ['aux', 'Aux Files'], ['console', 'Console'], ['com0', 'Com0'],
    ['food.', 'Food'], ['ab\u0007cd', 'Ab Cd'], ['a b', 'A b'],
    ['a'.repeat(60), 'A' + 'a'.repeat(39)],
    ['a'.repeat(39) + ' b', 'A' + 'a'.repeat(38)],
    ['a'.repeat(39) + '\u{1F600}', 'A' + 'a'.repeat(38) + '\u{1F600}'],
    ['a'.repeat(40) + '\u{1F600}', 'A' + 'a'.repeat(39)],
    ['a'.repeat(39) + '\u{1F600}\u{1F600}', 'A' + 'a'.repeat(38) + '\u{1F600}'],
  ];
  const got = await page.evaluate((r) => r.map(([raw]) => window.__t.m.cleanFolderName(raw)), rows);
  expect(got).toEqual(rows.map((r) => r[1]));
  expect(await page.evaluate(() => window.__t.m.cleanFolderName(null))).toBe('Other');
});

test('listsOnlyTopLevelSupportedImages', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    for (const n of ['b.PNG', 'a.jpg', 'c.heic', 'd.txt', 'sub/e.jpg']) await t.put(n);
    const { images, skipped } = await t.m.listImages(t.dir);
    return { images: images.map((i) => i.name), skipped: skipped.map((s) => s.name), hasHandle: !!images[0].handle };
  });
  expect(r.images).toEqual(['a.jpg', 'b.PNG']);
  expect(r.skipped).toEqual(['c.heic', 'd.txt']);
  expect(r.hasHandle).toBe(true);
});

test('movesIntoNewFolderAndKeepsBytes', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('a.jpg', 'the-exact-bytes-123');
    const h = await t.dir.getFileHandle('a.jpg');
    const res = await t.m.moveInto(t.dir, h, 'food');
    return { res, tree: await t.tree(), body: await t.read('Food/a.jpg') };
  });
  expect(r.res).toEqual({ from: 'a.jpg', to: 'Food/a.jpg' });
  expect(r.tree).toEqual(['Food/', 'Food/a.jpg']);
  expect(r.body).toBe('the-exact-bytes-123');
});

test('collisionGetsNumberedName', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('Food/a.jpg', 'old');
    await t.put('a.jpg', 'new1');
    await t.put('A.JPG', 'new2');
    const out = [];
    out.push(await t.m.moveInto(t.dir, await t.dir.getFileHandle('a.jpg'), 'Food'));
    out.push(await t.m.moveInto(t.dir, await t.dir.getFileHandle('A.JPG'), 'Food'));
    return { out, tree: await t.tree(), old: await t.read('Food/a.jpg'), n1: await t.read('Food/a (1).jpg'), n2: await t.read('Food/A (2).JPG') };
  });
  expect(r.out.map((x) => x.to)).toEqual(['Food/a (1).jpg', 'Food/A (2).JPG']);
  expect(r.tree).toEqual(['Food/', 'Food/A (2).JPG', 'Food/a (1).jpg', 'Food/a.jpg']);
  expect([r.old, r.n1, r.n2]).toEqual(['old', 'new1', 'new2']);
});

test('two sources differing only by case never overwrite each other', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('IMG.jpg', 'upper');
    await t.put('img.JPG', 'lower');
    await t.m.moveInto(t.dir, await t.dir.getFileHandle('IMG.jpg'), 'Pics');
    const res = await t.m.moveInto(t.dir, await t.dir.getFileHandle('img.JPG'), 'Pics');
    return { res, a: await t.read('Pics/IMG.jpg'), b: await t.read('Pics/img (1).JPG') };
  });
  expect(r.res.to).toBe('Pics/img (1).JPG');
  expect([r.a, r.b]).toEqual(['upper', 'lower']);
});

test('copyFallbackUsedWhenMoveIsUnavailable', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('a.jpg', 'payload');
    const saved = FileSystemFileHandle.prototype.move;
    FileSystemFileHandle.prototype.move = undefined;
    const h = await t.dir.getFileHandle('a.jpg');
    const usedMove = typeof h.move === 'function';
    try {
      await t.m.moveInto(t.dir, h, 'Food');
    } finally {
      FileSystemFileHandle.prototype.move = saved;
    }
    return { usedMove, tree: await t.tree(), body: await t.read('Food/a.jpg') };
  });
  expect(r.usedMove).toBe(false);
  expect(r.tree).toEqual(['Food/', 'Food/a.jpg']);
  expect(r.body).toBe('payload');
});

test('fallsBackWhenMoveThrowsNotSupportedError', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('a.jpg', 'payload');
    const saved = FileSystemFileHandle.prototype.move;
    FileSystemFileHandle.prototype.move = async () => { throw new DOMException('nope', 'NotSupportedError'); };
    try {
      await t.m.moveInto(t.dir, await t.dir.getFileHandle('a.jpg'), 'Food');
    } finally {
      FileSystemFileHandle.prototype.move = saved;
    }
    return t.tree();
  });
  expect(r).toEqual(['Food/', 'Food/a.jpg']);
});

test('a move() that reports success but does nothing is an error and keeps the original', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('a.jpg', 'payload');
    const saved = FileSystemFileHandle.prototype.move;
    FileSystemFileHandle.prototype.move = async () => {};
    let error = null;
    try {
      await t.m.moveInto(t.dir, await t.dir.getFileHandle('a.jpg'), 'Food');
    } catch (e) {
      error = e.message;
    } finally {
      FileSystemFileHandle.prototype.move = saved;
    }
    return { error, tree: await t.tree() };
  });
  expect(r.error).toMatch(/could not be verified/);
  expect(r.tree).toContain('a.jpg');
  expect(r.tree).not.toContain('Food/a.jpg');
});

test('a move that happened but cannot be verified is still recorded (with a warning) and undo brings it back', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('a.jpg', 'payload');
    const savedMove = FileSystemFileHandle.prototype.move;
    const savedGet = FileSystemDirectoryHandle.prototype.getFileHandle;
    FileSystemFileHandle.prototype.move = async function (...args) {
      await savedMove.apply(this, args); // really moves
      FileSystemDirectoryHandle.prototype.getFileHandle = async function () { // verification throws once
        FileSystemDirectoryHandle.prototype.getFileHandle = savedGet;
        throw new Error('flaky check');
      };
    };
    let res;
    try {
      res = await t.m.applyPlan(t.dir, [{ name: 'a.jpg', folder: 'Food' }]);
    } finally {
      FileSystemFileHandle.prototype.move = savedMove;
      FileSystemDirectoryHandle.prototype.getFileHandle = savedGet;
    }
    const afterApply = await t.tree();
    const u = await t.m.undo(t.dir, res.moved, res.createdFolders);
    return { res, afterApply, u, tree: await t.tree() };
  });
  expect(r.res.failed).toEqual([]);
  expect(r.res.moved).toHaveLength(1);
  expect(r.res.moved[0]).toMatchObject({ from: 'a.jpg', to: 'Food/a.jpg' });
  expect(r.res.moved[0].warning).toBeTruthy();
  expect(r.afterApply).toEqual(['Food/', 'Food/a.jpg']);
  expect(r.u.restored).toBe(1);
  expect(r.tree).toEqual(['a.jpg']);
});

for (const mode of ['throws mid-write', 'silently truncates']) {
  test(`failedWriteLeavesOriginalAndNoPartialCopy (${mode})`, async ({ page }) => {
    const r = await page.evaluate(async (mode) => {
      const t = window.__t;
      await t.put('a.jpg', 'x'.repeat(100000));
      const savedMove = FileSystemFileHandle.prototype.move;
      const savedCw = FileSystemFileHandle.prototype.createWritable;
      FileSystemFileHandle.prototype.move = undefined;
      FileSystemFileHandle.prototype.createWritable = async function () {
        if (mode === 'throws mid-write') {
          return new WritableStream({ write() { throw new Error('disk full'); } });
        }
        return new WritableStream({ write() {} }); // swallows data: size mismatch
      };
      let error = null;
      try {
        await t.m.moveInto(t.dir, await t.dir.getFileHandle('a.jpg'), 'Food');
      } catch (e) {
        error = e.message;
      }
      const plan = await t.m.applyPlan(t.dir, [{ name: 'a.jpg', folder: 'Food' }]);
      FileSystemFileHandle.prototype.move = savedMove;
      FileSystemFileHandle.prototype.createWritable = savedCw;
      return { error, plan, tree: await t.tree(), body: (await t.read('a.jpg')).length };
    }, mode);
    expect(r.error).toBeTruthy();
    expect(r.plan.failed).toHaveLength(1);
    expect(r.plan.failed[0].name).toBe('a.jpg');
    expect(r.plan.moved).toEqual([]);
    expect(r.plan.createdFolders).toEqual([]);
    expect(r.tree).toEqual(['Food/', 'a.jpg']); // Food/ left by the direct moveInto call; no file inside
    expect(r.body).toBe(100000);
  });
}

test('applyContinuesAfterOneFailure', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    for (const n of ['a.jpg', 'b.jpg', 'c.jpg']) await t.put(n);
    await t.dir.removeEntry('b.jpg');
    const progress = [];
    const res = await t.m.applyPlan(
      t.dir,
      [{ name: 'a.jpg', folder: 'Food' }, { name: 'b.jpg', folder: 'Food' }, { name: 'c.jpg', folder: 'Pets' }],
      (p) => progress.push(p.done),
    );
    return { res, progress, tree: await t.tree() };
  });
  expect(r.res.moved.map((m) => m.to)).toEqual(['Food/a.jpg', 'Pets/c.jpg']);
  expect(r.res.failed).toHaveLength(1);
  expect(r.res.failed[0].name).toBe('b.jpg');
  expect(r.res.createdFolders.sort()).toEqual(['Food', 'Pets']);
  expect(r.progress).toEqual([1, 2, 3]);
  expect(r.tree).toEqual(['Food/', 'Food/a.jpg', 'Pets/', 'Pets/c.jpg']);
});

test('undoRestoresEverythingAndRemovesEmptyAppFolders', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('a.jpg', 'A');
    await t.put('b.jpg', 'B');
    await t.put('Existing/keep.txt', 'k');
    await t.dir.getDirectoryHandle('EmptyPre', { create: true });
    const res = await t.m.applyPlan(t.dir, [{ name: 'a.jpg', folder: 'Food' }, { name: 'b.jpg', folder: 'Empty Pre' }, { name: 'a.jpg', folder: 'Food' }]);
    const afterApply = await t.tree();
    const u = await t.m.undo(t.dir, res.moved, res.createdFolders);
    return { res, afterApply, u, tree: await t.tree(), a: await t.read('a.jpg'), b: await t.read('b.jpg') };
  });
  expect(r.afterApply).toEqual(['Empty Pre/', 'Empty Pre/b.jpg', 'EmptyPre/', 'Existing/', 'Existing/keep.txt', 'Food/', 'Food/a.jpg']);
  expect(r.res.failed).toHaveLength(1); // second a.jpg no longer exists
  expect(r.u).toEqual({ restored: 2, failed: [] });
  expect(r.tree).toEqual(['EmptyPre/', 'Existing/', 'Existing/keep.txt', 'a.jpg', 'b.jpg']);
  expect([r.a, r.b]).toEqual(['A', 'B']);
});

test('undo keeps a pre-existing folder and a folder that gained a foreign file', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('Pets/old.jpg', 'old');
    await t.put('a.jpg', 'A');
    await t.put('b.jpg', 'B');
    const res = await t.m.applyPlan(t.dir, [{ name: 'a.jpg', folder: 'Pets' }, { name: 'b.jpg', folder: 'Food' }]);
    await t.put('Food/foreign.txt', 'f');
    const u = await t.m.undo(t.dir, res.moved, res.createdFolders);
    return { createdFolders: res.createdFolders, u, tree: await t.tree() };
  });
  expect(r.createdFolders).toEqual(['Food']);
  expect(r.u.restored).toBe(2);
  expect(r.tree).toEqual(['Food/', 'Food/foreign.txt', 'Pets/', 'Pets/old.jpg', 'a.jpg', 'b.jpg']);
});

test('undo restores the original name when the moved file was numbered, and numbers on top-level collision', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('Food/a.jpg', 'old');
    await t.put('a.jpg', 'new');
    const res = await t.m.applyPlan(t.dir, [{ name: 'a.jpg', folder: 'Food' }]);
    await t.put('a.jpg', 'newcomer'); // top-level name is taken again before undo
    const u = await t.m.undo(t.dir, res.moved, res.createdFolders);
    return { to: res.moved[0].to, u, tree: await t.tree(), top: await t.read('a.jpg'), back: await t.read('a (1).jpg') };
  });
  expect(r.to).toBe('Food/a (1).jpg');
  expect(r.u.restored).toBe(1);
  expect(r.tree).toEqual(['Food/', 'Food/a.jpg', 'a (1).jpg', 'a.jpg']);
  expect([r.top, r.back]).toEqual(['newcomer', 'new']);
});

test('undo reports a file that is gone and still restores the rest', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('a.jpg');
    await t.put('b.jpg');
    const res = await t.m.applyPlan(t.dir, [{ name: 'a.jpg', folder: 'Food' }, { name: 'b.jpg', folder: 'Food' }]);
    await (await t.dir.getDirectoryHandle('Food')).removeEntry('a.jpg');
    const u = await t.m.undo(t.dir, res.moved, res.createdFolders);
    return { u, tree: await t.tree() };
  });
  expect(r.u.restored).toBe(1);
  expect(r.u.failed.map((f) => f.name)).toEqual(['a.jpg']);
  expect(r.tree).toEqual(['b.jpg']);
});

test('applyPlanReturnsMovedEvenIfTheFolderBreaksMidway', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('a.jpg');
    await t.put('b.jpg');
    const saved = FileSystemDirectoryHandle.prototype.values;
    let calls = 0;
    FileSystemDirectoryHandle.prototype.values = function () {
      if (++calls > 1) throw new DOMException('permission revoked', 'NotAllowedError');
      return saved.call(this);
    };
    let res, thrown = null;
    try {
      res = await t.m.applyPlan(t.dir, [{ name: 'a.jpg', folder: 'Food' }, { name: 'b.jpg', folder: 'Food' }]);
    } catch (e) {
      thrown = e.message;
    } finally {
      FileSystemDirectoryHandle.prototype.values = saved;
    }
    return { res, thrown, tree: await t.tree() };
  });
  expect(r.thrown).toBeNull();
  expect(r.res.moved.map((m) => m.to)).toEqual(['Food/a.jpg']);
  expect(r.res.failed.map((f) => f.name)).toEqual(['b.jpg']);
  expect(r.res.createdFolders).toEqual(['Food']);
});

test('applyPlanReturnsMovedEvenIfOnProgressThrows', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('a.jpg');
    await t.put('b.jpg');
    let thrown = null, res;
    try {
      res = await t.m.applyPlan(t.dir, [{ name: 'a.jpg', folder: 'Food' }, { name: 'b.jpg', folder: 'Food' }], () => { throw new Error('ui broke'); });
    } catch (e) {
      thrown = e.message;
    }
    return { res, thrown, tree: await t.tree() };
  });
  expect(r.thrown).toBeNull();
  expect(r.res.moved).toHaveLength(2);
  expect(r.res.createdFolders).toEqual(['Food']);
  expect(r.tree).toEqual(['Food/', 'Food/a.jpg', 'Food/b.jpg']);
});

test('copy fallback never touches a target another program created in between', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('a.jpg', 'mine');
    await t.dir.getDirectoryHandle('Food', { create: true });
    const savedMove = FileSystemFileHandle.prototype.move;
    const savedGet = FileSystemDirectoryHandle.prototype.getFileHandle;
    FileSystemFileHandle.prototype.move = undefined;
    let raced = false;
    FileSystemDirectoryHandle.prototype.getFileHandle = async function (name, opts) {
      if (opts && opts.create && name === 'a.jpg' && !raced) {
        raced = true; // another program writes the file just before we create it
        const fh = await savedGet.call(this, name, opts);
        const w = await fh.createWritable();
        await w.write('foreign content');
        await w.close();
        return fh;
      }
      return savedGet.call(this, name, opts);
    };
    let res;
    try {
      res = await t.m.moveInto(t.dir, await t.dir.getFileHandle('a.jpg'), 'Food');
    } finally {
      FileSystemFileHandle.prototype.move = savedMove;
      FileSystemDirectoryHandle.prototype.getFileHandle = savedGet;
    }
    return { raced, res, tree: await t.tree(), foreign: await t.read('Food/a.jpg'), mine: await t.read('Food/a (1).jpg') };
  });
  expect(r.raced).toBe(true);
  expect(r.res.to).toBe('Food/a (1).jpg');
  expect(r.tree).toEqual(['Food/', 'Food/a (1).jpg', 'Food/a.jpg']);
  expect([r.foreign, r.mine]).toEqual(['foreign content', 'mine']);
});

test('failedCopyLeavesExistingSameNameTargetUntouched', async ({ page }) => {
  const r = await page.evaluate(async () => {
    const t = window.__t;
    await t.put('Food/a.jpg', 'old content');
    await t.put('a.jpg', 'new content');
    const savedMove = FileSystemFileHandle.prototype.move;
    const savedCw = FileSystemFileHandle.prototype.createWritable;
    FileSystemFileHandle.prototype.move = undefined;
    FileSystemFileHandle.prototype.createWritable = async function () {
      return new WritableStream({ write() { throw new Error('disk full'); } });
    };
    const res = await t.m.applyPlan(t.dir, [{ name: 'a.jpg', folder: 'Food' }]);
    FileSystemFileHandle.prototype.move = savedMove;
    FileSystemFileHandle.prototype.createWritable = savedCw;
    return { res, tree: await t.tree(), old: await t.read('Food/a.jpg'), orig: await t.read('a.jpg') };
  });
  expect(r.res.failed).toHaveLength(1);
  expect(r.res.moved).toEqual([]);
  expect(r.tree).toEqual(['Food/', 'Food/a.jpg', 'a.jpg']);
  expect([r.old, r.orig]).toEqual(['old content', 'new content']);
});
