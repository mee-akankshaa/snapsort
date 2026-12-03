import { listImages } from './fsops.js';
import { ApiError } from './api.js';
import { buildPlan } from './planner.js';

const $ = (id) => document.getElementById(id);
const STEPS = ['choose', 'empty', 'privacy', 'categories', 'progress', 'plan'];

const CAP_COPY = 'Daily demo limit reached. The sample photos still work, or run it locally with your own key.';

let current = null; // latest plan, so its thumbnail URLs can be released
function disposePlan() { current?.dispose(); current = null; }
let picked = null; // {images, skipped}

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

// Task 8 replaces this with the full review screen. Keep it a single entry point.
export function renderPlan(plan, container) {
  container.replaceChildren();
  const cols = document.createElement('div');
  cols.className = 'cols';
  for (const folder of plan.folders) {
    const items = plan.items.filter((i) => i.folder === folder);
    if (!items.length) continue;
    const col = document.createElement('section');
    col.className = 'col';
    const h = document.createElement('h3');
    h.textContent = `${folder} (${items.length})`;
    const grid = document.createElement('div');
    grid.className = 'thumbs';
    for (const it of items) {
      const img = document.createElement('img');
      img.src = it.thumbUrl;
      img.loading = 'lazy';
      img.decoding = 'async';
      img.alt = it.name;
      grid.append(img);
    }
    col.append(h, grid);
    cols.append(col);
  }
  container.append(cols);
}

function showPlan(plan) {
  current = plan;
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
      showPlan(await plan.resume());
    } catch (e) {
      showPlan({ ...plan, stopped: new ApiError({ status: 0, detail: e?.message || 'Something went wrong.' }), pending: plan.pending });
    }
    cont.disabled = false;
  };
  if (plan.grouped) renderPlan(plan, $('plan'));
  else {
    const p = document.createElement('p');
    p.textContent = `${plan.looked} of ${plan.total} images looked at \u2014 nothing has been moved.`;
    $('plan').replaceChildren(p);
  }
  const sk = $('plan-skipped');
  sk.replaceChildren(...plan.skipped.map((s) => Object.assign(document.createElement('li'), { textContent: `${s.name}: ${s.reason}` })));
}

async function choose() {
  say('');
  let dir;
  try {
    dir = await pickFolder();
  } catch (e) {
    if (e?.name !== 'AbortError') say("Couldn't open that folder. Check the permission and try again.");
    return;
  }
  disposePlan();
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

async function sort() {
  const categories = $('cats').value.split(',').map((s) => s.trim()).filter(Boolean);
  $('sort-error').hidden = true;
  show('progress');
  const bar = $('bar');
  const text = $('progress');
  try {
    const plan = await buildPlan(picked.images, categories, {
      onProgress: ({ done, total }) => {
        bar.max = Math.max(1, total);
        bar.value = done;
        text.textContent = `Looked at ${done} of ${total} images`;
      },
    });
    showPlan(plan);
  } catch (e) {
    show('categories');
    const err = $('sort-error');
    err.textContent = limitMessage(e);
    err.hidden = false;
  }
}

$('choose').onclick = choose;
$('sample').onclick = () => { say('The sample photos arrive in the next update.'); };
$('empty-back').onclick = () => show('choose');
$('privacy-back').onclick = () => { disposePlan(); show('choose'); };
$('privacy-continue').onclick = () => show('categories');
$('sort').onclick = sort;

if (!hasPicker()) {
  $('choose').hidden = true;
  $('unsupported').hidden = false;
}
show('choose', { focus: false });
