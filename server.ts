import 'dotenv/config';
import express from 'express';
import fs from 'fs';
import path from 'path';
import { fileURLToPath } from 'url';
import { GoogleGenAI } from '@google/genai';
import JSZip from 'jszip';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const PORT = Number(process.env.PORT) || 3000;
const isProd = process.env.NODE_ENV === 'production';

const ZIP_IGNORED_DIRS = new Set(['node_modules', 'dist', '.git', '.aistudio', '.vite']);
const ZIP_IGNORED_FILES = new Set(['.env', '.env.local', '.DS_Store']);

function addDirectoryToZip(zip: JSZip, rootDir: string, currentDir: string) {
  const entries = fs.readdirSync(currentDir, { withFileTypes: true });
  for (const entry of entries) {
    if (entry.isDirectory()) {
      if (ZIP_IGNORED_DIRS.has(entry.name)) continue;
      addDirectoryToZip(zip, rootDir, path.join(currentDir, entry.name));
    } else if (entry.isFile()) {
      if (ZIP_IGNORED_FILES.has(entry.name)) continue;
      const fullPath = path.join(currentDir, entry.name);
      const relPath = path.relative(rootDir, fullPath).split(path.sep).join('/');
      const data = fs.readFileSync(fullPath);
      zip.file(relPath, data);
    }
  }
}

function getGeminiClient(): GoogleGenAI {
  const apiKey = process.env.GEMINI_API_KEY;
  if (!apiKey) {
    throw new Error('MISSING_API_KEY');
  }
  return new GoogleGenAI({
    apiKey,
    httpOptions: { headers: { 'User-Agent': 'aistudio-build' } },
  });
}

async function startServer() {
  const app = express();
  app.use(express.json({ limit: '1mb' }));

  // Export complete APK-ready project ZIP
  app.get('/api/export/zip', async (_req, res) => {
    try {
      const zip = new JSZip();
      addDirectoryToZip(zip, __dirname, __dirname);
      const buffer = await zip.generateAsync({
        type: 'nodebuffer',
        compression: 'DEFLATE',
        compressionOptions: { level: 6 },
      });
      res.setHeader('Content-Type', 'application/zip');
      res.setHeader('Content-Disposition', 'attachment; filename="keyforge-lab-apk-project.zip"');
      res.setHeader('Content-Length', String(buffer.length));
      res.send(buffer);
    } catch {
      res.status(500).json({ error: 'Failed to generate project ZIP archive.' });
    }
  });

  // Server-side Gemini Interactions API endpoint
  app.post('/api/ai/ask', async (req, res) => {
    const rawPrompt = typeof req.body?.prompt === 'string' ? req.body.prompt.trim() : '';
    const mode = typeof req.body?.mode === 'string' ? req.body.mode : 'ask';
    const contextText = typeof req.body?.contextText === 'string' ? req.body.contextText.slice(0, 4000) : '';

    if (!rawPrompt && mode === 'ask') {
      res.status(400).json({ error: 'Please enter a question for the AI assistant.' });
      return;
    }

    let finalInput = rawPrompt;
    if (mode === 'polish' && contextText) {
      finalInput = `Fix grammar, spelling, and clarity for the following text (keep its original language, whether Bengali or English, and return only the improved text):\n\n${contextText}`;
    } else if (mode === 'translate' && contextText) {
      finalInput = `If the following text is in Bengali, translate it cleanly to natural English. If it is in English, translate it cleanly to natural Bengali. Return only the translated text:\n\n${contextText}`;
    } else if (mode === 'reply' && contextText) {
      finalInput = `Write a concise, polite reply to the following message (in the same language as the message):\n\n${contextText}`;
    } else if (contextText && rawPrompt) {
      finalInput = `Context from keyboard scratchpad:\n${contextText}\n\nUser request:\n${rawPrompt}`;
    }

    try {
      const ai = getGeminiClient();
      const interaction = await ai.interactions.create({
        model: 'gemini-helium',
        input: finalInput,
        system_instruction:
          'You are an inline smart keyboard assistant. Answer clearly, concisely, and accurately in Bengali or English matching the user prompt.',
        store: false,
      });

      const answer = interaction.output_text?.trim();
      if (!answer) {
        res.status(502).json({ error: 'AI returned an empty response. Please try again.' });
        return;
      }

      res.json({ answer });
    } catch (err: unknown) {
      const message = err instanceof Error ? err.message : String(err);
      if (message === 'MISSING_API_KEY') {
        res.status(503).json({
          error:
            'Gemini API key is not configured yet. Please add GEMINI_API_KEY in Settings > Secrets.',
        });
        return;
      }
      if (message.includes('403') || message.includes('PERMISSION_DENIED') || message.includes('API_KEY_INVALID')) {
        res.status(403).json({
          error: 'API key was rejected. Please verify GEMINI_API_KEY in Settings > Secrets.',
        });
        return;
      }
      if (message.includes('429') || message.includes('RESOURCE_EXHAUSTED')) {
        res.status(429).json({
          error: 'Rate limit reached. Please wait a moment or check your API quota in Settings > Secrets.',
        });
        return;
      }
      res.status(500).json({ error: 'Failed to reach AI service. Please try again.' });
    }
  });

  if (!isProd) {
    const { createServer: createViteServer } = await import('vite');
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  } else {
    const distDir = path.resolve(__dirname, 'dist');
    app.use(express.static(distDir));
    app.get('*', (_req, res) => {
      const indexPath = path.join(distDir, 'index.html');
      if (fs.existsSync(indexPath)) {
        res.sendFile(indexPath);
      } else {
        res.status(404).send('Build output not found.');
      }
    });
  }

  app.listen(PORT, '0.0.0.0', () => {
    console.log(`KeyForge Lab server listening on port ${PORT}`);
  });
}

startServer().catch((err) => {
  console.error('Failed to start server:', err);
  process.exit(1);
});
