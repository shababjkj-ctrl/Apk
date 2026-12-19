import { useCallback, useEffect, useRef, useState } from 'react';
import {
  BatteryCharging,
  BatteryMedium,
  Bell,
  Camera,
  CheckCircle2,
  ExternalLink,
  Flashlight,
  Lock,
  MapPin,
  Mic,
  Radio,
  ShieldAlert,
  Volume2,
  VolumeX,
  Wifi,
} from 'lucide-react';
import { useRelaySocket } from '../hooks/useRelaySocket';
import { copy, type Lang } from '../i18n';
import type { CommandRecord, DeviceTelemetry } from '../types';

interface TargetAgentViewProps {
  roomCode: string;
  lang: Lang;
  compact?: boolean;
}

interface BatteryManagerLike extends EventTarget {
  level: number;
  charging: boolean;
}

interface NetworkInformationLike {
  effectiveType?: string;
  downlink?: number;
  rtt?: number;
}

export function TargetAgentView({ roomCode, lang, compact = false }: TargetAgentViewProps) {
  const t = copy[lang];

  const [hardwareArmed, setHardwareArmed] = useState(false);
  const [sirenActive, setSirenActive] = useState(false);
  const [ringActive, setRingActive] = useState(false);
  const [cameraActive, setCameraActive] = useState(false);
  const [cameraFacing, setCameraFacing] = useState<'user' | 'environment'>('environment');
  const [torchActive, setTorchActive] = useState(false);
  const [screenLocked, setScreenLocked] = useState(false);
  const [lockMessage, setLockMessage] = useState<string>('');
  const [wakeLockActive, setWakeLockActive] = useState(false);
  const [screenFlashActive, setScreenFlashActive] = useState(false);
  const [micRecording, setMicRecording] = useState(false);
  const [gpsActive, setGpsActive] = useState(false);
  const [alertBanner, setAlertBanner] = useState<string | null>(null);
  const [requestedLink, setRequestedLink] = useState<string | null>(null);
  const [lastActionNote, setLastActionNote] = useState<string>('');

  const [batteryLevel, setBatteryLevel] = useState<number | null>(null);
  const [batteryCharging, setBatteryCharging] = useState<boolean | null>(null);
  const [coords, setCoords] = useState<{
    lat: number | null;
    lng: number | null;
    accuracy: number | null;
    speed: number | null;
    ts: number | null;
  }>({ lat: null, lng: null, accuracy: null, speed: null, ts: null });

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const frameIntervalRef = useRef<number | null>(null);
  const audioCtxRef = useRef<AudioContext | null>(null);
  const sirenTimerRef = useRef<number | null>(null);
  const sirenOscRef = useRef<OscillatorNode | null>(null);
  const sirenGainRef = useRef<GainNode | null>(null);
  const ringTimerRef = useRef<number | null>(null);
  const wakeLockRef = useRef<{ release: () => Promise<void> } | null>(null);
  const gpsWatchRef = useRef<number | null>(null);
  const flashTimerRef = useRef<number | null>(null);

  const deviceName =
    typeof navigator !== 'undefined'
      ? `${navigator.platform || 'Smartphone'} (${window.innerWidth}×${window.innerHeight})`
      : 'Smartphone';

  const stopRing = useCallback(() => {
    if (ringTimerRef.current) {
      window.clearInterval(ringTimerRef.current);
      ringTimerRef.current = null;
    }
    setRingActive(false);
  }, []);

  const startRing = useCallback(async () => {
    stopRing();
    const AudioContextCtor =
      window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    if (!AudioContextCtor) throw new Error('Web Audio API unsupported');
    if (!audioCtxRef.current) {
      audioCtxRef.current = new AudioContextCtor();
    }
    const ctx = audioCtxRef.current;
    if (ctx.state === 'suspended') await ctx.resume();

    const playBurst = () => {
      const o1 = ctx.createOscillator();
      const o2 = ctx.createOscillator();
      const gain = ctx.createGain();
      o1.type = 'sine';
      o2.type = 'sine';
      o1.frequency.setValueAtTime(440, ctx.currentTime);
      o2.frequency.setValueAtTime(480, ctx.currentTime);
      gain.gain.setValueAtTime(0.22, ctx.currentTime);
      o1.connect(gain);
      o2.connect(gain);
      gain.connect(ctx.destination);
      o1.start();
      o2.start();
      o1.stop(ctx.currentTime + 0.9);
      o2.stop(ctx.currentTime + 0.9);
    };

    playBurst();
    ringTimerRef.current = window.setInterval(playBurst, 1600);
    setRingActive(true);
  }, [stopRing]);

  const stopSiren = useCallback(() => {
    if (sirenTimerRef.current) {
      window.clearInterval(sirenTimerRef.current);
      sirenTimerRef.current = null;
    }
    try {
      sirenOscRef.current?.stop();
      sirenOscRef.current?.disconnect();
      sirenGainRef.current?.disconnect();
    } catch {
      // Ignore already stopped oscillator
    }
    sirenOscRef.current = null;
    sirenGainRef.current = null;
    setSirenActive(false);
  }, []);

  const startSiren = useCallback(async () => {
    stopSiren();
    const AudioContextCtor =
      window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    if (!AudioContextCtor) {
      throw new Error('Web Audio API unsupported');
    }
    if (!audioCtxRef.current) {
      audioCtxRef.current = new AudioContextCtor();
    }
    const ctx = audioCtxRef.current;
    if (ctx.state === 'suspended') {
      await ctx.resume();
    }

    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    osc.type = 'sawtooth';
    osc.frequency.setValueAtTime(760, ctx.currentTime);
    gain.gain.setValueAtTime(0.28, ctx.currentTime);
    osc.connect(gain);
    gain.connect(ctx.destination);
    osc.start();

    let high = false;
    sirenTimerRef.current = window.setInterval(() => {
      high = !high;
      osc.frequency.exponentialRampToValueAtTime(high ? 1380 : 680, ctx.currentTime + 0.25);
    }, 320);

    sirenOscRef.current = osc;
    sirenGainRef.current = gain;
    setSirenActive(true);
  }, [stopSiren]);

  const stopCamera = useCallback(() => {
    if (frameIntervalRef.current) {
      window.clearInterval(frameIntervalRef.current);
      frameIntervalRef.current = null;
    }
    if (streamRef.current) {
      streamRef.current.getTracks().forEach((tr) => tr.stop());
      streamRef.current = null;
    }
    if (videoRef.current) {
      videoRef.current.srcObject = null;
    }
    setCameraActive(false);
    setTorchActive(false);
  }, []);

  const startCamera = useCallback(
    async (facing: 'user' | 'environment') => {
      stopCamera();
      if (!navigator.mediaDevices?.getUserMedia) {
        throw new Error('Camera API unavailable in this browser context');
      }
      const stream = await navigator.mediaDevices.getUserMedia({
        video: {
          facingMode: { ideal: facing },
          width: { ideal: 640 },
          height: { ideal: 480 },
        },
        audio: false,
      });
      streamRef.current = stream;
      if (videoRef.current) {
        videoRef.current.srcObject = stream;
        await videoRef.current.play().catch(() => undefined);
      }
      setCameraFacing(facing);
      setCameraActive(true);
    },
    [stopCamera]
  );

  const toggleTorch = useCallback(
    async (desired?: boolean) => {
      const stream = streamRef.current;
      if (!stream) {
        throw new Error('Start camera first to access flashlight');
      }
      const videoTrack = stream.getVideoTracks()[0];
      if (!videoTrack) throw new Error('No video track active');
      const next = typeof desired === 'boolean' ? desired : !torchActive;
      const caps = videoTrack.getCapabilities?.() as MediaTrackCapabilities & { torch?: boolean };
      if (!caps?.torch) {
        throw new Error('Torch not supported on this lens/browser');
      }
      await videoTrack.applyConstraints({
        advanced: [{ torch: next } as MediaTrackConstraintSet],
      });
      setTorchActive(next);
    },
    [torchActive]
  );

  const requestGps = useCallback(() => {
    if (!navigator.geolocation) return;
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        setCoords({
          lat: pos.coords.latitude,
          lng: pos.coords.longitude,
          accuracy: Math.round(pos.coords.accuracy),
          speed: pos.coords.speed,
          ts: pos.timestamp,
        });
        setGpsActive(true);
      },
      () => {
        setGpsActive(false);
      },
      { enableHighAccuracy: true, timeout: 10000 }
    );

    if (gpsWatchRef.current === null) {
      gpsWatchRef.current = navigator.geolocation.watchPosition(
        (pos) => {
          setCoords({
            lat: pos.coords.latitude,
            lng: pos.coords.longitude,
            accuracy: Math.round(pos.coords.accuracy),
            speed: pos.coords.speed,
            ts: pos.timestamp,
          });
          setGpsActive(true);
        },
        () => undefined,
        { enableHighAccuracy: true, maximumAge: 5000 }
      );
    }
  }, []);

  const handleArmHardware = async () => {
    const AudioContextCtor =
      window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    if (AudioContextCtor) {
      if (!audioCtxRef.current) {
        audioCtxRef.current = new AudioContextCtor();
      }
      if (audioCtxRef.current.state === 'suspended') {
        await audioCtxRef.current.resume().catch(() => undefined);
      }
    }
    if ('speechSynthesis' in window) {
      const prime = new SpeechSynthesisUtterance('');
      prime.volume = 0;
      window.speechSynthesis.speak(prime);
    }
    requestGps();
    setHardwareArmed(true);
  };

  // Hold refs to relay functions so command handler stays stable
  const relayRef = useRef<{
    sendAck: (id: string, status: 'executed' | 'failed', detail?: string) => boolean;
    sendSnapshot: (dataUrl: string, facing: 'user' | 'environment') => boolean;
    sendAudioClip: (dataUrl: string, durationSec: number) => boolean;
    sendVideoClip: (dataUrl: string, durationSec: number, facing: 'user' | 'environment') => boolean;
  } | null>(null);

  const captureFrameDataUrl = useCallback((quality = 0.55, maxW = 480): string | null => {
    const video = videoRef.current;
    const canvas = canvasRef.current;
    if (!video || !canvas || video.readyState < 2) return null;
    const w = video.videoWidth || 640;
    const h = video.videoHeight || 480;
    const scale = Math.min(1, maxW / w);
    canvas.width = Math.round(w * scale);
    canvas.height = Math.round(h * scale);
    const ctx = canvas.getContext('2d');
    if (!ctx) return null;
    ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
    return canvas.toDataURL('image/jpeg', quality);
  }, []);

  const handleCommand = useCallback(
    async (cmd: CommandRecord) => {
      const ack = (status: 'executed' | 'failed', detail?: string) => {
        relayRef.current?.sendAck(cmd.id, status, detail);
      };

      setLastActionNote(`${cmd.action} (${new Date(cmd.createdAt).toLocaleTimeString()})`);

      try {
        switch (cmd.action) {
          case 'siren_start':
            await startSiren();
            ack('executed', 'Siren active');
            break;
          case 'siren_stop':
            stopSiren();
            ack('executed', 'Siren stopped');
            break;
          case 'ring_start':
            await startRing();
            ack('executed', 'Ringtone playing');
            break;
          case 'ring_stop':
            stopRing();
            ack('executed', 'Ringtone stopped');
            break;
          case 'vibrate': {
            const mode = cmd.payload?.pattern === 'sos' ? 'sos' : 'pulse';
            const pattern =
              mode === 'sos'
                ? [150, 80, 150, 80, 150, 200, 400, 80, 400, 80, 400, 200, 150, 80, 150, 80, 150]
                : [280, 120, 280, 120, 450];
            if ('vibrate' in navigator) {
              navigator.vibrate(pattern);
              ack('executed', `Vibration (${mode})`);
            } else {
              ack('failed', 'Vibration API unsupported on this browser');
            }
            break;
          }
          case 'speak_tts': {
            const text = String(cmd.payload?.text || '').trim();
            if (!text) {
              ack('failed', 'Empty message');
              return;
            }
            if (!('speechSynthesis' in window)) {
              ack('failed', 'Speech synthesis unsupported');
              return;
            }
            window.speechSynthesis.cancel();
            const utter = new SpeechSynthesisUtterance(text);
            const hasBengali = /[\u0980-\u09FF]/.test(text);
            utter.lang = hasBengali ? 'bn-BD' : 'en-US';
            utter.rate = 0.98;
            window.speechSynthesis.speak(utter);
            ack('executed', `Spoken: ${text.slice(0, 32)}`);
            break;
          }
          case 'lock_screen': {
            const message = String(cmd.payload?.message || t.agentLockedTitle);
            setLockMessage(message);
            setScreenLocked(true);
            ack('executed', 'Screen locked');
            break;
          }
          case 'unlock_screen':
            setScreenLocked(false);
            ack('executed', 'Screen unlocked');
            break;
          case 'camera_start': {
            const facing = cmd.payload?.facing === 'user' ? 'user' : 'environment';
            await startCamera(facing);
            ack('executed', `Camera started (${facing})`);
            break;
          }
          case 'camera_stop':
            stopCamera();
            ack('executed', 'Camera stopped');
            break;
          case 'camera_switch': {
            const nextFacing = cameraFacing === 'environment' ? 'user' : 'environment';
            await startCamera(nextFacing);
            ack('executed', `Switched to ${nextFacing}`);
            break;
          }
          case 'camera_snapshot': {
            const reqFacing =
              cmd.payload?.facing === 'user' || cmd.payload?.facing === 'environment'
                ? cmd.payload.facing
                : cameraFacing;
            if (!streamRef.current || reqFacing !== cameraFacing) {
              await startCamera(reqFacing);
              await new Promise((r) => window.setTimeout(r, 550));
            }
            const snap = captureFrameDataUrl(0.82, 960);
            if (snap) {
              relayRef.current?.sendSnapshot(snap, reqFacing);
              ack('executed', `Snapshot captured (${reqFacing})`);
            } else {
              ack('failed', 'Camera frame not ready');
            }
            break;
          }
          case 'video_clip': {
            if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
              ack('failed', 'MediaRecorder unavailable');
              return;
            }
            const recFacing = cmd.payload?.facing === 'user' ? 'user' : 'environment';
            const rawDur = Number(cmd.payload?.durationSec);
            const durSec =
              Number.isFinite(rawDur) && rawDur > 0
                ? Math.max(3, Math.min(45, Math.round(rawDur)))
                : 5;
            const recStream = await navigator.mediaDevices.getUserMedia({
              video: { facingMode: { ideal: recFacing }, width: { ideal: 480 }, height: { ideal: 360 } },
              audio: true,
            });
            let recorder: MediaRecorder;
            try {
              recorder = new MediaRecorder(recStream, { videoBitsPerSecond: 450_000 });
            } catch {
              recorder = new MediaRecorder(recStream);
            }
            const chunks: BlobPart[] = [];
            recorder.ondataavailable = (ev) => {
              if (ev.data.size > 0) chunks.push(ev.data);
            };
            recorder.onstop = () => {
              recStream.getTracks().forEach((tr) => tr.stop());
              const blob = new Blob(chunks, { type: recorder.mimeType || 'video/webm' });
              const reader = new FileReader();
              reader.onloadend = () => {
                if (typeof reader.result === 'string') {
                  relayRef.current?.sendVideoClip(reader.result, durSec, recFacing);
                  ack('executed', `${durSec}s ${recFacing} video sent`);
                }
              };
              reader.readAsDataURL(blob);
            };
            recorder.start();
            window.setTimeout(() => {
              if (recorder.state === 'recording') recorder.stop();
            }, durSec * 1000);
            break;
          }
          case 'screen_record': {
            if (!navigator.mediaDevices?.getDisplayMedia || typeof MediaRecorder === 'undefined') {
              ack('failed', 'Screen capture unsupported in this mobile browser (use Android APK)');
              return;
            }
            const rawDur = Number(cmd.payload?.durationSec);
            const durSec =
              Number.isFinite(rawDur) && rawDur > 0
                ? Math.max(3, Math.min(30, Math.round(rawDur)))
                : 10;
            const scrStream = await navigator.mediaDevices.getDisplayMedia({
              video: true,
              audio: false,
            });
            let recorder: MediaRecorder;
            try {
              recorder = new MediaRecorder(scrStream, { videoBitsPerSecond: 450_000 });
            } catch {
              recorder = new MediaRecorder(scrStream);
            }
            const chunks: BlobPart[] = [];
            recorder.ondataavailable = (ev) => {
              if (ev.data.size > 0) chunks.push(ev.data);
            };
            recorder.onstop = () => {
              scrStream.getTracks().forEach((tr) => tr.stop());
              const blob = new Blob(chunks, { type: recorder.mimeType || 'video/webm' });
              const reader = new FileReader();
              reader.onloadend = () => {
                if (typeof reader.result === 'string') {
                  relayRef.current?.sendVideoClip(reader.result, durSec, 'environment');
                  ack('executed', `${durSec}s screen recording sent`);
                }
              };
              reader.readAsDataURL(blob);
            };
            recorder.start();
            window.setTimeout(() => {
              if (recorder.state === 'recording') recorder.stop();
            }, durSec * 1000);
            break;
          }
          case 'torch_toggle':
            await toggleTorch();
            ack('executed', 'Torch toggled');
            break;
          case 'screen_flash': {
            setScreenFlashActive(true);
            if (flashTimerRef.current) window.clearTimeout(flashTimerRef.current);
            flashTimerRef.current = window.setTimeout(() => {
              setScreenFlashActive(false);
            }, 4500);
            ack('executed', 'Screen strobe active (4.5s)');
            break;
          }
          case 'wake_lock_toggle': {
            if (wakeLockActive && wakeLockRef.current) {
              await wakeLockRef.current.release();
              wakeLockRef.current = null;
              setWakeLockActive(false);
              ack('executed', 'Wake lock released');
            } else if ('wakeLock' in navigator) {
              const sentinel = await (
                navigator as unknown as {
                  wakeLock: { request: (type: 'screen') => Promise<{ release: () => Promise<void> }> };
                }
              ).wakeLock.request('screen');
              wakeLockRef.current = sentinel;
              setWakeLockActive(true);
              ack('executed', 'Wake lock active');
            } else {
              ack('failed', 'Wake Lock API unsupported');
            }
            break;
          }
          case 'gps_request':
            requestGps();
            ack('executed', 'GPS refresh requested');
            break;
          case 'audio_record':
          case 'audio_record_10': {
            if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
              ack('failed', 'MediaRecorder unavailable');
              return;
            }
            const durSec = cmd.action === 'audio_record_10' ? 10 : 5;
            setMicRecording(true);
            const micStream = await navigator.mediaDevices.getUserMedia({ audio: true });
            const recorder = new MediaRecorder(micStream);
            const chunks: BlobPart[] = [];
            recorder.ondataavailable = (ev) => {
              if (ev.data.size > 0) chunks.push(ev.data);
            };
            recorder.onstop = () => {
              micStream.getTracks().forEach((tr) => tr.stop());
              setMicRecording(false);
              const blob = new Blob(chunks, { type: recorder.mimeType || 'audio/webm' });
              const reader = new FileReader();
              reader.onloadend = () => {
                if (typeof reader.result === 'string') {
                  relayRef.current?.sendAudioClip(reader.result, durSec);
                  ack('executed', `${durSec}s audio clip sent`);
                }
              };
              reader.readAsDataURL(blob);
            };
            recorder.start();
            window.setTimeout(() => {
              if (recorder.state === 'recording') recorder.stop();
            }, durSec * 1000);
            break;
          }
          case 'push_alert': {
            const msgText = String(cmd.payload?.message || 'Alert from controller');
            setAlertBanner(msgText);
            ack('executed', 'Alert displayed');
            break;
          }
          case 'open_url': {
            const url = String(cmd.payload?.url || '').trim();
            if (!url) {
              ack('failed', 'Empty URL');
              return;
            }
            setRequestedLink(url);
            ack('executed', `Link ready: ${url.slice(0, 40)}`);
            break;
          }
        }
      } catch (err) {
        const message = err instanceof Error ? err.message : 'Command failed';
        ack('failed', message);
      }
    },
    [
      cameraFacing,
      captureFrameDataUrl,
      requestGps,
      startCamera,
      startSiren,
      stopCamera,
      stopSiren,
      t.agentLockedTitle,
      toggleTorch,
      wakeLockActive,
    ]
  );

  const relay = useRelaySocket({
    roomCode,
    role: 'target',
    deviceName,
    onCommandReceived: handleCommand,
  });

  relayRef.current = {
    sendAck: relay.sendAck,
    sendSnapshot: relay.sendSnapshot,
    sendAudioClip: relay.sendAudioClip,
    sendVideoClip: relay.sendVideoClip,
  };

  // Battery API listener
  useEffect(() => {
    const nav = navigator as unknown as { getBattery?: () => Promise<BatteryManagerLike> };
    if (!nav.getBattery) return;
    let batteryRef: BatteryManagerLike | null = null;
    const syncBattery = () => {
      if (!batteryRef) return;
      setBatteryLevel(Math.round(batteryRef.level * 100));
      setBatteryCharging(batteryRef.charging);
    };
    nav
      .getBattery()
      .then((bat) => {
        batteryRef = bat;
        syncBattery();
        bat.addEventListener('levelchange', syncBattery);
        bat.addEventListener('chargingchange', syncBattery);
      })
      .catch(() => undefined);

    return () => {
      if (batteryRef) {
        batteryRef.removeEventListener('levelchange', syncBattery);
        batteryRef.removeEventListener('chargingchange', syncBattery);
      }
    };
  }, []);

  const { sendMediaFrame, sendTelemetry } = relay;

  // Stream video frames over WebSocket while camera is active
  useEffect(() => {
    if (!cameraActive) return;
    frameIntervalRef.current = window.setInterval(() => {
      const frame = captureFrameDataUrl(0.5, 420);
      if (frame) {
        sendMediaFrame(frame, cameraFacing);
      }
    }, 220);

    return () => {
      if (frameIntervalRef.current) {
        window.clearInterval(frameIntervalRef.current);
        frameIntervalRef.current = null;
      }
    };
  }, [cameraActive, cameraFacing, captureFrameDataUrl, sendMediaFrame]);

  // Publish live telemetry periodically and on state change
  useEffect(() => {
    const buildTelemetry = (): DeviceTelemetry => {
      const conn = (navigator as unknown as { connection?: NetworkInformationLike }).connection;
      return {
        deviceName,
        platform: navigator.platform || 'Mobile Web',
        batteryLevel,
        batteryCharging,
        networkType: conn?.effectiveType || (navigator.onLine ? 'online' : 'offline'),
        downlinkMbps: typeof conn?.downlink === 'number' ? conn.downlink : null,
        rttMs: typeof conn?.rtt === 'number' ? conn.rtt : null,
        latitude: coords.lat,
        longitude: coords.lng,
        accuracyMeters: coords.accuracy,
        speedMps: coords.speed,
        gpsTimestamp: coords.ts,
        cameraActive,
        cameraFacing,
        torchActive,
        sirenActive,
        ringActive,
        screenLocked,
        wakeLockActive,
        screenFlashActive,
        micRecording,
        screenWidth: window.innerWidth,
        screenHeight: window.innerHeight,
        updatedAt: Date.now(),
      };
    };

    sendTelemetry(buildTelemetry());
    const timer = window.setInterval(() => {
      sendTelemetry(buildTelemetry());
    }, 3000);

    return () => window.clearInterval(timer);
  }, [
    batteryCharging,
    batteryLevel,
    cameraActive,
    cameraFacing,
    coords,
    deviceName,
    micRecording,
    screenFlashActive,
    screenLocked,
    sendTelemetry,
    sirenActive,
    torchActive,
    wakeLockActive,
  ]);

  // Cleanup hardware on unmount
  useEffect(() => {
    return () => {
      stopSiren();
      stopRing();
      stopCamera();
      if (gpsWatchRef.current !== null && navigator.geolocation) {
        navigator.geolocation.clearWatch(gpsWatchRef.current);
      }
      wakeLockRef.current?.release().catch(() => undefined);
    };
  }, [stopCamera, stopRing, stopSiren]);

  return (
    <div
      className={`relative overflow-hidden rounded-xl border border-slate-200 bg-white ${
        compact ? 'p-4' : 'mx-auto max-w-md p-5'
      }`}
    >
      {/* Screen Flash Strobe Overlay */}
      {screenFlashActive && (
        <div
          className="fixed inset-0 z-50 flex flex-col items-center justify-center bg-amber-400 text-slate-950 animate-pulse"
          onClick={() => setScreenFlashActive(false)}
        >
          <ShieldAlert className="h-14 w-14" />
          <p className="mt-3 text-lg font-bold">{t.screenFlash}</p>
        </div>
      )}

      {/* Remote Screen Lock Overlay */}
      {screenLocked && (
        <div className="fixed inset-0 z-50 flex flex-col items-center justify-center bg-slate-950 px-6 text-center text-white">
          <div className="flex h-16 w-16 items-center justify-center rounded-2xl bg-rose-600/20 text-rose-400">
            <Lock className="h-8 w-8" />
          </div>
          <h3 className="mt-5 text-xl font-bold">{t.agentLockedTitle}</h3>
          <p className="mt-2 max-w-xs text-sm leading-relaxed text-slate-300">{lockMessage}</p>
          <button
            type="button"
            onClick={() => setScreenLocked(false)}
            className="mt-8 min-h-[44px] rounded-lg border border-slate-700 px-5 py-2.5 text-xs font-medium text-slate-300 hover:bg-slate-900"
          >
            {t.unlockScreen}
          </button>
        </div>
      )}

      <div className="flex items-start justify-between gap-3 border-b border-slate-100 pb-4">
        <div>
          <h2 className="text-lg font-bold text-slate-900">{t.agentTitle}</h2>
          <p className="mt-0.5 text-xs text-slate-600">{t.agentSubtitle}</p>
        </div>
        <div className="text-right">
          <div className="font-mono text-sm font-bold tracking-wider text-slate-900 tabular-nums">
            {roomCode}
          </div>
          <div className="text-xs text-slate-500">
            {relay.socketStatus === 'open' ? (
              <span className="font-medium text-emerald-700">
                {relay.presence.controllerCount > 0 ? 'Controller Online' : 'Relay Ready'}
              </span>
            ) : (
              <span className="text-amber-700">Reconnecting...</span>
            )}
          </div>
        </div>
      </div>

      {/* Urgent Alert Banner */}
      {alertBanner && (
        <div className="mt-4 flex items-start justify-between gap-3 rounded-lg border border-rose-200 bg-rose-50 p-3.5 text-rose-900">
          <div className="flex items-start gap-2.5">
            <Bell className="mt-0.5 h-4 w-4 shrink-0 text-rose-600" />
            <p className="text-sm font-medium leading-snug">{alertBanner}</p>
          </div>
          <button
            type="button"
            onClick={() => setAlertBanner(null)}
            className="min-h-[36px] shrink-0 rounded-md border border-rose-200 bg-white px-2.5 text-xs font-medium text-rose-800 hover:bg-rose-100"
          >
            {t.agentDismissAlert}
          </button>
        </div>
      )}

      {/* Remote URL / Dialer Link */}
      {requestedLink && (
        <div className="mt-4 flex items-center justify-between gap-3 rounded-lg border border-sky-200 bg-sky-50 p-3.5">
          <div className="min-w-0">
            <div className="text-xs font-medium text-sky-900">{t.agentOpenRequestedLink}</div>
            <div className="truncate font-mono text-xs text-sky-700">{requestedLink}</div>
          </div>
          <a
            href={requestedLink}
            target="_blank"
            rel="noreferrer"
            className="inline-flex min-h-[44px] shrink-0 items-center gap-1.5 rounded-lg bg-sky-700 px-3.5 text-xs font-medium text-white hover:bg-sky-800"
          >
            <ExternalLink className="h-3.5 w-3.5" />
            <span>Open</span>
          </a>
        </div>
      )}

      {/* Live Status Grid */}
      <div className="mt-4 grid grid-cols-2 gap-3">
        <div className="rounded-lg border border-slate-200 bg-slate-50 p-3">
          <div className="flex items-center gap-1.5 text-xs text-slate-500">
            {batteryCharging ? (
              <BatteryCharging className="h-3.5 w-3.5 text-emerald-600" />
            ) : (
              <BatteryMedium className="h-3.5 w-3.5 text-slate-500" />
            )}
            <span>{t.batteryLabel}</span>
          </div>
          <div className="mt-1 font-mono text-base font-semibold text-slate-900 tabular-nums">
            {batteryLevel !== null ? `${batteryLevel}%` : 'N/A'}
          </div>
        </div>

        <div className="rounded-lg border border-slate-200 bg-slate-50 p-3">
          <div className="flex items-center gap-1.5 text-xs text-slate-500">
            <Wifi className="h-3.5 w-3.5 text-slate-500" />
            <span>{t.networkLabel}</span>
          </div>
          <div className="mt-1 font-mono text-base font-semibold uppercase text-slate-900 tabular-nums">
            {relay.serverPingMs !== null ? `${relay.serverPingMs} ms` : '—'}
          </div>
        </div>
      </div>

      {/* Camera Preview (hidden unless cameraActive) */}
      <div className={`mt-4 ${cameraActive ? 'block' : 'hidden'}`}>
        <div className="mb-1.5 flex items-center justify-between text-xs text-slate-600">
          <span className="flex items-center gap-1.5 font-medium">
            <Camera className="h-3.5 w-3.5 text-sky-700" />
            {t.agentCameraPreview}
          </span>
          {torchActive && (
            <span className="flex items-center gap-1 font-medium text-amber-700">
              <Flashlight className="h-3.5 w-3.5" />
              Torch On
            </span>
          )}
        </div>
        <div className="overflow-hidden rounded-lg border border-slate-200 bg-slate-950">
          <video
            ref={videoRef}
            playsInline
            muted
            className="aspect-video w-full object-cover"
          />
        </div>
      </div>
      <canvas ref={canvasRef} className="hidden" />

      {/* Active hardware states */}
      {(sirenActive || micRecording || wakeLockActive) && (
        <div className="mt-4 space-y-2">
          {sirenActive && (
            <div className="flex items-center justify-between rounded-lg border border-rose-200 bg-rose-50 px-3.5 py-2.5">
              <span className="flex items-center gap-2 text-xs font-semibold text-rose-800">
                <Volume2 className="h-4 w-4" />
                Siren Playing
              </span>
              <button
                type="button"
                onClick={stopSiren}
                className="inline-flex min-h-[36px] items-center gap-1 rounded-md bg-rose-700 px-3 text-xs font-medium text-white"
              >
                <VolumeX className="h-3.5 w-3.5" />
                <span>{t.sirenStop}</span>
              </button>
            </div>
          )}
          {micRecording && (
            <div className="flex items-center gap-2 rounded-lg border border-amber-200 bg-amber-50 px-3.5 py-2.5 text-xs font-medium text-amber-900">
              <Mic className="h-4 w-4 text-amber-700" />
              <span>Recording 5s Microphone Clip...</span>
            </div>
          )}
        </div>
      )}

      {/* Mobile Thumb-Zone Primary Permissions */}
      <div className="mt-5 space-y-2.5">
        <button
          type="button"
          onClick={handleArmHardware}
          className={`flex min-h-[48px] w-full items-center justify-center gap-2 rounded-xl px-4 text-sm font-semibold transition-colors ${
            hardwareArmed
              ? 'border border-emerald-200 bg-emerald-50 text-emerald-800'
              : 'bg-slate-900 text-white hover:bg-slate-800'
          }`}
        >
          {hardwareArmed ? <CheckCircle2 className="h-4 w-4" /> : <Radio className="h-4 w-4" />}
          <span>{hardwareArmed ? t.hardwareArmed : t.armHardwareBtn}</span>
        </button>

        <button
          type="button"
          onClick={requestGps}
          className={`flex min-h-[48px] w-full items-center justify-center gap-2 rounded-xl border px-4 text-sm font-medium transition-colors ${
            gpsActive
              ? 'border-sky-200 bg-sky-50 text-sky-900'
              : 'border-slate-200 bg-white text-slate-800 hover:bg-slate-50'
          }`}
        >
          <MapPin className="h-4 w-4" />
          <span>
            {gpsActive && coords.lat !== null
              ? `${t.gpsActive} (${coords.lat.toFixed(4)}, ${coords.lng?.toFixed(4)})`
              : t.enableGpsBtn}
          </span>
        </button>

        <button
          type="button"
          onClick={() =>
            relay.sendNotification({
              id: `test_${Date.now()}`,
              appName: 'DuraLink Test',
              packageName: 'com.duralink.agent',
              title: lang === 'bn' ? 'টেস্ট নোটিফিকেশন' : 'Test Notification',
              text:
                lang === 'bn'
                  ? 'টার্গেট ফোন থেকে লাইভ নোটিফিকেশন রিলে কাজ করছে।'
                  : 'Live notification relay from target device is working.',
              timestamp: Date.now(),
            })
          }
          className="flex min-h-[44px] w-full items-center justify-center gap-2 rounded-xl border border-slate-200 bg-slate-50 px-4 text-xs font-medium text-slate-700 transition-colors hover:bg-slate-100"
        >
          <Bell className="h-4 w-4" />
          <span>
            {lang === 'bn'
              ? 'টেস্ট নোটিফিকেশন পাঠান (APK-তে সব অ্যাপের নোটিফিকেশন আসে)'
              : 'Send Test Notification (APK forwards all OS notifications)'}
          </span>
        </button>
      </div>

      {lastActionNote && (
        <div className="mt-4 border-t border-slate-100 pt-3 text-xs text-slate-500">
          Last command: <span className="font-mono text-slate-700">{lastActionNote}</span>
        </div>
      )}
    </div>
  );
}
