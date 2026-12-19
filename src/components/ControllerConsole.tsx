import { useState } from 'react';
import {
  Activity,
  BatteryCharging,
  BatteryMedium,
  Bell,
  Camera,
  CameraOff,
  CheckCircle2,
  Clock,
  Download,
  ExternalLink,
  Flashlight,
  Link2,
  Lock,
  MapPin,
  Mic,
  PhoneCall,
  RefreshCw,
  Send,
  Smartphone,
  Sun,
  SwitchCamera,
  Unlock,
  Vibrate,
  Video,
  Volume2,
  VolumeX,
  Wifi,
  XCircle,
} from 'lucide-react';
import { copy, type Lang } from '../i18n';
import type { RelayState } from '../hooks/useRelaySocket';
import type { CommandAction } from '../types';
import { QrCodeCard } from './QrCodeCard';

interface ControllerConsoleProps {
  roomCode: string;
  lang: Lang;
  relay: RelayState;
  sendCommand: (action: CommandAction, payload?: Record<string, unknown>) => boolean;
  onCreateNewRoom: () => void;
  onJoinRoomCode: (code: string) => void;
}

export function ControllerConsole({
  roomCode,
  lang,
  relay,
  sendCommand,
  onCreateNewRoom,
  onJoinRoomCode,
}: ControllerConsoleProps) {
  const t = copy[lang];

  const [ttsText, setTtsText] = useState(
    lang === 'bn' ? 'হ্যালো, এটি রিমোট কন্ট্রোলার থেকে পাঠানো বার্তা।' : 'Hello, this is a remote broadcast.'
  );
  const [lockMsg, setLockMsg] = useState(
    lang === 'bn'
      ? 'এই ফোনটি নিরাপত্তার জন্য রিমোটলি লক করা হয়েছে।'
      : 'This device has been remotely locked by its owner.'
  );
  const [remoteUrl, setRemoteUrl] = useState('https://maps.google.com');
  const [videoDuration, setVideoDuration] = useState<number>(10);

  const tel = relay.telemetry;
  const targetOnline = relay.presence.targetCount > 0;

  const mapsHref =
    tel?.latitude != null && tel?.longitude != null
      ? `https://www.google.com/maps?q=${tel.latitude},${tel.longitude}`
      : null;

  const [notifQuery, setNotifQuery] = useState('');

  const filteredNotifs = relay.notifications.filter((n) => {
    if (!notifQuery.trim()) return true;
    const q = notifQuery.toLowerCase();
    return (
      n.appName.toLowerCase().includes(q) ||
      n.title.toLowerCase().includes(q) ||
      n.text.toLowerCase().includes(q)
    );
  });

  return (
    <div className="space-y-6">
      {/* Top 4-column Telemetry KPI Strip */}
      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-4">
        {/* Connection & Latency */}
        <div className="rounded-xl border border-slate-200 bg-white p-4">
          <div className="flex items-center justify-between text-xs font-medium text-slate-500">
            <span>{t.latencyLabel}</span>
            <Activity className="h-4 w-4 text-slate-400" />
          </div>
          <div className="mt-2 flex items-baseline gap-2">
            <span className="font-mono text-2xl font-bold text-slate-900 tabular-nums">
              {targetOnline && relay.targetPingMs !== null
                ? `${relay.targetPingMs} ms`
                : relay.serverPingMs !== null
                ? `${relay.serverPingMs} ms`
                : '—'}
            </span>
            <span className="text-xs text-slate-500">
              {targetOnline ? t.statusConnected : t.statusWaiting}
            </span>
          </div>
          <div className="mt-1.5 text-xs text-slate-500">
            {t.relayLabel}:{' '}
            <span className="font-mono tabular-nums text-slate-700">
              {relay.serverPingMs !== null ? `${relay.serverPingMs} ms` : '—'}
            </span>
            <span aria-hidden="true"> · </span>
            <span className={targetOnline ? 'font-medium text-emerald-700' : 'text-amber-700'}>
              {targetOnline ? 'Live Link' : 'Standby'}
            </span>
          </div>
        </div>

        {/* Battery */}
        <div className="rounded-xl border border-slate-200 bg-white p-4">
          <div className="flex items-center justify-between text-xs font-medium text-slate-500">
            <span>{t.batteryLabel}</span>
            {tel?.batteryCharging ? (
              <BatteryCharging className="h-4 w-4 text-emerald-600" />
            ) : (
              <BatteryMedium className="h-4 w-4 text-slate-400" />
            )}
          </div>
          <div className="mt-2 flex items-baseline gap-2">
            <span className="font-mono text-2xl font-bold text-slate-900 tabular-nums">
              {tel?.batteryLevel !== null && tel?.batteryLevel !== undefined
                ? `${tel.batteryLevel}%`
                : '—'}
            </span>
            <span className="text-xs text-slate-500">
              {tel?.batteryCharging === true
                ? t.charging
                : tel?.batteryCharging === false
                ? t.discharging
                : 'Telemetry'}
            </span>
          </div>
          <div className="mt-1.5 truncate text-xs text-slate-500">
            {tel?.deviceName || 'No phone paired yet'}
          </div>
        </div>

        {/* Network */}
        <div className="rounded-xl border border-slate-200 bg-white p-4">
          <div className="flex items-center justify-between text-xs font-medium text-slate-500">
            <span>{t.networkLabel}</span>
            <Wifi className="h-4 w-4 text-slate-400" />
          </div>
          <div className="mt-2 flex items-baseline gap-2">
            <span className="font-mono text-2xl font-bold uppercase text-slate-900 tabular-nums">
              {tel?.networkType || '—'}
            </span>
            {tel?.downlinkMbps !== null && tel?.downlinkMbps !== undefined && (
              <span className="font-mono text-xs text-slate-500 tabular-nums">
                {tel.downlinkMbps} Mbps
              </span>
            )}
          </div>
          <div className="mt-1.5 text-xs text-slate-500">
            {tel ? `${tel.screenWidth}×${tel.screenHeight} · ${tel.platform}` : 'Awaiting agent'}
          </div>
        </div>

        {/* GPS */}
        <div className="rounded-xl border border-slate-200 bg-white p-4">
          <div className="flex items-center justify-between text-xs font-medium text-slate-500">
            <span>{t.gpsLabel}</span>
            <MapPin className="h-4 w-4 text-slate-400" />
          </div>
          <div className="mt-2 font-mono text-base font-bold text-slate-900 tabular-nums">
            {tel?.latitude != null && tel?.longitude != null
              ? `${tel.latitude.toFixed(4)}, ${tel.longitude.toFixed(4)}`
              : '—'}
          </div>
          <div className="mt-1.5 text-xs text-slate-500">
            {tel?.accuracyMeters != null
              ? `±${tel.accuracyMeters}m accuracy`
              : t.gpsPending}
          </div>
        </div>
      </div>

      {/* Main 2-Column Workspace */}
      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
        {/* Primary Left Column (7 cols) */}
        <div className="space-y-6 lg:col-span-7">
          {/* Remote Camera & Torch */}
          <section className="rounded-xl border border-slate-200 bg-white p-5">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="text-base font-semibold text-slate-900">{t.cameraTitle}</h2>
                <p className="mt-0.5 text-xs text-slate-500">
                  {tel?.cameraActive
                    ? `${tel.cameraFacing === 'environment' ? 'Rear Lens' : 'Front Lens'} · Streaming`
                    : t.cameraOfflineHint}
                </p>
              </div>
              <div className="flex flex-wrap items-center gap-2">
                {!tel?.cameraActive ? (
                  <button
                    type="button"
                    disabled={!targetOnline}
                    onClick={() => sendCommand('camera_start', { facing: 'environment' })}
                    className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg bg-slate-900 px-3.5 py-2 text-xs font-medium text-white transition-colors hover:bg-slate-800 disabled:cursor-not-allowed disabled:bg-slate-200 disabled:text-slate-500 whitespace-nowrap shrink-0"
                  >
                    <Camera className="h-3.5 w-3.5" />
                    <span>{t.startCamera}</span>
                  </button>
                ) : (
                  <button
                    type="button"
                    onClick={() => sendCommand('camera_stop')}
                    className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg bg-rose-700 px-3.5 py-2 text-xs font-medium text-white transition-colors hover:bg-rose-800 whitespace-nowrap shrink-0"
                  >
                    <CameraOff className="h-3.5 w-3.5" />
                    <span>{t.stopCamera}</span>
                  </button>
                )}
              </div>
            </div>

            <div className="mt-4 overflow-hidden rounded-lg border border-slate-200 bg-slate-950">
              {relay.liveFrame ? (
                <img
                  src={relay.liveFrame.dataUrl}
                  alt="Remote phone live camera stream"
                  referrerPolicy="no-referrer"
                  className="aspect-video w-full object-contain"
                />
              ) : (
                <div className="flex aspect-video w-full flex-col items-center justify-center bg-slate-900 px-6 text-center text-slate-400">
                  <Smartphone className="h-10 w-10 text-slate-600" />
                  <p className="mt-3 max-w-sm text-xs leading-relaxed text-slate-400">
                    {t.cameraOfflineHint}
                  </p>
                </div>
              )}
            </div>

            <div className="mt-4 flex flex-wrap items-center gap-2">
              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand('camera_switch')}
                className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
              >
                <SwitchCamera className="h-3.5 w-3.5" />
                <span>{t.switchCamera}</span>
              </button>

              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand('camera_snapshot', { facing: 'environment' })}
                className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
              >
                <Camera className="h-3.5 w-3.5" />
                <span>{t.takeSnapshot}</span>
              </button>

              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand('camera_snapshot', { facing: 'user' })}
                className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
              >
                <Camera className="h-3.5 w-3.5 text-sky-700" />
                <span>{lang === 'bn' ? 'সেলফি ছবি' : 'Front Photo'}</span>
              </button>

              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand('torch_toggle')}
                className={`inline-flex min-h-[40px] items-center gap-1.5 rounded-lg border px-3 py-2 text-xs font-medium transition-colors disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0 ${
                  tel?.torchActive
                    ? 'border-amber-300 bg-amber-50 text-amber-900'
                    : 'border-slate-200 bg-white text-slate-700 hover:bg-slate-50'
                }`}
              >
                <Flashlight className="h-3.5 w-3.5" />
                <span>{t.torchToggle}</span>
              </button>
            </div>

            {/* Custom Duration Rear / Front Video Recorder */}
            <div className="mt-3 flex flex-wrap items-center gap-2 border-t border-slate-100 pt-3">
              <label className="text-xs font-medium text-slate-600 whitespace-nowrap">
                {lang === 'bn' ? 'ভিডিও সময় (সেকেন্ড):' : 'Video Duration (sec):'}
              </label>
              <input
                type="number"
                min={3}
                max={45}
                value={videoDuration}
                onChange={(e) => {
                  const v = Number(e.target.value);
                  if (!Number.isNaN(v)) setVideoDuration(Math.max(3, Math.min(45, v)));
                }}
                className="h-9 w-16 rounded-lg border border-slate-200 bg-slate-50 px-2.5 text-center font-mono text-xs font-semibold text-slate-900 tabular-nums focus:border-sky-600 focus:bg-white focus:outline-none"
              />
              <button
                type="button"
                disabled={!targetOnline}
                onClick={() =>
                  sendCommand('video_clip', { facing: 'environment', durationSec: videoDuration })
                }
                className="inline-flex min-h-[38px] items-center gap-1.5 rounded-lg bg-slate-900 px-3 py-1.5 text-xs font-medium text-white transition-colors hover:bg-slate-800 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
              >
                <Video className="h-3.5 w-3.5" />
                <span>
                  {lang === 'bn'
                    ? `পেছনের ক্যামেরায় ভিডিও (${videoDuration}s)`
                    : `Rear Video (${videoDuration}s)`}
                </span>
              </button>
              <button
                type="button"
                disabled={!targetOnline}
                onClick={() =>
                  sendCommand('video_clip', { facing: 'user', durationSec: videoDuration })
                }
                className="inline-flex min-h-[38px] items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
              >
                <Video className="h-3.5 w-3.5 text-sky-700" />
                <span>
                  {lang === 'bn'
                    ? `সামনের ক্যামেরায় ভিডিও (${videoDuration}s)`
                    : `Front Video (${videoDuration}s)`}
                </span>
              </button>
              <button
                type="button"
                disabled={!targetOnline}
                onClick={() =>
                  sendCommand('screen_record', { durationSec: Math.min(30, videoDuration) })
                }
                className="inline-flex min-h-[38px] items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
              >
                <Smartphone className="h-3.5 w-3.5 text-rose-600" />
                <span>
                  {lang === 'bn'
                    ? `স্ক্রিন রেকর্ড (${Math.min(30, videoDuration)}s)`
                    : `Screen Record (${Math.min(30, videoDuration)}s)`}
                </span>
              </button>
            </div>
          </section>

          {/* Hardware & Alert Controls */}
          <section className="rounded-xl border border-slate-200 bg-white p-5">
            <h2 className="text-base font-semibold text-slate-900">{t.hardwareControls}</h2>

            <div className="mt-4 grid grid-cols-2 gap-2.5 sm:grid-cols-3">
              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand(tel?.sirenActive ? 'siren_stop' : 'siren_start')}
                className={`flex min-h-[44px] items-center justify-center gap-2 rounded-lg border px-3 py-2 text-xs font-semibold transition-colors disabled:cursor-not-allowed disabled:opacity-50 ${
                  tel?.sirenActive
                    ? 'border-rose-700 bg-rose-700 text-white'
                    : 'border-slate-200 bg-slate-50 text-slate-800 hover:bg-slate-100'
                }`}
              >
                {tel?.sirenActive ? <VolumeX className="h-4 w-4" /> : <Volume2 className="h-4 w-4" />}
                <span>{tel?.sirenActive ? t.sirenStop : t.sirenStart}</span>
              </button>

              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand(tel?.ringActive ? 'ring_stop' : 'ring_start')}
                className={`flex min-h-[44px] items-center justify-center gap-2 rounded-lg border px-3 py-2 text-xs font-semibold transition-colors disabled:cursor-not-allowed disabled:opacity-50 ${
                  tel?.ringActive
                    ? 'border-sky-700 bg-sky-700 text-white'
                    : 'border-slate-200 bg-slate-50 text-slate-800 hover:bg-slate-100'
                }`}
              >
                <PhoneCall className="h-4 w-4" />
                <span>
                  {tel?.ringActive
                    ? lang === 'bn'
                      ? 'রিংটোন বন্ধ'
                      : 'Stop Ring'
                    : lang === 'bn'
                    ? 'রিংটোন বাজান'
                    : 'Ringtone'}
                </span>
              </button>

              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand('vibrate', { pattern: 'pulse' })}
                className="flex min-h-[44px] items-center justify-center gap-2 rounded-lg border border-slate-200 bg-slate-50 px-3 py-2 text-xs font-medium text-slate-800 transition-colors hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-50"
              >
                <Vibrate className="h-4 w-4" />
                <span>{t.vibratePulse}</span>
              </button>

              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand('vibrate', { pattern: 'sos' })}
                className="flex min-h-[44px] items-center justify-center gap-2 rounded-lg border border-slate-200 bg-slate-50 px-3 py-2 text-xs font-medium text-slate-800 transition-colors hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-50"
              >
                <Vibrate className="h-4 w-4 text-rose-600" />
                <span>{t.vibrateSos}</span>
              </button>

              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand('screen_flash')}
                className="flex min-h-[44px] items-center justify-center gap-2 rounded-lg border border-slate-200 bg-slate-50 px-3 py-2 text-xs font-medium text-slate-800 transition-colors hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-50"
              >
                <Sun className="h-4 w-4 text-amber-600" />
                <span>{t.screenFlash}</span>
              </button>

              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand('wake_lock_toggle')}
                className={`flex min-h-[44px] items-center justify-center gap-2 rounded-lg border px-3 py-2 text-xs font-medium transition-colors disabled:cursor-not-allowed disabled:opacity-50 ${
                  tel?.wakeLockActive
                    ? 'border-sky-300 bg-sky-50 text-sky-900'
                    : 'border-slate-200 bg-slate-50 text-slate-800 hover:bg-slate-100'
                }`}
              >
                <Smartphone className="h-4 w-4" />
                <span>{t.wakeLock}</span>
              </button>

              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand('audio_record')}
                className={`flex min-h-[44px] items-center justify-center gap-2 rounded-lg border px-3 py-2 text-xs font-medium transition-colors disabled:cursor-not-allowed disabled:opacity-50 ${
                  tel?.micRecording
                    ? 'border-amber-300 bg-amber-50 text-amber-900'
                    : 'border-slate-200 bg-slate-50 text-slate-800 hover:bg-slate-100'
                }`}
              >
                <Mic className="h-4 w-4" />
                <span>{t.recordMic}</span>
              </button>

              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand('audio_record_10')}
                className="flex min-h-[44px] items-center justify-center gap-2 rounded-lg border border-slate-200 bg-slate-50 px-3 py-2 text-xs font-medium text-slate-800 transition-colors hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-50"
              >
                <Mic className="h-4 w-4 text-sky-700" />
                <span>{lang === 'bn' ? '১০ সেকেন্ড অডিও' : '10s Mic Clip'}</span>
              </button>
            </div>

            {/* Lock Screen Controls */}
            <div className="mt-4 border-t border-slate-100 pt-4">
              <div className="flex flex-col gap-2 sm:flex-row">
                <input
                  type="text"
                  value={lockMsg}
                  onChange={(e) => setLockMsg(e.target.value)}
                  placeholder={t.lockPlaceholder}
                  className="h-10 flex-1 rounded-lg border border-slate-200 bg-slate-50 px-3 text-sm text-slate-900 focus:border-sky-600 focus:bg-white focus:outline-none"
                />
                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    disabled={!targetOnline}
                    onClick={() => sendCommand('lock_screen', { message: lockMsg })}
                    className="inline-flex h-10 items-center gap-1.5 rounded-lg bg-slate-900 px-3.5 text-xs font-medium text-white hover:bg-slate-800 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
                  >
                    <Lock className="h-3.5 w-3.5" />
                    <span>{t.lockScreen}</span>
                  </button>
                  <button
                    type="button"
                    disabled={!targetOnline}
                    onClick={() => sendCommand('unlock_screen')}
                    className="inline-flex h-10 items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3.5 text-xs font-medium text-slate-700 hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
                  >
                    <Unlock className="h-3.5 w-3.5" />
                    <span>{t.unlockScreen}</span>
                  </button>
                </div>
              </div>
            </div>
          </section>

          {/* Voice Broadcast & Remote Link */}
          <section className="rounded-xl border border-slate-200 bg-white p-5">
            <h2 className="text-base font-semibold text-slate-900">{t.voiceBroadcast}</h2>
            <div className="mt-3 space-y-3">
              <textarea
                rows={2}
                value={ttsText}
                onChange={(e) => setTtsText(e.target.value)}
                placeholder={t.ttsPlaceholder}
                className="w-full rounded-lg border border-slate-200 bg-slate-50 px-3 py-2.5 text-sm text-slate-900 focus:border-sky-600 focus:bg-white focus:outline-none"
              />
              <div className="flex flex-wrap items-center gap-2">
                <button
                  type="button"
                  disabled={!targetOnline || !ttsText.trim()}
                  onClick={() => sendCommand('speak_tts', { text: ttsText })}
                  className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg bg-sky-700 px-4 py-2 text-xs font-medium text-white transition-colors hover:bg-sky-800 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
                >
                  <Volume2 className="h-3.5 w-3.5" />
                  <span>{t.speakBtn}</span>
                </button>
                <button
                  type="button"
                  disabled={!targetOnline || !ttsText.trim()}
                  onClick={() => sendCommand('push_alert', { message: ttsText })}
                  className="inline-flex min-h-[40px] items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-4 py-2 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
                >
                  <Bell className="h-3.5 w-3.5" />
                  <span>{t.alertBtn}</span>
                </button>
              </div>
            </div>

            <div className="mt-4 border-t border-slate-100 pt-4">
              <label className="block text-xs font-medium text-slate-600">{t.openUrlLabel}</label>
              <div className="mt-1.5 flex items-center gap-2">
                <div className="relative flex-1">
                  <Link2 className="pointer-events-none absolute left-3 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-slate-400" />
                  <input
                    type="text"
                    value={remoteUrl}
                    onChange={(e) => setRemoteUrl(e.target.value)}
                    placeholder={t.openUrlPlaceholder}
                    className="h-10 w-full rounded-lg border border-slate-200 bg-slate-50 pl-9 pr-3 font-mono text-xs text-slate-900 focus:border-sky-600 focus:bg-white focus:outline-none"
                  />
                </div>
                <button
                  type="button"
                  disabled={!targetOnline || !remoteUrl.trim()}
                  onClick={() => sendCommand('open_url', { url: remoteUrl })}
                  className="inline-flex h-10 items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3.5 text-xs font-medium text-slate-700 hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
                >
                  <Send className="h-3.5 w-3.5" />
                  <span>{t.sendUrlBtn}</span>
                </button>
              </div>
            </div>
          </section>

          {/* Snapshots & Audio Clips */}
          <section className="rounded-xl border border-slate-200 bg-white p-5">
            <h2 className="text-base font-semibold text-slate-900">{t.snapshotsTitle}</h2>

            {relay.snapshots.length === 0 &&
            relay.audioClips.length === 0 &&
            relay.videoClips.length === 0 ? (
              <p className="mt-3 text-xs text-slate-500">{t.noMediaYet}</p>
            ) : (
              <div className="mt-4 space-y-4">
                {relay.snapshots.length > 0 && (
                  <div className="grid grid-cols-2 gap-3 sm:grid-cols-3">
                    {relay.snapshots.map((snap) => (
                      <div
                        key={snap.id}
                        className="overflow-hidden rounded-lg border border-slate-200 bg-slate-50"
                      >
                        <img
                          src={snap.dataUrl}
                          alt={`Snapshot ${snap.facing}`}
                          referrerPolicy="no-referrer"
                          className="aspect-video w-full object-cover"
                        />
                        <div className="flex items-center justify-between px-2.5 py-1.5 text-[11px] text-slate-600">
                          <span className="font-mono tabular-nums">
                            {new Date(snap.capturedAt).toLocaleTimeString()}
                          </span>
                          <a
                            href={snap.dataUrl}
                            download={`duralink_${snap.id}.jpg`}
                            className="inline-flex items-center gap-1 font-medium text-sky-700 hover:underline"
                          >
                            <Download className="h-3 w-3" />
                            <span>JPG</span>
                          </a>
                        </div>
                      </div>
                    ))}
                  </div>
                )}

                {relay.videoClips.length > 0 && (
                  <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                    {relay.videoClips.map((vid) => (
                      <div
                        key={vid.id}
                        className="overflow-hidden rounded-lg border border-slate-200 bg-slate-50"
                      >
                        <video controls src={vid.dataUrl} className="aspect-video w-full bg-black" />
                        <div className="flex items-center justify-between px-2.5 py-1.5 text-[11px] text-slate-600">
                          <span className="font-mono tabular-nums">
                            {vid.durationSec}s · {new Date(vid.capturedAt).toLocaleTimeString()}
                          </span>
                          <a
                            href={vid.dataUrl}
                            download={`duralink_${vid.id}.webm`}
                            className="inline-flex items-center gap-1 font-medium text-sky-700 hover:underline"
                          >
                            <Download className="h-3 w-3" />
                            <span>Video</span>
                          </a>
                        </div>
                      </div>
                    ))}
                  </div>
                )}

                {relay.audioClips.length > 0 && (
                  <div className="space-y-2">
                    {relay.audioClips.map((clip) => (
                      <div
                        key={clip.id}
                        className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-slate-200 bg-slate-50 px-3 py-2"
                      >
                        <div className="text-xs text-slate-700">
                          <span className="font-medium">Mic Clip ({clip.durationSec}s)</span>
                          <span aria-hidden="true"> · </span>
                          <span className="font-mono tabular-nums">
                            {new Date(clip.capturedAt).toLocaleTimeString()}
                          </span>
                        </div>
                        <audio controls src={clip.dataUrl} className="h-8 max-w-full" />
                      </div>
                    ))}
                  </div>
                )}
              </div>
            )}
          </section>
        </div>

        {/* Right Column (5 cols) */}
        <div className="space-y-6 lg:col-span-5">
          <QrCodeCard
            roomCode={roomCode}
            targetCount={relay.presence.targetCount}
            lang={lang}
            onCreateNewRoom={onCreateNewRoom}
            onJoinRoomCode={onJoinRoomCode}
          />

          {/* GPS Radar & Coordinate Card */}
          <section className="rounded-xl border border-slate-200 bg-white p-5">
            <div className="flex items-center justify-between gap-3">
              <h2 className="text-base font-semibold text-slate-900">{t.gpsTitle}</h2>
              <button
                type="button"
                disabled={!targetOnline}
                onClick={() => sendCommand('gps_request')}
                className="inline-flex min-h-[36px] items-center gap-1.5 rounded-lg border border-slate-200 bg-slate-50 px-3 text-xs font-medium text-slate-700 hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-50 whitespace-nowrap shrink-0"
              >
                <RefreshCw className="h-3.5 w-3.5" />
                <span>{t.requestGps}</span>
              </button>
            </div>

            <div className="mt-4 flex items-center gap-4">
              {/* Precision Coordinate Radar SVG */}
              <div className="flex h-28 w-28 shrink-0 items-center justify-center rounded-lg border border-slate-200 bg-slate-950 p-2">
                <svg viewBox="0 0 100 100" className="h-full w-full">
                  <circle cx="50" cy="50" r="42" fill="none" stroke="#1e293b" strokeWidth="1" />
                  <circle cx="50" cy="50" r="28" fill="none" stroke="#1e293b" strokeWidth="1" />
                  <circle cx="50" cy="50" r="14" fill="none" stroke="#334155" strokeWidth="1" />
                  <line x1="50" y1="4" x2="50" y2="96" stroke="#1e293b" strokeWidth="1" />
                  <line x1="4" y1="50" x2="96" y2="50" stroke="#1e293b" strokeWidth="1" />
                  {tel?.latitude != null ? (
                    <>
                      <circle cx="50" cy="50" r="8" fill="#0ea5e9" fillOpacity="0.25" />
                      <circle cx="50" cy="50" r="3.5" fill="#38bdf8" />
                    </>
                  ) : (
                    <circle cx="50" cy="50" r="3" fill="#475569" />
                  )}
                </svg>
              </div>

              <div className="min-w-0 flex-1 space-y-1.5 text-xs">
                <div>
                  <span className="text-slate-500">Lat / Lng: </span>
                  <span className="font-mono font-semibold text-slate-900 tabular-nums">
                    {tel?.latitude != null && tel?.longitude != null
                      ? `${tel.latitude.toFixed(5)}, ${tel.longitude.toFixed(5)}`
                      : 'N/A'}
                  </span>
                </div>
                <div>
                  <span className="text-slate-500">Accuracy: </span>
                  <span className="font-mono text-slate-800 tabular-nums">
                    {tel?.accuracyMeters != null ? `±${tel.accuracyMeters} m` : '—'}
                  </span>
                </div>
                <div>
                  <span className="text-slate-500">Updated: </span>
                  <span className="font-mono text-slate-800 tabular-nums">
                    {tel?.gpsTimestamp ? new Date(tel.gpsTimestamp).toLocaleTimeString() : '—'}
                  </span>
                </div>
                {mapsHref && (
                  <div className="pt-1">
                    <a
                      href={mapsHref}
                      target="_blank"
                      rel="noreferrer"
                      className="inline-flex items-center gap-1 font-medium text-sky-700 hover:underline"
                    >
                      <ExternalLink className="h-3.5 w-3.5" />
                      <span>{t.openMaps}</span>
                    </a>
                  </div>
                )}
              </div>
            </div>
          </section>

          {/* Live Phone Notifications */}
          <section className="rounded-xl border border-slate-200 bg-white p-5">
            <div className="flex items-center justify-between gap-3">
              <div>
                <h2 className="text-base font-semibold text-slate-900">
                  {lang === 'bn' ? 'ফোনের নোটিফিকেশনসমূহ' : 'Phone Notifications'}
                </h2>
                <p className="mt-0.5 text-xs text-slate-500">
                  {lang === 'bn'
                    ? 'Android APK-তে Notification Access চালু থাকলে সব অ্যাপের নোটিফিকেশন এখানে ও টেলিগ্রামে আসবে।'
                    : 'Incoming phone notifications relayed live from the Android APK.'}
                </p>
              </div>
              <span className="font-mono text-xs text-slate-500 tabular-nums shrink-0">
                {relay.notifications.length}
              </span>
            </div>

            {relay.notifications.length > 0 && (
              <input
                type="text"
                value={notifQuery}
                onChange={(e) => setNotifQuery(e.target.value)}
                placeholder={lang === 'bn' ? 'অ্যাপ বা লেখা দিয়ে খুঁজুন...' : 'Filter notifications...'}
                className="mt-3 h-9 w-full rounded-lg border border-slate-200 bg-slate-50 px-3 text-xs text-slate-900 focus:border-sky-600 focus:bg-white focus:outline-none"
              />
            )}

            {filteredNotifs.length === 0 ? (
              <p className="mt-3 text-xs text-slate-500">
                {lang === 'bn'
                  ? 'এখনো কোনো নোটিফিকেশন আসেনি।'
                  : 'No incoming notifications recorded yet.'}
              </p>
            ) : (
              <div className="mt-3 max-h-72 divide-y divide-slate-100 overflow-y-auto border-t border-slate-100">
                {filteredNotifs.map((n, idx) => (
                  <div key={`${n.id}_${n.timestamp}_${idx}`} className="py-2.5 text-xs">
                    <div className="flex items-center justify-between gap-2 text-slate-500">
                      <span className="font-medium text-slate-700 truncate">{n.appName || n.packageName}</span>
                      <span className="font-mono tabular-nums shrink-0">
                        {new Date(n.timestamp).toLocaleTimeString([], {
                          hour: '2-digit',
                          minute: '2-digit',
                          second: '2-digit',
                        })}
                      </span>
                    </div>
                    {n.title && <div className="mt-0.5 font-semibold text-slate-900">{n.title}</div>}
                    {n.text && <div className="mt-0.5 text-slate-600 break-words">{n.text}</div>}
                  </div>
                ))}
              </div>
            )}
          </section>

          {/* Command Execution Log */}
          <section className="rounded-xl border border-slate-200 bg-white p-5">
            <h2 className="text-base font-semibold text-slate-900">{t.commandLogTitle}</h2>

            {relay.history.length === 0 ? (
              <p className="mt-3 text-xs text-slate-500">{t.noCommandsYet}</p>
            ) : (
              <div className="mt-3 max-h-80 overflow-y-auto border-t border-slate-100">
                <table className="w-full text-left text-xs">
                  <thead>
                    <tr className="border-b border-slate-100 text-slate-500">
                      <th className="py-2 pr-2 font-medium">{t.colTime}</th>
                      <th className="py-2 pr-2 font-medium">{t.colCommand}</th>
                      <th className="py-2 pr-2 font-medium">{t.colSource}</th>
                      <th className="py-2 text-right font-medium">{t.colStatus}</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-slate-100">
                    {relay.history.slice(0, 20).map((item) => (
                      <tr key={item.id} className="h-10 hover:bg-slate-50">
                        <td className="py-2 pr-2 font-mono text-slate-500 tabular-nums whitespace-nowrap">
                          {new Date(item.createdAt).toLocaleTimeString([], {
                            hour: '2-digit',
                            minute: '2-digit',
                            second: '2-digit',
                          })}
                        </td>
                        <td className="py-2 pr-2 font-mono font-medium text-slate-900">
                          {item.action}
                        </td>
                        <td className="py-2 pr-2 text-slate-600">{item.source}</td>
                        <td className="py-2 text-right whitespace-nowrap">
                          {item.status === 'executed' ? (
                            <span className="inline-flex items-center gap-1 font-medium text-emerald-700">
                              <CheckCircle2 className="h-3.5 w-3.5" />
                              <span>Done</span>
                            </span>
                          ) : item.status === 'failed' ? (
                            <span
                              title={item.detail}
                              className="inline-flex items-center gap-1 font-medium text-rose-700"
                            >
                              <XCircle className="h-3.5 w-3.5" />
                              <span>Failed</span>
                            </span>
                          ) : (
                            <span className="inline-flex items-center gap-1 text-amber-700">
                              <Clock className="h-3.5 w-3.5" />
                              <span>Sent</span>
                            </span>
                          )}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </section>
        </div>
      </div>
    </div>
  );
}
