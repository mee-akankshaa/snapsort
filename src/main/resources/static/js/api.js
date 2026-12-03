// Thin wrappers around the SnapSort server API. All errors surface as ApiError.
export class ApiError extends Error {
  constructor({ status, kind = null, detail = '', retryAfter = null }) {
    super(detail || `Request failed (${status})`);
    this.name = 'ApiError';
    this.status = status;
    this.kind = kind; // VISITOR_DAILY | VISITOR_RATE | GLOBAL_DAILY | GLOBAL_BUSY on 429
    this.detail = detail;
    this.retryAfter = retryAfter; // seconds, from the Retry-After header
  }
}

async function call(path, options) {
  let res;
  try {
    res = await fetch(path, options);
  } catch {
    throw new ApiError({ status: 0, detail: "Couldn't reach the server. Check your connection and try again." });
  }
  if (!res.ok) {
    let body = {};
    try { body = await res.json(); } catch { /* not JSON */ }
    const ra = parseInt(res.headers.get('Retry-After') ?? '', 10);
    throw new ApiError({
      status: res.status,
      kind: body.kind ?? null,
      detail: body.detail || body.title || '',
      retryAfter: Number.isFinite(ra) ? ra : null,
    });
  }
  return res.json();
}

function toBase64(bytes) {
  let s = '';
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(s);
}

const post = (path, body) => call(path, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body),
});

/** mode: 'CATEGORIES' | 'LABELS'; thumbs: [{id, jpeg: Uint8Array}] -> {items, remainingToday} */
export function classify(mode, categories, thumbs) {
  return post('/api/classify', {
    mode,
    categories,
    images: thumbs.map((t) => ({ id: t.id, jpegBase64: toBase64(t.jpeg) })),
  });
}

/** labelCounts: [{label, count}] -> {folders, labelToFolder} */
export const group = (labelCounts) => post('/api/group', { labels: labelCounts });

/** -> {remainingToday} */
export const limits = () => call('/api/limits');
