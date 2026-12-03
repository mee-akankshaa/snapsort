// Small JPEG previews: longest side 384 px, at most 100 KB. Originals never leave the browser.
const MAX_SIDE = 384;
const MAX_BYTES = 100 * 1000;
const QUALITIES = [0.8, 0.7, 0.6, 0.5, 0.4, 0.3, 0.2];

async function encode(bitmap, scale) {
  const w = Math.max(1, Math.round(bitmap.width * scale));
  const h = Math.max(1, Math.round(bitmap.height * scale));
  const canvas = new OffscreenCanvas(w, h);
  const ctx = canvas.getContext('2d');
  ctx.fillStyle = '#fff'; // JPEG has no alpha; transparent PNGs would turn black
  ctx.fillRect(0, 0, w, h);
  ctx.drawImage(bitmap, 0, 0, w, h);
  let last = null;
  for (const quality of QUALITIES) {
    const blob = await canvas.convertToBlob({ type: 'image/jpeg', quality });
    last = new Uint8Array(await blob.arrayBuffer());
    if (last.length <= MAX_BYTES) return last;
  }
  return last.length <= MAX_BYTES ? last : null;
}

/** File -> JPEG bytes (Uint8Array). Throws if the browser can't decode the file. */
export async function makeThumb(file) {
  const bitmap = await createImageBitmap(file); // rejects for undecodable files
  try {
    let scale = Math.min(1, MAX_SIDE / Math.max(bitmap.width, bitmap.height));
    for (let attempt = 0; attempt < 4; attempt++) {
      const out = await encode(bitmap, scale);
      if (out) return out;
      scale *= 0.75;
    }
    throw new Error('thumbnail too large');
  } finally {
    bitmap.close();
  }
}
