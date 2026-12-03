// Builds the sorting plan: thumbnails -> server -> folders. Nothing is moved here.
import { cleanFolderName } from './fsops.js';
import { makeThumb } from './thumbs.js';
import * as api from './api.js';

export const BATCH = 12;
export const MAX_CATEGORIES = 20;
const MAX_WAIT_S = 60;
const DEFAULT_WAIT_S = 10;
const MAX_RATE_RETRIES = 5; // in a row, per batch
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const UNREADABLE = "couldn't read this image";

function asApiError(e) {
  return e instanceof api.ApiError ? e : new api.ApiError({ status: 0, detail: String(e?.message || e) });
}

/**
 * Plan = {grouped, looked, total, dispose(), folders: string[], items: {name, folder, thumbUrl}[], pending: string[],
 *         skipped: {name, reason}[], leftOut: number, stopped: ApiError|null,
 *         noQuota: boolean, resume: () => Promise<Plan>}
 * images: [{name, handle}] from fsops.listImages. categories: raw strings (may be empty).
 */
export async function buildPlan(images, categories, { onProgress = () => {} } = {}) {
  const cats = [];
  for (const raw of categories || []) {
    if (!String(raw).trim()) continue;
    const c = cleanFolderName(raw);
    if (!cats.includes(c)) cats.push(c);
  }
  if (cats.length === 1 && cats[0].toLowerCase() === 'other') cats.length = 0; // "Other" alone = let the AI choose
  if (cats.length > MAX_CATEGORIES) {
    throw new api.ApiError({ status: 400, detail: `Use at most ${MAX_CATEGORIES} categories.` });
  }
  const mode = cats.length ? 'CATEGORIES' : 'LABELS';

  const lim = await api.limits();
  const remainingToday = lim && lim.remainingToday;
  if (typeof remainingToday !== 'number' || !Number.isFinite(remainingToday)) {
    throw new api.ApiError({ status: 0, detail: 'Unexpected reply from the server. Try again.' });
  }
  const used = images.slice(0, Math.max(0, remainingToday));
  const leftOut = images.length - used.length;
  const entries = used.map(({ name, handle }) => ({ name, handle, jpeg: null, url: null, value: null, done: false, failed: false }));
  const skipped = [];
  let stopped = null;
  let grouping = null; // {folders, labelToFolder} once LABELS mode has grouped

  const finished = () => entries.filter((e) => e.done || e.failed).length;

  async function ensureThumb(e) {
    if (e.jpeg) return true;
    try {
      e.jpeg = await makeThumb(await e.handle.getFile());
      e.url = URL.createObjectURL(new Blob([e.jpeg], { type: 'image/jpeg' }));
      return true;
    } catch {
      e.failed = true;
      skipped.push({ name: e.name, reason: UNREADABLE });
      return false;
    }
  }

  async function run() {
    stopped = null;
    onProgress({ done: finished(), total: entries.length });
    while (true) {
      const batch = entries.filter((e) => !e.done && !e.failed).slice(0, BATCH);
      if (!batch.length) break;
      const ready = [];
      for (const e of batch) if (await ensureThumb(e)) ready.push(e);
      if (ready.length) {
        const byId = new Map(ready.map((e, i) => [`i${i}`, e]));
        let res;
        for (let tries = 0; ; tries++) {
          try {
            res = await api.classify(mode, cats, ready.map((e, i) => ({ id: `i${i}`, jpeg: e.jpeg })));
            break;
          } catch (err) {
            const ae = asApiError(err);
            // The per-minute limit lifts in seconds: wait it out and retry the same batch.
            if (ae.status === 429 && ae.kind === 'VISITOR_RATE' && tries < MAX_RATE_RETRIES) {
              const secs = Math.min(MAX_WAIT_S, Math.max(1, ae.retryAfter ?? DEFAULT_WAIT_S));
              onProgress({ done: finished(), total: entries.length, waiting: true });
              await sleep(secs * 1000);
              continue;
            }
            stopped = ae;
            return;
          }
        }
        for (const [id, e] of byId) {
          const item = res.items.find((x) => x.id === id);
          e.value = item ? item.value : 'Other';
          e.done = true;
        }
      }
      onProgress({ done: finished(), total: entries.length });
    }
    if (mode === 'LABELS' && !grouping) {
      const counts = new Map();
      for (const e of entries) if (e.done) counts.set(e.value, (counts.get(e.value) || 0) + 1);
      if (!counts.size) { grouping = { folders: [], labelToFolder: {} }; return; }
      try {
        const g = await api.group([...counts].map(([label, count]) => ({ label, count })));
        if (!g || !Array.isArray(g.folders) || !g.labelToFolder || typeof g.labelToFolder !== 'object') {
          throw new api.ApiError({ status: 0, detail: 'The server sent back a folder list we could not read. Try again.' });
        }
        grouping = g;
      } catch (err) {
        stopped = asApiError(err);
      }
    }
  }

  function folderOf(e) {
    if (mode === 'CATEGORIES') {
      const c = cleanFolderName(e.value);
      return cats.includes(c) ? c : 'Other';
    }
    return cleanFolderName(grouping.labelToFolder[e.value] ?? 'Other');
  }

  function snapshot() {
    const ready = mode === 'CATEGORIES' || grouping;
    const items = ready
      ? entries.filter((e) => e.done).map((e) => ({ name: e.name, folder: folderOf(e), thumbUrl: e.url }))
      : [];
    const base = mode === 'CATEGORIES' ? cats : (grouping ? grouping.folders.map(cleanFolderName) : []);
    const folders = [...new Set(base)];
    if (items.some((i) => i.folder === 'Other') && !folders.includes('Other')) folders.push('Other');
    return {
      grouped: Boolean(ready),
      looked: entries.filter((e) => e.done || e.failed).length,
      total: entries.length,
      folders,
      items,
      pending: entries.filter((e) => !e.done && !e.failed).map((e) => e.name),
      skipped: [...skipped],
      leftOut,
      stopped,
      noQuota: used.length === 0 && images.length > 0,
      dispose: () => { for (const e of entries) if (e.url) { URL.revokeObjectURL(e.url); e.url = null; } },
      resume: async () => { await run(); return snapshot(); },
    };
  }

  await run();
  return snapshot();
}
