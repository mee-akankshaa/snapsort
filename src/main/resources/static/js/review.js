// Review screen: edit the plan (rename, merge, move), apply it, undo it.
// The plan edits are pure functions; nothing touches the visitor's files until onApply runs.
import { cleanFolderName } from './fsops.js';

export const DATE_NOTICE = "Moved files keep their photo data, but their 'date modified' becomes today.";

const plural = (n, one, many) => `${n} ${n === 1 ? one : many}`;
const sameName = (a, b) => a.toLowerCase() === b.toLowerCase();

/** Folders that have at least one image, in plan order. Empty ones are never shown or created. */
export function visibleFolders(plan) {
  const used = new Set(plan.items.map((i) => i.folder.toLowerCase()));
  const out = [];
  for (const f of plan.folders) if (used.has(f.toLowerCase()) && !out.some((o) => sameName(o, f))) out.push(f);
  for (const i of plan.items) if (!out.some((o) => sameName(o, i.folder))) out.push(i.folder);
  return out;
}

// A name that has nothing left after stripping illegal characters is rejected, not turned into "Other".
export function checkFolderName(raw) {
  const stripped = String(raw ?? '').replace(/[/\\:*?"<>|\x00-\x1F\x7F]/g, ' ').replace(/[ .]+/g, '');
  if (!stripped) return { ok: false, reason: 'Type a name with at least one letter or number.' };
  return { ok: true, name: cleanFolderName(raw) };
}

function resolveTarget(plan, wanted, except) {
  const hit = plan.folders.find((f) => sameName(f, wanted) && !(except && f === except));
  return hit ?? wanted;
}

/** Renames a folder. Renaming to an existing name (any case, after cleaning) merges the two. */
// original category (as the AI returned it, lower-cased) -> folder it lives in now
export function withAliases(plan) {
  if (plan.aliases) return plan;
  const aliases = {};
  for (const i of plan.items) aliases[i.folder.toLowerCase()] = i.folder;
  return { ...plan, aliases };
}

export function renameFolder(plan, from, to) {
  const checked = checkFolderName(to);
  if (!checked.ok) throw new RangeError(checked.reason);
  const target = sameName(from, checked.name) ? checked.name : resolveTarget(plan, checked.name, from);
  const items = plan.items.map((i) => (i.folder === from ? { ...i, folder: target } : i));
  const folders = [];
  for (const f of plan.folders) {
    const n = f === from ? target : f;
    if (!folders.some((x) => sameName(x, n))) folders.push(n);
  }
  if (!folders.some((x) => sameName(x, target))) folders.push(target);
  const aliases = { ...withAliases(plan).aliases };
  for (const k of Object.keys(aliases)) if (aliases[k] === from) aliases[k] = target;
  return { ...plan, items, folders, aliases };
}

/** Moves one image to another folder (created in the plan if new). */
export function moveItem(plan, name, folder) {
  const target = resolveTarget(plan, cleanFolderName(folder));
  const items = plan.items.map((i) => (i.name === name ? { ...i, folder: target } : i));
  const folders = plan.folders.some((f) => f === target) ? plan.folders : [...plan.folders, target];
  return { ...plan, items, folders };
}

/** After Continue: keep the visitor's edits, add only newly classified items. */
export function mergeResumed(edited, next) {
  const aliases = { ...(edited.aliases || {}) };
  const known = new Set(edited.items.map((i) => i.name));
  const items = [...edited.items];
  const folders = [...edited.folders];
  for (const i of next.items) {
    if (known.has(i.name)) continue;
    const key = i.folder.toLowerCase();
    const target = aliases[key] ?? i.folder;
    aliases[key] = target;
    const f = folders.find((x) => sameName(x, target));
    if (!f) folders.push(target);
    items.push({ ...i, folder: f ?? target });
  }
  return { ...next, items, folders, aliases };
}

function el(tag, props = {}, ...kids) {
  const e = Object.assign(document.createElement(tag), props);
  e.append(...kids);
  return e;
}

function applyLabel(plan) {
  const n = plan.items.length;
  const m = visibleFolders(plan).length;
  return `Apply: move ${plural(n, 'image', 'images')} into ${plural(m, 'folder', 'folders')}`;
}

/**
 * Returns the review element.
 * handlers: onApply(plan, onProgress) -> {moved, failed, ...}; onUndo() -> {restored, failed};
 *           onStartOver(); onPhase(name) optional ('review'|'applying'|'done'|'undoing'|'undone').
 */
export function renderReview(initial, { onApply, onUndo, onStartOver, onPhase = () => {} } = {}) {
  let plan = initial.grouped ? withAliases(initial) : initial;
  let phase = 'review';
  let editing = null; // folder being renamed
  let renameError = '';
  let focusAfter = null;
  let dragName = null;
  let result = null;
  let undoResult = null;
  const root = el('div', { className: 'review' });
  const live = el('p', { className: 'sr-only', role: 'status' });
  const readOnly = !plan.grouped;

  const setPhase = (p) => { phase = p; onPhase(p); };
  const busy = () => phase === 'applying' || phase === 'undoing';

  function startOverButton(label = 'Start over') {
    const b = el('button', { className: 'btn', type: 'button', textContent: label, disabled: busy() });
    b.onclick = () => onStartOver?.();
    return b;
  }

  function summaryBlock() {
    const folders = new Set(result.moved.map((m) => m.to.split('/')[0].toLowerCase())).size;
    const box = el('div', { className: 'done' });
    box.append(el('p', { className: 'big', textContent: `${plural(result.moved.length, 'image', 'images')} sorted into ${plural(folders, 'folder', 'folders')}` }));
    if (result.failed.length) {
      box.append(el('p', { textContent: `${plural(result.failed.length, 'image', 'images')} could not be moved and stayed where ${result.failed.length === 1 ? 'it was' : 'they were'}:` }));
      box.append(el('ul', { className: 'fails' }, ...result.failed.map((f) => el('li', { textContent: `${f.name}: ${f.error}` }))));
    }
    const warned = result.moved.filter((m) => m.warning);
    if (warned.length) {
      box.append(el('p', { textContent: `${plural(warned.length, 'image was', 'images were')} moved, but we could not confirm it. Check the folder; Undo will report any that are missing:` }));
      box.append(el('ul', { className: 'fails' }, ...warned.map((m) => el('li', { textContent: m.warning }))));
    }
    const cp = result.cleanupProblems?.length || 0;
    if (cp) box.append(el('p', { className: 'note', textContent: `${plural(cp, 'folder', 'folders')} could not be tidied up. Your images are safe.` }));
    return box;
  }

  function renderDone() {
    root.replaceChildren(live);
    root.append(summaryBlock());
    if (phase === 'undone') {
      const box = el('div', { className: 'done' });
      box.append(el('p', { className: 'big', textContent: `${plural(undoResult.restored, 'image is', 'images are')} back where ${undoResult.restored === 1 ? 'it was' : 'they were'}.` }));
      if (undoResult.failed.length) {
        box.append(el('p', { textContent: `${plural(undoResult.failed.length, 'image', 'images')} could not be put back:` }));
        box.append(el('ul', { className: 'fails' }, ...undoResult.failed.map((f) => el('li', { textContent: `${f.name}: ${f.error}` }))));
      }
      root.replaceChildren(live, box, el('div', { className: 'row' }, startOverButton()));
      return;
    }
    const undoBtn = el('button', { className: 'btn primary', type: 'button', textContent: 'Undo', disabled: busy() || !result.moved.length });
    undoBtn.onclick = async () => {
      setPhase('undoing');
      renderDone();
      let r;
      try {
        r = await onUndo();
      } catch (e) {
        r = { restored: 0, failed: result.moved.map((m) => ({ name: m.from, error: e?.message || 'Undo failed' })) };
      }
      undoResult = r;
      setPhase('undone');
      renderDone();
    };
    const row = el('div', { className: 'row' });
    if (result.moved.length) row.append(undoBtn);
    row.append(startOverButton('Start over (ends Undo)'));
    root.append(row);
    if (phase === 'undoing') root.append(el('p', { className: 'note', textContent: 'Putting your images back…' }));
    else if (result.moved.length) root.append(el('p', { className: 'note', textContent: 'Undo stays available until you start over or close this tab.' }));
  }

  function column(folder) {
    const items = plan.items.filter((i) => i.folder === folder);
    const col = el('section', { className: 'col' });
    col.dataset.folder = folder;
    const head = el('div', { className: 'colhead' });
    if (editing === folder) {
      const input = el('input', { type: 'text', value: folder, autocomplete: 'off', disabled: busy() });
      input.setAttribute('aria-label', `New name for ${folder}`);
      const save = () => {
        try {
          if (busy()) return;
          const next = renameFolder(plan, folder, input.value);
          const resolved = next.items.find((i) => plan.items.find((o) => o.name === i.name)?.folder === folder)?.folder ?? cleanFolderName(input.value);
          plan = next;
          focusAfter = { rename: resolved };
          editing = null; renameError = '';
          live.textContent = `Renamed to ${resolved}.`;
        } catch (e) {
          renameError = e.message;
        }
        render();
      };
      input.onkeydown = (ev) => {
        if (busy()) return;
        if (ev.key === 'Enter') { ev.preventDefault(); save(); }
        if (ev.key === 'Escape') { editing = null; renameError = ''; focusAfter = { rename: folder }; render(); }
      };
      const ok = el('button', { className: 'btn small', type: 'button', textContent: 'Save', disabled: busy() });
      ok.onclick = save;
      const cancel = el('button', { className: 'btn small', type: 'button', textContent: 'Cancel', disabled: busy() });
      cancel.onclick = () => {
        if (busy()) return; editing = null; renameError = ''; focusAfter = { rename: folder }; render(); };
      head.append(input, ok, cancel);
      focusAfter = { input };
      col.append(head);
      if (renameError) col.append(el('p', { className: 'err', role: 'alert', textContent: `${renameError} The name stays "${folder}".` }));
    } else {
      head.append(el('h3', { textContent: `${folder} (${items.length})` }));
      if (!readOnly) {
        const rn = el('button', { className: 'btn small', type: 'button', textContent: 'Rename', disabled: busy() });
        rn.setAttribute('aria-label', `Rename ${folder}`);
        rn.dataset.rename = folder;
        rn.onclick = () => { editing = folder; renameError = ''; render(); };
        head.append(rn);
      }
      col.append(head);
    }
    const grid = el('div', { className: 'thumbs' });
    const targets = visibleFolders(plan);
    if (!targets.some((f) => sameName(f, 'Other'))) targets.push('Other');
    for (const it of items) {
      const cell = el('div', { className: 'thumb' });
      cell.dataset.name = it.name;
      cell.append(el('img', { src: it.thumbUrl, loading: 'lazy', decoding: 'async', alt: it.name, draggable: false }));
      if (!readOnly) {
        cell.draggable = !busy();
        cell.ondragstart = (ev) => {
          dragName = it.name;
          ev.dataTransfer.setData('text/plain', it.name);
          ev.dataTransfer.effectAllowed = 'move';
        };
        cell.ondragend = () => { dragName = null; };
        const sel = el('select', { disabled: busy() });
        sel.setAttribute('aria-label', `Move ${it.name} to…`);
        sel.append(el('option', { value: '', textContent: 'Move to…' }));
        for (const f of targets) if (!sameName(f, folder)) sel.append(el('option', { value: f, textContent: f }));
        sel.onchange = () => {
          if (!sel.value) return;
          plan = moveItem(plan, it.name, sel.value);
          live.textContent = `Moved ${it.name} to ${plan.items.find((x) => x.name === it.name).folder}.`;
          focusAfter = { thumb: it.name };
          render();
        };
        cell.append(sel);
      }
      grid.append(cell);
    }
    col.append(grid);
    if (!readOnly) {
      col.ondragover = (ev) => { if (dragName && !busy()) { ev.preventDefault(); col.classList.add('over'); } };
      col.ondragleave = () => col.classList.remove('over');
      col.ondrop = (ev) => {
        ev.preventDefault();
        col.classList.remove('over');
        const name = dragName || ev.dataTransfer.getData('text/plain');
        dragName = null;
        if (!name || busy()) return;
        const cur = plan.items.find((i) => i.name === name);
        if (!cur || cur.folder === folder) return;
        plan = moveItem(plan, name, folder);
        live.textContent = `Moved ${name} to ${plan.items.find((x) => x.name === name).folder}.`;
        focusAfter = { thumb: name };
        render();
      };
    }
    return col;
  }

  function render() {
    if (phase === 'done' || phase === 'undoing' || phase === 'undone') return renderDone();
    root.replaceChildren(live);
    if (!plan.grouped) {
      root.append(el('p', { textContent: `${plan.looked} of ${plan.total} images looked at — nothing has been moved.` }), el('div', { className: 'row' }, startOverButton()));
      return;
    }
    const cols = el('div', { className: 'cols' }, ...visibleFolders(plan).map(column));
    root.append(cols);
    if (readOnly) {
      root.append(el('div', { className: 'row' }, startOverButton()), el('p', { className: 'note', textContent: 'Nothing has been moved yet.' }));
    } else {
      root.append(el('p', { className: 'hint', textContent: 'Drag a thumbnail to another column to change its category, or use its "Move to…" menu.' }));
      const apply = el('button', { className: 'btn primary', type: 'button', id: 'apply', textContent: applyLabel(plan), disabled: busy() || editing !== null || !plan.items.length });
      apply.onclick = doApply;
      const row = el('div', { className: 'row actions' }, apply, startOverButton());
      root.append(row);
      if (editing !== null) root.append(el('p', { className: 'hint', id: 'rename-hint', textContent: 'Save or cancel the rename first.' }));
      root.append(el('p', { className: 'note', id: 'date-note', textContent: DATE_NOTICE }));
      if (phase === 'applying') {
        root.append(el('progress', { id: 'apply-bar', max: Math.max(1, plan.items.length), value: 0 }), el('p', { id: 'apply-text', role: 'status', textContent: 'Moving…' }));
      } else root.append(el('p', { className: 'note', textContent: 'Nothing has been moved yet.' }));
    }
    if (focusAfter) {
      const f = focusAfter; focusAfter = null;
      if (f.input) f.input.focus?.();
      else if (f.rename) root.querySelector(`[data-rename="${CSS.escape(f.rename)}"]`)?.focus();
      else if (f.thumb) root.querySelector(`.thumb[data-name="${CSS.escape(f.thumb)}"] select`)?.focus();
    }
  }

  async function doApply() {
    if (busy() || editing !== null || !plan.items.length) return;
    const frozen = plan;
    setPhase('applying');
    render();
    const onProgress = ({ done, total }) => {
      const bar = root.querySelector('#apply-bar');
      const text = root.querySelector('#apply-text');
      if (bar) { bar.max = Math.max(1, total); bar.value = done; }
      if (text) text.textContent = `Moved ${done} of ${total}`;
    };
    try {
      result = await onApply(frozen, onProgress);
    } catch (e) {
      result = { moved: [], failed: frozen.items.map((i) => ({ name: i.name, error: e?.message || 'Could not apply' })), createdFolders: [] };
    }
    setPhase('done');
    render();
    root.querySelector('.big')?.setAttribute('tabindex', '-1');
    root.querySelector('.big')?.focus();
  }

  root.getPlan = () => plan;
  render();
  return root;
}
