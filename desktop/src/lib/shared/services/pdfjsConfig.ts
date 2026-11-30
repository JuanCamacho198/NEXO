import * as pdfjsLib from 'pdfjs-dist';

/**
 * Where pdf.js finds its decoders and font data, served under `pdfjs/` by the
 * `pdfjs-assets` Vite plugin. Without `wasmUrl` a JPEG 2000 image fails with
 * `JpxError: OpenJPEG failed to initialize` and paints nothing, so a scanned
 * book renders as white pages and gets a white cover.
 */
export type PdfAssetParams = {
  wasmUrl: string;
  cMapUrl: string;
  cMapPacked: true;
  standardFontDataUrl: string;
  iccUrl: string;
};

export function pdfAssetParams(): PdfAssetParams | Record<string, never> {
  if (typeof document === 'undefined') return {};
  const assetDir = (dir: string): string => new URL(`pdfjs/${dir}/`, document.baseURI).href;
  return {
    wasmUrl: assetDir('wasm'),
    cMapUrl: assetDir('cmaps'),
    cMapPacked: true,
    standardFontDataUrl: assetDir('standard_fonts'),
    iccUrl: assetDir('iccs'),
  };
}

let workerConfigured = false;

export function configurePdfWorker(): void {
  if (workerConfigured) return;
  pdfjsLib.GlobalWorkerOptions.workerSrc = new URL(
    'pdfjs-dist/build/pdf.worker.min.mjs',
    import.meta.url,
  ).toString();
  workerConfigured = true;
}

export function openPdfDocument(data: Uint8Array): pdfjsLib.PDFDocumentLoadingTask {
  configurePdfWorker();
  return pdfjsLib.getDocument({ data, ...pdfAssetParams() });
}
