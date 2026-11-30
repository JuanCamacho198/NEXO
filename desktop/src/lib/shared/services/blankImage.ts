const NEAR_WHITE = 245;

/** True when every visible pixel of RGBA `data` is near-white: nothing was painted. */
export function isBlankPixels(data: Uint8ClampedArray): boolean {
  for (let i = 0; i < data.length; i += 4) {
    if (data[i + 3] === 0) continue;
    if (data[i] < NEAR_WHITE || data[i + 1] < NEAR_WHITE || data[i + 2] < NEAR_WHITE) return false;
  }
  return true;
}

export function isBlankCanvas(canvas: HTMLCanvasElement): boolean {
  const ctx = canvas.getContext('2d');
  if (!ctx || canvas.width === 0 || canvas.height === 0) return false;
  return isBlankPixels(ctx.getImageData(0, 0, canvas.width, canvas.height).data);
}

const PROBE_SIZE = 48;

/** Decodes encoded image bytes and reports whether the picture is blank. False when undecodable. */
export async function isBlankImageBytes(bytes: Uint8Array): Promise<boolean> {
  if (typeof createImageBitmap !== 'function' || typeof document === 'undefined') return false;
  try {
    const bitmap = await createImageBitmap(new Blob([bytes as BlobPart]));
    const canvas = document.createElement('canvas');
    canvas.width = PROBE_SIZE;
    canvas.height = PROBE_SIZE;
    const ctx = canvas.getContext('2d');
    if (!ctx) return false;
    ctx.drawImage(bitmap, 0, 0, PROBE_SIZE, PROBE_SIZE);
    bitmap.close();
    return isBlankPixels(ctx.getImageData(0, 0, PROBE_SIZE, PROBE_SIZE).data);
  } catch {
    return false;
  }
}
