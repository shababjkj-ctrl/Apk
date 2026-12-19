import { useEffect, useState } from 'react';
import QRCode from 'qrcode';
import { Check, Copy, ExternalLink, RefreshCw, Smartphone } from 'lucide-react';
import { copy, type Lang } from '../i18n';

interface QrCodeCardProps {
  roomCode: string;
  targetCount: number;
  lang: Lang;
  onCreateNewRoom: () => void;
  onJoinRoomCode: (code: string) => void;
}

export function QrCodeCard({
  roomCode,
  targetCount,
  lang,
  onCreateNewRoom,
  onJoinRoomCode,
}: QrCodeCardProps) {
  const t = copy[lang];
  const [qrDataUrl, setQrDataUrl] = useState<string>('');
  const [copiedLink, setCopiedLink] = useState(false);
  const [codeInput, setCodeInput] = useState(roomCode);

  useEffect(() => {
    setCodeInput(roomCode);
  }, [roomCode]);

  const targetUrl =
    typeof window !== 'undefined'
      ? `${window.location.origin}/?mode=agent&code=${encodeURIComponent(roomCode)}`
      : '';

  useEffect(() => {
    if (!targetUrl) return;
    let active = true;
    QRCode.toDataURL(targetUrl, {
      width: 240,
      margin: 1,
      color: {
        dark: '#0f172a',
        light: '#ffffff',
      },
    })
      .then((url) => {
        if (active) setQrDataUrl(url);
      })
      .catch(() => {
        if (active) setQrDataUrl('');
      });
    return () => {
      active = false;
    };
  }, [targetUrl]);

  const handleCopyLink = async () => {
    try {
      await navigator.clipboard.writeText(targetUrl);
      setCopiedLink(true);
      window.setTimeout(() => setCopiedLink(false), 1800);
    } catch {
      // Fallback ignored if clipboard blocked
    }
  };

  const handleSubmitCode = (e: React.FormEvent) => {
    e.preventDefault();
    const cleaned = codeInput.trim().toUpperCase().replace(/[^A-Z0-9]/g, '');
    if (cleaned.length >= 4) {
      onJoinRoomCode(cleaned);
    }
  };

  return (
    <section className="rounded-xl border border-slate-200 bg-white p-5">
      <div className="flex items-start justify-between gap-4">
        <div>
          <h2 className="text-base font-semibold text-slate-900">{t.pairingTitle}</h2>
          <p className="mt-1 text-xs leading-relaxed text-slate-600">{t.pairingSubtitle}</p>
        </div>
        <button
          type="button"
          onClick={onCreateNewRoom}
          className="inline-flex min-h-[40px] shrink-0 items-center gap-1.5 rounded-lg border border-slate-200 bg-slate-50 px-3 py-2 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-100 hover:text-slate-900 whitespace-nowrap"
        >
          <RefreshCw className="h-3.5 w-3.5" />
          <span>{t.pairAction}</span>
        </button>
      </div>

      <div className="mt-4 flex flex-col gap-4 sm:flex-row sm:items-center">
        <div className="flex h-36 w-36 shrink-0 items-center justify-center rounded-lg border border-slate-200 bg-white p-2">
          {qrDataUrl ? (
            <img
              src={qrDataUrl}
              alt={`QR pairing code ${roomCode}`}
              referrerPolicy="no-referrer"
              className="h-full w-full object-contain"
            />
          ) : (
            <Smartphone className="h-8 w-8 text-slate-300" />
          )}
        </div>

        <div className="min-w-0 flex-1 space-y-3">
          <div>
            <div className="text-xs font-medium text-slate-500">{t.roomCodeLabel}</div>
            <div className="mt-1 flex items-center gap-3">
              <span className="font-mono text-2xl font-bold tracking-widest text-slate-900 tabular-nums">
                {roomCode}
              </span>
              <span className="text-xs text-slate-500">
                <span aria-hidden="true">· </span>
                <span className={targetCount > 0 ? 'font-medium text-emerald-700' : 'text-amber-700'}>
                  {targetCount > 0 ? `${targetCount} ${t.statusConnected}` : t.statusWaiting}
                </span>
              </span>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={handleCopyLink}
              className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg bg-slate-900 px-3.5 py-2 text-xs font-medium text-white transition-colors hover:bg-slate-800 whitespace-nowrap shrink-0"
            >
              {copiedLink ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
              <span>{copiedLink ? t.copied : t.copyLink}</span>
            </button>
            <a
              href={targetUrl}
              target="_blank"
              rel="noreferrer"
              className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3.5 py-2 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-50 whitespace-nowrap shrink-0"
            >
              <ExternalLink className="h-3.5 w-3.5" />
              <span>{t.navAgent}</span>
            </a>
          </div>

          <form onSubmit={handleSubmitCode} className="flex items-center gap-2 pt-1">
            <input
              type="text"
              value={codeInput}
              onChange={(e) => setCodeInput(e.target.value.toUpperCase())}
              maxLength={8}
              aria-label={t.roomCodeLabel}
              className="h-10 w-32 rounded-lg border border-slate-200 bg-slate-50 px-3 font-mono text-sm font-medium uppercase tracking-wider text-slate-900 focus:border-sky-600 focus:bg-white focus:outline-none"
            />
            <button
              type="submit"
              className="inline-flex h-10 items-center rounded-lg border border-slate-200 bg-white px-3 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-50 whitespace-nowrap shrink-0"
            >
              {t.joinRoom}
            </button>
          </form>
        </div>
      </div>
    </section>
  );
}
