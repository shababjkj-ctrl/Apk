import JSZip from 'jszip';

const RAW_PROJECT_FILES = import.meta.glob(
  [
    '/index.html',
    '/package.json',
    '/tsconfig.json',
    '/vite.config.ts',
    '/metadata.json',
    '/capacitor.config.json',
    '/server.ts',
    '/.env.example',
    '/public/manifest.webmanifest',
    '/.github/workflows/build-apk.yml',
    '/android-keyboard/**/*.kt',
    '/android-keyboard/**/*.kts',
    '/android-keyboard/**/*.xml',
    '/android-keyboard/**/*.properties',
    '/android-keyboard/app/proguard-rules.pro',
    '/src/**/*.ts',
    '/src/**/*.tsx',
    '/src/**/*.css',
  ],
  { query: '?raw', import: 'default', eager: true }
) as Record<string, string>;

function triggerBlobDownload(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  window.setTimeout(() => URL.revokeObjectURL(url), 1500);
}

async function isValidZipBlob(blob: Blob): Promise<boolean> {
  if (blob.size < 4) return false;
  const header = new Uint8Array(await blob.slice(0, 2).arrayBuffer());
  // Valid ZIP files always start with 'PK' (0x50, 0x4B)
  return header[0] === 0x50 && header[1] === 0x4b;
}

async function buildClientFallbackZip(): Promise<Blob> {
  const zip = new JSZip();
  for (const [absPath, content] of Object.entries(RAW_PROJECT_FILES)) {
    const cleanPath = absPath.startsWith('/') ? absPath.slice(1) : absPath;
    zip.file(cleanPath, content);
  }
  return zip.generateAsync({
    type: 'blob',
    compression: 'DEFLATE',
    compressionOptions: { level: 6 },
  });
}

export async function downloadProjectZip(): Promise<void> {
  const filename = 'keyforge-lab-apk-project.zip';

  try {
    const res = await fetch('/api/export/zip', { cache: 'no-store' });
    const contentType = res.headers.get('content-type') ?? '';
    if (res.ok && contentType.includes('zip')) {
      const serverBlob = await res.blob();
      if (await isValidZipBlob(serverBlob)) {
        triggerBlobDownload(serverBlob, filename);
        return;
      }
    }
  } catch {
    // Fall back to client-side ZIP generation
  }

  const clientBlob = await buildClientFallbackZip();
  triggerBlobDownload(clientBlob, filename);
}
