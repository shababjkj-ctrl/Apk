import { useCallback, useEffect, useRef, useState } from 'react';
import type {
  AudioClipItem,
  ClientRole,
  CommandAction,
  CommandRecord,
  DeviceTelemetry,
  PhoneNotification,
  RoomPresence,
  SnapshotItem,
  VideoClipItem,
  WsIncomingMessage,
  WsOutgoingMessage,
} from '../types';

export interface RelayState {
  socketStatus: 'connecting' | 'open' | 'closed';
  presence: RoomPresence;
  telemetry: DeviceTelemetry | null;
  history: CommandRecord[];
  notifications: PhoneNotification[];
  liveFrame: { dataUrl: string; facing: 'user' | 'environment'; ts: number } | null;
  snapshots: SnapshotItem[];
  audioClips: AudioClipItem[];
  videoClips: VideoClipItem[];
  serverPingMs: number | null;
  targetPingMs: number | null;
  lastError: string | null;
}

interface UseRelayOptions {
  roomCode: string;
  role: ClientRole;
  deviceName?: string;
  enabled?: boolean;
  onCommandReceived?: (command: CommandRecord) => void;
}

export function useRelaySocket({
  roomCode,
  role,
  deviceName,
  enabled = true,
  onCommandReceived,
}: UseRelayOptions) {
  const wsRef = useRef<WebSocket | null>(null);
  const reconnectTimerRef = useRef<number | null>(null);
  const onCommandRef = useRef(onCommandReceived);
  onCommandRef.current = onCommandReceived;

  const [state, setState] = useState<RelayState>({
    socketStatus: 'connecting',
    presence: { roomCode, controllerCount: 0, targetCount: 0 },
    telemetry: null,
    history: [],
    notifications: [],
    liveFrame: null,
    snapshots: [],
    audioClips: [],
    videoClips: [],
    serverPingMs: null,
    targetPingMs: null,
    lastError: null,
  });

  const sendRaw = useCallback((msg: WsIncomingMessage) => {
    const ws = wsRef.current;
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(msg));
      return true;
    }
    return false;
  }, []);

  useEffect(() => {
    if (!enabled || !roomCode) return;

    let cancelled = false;
    let attempt = 0;

    const connect = () => {
      if (cancelled) return;
      const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
      const url = `${proto}//${window.location.host}/ws`;

      setState((prev) => ({
        ...prev,
        socketStatus: 'connecting',
        lastError: null,
      }));

      const ws = new WebSocket(url);
      wsRef.current = ws;

      ws.onopen = () => {
        if (cancelled) {
          ws.close();
          return;
        }
        attempt = 0;
        setState((prev) => ({ ...prev, socketStatus: 'open', lastError: null }));
        ws.send(
          JSON.stringify({
            type: 'join',
            roomCode,
            role,
            deviceName,
          } satisfies WsIncomingMessage)
        );
      };

      ws.onmessage = (event) => {
        let msg: WsOutgoingMessage;
        try {
          msg = JSON.parse(event.data) as WsOutgoingMessage;
        } catch {
          return;
        }

        switch (msg.type) {
          case 'room:state':
            setState((prev) => ({
              ...prev,
              presence: msg.presence,
              telemetry: msg.telemetry,
              history: msg.history,
              notifications: msg.notifications || [],
            }));
            break;
          case 'notification:new':
            setState((prev) => {
              const exists = prev.notifications.some(
                (n) => n.id === msg.notification.id && n.timestamp === msg.notification.timestamp
              );
              if (exists) return prev;
              return {
                ...prev,
                notifications: [msg.notification, ...prev.notifications].slice(0, 50),
              };
            });
            break;
          case 'presence:update':
            setState((prev) => ({
              ...prev,
              presence: msg.presence,
              liveFrame: msg.presence.targetCount === 0 ? null : prev.liveFrame,
            }));
            break;
          case 'telemetry:update':
            setState((prev) => ({
              ...prev,
              telemetry: msg.data,
            }));
            break;
          case 'command:recorded':
            setState((prev) => {
              if (prev.history.some((h) => h.id === msg.command.id)) return prev;
              return {
                ...prev,
                history: [msg.command, ...prev.history].slice(0, 60),
              };
            });
            break;
          case 'command:ack':
            setState((prev) => ({
              ...prev,
              history: prev.history.map((item) =>
                item.id === msg.id
                  ? { ...item, status: msg.status, detail: msg.detail, ackAt: msg.ackAt }
                  : item
              ),
            }));
            break;
          case 'command:dispatch':
            onCommandRef.current?.(msg.command);
            break;
          case 'media:frame':
            setState((prev) => ({
              ...prev,
              liveFrame: { dataUrl: msg.dataUrl, facing: msg.facing, ts: msg.ts },
            }));
            break;
          case 'media:snapshot':
            setState((prev) => {
              if (prev.snapshots.some((s) => s.id === msg.id)) return prev;
              return {
                ...prev,
                snapshots: [
                  {
                    id: msg.id,
                    dataUrl: msg.dataUrl,
                    facing: msg.facing,
                    capturedAt: msg.capturedAt,
                  },
                  ...prev.snapshots,
                ].slice(0, 12),
              };
            });
            break;
          case 'audio:clip':
            setState((prev) => {
              if (prev.audioClips.some((a) => a.id === msg.id)) return prev;
              return {
                ...prev,
                audioClips: [
                  {
                    id: msg.id,
                    dataUrl: msg.dataUrl,
                    durationSec: msg.durationSec,
                    capturedAt: msg.capturedAt,
                  },
                  ...prev.audioClips,
                ].slice(0, 10),
              };
            });
            break;
          case 'media:video':
            setState((prev) => {
              if (prev.videoClips.some((v) => v.id === msg.id)) return prev;
              return {
                ...prev,
                videoClips: [
                  {
                    id: msg.id,
                    dataUrl: msg.dataUrl,
                    durationSec: msg.durationSec,
                    facing: msg.facing,
                    capturedAt: msg.capturedAt,
                  },
                  ...prev.videoClips,
                ].slice(0, 6),
              };
            });
            break;
          case 'pong':
            setState((prev) => ({
              ...prev,
              serverPingMs: Math.max(1, Date.now() - msg.clientTs),
            }));
            break;
          case 'target:ping':
            if (role === 'target') {
              ws.send(
                JSON.stringify({
                  type: 'target:pong',
                  clientTs: msg.clientTs,
                } satisfies WsIncomingMessage)
              );
            }
            break;
          case 'target:pong':
            if (role === 'controller') {
              setState((prev) => ({
                ...prev,
                targetPingMs: Math.max(1, Date.now() - msg.clientTs),
              }));
            }
            break;
          case 'error':
            setState((prev) => ({ ...prev, lastError: msg.message }));
            break;
        }
      };

      ws.onclose = () => {
        if (cancelled) return;
        setState((prev) => ({ ...prev, socketStatus: 'closed' }));
        const delay = Math.min(5000, 600 * Math.pow(1.5, attempt));
        attempt += 1;
        reconnectTimerRef.current = window.setTimeout(connect, delay);
      };

      ws.onerror = () => {
        ws.close();
      };
    };

    connect();

    const pingInterval = window.setInterval(() => {
      const ws = wsRef.current;
      if (ws && ws.readyState === WebSocket.OPEN) {
        const now = Date.now();
        ws.send(JSON.stringify({ type: 'ping', clientTs: now } satisfies WsIncomingMessage));
        if (role === 'controller') {
          ws.send(
            JSON.stringify({ type: 'target:ping', clientTs: now } satisfies WsIncomingMessage)
          );
        }
      }
    }, 4000);

    return () => {
      cancelled = true;
      window.clearInterval(pingInterval);
      if (reconnectTimerRef.current) {
        window.clearTimeout(reconnectTimerRef.current);
      }
      wsRef.current?.close();
      wsRef.current = null;
    };
  }, [roomCode, role, deviceName, enabled]);

  const sendCommand = useCallback(
    (action: CommandAction, payload?: Record<string, unknown>) => {
      const id = `cmd_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`;
      return sendRaw({
        type: 'command:send',
        id,
        action,
        payload,
      });
    },
    [sendRaw]
  );

  const sendAck = useCallback(
    (id: string, status: 'executed' | 'failed', detail?: string) => {
      return sendRaw({
        type: 'command:ack',
        id,
        status,
        detail,
      });
    },
    [sendRaw]
  );

  const sendTelemetry = useCallback(
    (data: DeviceTelemetry) => {
      return sendRaw({
        type: 'telemetry:update',
        data,
      });
    },
    [sendRaw]
  );

  const sendMediaFrame = useCallback(
    (dataUrl: string, facing: 'user' | 'environment') => {
      return sendRaw({
        type: 'media:frame',
        dataUrl,
        facing,
        ts: Date.now(),
      });
    },
    [sendRaw]
  );

  const sendSnapshot = useCallback(
    (dataUrl: string, facing: 'user' | 'environment') => {
      return sendRaw({
        type: 'media:snapshot',
        id: `snap_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
        dataUrl,
        facing,
        capturedAt: Date.now(),
      });
    },
    [sendRaw]
  );

  const sendAudioClip = useCallback(
    (dataUrl: string, durationSec: number) => {
      return sendRaw({
        type: 'audio:clip',
        id: `aud_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
        dataUrl,
        durationSec,
        capturedAt: Date.now(),
      });
    },
    [sendRaw]
  );

  const sendVideoClip = useCallback(
    (dataUrl: string, durationSec: number, facing: 'user' | 'environment') => {
      return sendRaw({
        type: 'media:video',
        id: `vid_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
        dataUrl,
        durationSec,
        facing,
        capturedAt: Date.now(),
      });
    },
    [sendRaw]
  );

  const sendNotification = useCallback(
    (notification: PhoneNotification) => {
      return sendRaw({
        type: 'notification:new',
        notification,
      });
    },
    [sendRaw]
  );

  return {
    ...state,
    sendCommand,
    sendAck,
    sendTelemetry,
    sendNotification,
    sendMediaFrame,
    sendSnapshot,
    sendAudioClip,
    sendVideoClip,
  };
}
