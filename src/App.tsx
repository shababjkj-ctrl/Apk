import { useCallback, useEffect, useState } from 'react';
import { Download } from 'lucide-react';
import { ControllerConsole } from './components/ControllerConsole';
import { TargetAgentView } from './components/TargetAgentView';
import { TelegramBotPanel } from './components/TelegramBotPanel';
import { WebhookGuide } from './components/WebhookGuide';
import { useRelaySocket } from './hooks/useRelaySocket';
import { copy, type Lang } from './i18n';
import { downloadApkZip } from './utils/downloadApkZip';

type ViewMode = 'controller' | 'agent' | 'split' | 'telegram' | 'webhook';

const STORAGE_ROOM_KEY = 'duralink_room_code';
const STORAGE_LANG_KEY = 'duralink_lang';

function generateLocalCode(): string {
  const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  let out = '';
  for (let i = 0; i < 6; i++) {
    out += alphabet[Math.floor(Math.random() * alphabet.length)];
  }
  return out;
}

function getInitialUrlState(): { mode: ViewMode; code: string } {
  if (typeof window === 'undefined') {
    return { mode: 'controller', code: 'DURALINK' };
  }
  const params = new URLSearchParams(window.location.search);
  const urlMode = params.get('mode');
  const urlCode = params.get('code')?.toUpperCase().replace(/[^A-Z0-9]/g, '');

  const savedCode = localStorage.getItem(STORAGE_ROOM_KEY) || '';
  const code =
    urlCode && urlCode.length >= 4
      ? urlCode
      : savedCode && savedCode.length >= 4
      ? savedCode
      : 'DURALINK';

  localStorage.setItem(STORAGE_ROOM_KEY, code);

  if (urlMode === 'agent') return { mode: 'agent', code };
  if (urlMode === 'split') return { mode: 'split', code };
  if (urlMode === 'telegram') return { mode: 'telegram', code };
  if (urlMode === 'webhook') return { mode: 'webhook', code };
  return { mode: 'controller', code };
}

