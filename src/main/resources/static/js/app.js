import { listImages, applyPlan, undo, cleanFolderName } from './fsops.js';
import { renderReview, mergeResumed } from './review.js';
import { ApiError } from './api.js';
import { buildPlan } from './planner.js';

const $ = (id) => document.getElementById(id);
const STEPS = ['choose', 'empty', 'privacy', 'categories', 'progress', 'plan'];

const CAP_COPY = 'Daily demo limit reached. The sample photos still work, or run it locally with your own key.';

let current = null; // latest plan, so its thumbnail URLs can be released
function disposePlan() { current?.dispose(); current = null; }
let picked = null; // {images, skipped}
let pickedDir = null;
let review = null; // current review element; getPlan() holds the visitor's edits
let lastApply = null; // {moved, createdFolders} of the latest Apply, for Undo
let demo = false; // true while the sample photos (OPFS snapsort-demo/) are being sorted
const DEMO_DIR = 'snapsort-demo';
const STORED_COPY = "The daily limit for live AI sorting is reached, so your own categories can't run right now. You can still look at the stored example, which was sorted ahead of time.";

function show(step, { focus = true } = {}) {
  for (const s of STEPS) $(`step-${s}`).hidden = s !== step;
  if (focus && step !== 'choose') $(`step-${step}`).querySelector('h2')?.focus();
}

function say(text) {
  const el = $('message');
  el.textContent = text || '';
  el.hidden = !text;
}

// Test hook: inert unless a test sets window.__pickFolder = async () => directoryHandle.
const hasPicker = () => typeof window.__pickFolder === 'function' || typeof window.showDirectoryPicker === 'function';

async function pickFolder() {
  if (typeof window.__pickFolder === 'function') return window.__pickFolder();
  return window.showDirectoryPicker({ mode: 'readwrite' });
}

function limitMessage(err) {
  if (err.status === 429) {
    if (err.kind === 'VISITOR_DAILY') return CAP_COPY;
    const wait = err.retryAfter ? ` Try again in about ${err.retryAfter} seconds.` : '';
    if (err.kind === 'VISITOR_RATE') return `You're going a little fast.${wait}`;
    return (err.detail || "The demo's shared AI quota is used up for now.") + wait;
  }
  return err.detail || 'Something went wrong. Try again.';
}

export function renderPlan(plan, container) {
  review = renderReview(plan, {
    onApply: async (p, onProgress) => {
      const r = await applyPlan(pickedDir, p.items.map(({ name, folder }) => ({ name, folder })), onProgress);
      lastApply = r;
      return r;
    },
    onUndo: () => undo(pickedDir, lastApply.moved, lastApply.createdFolders),
    onStartOver: () => { disposePlan(); show('choose'); },
    onPhase: (phase) => {
      if (demo && (phase === 'done' || phase === 'undone')) showTree();
      else $('tree').hidden = true;
      const h = $('h-plan');
      h.textContent = { review: 'Your sorting plan', applying: 'Moving your images', done: 'All done', undoing: 'Putting images back', undone: 'Undone' }[phase] || 'Your sorting plan';
      $('continue').hidden = phase !== 'review' || !current?.stopped;
    },
  });
  container.replaceChildren(review);
}

// Shows what the private demo folder looks like now: folder names with file counts.
async function showTree() {
  const rows = [];
  let loose = 0;
  for await (const [name, h] of pickedDir.entries()) {
    if (h.kind === 'file') { loose++; continue; }
    let n = 0;
    for await (const e of h.values()) if (e.kind === 'file') n++;
    rows.push(`${name} (${n})`);
  }
  rows.sort();
  if (loose) rows.push(`Not sorted (${loose})`);
  $('tree-list').replaceChildren(...rows.map((t) => Object.assign(document.createElement('li'), { textContent: t })));
  $('tree').hidden = false;
}

function showPlan(plan) {
  current = plan;
  $('tree').hidden = true;
  show('plan');
  const banner = $('banner');
  banner.hidden = plan.leftOut === 0;
  banner.textContent = plan.leftOut
    ? `${plan.leftOut} ${plan.leftOut === 1 ? 'image was' : 'images were'} left out because today's limit doesn't cover them. They stay untouched in your folder.`
    : '';
  const stop = $('stop');
  const cont = $('continue');
  const stopped = plan.stopped || plan.noQuota;
  stop.hidden = !stopped;
  const n = plan.pending.length;
  if (plan.stopped) stop.textContent = `${limitMessage(plan.stopped)} Nothing has been moved.${n ? ` ${n} ${n === 1 ? 'image' : 'images'} still to look at.` : ''}`;
  else if (plan.noQuota) stop.textContent = CAP_COPY;
  cont.hidden = !plan.stopped;
  cont.onclick = async () => {
    cont.disabled = true;
    show('progress');
    try {
      const edited = review?.getPlan?.() ?? plan;
      const next = await plan.resume();
      showPlan(next.grouped ? mergeResumed(edited, next) : next);
    } catch (e) {
      showPlan({ ...(review?.getPlan?.() ?? plan), stopped: new ApiError({ status: 0, detail: e?.message || 'Something went wrong.' }), pending: plan.pending });
    }
    cont.disabled = false;
  };
  $('h-plan').textContent = 'Your sorting plan';
  renderPlan(plan, $('plan'));
  const sk = $('plan-skipped');
  sk.replaceChildren(...plan.skipped.map((s) => Object.assign(document.createElement('li'), { textContent: `${s.name}: ${s.reason}` })));
}

