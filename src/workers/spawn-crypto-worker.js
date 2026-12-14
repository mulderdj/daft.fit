// @ts-check
/**
 * Spawns a fresh module Worker for CPU/memory-heavy crypto and .fit parsing,
 * or returns null when running in Node/SSR/non-worker environments.
 * Isolated here so Jest can map this helper without `import.meta.url` transform issues.
 * @returns {Worker | null}
 */
export function spawnCryptoWorker() {
  if (typeof Worker !== 'function') return null;
  try {
    return new Worker(new URL('./crypto-worker.js', import.meta.url), { type: 'module' });
  } catch {
    return null;
  }
}
