// Browser file operations for SnapSort (File System Access API).
// This is the only module that touches the visitor's real files. Safety rule:
// a failed step must leave the original where it was.

export const IMAGE_EXT = ['.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp', '.avif'];

const MAX_FOLDER_LENGTH = 40;
const RESERVED = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])$/;

// Must match dev.akanksha.snapsort.sort.FolderNames.clean exactly (ASCII-only classes).
export function cleanFolderName(raw) {
  if (raw == null) return 'Other';
  const edges = (s) => s.replace(/^[ .]+|[ .]+$/g, '');
  let s = String(raw)
    .replace(/[/\\:*?"<>|\x00-\x1F\x7F]/g, ' ')
    .replace(/[ \t\n\r\f\x0B]+/g, ' ')
    .replace(/^ +| +$/g, '');
  s = edges(s);
  const points = Array.from(s);
  if (points.length > MAX_FOLDER_LENGTH) {
    s = edges(points.slice(0, MAX_FOLDER_LENGTH).join(''));
  }
  if (s === '') return 'Other';
  s = s
    .split(' ')
    .map((w) => {
      const [first, ...rest] = Array.from(w);
      return first.toUpperCase() + rest.join('').toLowerCase();
    })
    .join(' ');
  // Windows reserves CON, CON.txt, ...: the part before the first dot decides.
  if (RESERVED.test(s.split('.')[0].replace(/ +$/, '').toLowerCase())) s += ' Files';
  return s;
}

function extOf(name) {
  const i = name.lastIndexOf('.');
  return i > 0 ? name.slice(i).toLowerCase() : '';
}

function errMsg(e) {
  return (e && (e.message || e.name)) || String(e);
}

export async function listImages(dir) {
  const images = [];
  const skipped = [];
  for await (const entry of dir.values()) {
    if (entry.kind !== 'file') continue; // subfolders are ignored
    const ext = extOf(entry.name);
    if (IMAGE_EXT.includes(ext)) {
      images.push({ name: entry.name, handle: entry });
    } else {
      skipped.push({ name: entry.name, reason: ext ? `Unsupported type ${ext}` : 'No file extension' });
    }
  }
  const byName = (a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0);
  images.sort(byName);
  skipped.sort(byName);
  return { images, skipped };
}

async function lowerNames(dir) {
  const names = new Set();
  for await (const name of dir.keys()) names.add(name.toLowerCase());
  return names;
}

// "name.ext" -> "name (1).ext", "name (2).ext"... case-insensitive against what exists.
async function freeName(targetDir, desired) {
  const taken = await lowerNames(targetDir);
  if (!taken.has(desired.toLowerCase())) return desired;
  const dot = desired.lastIndexOf('.');
  const base = dot > 0 ? desired.slice(0, dot) : desired;
  const ext = dot > 0 ? desired.slice(dot) : '';
  for (let n = 1; ; n++) {
    const candidate = `${base} (${n})${ext}`;
    if (!taken.has(candidate.toLowerCase())) return candidate;
  }
}

async function exists(dir, name) {
  try {
    await dir.getFileHandle(name);
    return true;
  } catch (e) {
    if (e && e.name === 'NotFoundError') return false;
    throw e;
  }
}

async function tryRemove(dir, name) {
  try {
    await dir.removeEntry(name);
  } catch (_) {
    /* best effort */
  }
}

// Moves a file into targetDir. parentDir is where the file lives now.
// desiredName defaults to the current name (numbered when taken). Returns the final name. On failure the original stays and any partial copy is removed.
// info.warning is set when move() resolved but the result could not be confirmed (the file did move).
async function relocate(parentDir, fileHandle, targetDir, desiredName, info = {}) {
  const srcName = fileHandle.name;
  const newName = await freeName(targetDir, desiredName || srcName);

  if (typeof fileHandle.move === 'function') {
    let unsupported = false;
    try {
      await fileHandle.move(targetDir, newName);
    } catch (e) {
      if (e instanceof TypeError || (e && e.name === 'NotSupportedError')) unsupported = true;
      else throw e;
    }
    if (!unsupported) {
      // move() resolved. If the source is still there, nothing moved: an error. If the check itself
      // fails or the target is not seen, the file may well have moved: report it (undo covers it).
      let sourceGone;
      let targetThere;
      try {
        sourceGone = !(await exists(parentDir, srcName));
        targetThere = sourceGone && (await exists(targetDir, newName));
      } catch (e) {
        info.warning = `Moved "${srcName}", but could not confirm it (${errMsg(e)})`;
        return newName;
      }
      if (!sourceGone) throw new Error(`Move of "${srcName}" could not be verified`);
      if (!targetThere) info.warning = `Moved "${srcName}", but could not find it in the new folder to confirm`;
      return newName;
    }
  }

  // Fallback: copy -> verify size -> remove original. Never writes to (or removes) a
  // file we did not create: a target that appears or has content is skipped for the next free name.
  const file = await fileHandle.getFile();
  let name = newName;
  for (let attempt = 0; attempt < 5; attempt++) {
    if (attempt > 0 || (await exists(targetDir, name))) name = await freeName(targetDir, desiredName || srcName);
    if (await exists(targetDir, name)) continue;
    const target = await targetDir.getFileHandle(name, { create: true });
    if ((await target.getFile()).size !== 0) continue; // someone else's file: leave it alone
    try {
      await file.stream().pipeTo(await target.createWritable());
      const copied = await target.getFile();
      if (copied.size !== file.size) {
        throw new Error(`Copy of "${srcName}" is incomplete (${copied.size} of ${file.size} bytes)`);
      }
      await parentDir.removeEntry(srcName);
    } catch (e) {
      await tryRemove(targetDir, name);
      throw e;
    }
    return name;
  }
  throw new Error(`Could not find a free name for "${srcName}"`);
}

async function folderHandle(dir, folderName, create) {
  const wanted = cleanFolderName(folderName);
  for await (const entry of dir.values()) {
    if (entry.kind === 'directory' && entry.name.toLowerCase() === wanted.toLowerCase()) return entry;
  }
  return create ? dir.getDirectoryHandle(wanted, { create: true }) : null;
}

export async function moveInto(dir, fileHandle, folderName) {
  const from = fileHandle.name;
  const folder = await folderHandle(dir, folderName, true);
  const info = {};
  const finalName = await relocate(dir, fileHandle, folder, undefined, info);
  return info.warning ? { from, to: `${folder.name}/${finalName}`, warning: info.warning } : { from, to: `${folder.name}/${finalName}` };
}

export async function applyPlan(dir, plan, onProgress) {
  const moved = [];
  const failed = [];
  const before = await lowerNames(dir);
  const touched = new Map(); // lowercase folder name -> display name (folders we may have created)
  for (const item of plan) {
    const folder = cleanFolderName(item.folder);
    if (!before.has(folder.toLowerCase())) touched.set(folder.toLowerCase(), folder);
  }
  let done = 0;
  for (const item of plan) {
    try {
      const handle = await dir.getFileHandle(item.name);
      moved.push(await moveInto(dir, handle, item.folder));
    } catch (e) {
      failed.push({ name: item.name, error: errMsg(e) });
    }
    done++;
    try {
      if (onProgress) onProgress({ done, total: plan.length, name: item.name });
    } catch (_) {
      /* a broken UI callback must never lose the undo log */
    }
  }
  // Folders we created that ended up empty (every move failed) are removed now.
  // Nothing here may throw: files are already moved and the caller needs `moved`.
  const createdFolders = [];
  const cleanupProblems = [];
  for (const [lower, display] of touched) {
    const hasMoved = moved.some((m) => m.to.split('/')[0].toLowerCase() === lower);
    try {
      const f = await folderHandle(dir, display, false);
      if (!f) continue;
      try {
        await dir.removeEntry(f.name); // non-recursive: refuses if it has files
      } catch (_) {
        if (hasMoved) createdFolders.push(f.name);
      }
    } catch (e) {
      cleanupProblems.push({ folder: display, error: errMsg(e) });
      if (hasMoved) createdFolders.push(display);
    }
  }
  return { moved, failed, createdFolders, cleanupProblems };
}

// createdFolders: names the app created during applyPlan; only those are removed (when empty).
export async function undo(dir, moved, createdFolders = []) {
  let restored = 0;
  const failed = [];
  for (const m of [...moved].reverse()) {
    try {
      const slash = m.to.indexOf('/');
      const folder = await dir.getDirectoryHandle(m.to.slice(0, slash));
      const handle = await folder.getFileHandle(m.to.slice(slash + 1));
      await relocate(folder, handle, dir, m.from);
      restored++;
    } catch (e) {
      failed.push({ name: m.from, error: errMsg(e) });
    }
  }
  for (const name of createdFolders) {
    try {
      await dir.removeEntry(name); // refuses when not empty
    } catch (_) {
      /* not empty or already gone: leave it */
    }
  }
  return { restored, failed };
}
