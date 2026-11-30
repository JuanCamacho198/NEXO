// Starts the PDF.js worker while the module graph is still loading, so its ~1.3 MB
// parse overlaps viewer.js's imports instead of following them. A classic external
// script because the viewer's CSP (`script-src 'self'`) refuses inline scripts.
// viewer.js hands this worker to GlobalWorkerOptions.workerPort and falls back to
// workerSrc when it is missing.
try {
  window.nexoEarlyWorker = new Worker('build/pdf.worker.min.mjs', { type: 'module' });
} catch (e) {}