async function choose() {
  say('');
  demo = false;
  let dir;
  try {
    dir = await pickFolder();
  } catch (e) {
    if (e?.name !== 'AbortError') say("Couldn't open that folder. Check the permission and try again.");
    return;
  }
  disposePlan();
  pickedDir = dir;
  lastApply = null;
  let listing;
  try {
    listing = await listImages(dir);
  } catch {
    say("Couldn't read that folder. Check the permission and try again.");
    return;
  }
  const { images, skipped } = listing;
  picked = { images, skipped };
  if (!images.length) {
    $('skipped').replaceChildren(...(skipped.length
      ? skipped.map((s) => Object.assign(document.createElement('li'), { textContent: `${s.name} (${s.reason})` }))
      : [Object.assign(document.createElement('li'), { textContent: 'This folder has no files at its top level.' })]));
    show('empty');
    return;
  }
  $('found').textContent = `Found ${images.length} ${images.length === 1 ? 'image' : 'images'} to sort${skipped.length ? ` (${skipped.length} other files will be left alone)` : ''}.`;
  show('privacy');
}

function sortError(text) {
  show('categories');
  const err = $('sort-error');
  err.textContent = text;
  err.hidden = false;
}

// Live AI is out of quota or unavailable: the sample demo offers the stored run instead.
const quotaOut = (e) => e && (e.status === 503 || (e.status === 429 && e.kind !== 'VISITOR_RATE' && e.kind !== 'GLOBAL_BUSY'));

async function sort() {
  const categories = $('cats').value.split(',').map((s) => s.trim()).filter(Boolean);
  $('sort-error').hidden = true;
  if (demo && !categories.length) {
    sortError('Type at least one category, or use "Show the stored example".');
    return;
  }
  disposePlan();
  lastApply = null;
  show('progress');
  const bar = $('bar');
  const text = $('progress');
  try {
    const plan = await buildPlan(picked.images, categories, {
      onProgress: ({ done, total, waiting }) => {
        bar.max = Math.max(1, total);
        bar.value = done;
        text.textContent = waiting
          ? `Looked at ${done} of ${total} images. Waiting a few seconds for the free AI limit…`
          : `Looked at ${done} of ${total} images`;
      },
    });
    if (demo && (plan.noQuota || quotaOut(plan.stopped))) {
      plan.dispose();
      sortError(STORED_COPY);
      return;
    }
    showPlan(plan);
  } catch (e) {
    sortError(demo && quotaOut(e) ? STORED_COPY : limitMessage(e));
  }
}

async function fetchJson(path) {
  const res = await fetch(path);
  if (!res.ok) throw new Error(`Could not load ${path}`);
  return res.json();
}

// Copies the bundled photos into OPFS snapsort-demo/ (starting over each time) and opens the category step.
async function startSample() {
  say('');
  if (!navigator.storage?.getDirectory) {
    say("This browser can't keep the sample photos in private storage, so the demo can't run here.");
    return;
  }
  disposePlan();
  lastApply = null;
  show('progress');
  $('bar').max = 1;
  $('bar').value = 0;
  $('progress').textContent = 'Copying the sample photos…';
  try {
    const root = await navigator.storage.getDirectory();
    try { await root.removeEntry(DEMO_DIR, { recursive: true }); } catch (e) { if (e?.name !== 'NotFoundError') throw e; }
    const dir = await root.getDirectoryHandle(DEMO_DIR, { create: true });
    const manifest = await fetchJson('/samples/manifest.json');
    $('bar').max = manifest.length;
    let n = 0;
    for (const { file } of manifest) {
      const res = await fetch(`/samples/${encodeURIComponent(file)}`);
      if (!res.ok) throw new Error(`Could not load ${file}`);
      const w = await (await dir.getFileHandle(file, { create: true })).createWritable();
      await w.write(await res.blob());
      await w.close();
      $('bar').value = ++n;
    }
    pickedDir = dir;
    picked = await listImages(dir);
  } catch {
    show('choose', { focus: false });
    say("Couldn't set up the sample photos in this browser's private storage. Try again.");
    return;
  }
  demo = true;
  $('cats').value = '';
  openCategories();
}

function openCategories() {
  $('sample-box').hidden = !demo;
  $('sample-privacy').hidden = !demo;
  $('sort-error').hidden = true;
  show('categories');
}

// The AI-chosen sort of the sample photos, worked out at build time: no AI call.
async function showStored() {
  say('');
  disposePlan();
  lastApply = null;
  let stored;
  try {
    stored = await fetchJson('/samples/auto-result.json');
  } catch {
    sortError("Couldn't load the stored example. Try again.");
    return;
  }
  const byName = new Map(picked.images.map((i) => [i.name, i.handle]));
  const urls = [];
  const items = [];
  for (const it of stored.items) {
    const handle = byName.get(it.name);
    if (!handle) continue;
    const url = URL.createObjectURL(await handle.getFile());
    urls.push(url);
    items.push({ name: it.name, folder: cleanFolderName(it.folder), thumbUrl: url });
  }
  const folders = [...new Set([...(stored.folders || []).map(cleanFolderName), ...items.map((i) => i.folder)])];
  showPlan({
    grouped: true, looked: items.length, total: items.length, folders, items, pending: [], skipped: [],
    leftOut: 0, stopped: null, noQuota: false,
    dispose: () => { for (const u of urls) URL.revokeObjectURL(u); urls.length = 0; },
    resume: async () => { throw new Error('Nothing to resume'); },
  });
}

$('choose').onclick = choose;
$('sample').onclick = startSample;
$('sample-stored').onclick = showStored;
$('empty-back').onclick = () => show('choose');
$('privacy-back').onclick = () => { disposePlan(); show('choose'); };
$('privacy-continue').onclick = openCategories;
$('sort').onclick = sort;

if (!hasPicker()) {
  $('choose').hidden = true;
  $('unsupported').hidden = false;
}
show('choose', { focus: false });
