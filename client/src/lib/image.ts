/** A picture the profile photo or shop logo can be made from: PNG, JPG or WebP, under 15 MB. Throws why not. */
export function checkImage(file: File) {
  if (!/^image\/(png|jpe?g|webp)$/.test(file.type)) {
    throw new Error('Use a PNG, JPG or WebP image.');
  }
  if (file.size > 15 * 1024 * 1024) throw new Error('That image is too large. Pick one under 15 MB.');
}

/**
 * Shrinks an image in the browser before upload, so phones on mobile data send
 * a small file. `square` centre-crops (profile photos); otherwise the whole
 * image is kept and fitted inside `max` × `max` (logos are often wide).
 * Output is WebP where the browser can encode it, else PNG (keeps transparency).
 */
export async function prepareImage(file: File, { max, square }: { max: number; square: boolean }): Promise<File> {
  checkImage(file);

  const bitmap = await loadBitmap(file);
  const sw = bitmap.width;
  const sh = bitmap.height;
  let sx = 0, sy = 0, cw = sw, ch = sh;
  if (square) {
    const side = Math.min(sw, sh);
    sx = (sw - side) / 2;
    sy = (sh - side) / 2;
    cw = ch = side;
  }
  const scale = Math.min(1, max / Math.max(cw, ch));
  const w = Math.max(1, Math.round(cw * scale));
  const h = Math.max(1, Math.round(ch * scale));

  const canvas = document.createElement('canvas');
  canvas.width = w;
  canvas.height = h;
  const ctx = canvas.getContext('2d');
  if (!ctx) throw new Error("Couldn't process the image.");
  ctx.imageSmoothingQuality = 'high';
  ctx.drawImage(bitmap, sx, sy, cw, ch, 0, 0, w, h);
  if ('close' in bitmap) (bitmap as ImageBitmap).close();

  let blob = await toBlob(canvas, 'image/webp', 0.88);
  if (!blob || blob.type !== 'image/webp') blob = await toBlob(canvas, 'image/png');
  if (!blob) throw new Error("Couldn't process the image.");
  const ext = blob.type === 'image/webp' ? 'webp' : 'png';
  return new File([blob], `image.${ext}`, { type: blob.type });
}

/**
 * The shop logo cut from the crop window's square (lib/logoCrop sourceSquare, in the photo's pixels),
 * as an `out` × `out` picture on white: where the square reaches past the photo, it's white. WebP where
 * the browser can make it, else PNG.
 */
export async function cropSquare(photo: ImageBitmap | HTMLImageElement, square: { x: number; y: number; size: number }, out: number): Promise<File> {
  const canvas = document.createElement('canvas');
  canvas.width = out;
  canvas.height = out;
  drawSquare(canvas, photo, square);
  let blob = await toBlob(canvas, 'image/webp', 0.9);
  if (!blob || blob.type !== 'image/webp') blob = await toBlob(canvas, 'image/png');
  if (!blob) throw new Error("Couldn't process the image.");
  const ext = blob.type === 'image/webp' ? 'webp' : 'png';
  return new File([blob], `logo.${ext}`, { type: blob.type });
}

/** Draws the square of the photo filling `canvas`, on white (also the crop window's live previews). */
export function drawSquare(canvas: HTMLCanvasElement, photo: ImageBitmap | HTMLImageElement, square: { x: number; y: number; size: number }) {
  const ctx = canvas.getContext('2d');
  if (!ctx) throw new Error("Couldn't process the image.");
  const n = canvas.width;
  ctx.fillStyle = '#ffffff';
  ctx.fillRect(0, 0, n, n);
  ctx.imageSmoothingQuality = 'high';
  ctx.drawImage(photo, square.x, square.y, square.size, square.size, 0, 0, n, n);
}

/** The picture, decoded once (turned the way the camera held it). */
export async function loadBitmap(file: File): Promise<ImageBitmap | HTMLImageElement> {
  if ('createImageBitmap' in window) {
    try {
      return await createImageBitmap(file, { imageOrientation: 'from-image' });
    } catch { /* fall through to <img> */ }
  }
  const url = URL.createObjectURL(file);
  try {
    const img = new Image();
    img.src = url;
    await img.decode();
    return img;
  } catch {
    throw new Error("Couldn't read that image.");
  } finally {
    URL.revokeObjectURL(url);
  }
}

function toBlob(canvas: HTMLCanvasElement, type: string, quality?: number) {
  return new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, type, quality));
}

/**
 * A phone photo for the AI to read (a bill, a dues register): shrunk so its long side is at most
 * `maxSide`, as a JPG on white, so a 4 MB photo goes up as a few hundred KB on mobile data. A small
 * JPG goes as it is. Null when this browser can't open the photo (HEIC on desktop Chrome): the
 * caller decides whether to send it as it is.
 */
export async function shrinkPhoto(file: File, maxSide: number): Promise<File | null> {
  let bitmap: ImageBitmap;
  try {
    bitmap = await createImageBitmap(file, { imageOrientation: 'from-image' });
  } catch {
    return null;
  }
  const scale = Math.min(1, maxSide / Math.max(bitmap.width, bitmap.height));
  if (scale === 1 && file.type === 'image/jpeg' && file.size <= 3 * 1024 * 1024) {
    bitmap.close();
    return file;
  }
  const canvas = document.createElement('canvas');
  canvas.width = Math.max(1, Math.round(bitmap.width * scale));
  canvas.height = Math.max(1, Math.round(bitmap.height * scale));
  const ctx = canvas.getContext('2d');
  if (!ctx) {
    bitmap.close();
    return file;
  }
  ctx.fillStyle = '#ffffff';
  ctx.fillRect(0, 0, canvas.width, canvas.height);
  ctx.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
  bitmap.close();
  const blob = await toBlob(canvas, 'image/jpeg', 0.9);
  if (!blob) return file;
  return new File([blob], file.name.replace(/\.[^.]+$/, '') + '.jpg', { type: 'image/jpeg' });
}