export default function App() {
  const initial = getInitialUrlState();
  const [viewMode, setViewMode] = useState<ViewMode>(initial.mode);
  const [roomCode, setRoomCode] = useState<string>(initial.code);
  const [lang, setLang] = useState<Lang>(() => {
    if (typeof window !== 'undefined') {
      const saved = localStorage.getItem(STORAGE_LANG_KEY);
      if (saved === 'en' || saved === 'bn') return saved;
    }
    return 'bn';
  });

  const [downloadingZip, setDownloadingZip] = useState(false);

  const t = copy[lang];

  const handleDownloadZip = useCallback(async () => {
    if (downloadingZip) return;
    setDownloadingZip(true);
    try {
      await downloadApkZip();
    } finally {
      setDownloadingZip(false);
    }
  }, [downloadingZip]);

  useEffect(() => {
    localStorage.setItem(STORAGE_LANG_KEY, lang);
  }, [lang]);

  useEffect(() => {
    localStorage.setItem(STORAGE_ROOM_KEY, roomCode);
  }, [roomCode]);

  const handleCreateNewRoom = useCallback(async () => {
    try {
      const res = await fetch('/api/rooms', { method: 'POST' });
      if (res.ok) {
        const data = (await res.json()) as { roomCode: string };
        setRoomCode(data.roomCode);
        return;
      }
    } catch {
      // Fallback to local code generation if offline
    }
    setRoomCode(generateLocalCode());
  }, []);

  const handleJoinRoomCode = useCallback((code: string) => {
    const cleaned = code.trim().toUpperCase().replace(/[^A-Z0-9]/g, '');
    if (cleaned.length >= 4) {
      setRoomCode(cleaned);
    }
  }, []);

  // Controller WebSocket stays active whenever viewing controller, split, or webhook
  const controllerRelay = useRelaySocket({
    roomCode,
    role: 'controller',
    deviceName: 'DuraLink Console',
    enabled: viewMode !== 'agent',
  });

  return (
    <div className="min-h-screen bg-slate-50 text-slate-900">
      {/* Strict 3-Zone Top Bar Contract */}
      <header className="border-b border-slate-200 bg-white">
        <div className="mx-auto flex max-w-7xl items-center justify-between gap-8 px-4 py-3.5 sm:px-6">
          <a
            href="/"
            onClick={(e) => {
              e.preventDefault();
              setViewMode('controller');
            }}
            className="font-display text-xl font-bold tracking-tight text-slate-900 whitespace-nowrap shrink-0"
          >
            {t.brand}
          </a>

          <nav className="hidden md:flex items-center gap-6 text-sm font-medium text-slate-600">
            <button
              type="button"
              onClick={() => setViewMode('controller')}
              className={`hover:text-slate-900 hover:underline underline-offset-4 transition-colors whitespace-nowrap shrink-0 ${
                viewMode === 'controller' ? 'text-slate-900 underline' : ''
              }`}
            >
              {t.navController}
            </button>
            <button
              type="button"
              onClick={() => setViewMode('agent')}
              className={`hover:text-slate-900 hover:underline underline-offset-4 transition-colors whitespace-nowrap shrink-0 ${
                viewMode === 'agent' ? 'text-slate-900 underline' : ''
              }`}
            >
              {t.navAgent}
            </button>
            <button
              type="button"
              onClick={() => setViewMode('split')}
              className={`hover:text-slate-900 hover:underline underline-offset-4 transition-colors whitespace-nowrap shrink-0 ${
                viewMode === 'split' ? 'text-slate-900 underline' : ''
              }`}
            >
              {t.modeSplit}
            </button>
            <button
              type="button"
              onClick={() => setViewMode('telegram')}
              className={`hover:text-slate-900 hover:underline underline-offset-4 transition-colors whitespace-nowrap shrink-0 ${
                viewMode === 'telegram' ? 'text-slate-900 underline' : ''
              }`}
            >
              {t.navTelegram}
            </button>
            <button
              type="button"
              onClick={() => setViewMode('webhook')}
              className={`hover:text-slate-900 hover:underline underline-offset-4 transition-colors whitespace-nowrap shrink-0 ${
                viewMode === 'webhook' ? 'text-slate-900 underline' : ''
              }`}
            >
              {t.navWebhook}
            </button>
          </nav>

          <div className="shrink-0">
            <button
              type="button"
              onClick={handleCreateNewRoom}
              className="rounded-lg bg-slate-900 px-4 py-2 text-xs font-medium text-white transition-colors hover:bg-slate-800 whitespace-nowrap shrink-0"
            >
              {t.pairAction}
            </button>
          </div>
        </div>
      </header>

      {/* Workspace Toolbar */}
      <div className="border-b border-slate-200/80 bg-slate-50">
        <div className="mx-auto flex max-w-7xl flex-wrap items-center justify-between gap-3 px-4 py-3 sm:px-6">
          <div className="flex flex-wrap items-center gap-1 rounded-lg bg-slate-200/70 p-1">
            <button
              type="button"
              onClick={() => setViewMode('controller')}
              className={`min-h-[36px] rounded-md px-3 py-1.5 text-xs font-medium transition-colors whitespace-nowrap shrink-0 ${
                viewMode === 'controller'
                  ? 'bg-white text-slate-900 shadow-xs'
                  : 'text-slate-600 hover:text-slate-900'
              }`}
            >
              {t.modeController}
            </button>
            <button
              type="button"
              onClick={() => setViewMode('agent')}
              className={`min-h-[36px] rounded-md px-3 py-1.5 text-xs font-medium transition-colors whitespace-nowrap shrink-0 ${
                viewMode === 'agent'
                  ? 'bg-white text-slate-900 shadow-xs'
                  : 'text-slate-600 hover:text-slate-900'
              }`}
            >
              {t.modeAgent}
            </button>
            <button
              type="button"
              onClick={() => setViewMode('split')}
              className={`min-h-[36px] rounded-md px-3 py-1.5 text-xs font-medium transition-colors whitespace-nowrap shrink-0 ${
                viewMode === 'split'
                  ? 'bg-white text-slate-900 shadow-xs'
                  : 'text-slate-600 hover:text-slate-900'
              }`}
            >
              {t.modeSplit}
            </button>
            <button
              type="button"
              onClick={() => setViewMode('telegram')}
              className={`min-h-[36px] rounded-md px-3 py-1.5 text-xs font-medium transition-colors whitespace-nowrap shrink-0 ${
                viewMode === 'telegram'
                  ? 'bg-white text-slate-900 shadow-xs'
                  : 'text-slate-600 hover:text-slate-900'
              }`}
            >
              {t.navTelegram}
            </button>
          </div>

          <div className="flex flex-wrap items-center gap-3">
            <button
              type="button"
              disabled={downloadingZip}
              onClick={() => void handleDownloadZip()}
              className="inline-flex min-h-[34px] items-center gap-1.5 rounded-lg bg-slate-900 px-3 py-1.5 text-xs font-medium text-white hover:bg-slate-800 disabled:opacity-60 whitespace-nowrap shrink-0"
            >
              <Download className="h-3.5 w-3.5" />
              <span>
                {downloadingZip
                  ? lang === 'bn'
                    ? 'ডাউনলোড হচ্ছে...'
                    : 'Downloading...'
                  : lang === 'bn'
                  ? 'পুরো প্রজেক্ট (.zip)'
                  : 'Full Project (.zip)'}
              </span>
            </button>

            <div className="hidden sm:flex items-center gap-2 text-xs text-slate-600">
              <span>{t.roomCodeLabel}:</span>
              <span className="font-mono font-bold tracking-wider text-slate-900 tabular-nums">
                {roomCode}
              </span>
              <span aria-hidden="true">·</span>
              <span
                className={
                  controllerRelay.socketStatus === 'open'
                    ? 'font-medium text-emerald-700'
                    : 'text-amber-700'
                }
              >
                {controllerRelay.socketStatus === 'open' ? 'Relay Online' : 'Connecting'}
              </span>
            </div>

            <div className="flex items-center gap-1 rounded-lg bg-slate-200/70 p-1">
              <button
                type="button"
                onClick={() => setLang('bn')}
                className={`min-h-[32px] rounded-md px-2.5 py-1 text-xs font-medium transition-colors whitespace-nowrap shrink-0 ${
                  lang === 'bn'
                    ? 'bg-white text-slate-900 shadow-xs'
                    : 'text-slate-600 hover:text-slate-900'
                }`}
              >
                বাংলা
              </button>
              <button
                type="button"
                onClick={() => setLang('en')}
                className={`min-h-[32px] rounded-md px-2.5 py-1 text-xs font-medium transition-colors whitespace-nowrap shrink-0 ${
                  lang === 'en'
                    ? 'bg-white text-slate-900 shadow-xs'
                    : 'text-slate-600 hover:text-slate-900'
                }`}
              >
                EN
              </button>
            </div>
          </div>
        </div>
      </div>

      {/* Main Content */}
      <main className="mx-auto max-w-7xl px-4 py-6 sm:px-6">
        {viewMode === 'controller' && (
          <ControllerConsole
            roomCode={roomCode}
            lang={lang}
            relay={controllerRelay}
            sendCommand={controllerRelay.sendCommand}
            onCreateNewRoom={handleCreateNewRoom}
            onJoinRoomCode={handleJoinRoomCode}
          />
        )}

        {viewMode === 'agent' && (
          <div className="py-2">
            <TargetAgentView roomCode={roomCode} lang={lang} />
          </div>
        )}

        {viewMode === 'split' && (
          <div className="grid grid-cols-1 gap-6 xl:grid-cols-12">
            <div className="xl:col-span-8">
              <ControllerConsole
                roomCode={roomCode}
                lang={lang}
                relay={controllerRelay}
                sendCommand={controllerRelay.sendCommand}
                onCreateNewRoom={handleCreateNewRoom}
                onJoinRoomCode={handleJoinRoomCode}
              />
            </div>
            <div className="xl:col-span-4">
              <div className="xl:sticky xl:top-6">
                <TargetAgentView roomCode={roomCode} lang={lang} compact />
              </div>
            </div>
          </div>
        )}

        {viewMode === 'telegram' && <TelegramBotPanel roomCode={roomCode} lang={lang} />}

        {viewMode === 'webhook' && <WebhookGuide roomCode={roomCode} lang={lang} />}
      </main>
    </div>
  );
}
