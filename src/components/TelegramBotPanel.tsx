import { useCallback, useEffect, useState } from 'react';
import {
  AlertTriangle,
  CheckCircle2,
  Download,
  ExternalLink,
  MessageSquare,
  RefreshCw,
  Smartphone,
  Trash2,
} from 'lucide-react';
import { copy, type Lang } from '../i18n';
import type { TelegramStatus } from '../types';
import { downloadApkZip } from '../utils/downloadApkZip';

interface TelegramBotPanelProps {
  roomCode: string;
  lang: Lang;
}

export function TelegramBotPanel({ roomCode, lang }: TelegramBotPanelProps) {
  const t = copy[lang];
  const [status, setStatus] = useState<TelegramStatus | null>(null);
  const [loading, setLoading] = useState(true);
  const [downloadingZip, setDownloadingZip] = useState(false);

  const handleDownloadZip = async () => {
    if (downloadingZip) return;
    setDownloadingZip(true);
    try {
      await downloadApkZip();
    } finally {
      setDownloadingZip(false);
    }
  };

  const fetchStatus = useCallback(async () => {
    try {
      const res = await fetch('/api/telegram/status');
      if (res.ok) {
        const data = (await res.json()) as TelegramStatus;
        setStatus(data);
      }
    } catch {
      // Ignore transient errors
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void fetchStatus();
    const timer = window.setInterval(() => void fetchStatus(), 5000);
    return () => window.clearInterval(timer);
  }, [fetchStatus]);

  const handleUnpair = async (chatId: string) => {
    await fetch(`/api/telegram/pair/${encodeURIComponent(chatId)}`, { method: 'DELETE' });
    void fetchStatus();
  };

  const commands = [
    {
      cmd: '/start / /menu',
      desc:
        lang === 'bn'
          ? 'কোনো /pair ছাড়াই সরাসরি অনলাইন ফোনে যুক্ত হয়ে ক্যাটাগরি-ভিত্তিক বাটন মেনু খুলবে (ক্যামেরা ও ভিডিও, স্ক্রিন ও অডিও, সাইরেন/লক, নোটিফিকেশন ও ভয়েস প্রম্পট)'
          : 'Auto-connects without /pair and opens the categorized interactive control hub (Camera & Video, Screen & Audio, Alarms & Lock, Notifications, and Voice/Alert prompts)',
    },
    {
      cmd: '/devices',
      desc:
        lang === 'bn'
          ? 'সব অনলাইন ফোন দেখুন এবং ১ ক্লিকে ডিভাইস বদলান'
          : 'List all online target phones and switch with 1 tap',
    },
    {
      cmd: '/notifications',
      desc:
        lang === 'bn'
          ? 'ফোনে আসা সর্বশেষ ১০টি নোটিফিকেশন দেখুন (নতুন নোটিফিকেশন অটোমেটিক টেলিগ্রামে আসে)'
          : 'View latest 10 phone notifications (live notifications forward automatically)',
    },
    {
      cmd: '/notif_on / /notif_off',
      desc:
        lang === 'bn'
          ? 'টেলিগ্রামে লাইভ নোটিফিকেশন ফরওয়ার্ডিং চালু বা মিউট করুন'
          : 'Enable or mute live phone notification forwarding',
    },
    {
      cmd: '/status / /battery',
      desc:
        lang === 'bn'
          ? 'ব্যাটারি %, চার্জিং, নেটওয়ার্ক ও GPS তথ্য দেখুন'
          : 'Get battery %, charging, network, and GPS summary',
    },
    {
      cmd: '/photo / /frontphoto',
      desc:
        lang === 'bn'
          ? 'ব্যাক বা ফ্রন্ট সেলফি ক্যামেরা দিয়ে ছবি তুলে টেলিগ্রামে পাঠান'
          : 'Capture rear or front camera snapshot and send to chat',
    },
    {
      cmd: '/rearvideo 15 · /frontvideo 15 · /videoclip 20 front',
      desc:
        lang === 'bn'
          ? 'নিজের পছন্দমতো সময় (৩–৪৫ সেকেন্ড) দিয়ে পেছনের বা সামনের ক্যামেরায় ভিডিও রেকর্ড করে টেলিগ্রামে পাঠান'
          : 'Record rear or front camera video for custom duration (3–45s) and send to Telegram',
    },
    {
      cmd: '/screenrecord 10',
      desc:
        lang === 'bn'
          ? 'ফোনের স্ক্রিন ভিডিও রেকর্ড (৩–৩০ সেকেন্ড) করে টেলিগ্রামে পাঠান'
          : 'Record phone screen video (3–30s) and send to Telegram',
    },
    {
      cmd: '/audio / /audio10',
      desc:
        lang === 'bn'
          ? '৫ বা ১০ সেকেন্ডের মাইক্রোফোন অডিও রেকর্ড করে পাঠান'
          : 'Record 5s or 10s microphone audio and send to chat',
    },
    {
      cmd: '/gps',
      desc:
        lang === 'bn'
          ? 'টেলিগ্রামে লাইভ Google Maps লোকেশন পিন পাঠান'
          : 'Send live GPS location pin to Telegram chat',
    },
    {
      cmd: '/siren / /stopsiren',
      desc:
        lang === 'bn'
          ? 'জোরালো অ্যালার্ম সাইরেন চালু বা বন্ধ করুন'
          : 'Start or stop the loud phone alarm siren',
    },
    {
      cmd: '/ring / /stopring',
      desc:
        lang === 'bn'
          ? 'ফোন খুঁজে পেতে রিংটোন বাজান বা বন্ধ করুন'
          : 'Play or stop phone ringtone sound',
    },
    {
      cmd: '/say <text>',
      desc:
        lang === 'bn'
          ? 'বাংলা বা ইংরেজি লেখা ফোনে জোরে স্পিক করুন'
          : 'Speak Bengali or English text aloud on phone',
    },
    {
      cmd: '/alert <text> / /open <url>',
      desc:
        lang === 'bn'
          ? 'স্ক্রিনে জরুরি বার্তা দেখান বা লিংক/ডায়ালার পাঠান'
          : 'Show urgent alert banner or send a URL/tel link',
    },
    {
      cmd: '/vibrate / /sos',
      desc:
        lang === 'bn'
          ? 'পালস বা SOS মোর্স কোড ভাইব্রেশন পাঠান'
          : 'Trigger pulse or SOS haptic vibration',
    },
    {
      cmd: '/torch / /flash / /wakelock',
      desc:
        lang === 'bn'
          ? 'ফ্ল্যাশলাইট, স্ক্রিন স্ট্রোব বা ওয়েক-লক টগল করুন'
          : 'Toggle LED flashlight, screen strobe, or wake lock',
    },
    {
      cmd: '/lock <msg> / /unlock',
      desc:
        lang === 'bn'
          ? 'ফোন রিমোটলি লক বা আনলক করুন'
          : 'Lock or unlock the phone screen remotely',
    },
  ];

  const onlineDevices = status?.onlineDevices || [];
  const pairedChats = status?.pairedChats || [];

  return (
    <div className="space-y-6">
      <section className="rounded-xl border border-slate-200 bg-white p-6">
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div>
            <h2 className="text-lg font-semibold text-slate-900">{t.telegramTitle}</h2>
            <p className="mt-1 max-w-2xl text-sm text-slate-600">{t.telegramSubtitle}</p>
          </div>

          <div className="flex items-center gap-2">
            {status?.running && status.botUsername && (
              <a
                href={`https://t.me/${status.botUsername}`}
                target="_blank"
                rel="noreferrer"
                className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg bg-sky-700 px-3.5 py-2 text-xs font-medium text-white hover:bg-sky-800 whitespace-nowrap shrink-0"
              >
                <ExternalLink className="h-3.5 w-3.5" />
                <span>@{status.botUsername}</span>
              </a>
            )}
            <button
              type="button"
              onClick={() => void fetchStatus()}
              className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg border border-slate-200 bg-slate-50 px-3 py-2 text-xs font-medium text-slate-700 hover:bg-slate-100 whitespace-nowrap shrink-0"
            >
              <RefreshCw className="h-3.5 w-3.5" />
              <span>Refresh</span>
            </button>
          </div>
        </div>

        {/* Bot Status Notice */}
        <div className="mt-5 rounded-lg border border-slate-200 bg-slate-50 p-4">
          {loading ? (
            <div className="text-xs text-slate-500">Checking Telegram bot status...</div>
          ) : status?.running ? (
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div className="flex items-center gap-2.5 text-sm font-medium text-emerald-800">
                <CheckCircle2 className="h-4 w-4 shrink-0 text-emerald-600" />
                <span>
                  {t.telegramActive}: <span className="font-mono">@{status.botUsername}</span>
                  {status.botName ? ` (${status.botName})` : ''}
                </span>
              </div>
              <div className="text-xs text-slate-600">
                Auto-Connect Default: <span className="font-mono font-bold text-slate-900">{status.defaultRoom}</span>
              </div>
            </div>
          ) : (
            <div className="flex items-start gap-3">
              <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-amber-600" />
              <div className="text-xs leading-relaxed text-slate-700">
                <div className="font-semibold text-slate-900">
                  {status?.lastError || t.telegramNotConfigured}
                </div>
                <p className="mt-1">{t.telegramConfigHint}</p>
              </div>
            </div>
          )}
        </div>

        <div className="mt-6 grid grid-cols-1 gap-6 lg:grid-cols-12">
          <div className="space-y-5 lg:col-span-5">
            {/* Zero-pair explanation + Android APK Build Guide */}
            <div className="rounded-lg border border-slate-200 bg-slate-50 p-4">
              <h3 className="text-sm font-semibold text-slate-900">
                {lang === 'bn'
                  ? 'অটো-কানেক্ট ও Android APK বিল্ড (GitHub)'
                  : 'Zero-Pair Auto-Connect & Android APK Build'}
              </h3>
              <p className="mt-1.5 text-xs leading-relaxed text-slate-600">
                {lang === 'bn'
                  ? `Android APK অ্যাপটি ইনস্টল করলে তা সরাসরি ডিফল্ট চ্যানেল (${roomCode}) দিয়ে সার্ভারে যুক্ত হয়ে যাবে — টেলিগ্রামে আলাদা করে /pair করতে হবে না। প্রজেক্টের /android-apk ফোল্ডারে পূর্ণাঙ্গ Kotlin সোর্স কোড এবং .github/workflows/build-apk.yml যুক্ত করা আছে, তাই GitHub-এ পুশ করলেই অটোমেটিক APK ফাইল তৈরি হয়ে যাবে।`
                  : `The native Android APK in /android-apk auto-connects to the default channel (${roomCode}) on launch — no /pair needed. Push this repository to GitHub and GitHub Actions (.github/workflows/build-apk.yml) automatically builds DuraLink-Agent-debug.apk for download.`}
              </p>
              <div className="mt-3">
                <button
                  type="button"
                  disabled={downloadingZip}
                  onClick={() => void handleDownloadZip()}
                  className="inline-flex min-h-[38px] items-center gap-1.5 rounded-lg bg-slate-900 px-3.5 py-2 text-xs font-medium text-white hover:bg-slate-800 disabled:opacity-60 whitespace-nowrap"
                >
                  <Download className="h-3.5 w-3.5" />
                  <span>
                    {downloadingZip
                      ? lang === 'bn'
                        ? 'ডাউনলোড হচ্ছে...'
                        : 'Downloading...'
                      : lang === 'bn'
                      ? 'পুরো প্রজেক্ট + APK জিপ ডাউনলোড (.zip)'
                      : 'Download Full Project + APK (.zip)'}
                  </span>
                </button>
              </div>
            </div>

            {/* Online Phones */}
            <div>
              <h3 className="text-sm font-semibold text-slate-900">
                {lang === 'bn' ? 'অনলাইন ফোনসমূহ' : 'Online Target Phones'}
              </h3>
              {onlineDevices.length === 0 ? (
                <p className="mt-2 text-xs text-slate-500">
                  {lang === 'bn'
                    ? 'কোনো ফোন এখনো অনলাইন নেই। APK বা টার্গেট মোড চালু করুন।'
                    : 'No target phones currently online.'}
                </p>
              ) : (
                <div className="mt-2 divide-y divide-slate-100 rounded-lg border border-slate-200">
                  {onlineDevices.map((dev) => (
                    <div
                      key={dev.roomCode}
                      className="flex items-center justify-between gap-3 px-3.5 py-2.5 text-xs"
                    >
                      <div className="flex items-center gap-2 min-w-0">
                        <Smartphone className="h-3.5 w-3.5 shrink-0 text-emerald-600" />
                        <span className="truncate font-medium text-slate-900">{dev.deviceName}</span>
                      </div>
                      <div className="font-mono text-slate-600 tabular-nums whitespace-nowrap shrink-0">
                        {dev.roomCode} · {dev.batteryLevel !== null ? `${dev.batteryLevel}%` : '—'}
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </div>

            {/* Active Telegram Chats */}
            <div>
              <h3 className="text-sm font-semibold text-slate-900">{t.telegramPairedChats}</h3>
              {pairedChats.length === 0 ? (
                <p className="mt-2 text-xs text-slate-500">{t.telegramNoChats}</p>
              ) : (
                <div className="mt-2 divide-y divide-slate-100 rounded-lg border border-slate-200">
                  {pairedChats.map((chat) => (
                    <div
                      key={chat.chatId}
                      className="flex items-center justify-between gap-3 px-3.5 py-2.5 text-xs"
                    >
                      <div className="flex items-center gap-2 min-w-0">
                        <MessageSquare className="h-3.5 w-3.5 shrink-0 text-sky-700" />
                        <span className="truncate font-medium text-slate-900">{chat.label}</span>
                        <span className="font-mono text-slate-500">{chat.roomCode}</span>
                      </div>
                      <button
                        type="button"
                        onClick={() => void handleUnpair(chat.chatId)}
                        className="inline-flex items-center gap-1 text-rose-700 hover:underline whitespace-nowrap shrink-0"
                      >
                        <Trash2 className="h-3.5 w-3.5" />
                        <span>{t.telegramUnpair}</span>
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </div>
          </div>

          <div className="lg:col-span-7">
            <h3 className="text-sm font-semibold text-slate-900">{t.telegramCommandsTitle}</h3>
            <div className="mt-2 divide-y divide-slate-100 rounded-lg border border-slate-200">
              {commands.map((item) => (
                <div key={item.cmd} className="px-3.5 py-2.5 text-xs">
                  <div className="font-mono font-semibold text-slate-900">{item.cmd}</div>
                  <div className="mt-0.5 text-slate-600">{item.desc}</div>
                </div>
              ))}
            </div>
          </div>
        </div>
      </section>
    </div>
  );
}
