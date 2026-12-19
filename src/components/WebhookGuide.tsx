import { useState } from 'react';
import { Check, Copy, Terminal } from 'lucide-react';
import { copy, type Lang } from '../i18n';

interface WebhookGuideProps {
  roomCode: string;
  lang: Lang;
}

export function WebhookGuide({ roomCode, lang }: WebhookGuideProps) {
  const t = copy[lang];
  const [copiedCurl, setCopiedCurl] = useState(false);

  const origin = typeof window !== 'undefined' ? window.location.origin : 'https://your-app-url';
  const endpoint = `${origin}/api/rooms/${roomCode}/command`;

  const curlExample = `curl -X POST "${endpoint}" \\
  -H "Content-Type: application/json" \\
  -d '{"action":"speak_tts","payload":{"text":"Alert from remote automation"}}'`;

  const handleCopy = async () => {
    try {
      await navigator.clipboard.writeText(curlExample);
      setCopiedCurl(true);
      window.setTimeout(() => setCopiedCurl(false), 1800);
    } catch {
      // Ignore clipboard failure
    }
  };

  const actions = [
    { name: 'siren_start / siren_stop', desc: 'Start or stop the loud Web Audio alarm on target phone' },
    { name: 'vibrate', desc: 'Trigger haptic vibration ({ "pattern": "pulse" | "sos" })' },
    { name: 'speak_tts', desc: 'Speak Bengali or English text aloud ({ "text": "..." })' },
    { name: 'camera_start / camera_stop', desc: 'Toggle live camera stream ({ "facing": "environment" | "user" })' },
    { name: 'camera_snapshot', desc: 'Capture and upload a high-resolution photo' },
    { name: 'torch_toggle', desc: 'Toggle camera LED flashlight on supported Android devices' },
    { name: 'lock_screen / unlock_screen', desc: 'Display or dismiss remote lock overlay ({ "message": "..." })' },
    { name: 'gps_request', desc: 'Request fresh GPS coordinate fix from target phone' },
    { name: 'audio_record', desc: 'Record a 5-second microphone clip and stream back' },
  ];

  return (
    <section className="rounded-xl border border-slate-200 bg-white p-6">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <h2 className="text-lg font-semibold text-slate-900">{t.webhookTitle}</h2>
          <p className="mt-1 max-w-2xl text-sm text-slate-600">{t.webhookSubtitle}</p>
        </div>
        <button
          type="button"
          onClick={handleCopy}
          className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg bg-slate-900 px-3.5 py-2 text-xs font-medium text-white hover:bg-slate-800 whitespace-nowrap shrink-0"
        >
          {copiedCurl ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
          <span>{copiedCurl ? t.copied : 'Copy cURL'}</span>
        </button>
      </div>

      <div className="mt-5 grid grid-cols-1 gap-6 lg:grid-cols-12">
        <div className="space-y-3 lg:col-span-6">
          <div className="text-xs font-medium text-slate-500">{t.webhookEndpoint}</div>
          <div className="rounded-lg border border-slate-200 bg-slate-50 px-3.5 py-2.5 font-mono text-xs text-slate-900 break-all">
            POST {endpoint}
          </div>
          <div className="rounded-lg border border-slate-800 bg-slate-950 p-4 text-slate-100">
            <div className="mb-2 flex items-center gap-2 text-xs text-slate-400">
              <Terminal className="h-3.5 w-3.5" />
              <span>Example HTTP Trigger</span>
            </div>
            <pre className="overflow-x-auto font-mono text-xs leading-relaxed text-sky-300">
              {curlExample}
            </pre>
          </div>
        </div>

        <div className="lg:col-span-6">
          <div className="text-xs font-medium text-slate-500">{t.webhookActions}</div>
          <div className="mt-2 divide-y divide-slate-100 rounded-lg border border-slate-200">
            {actions.map((act) => (
              <div key={act.name} className="px-3.5 py-2.5 text-xs">
                <div className="font-mono font-semibold text-slate-900">{act.name}</div>
                <div className="mt-0.5 text-slate-600">{act.desc}</div>
              </div>
            ))}
          </div>
        </div>
      </div>
    </section>
  );
}
