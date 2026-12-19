export type ClientRole = 'controller' | 'target';

export type CommandAction =
  | 'siren_start'
  | 'siren_stop'
  | 'ring_start'
  | 'ring_stop'
  | 'vibrate'
  | 'speak_tts'
  | 'lock_screen'
  | 'unlock_screen'
  | 'camera_start'
  | 'camera_stop'
  | 'camera_switch'
  | 'camera_snapshot'
  | 'video_clip'
  | 'screen_record'
  | 'torch_toggle'
  | 'screen_flash'
  | 'wake_lock_toggle'
  | 'gps_request'
  | 'audio_record'
  | 'audio_record_10'
  | 'open_url'
  | 'push_alert';

export interface DeviceTelemetry {
  deviceName: string;
  platform: string;
  batteryLevel: number | null;
  batteryCharging: boolean | null;
  networkType: string | null;
  downlinkMbps: number | null;
  rttMs: number | null;
  latitude: number | null;
  longitude: number | null;
  accuracyMeters: number | null;
  speedMps: number | null;
  gpsTimestamp: number | null;
  cameraActive: boolean;
  cameraFacing: 'user' | 'environment';
  torchActive: boolean;
  sirenActive: boolean;
  ringActive?: boolean;
  screenLocked: boolean;
  wakeLockActive: boolean;
  screenFlashActive: boolean;
  micRecording: boolean;
  screenWidth: number;
  screenHeight: number;
  updatedAt: number;
}

export interface CommandRecord {
  id: string;
  action: CommandAction;
  payload?: Record<string, unknown>;
  source: 'console' | 'webhook' | 'telegram';
  status: 'sent' | 'executed' | 'failed';
  detail?: string;
  createdAt: number;
  ackAt?: number;
}

export interface TelegramPairedChat {
  chatId: string;
  label: string;
  roomCode: string;
  pairedAt: number;
}

export interface OnlineDeviceSummary {
  roomCode: string;
  targetCount: number;
  deviceName: string;
  batteryLevel: number | null;
  lastActivityAt: number;
}

export interface TelegramStatus {
  configured: boolean;
  running: boolean;
  botUsername: string | null;
  botName: string | null;
  lastError: string | null;
  defaultRoom: string;
  autoConnectEnabled: boolean;
  pairedChats: TelegramPairedChat[];
  onlineDevices: OnlineDeviceSummary[];
}

export interface RoomPresence {
  roomCode: string;
  controllerCount: number;
  targetCount: number;
}

export interface SnapshotItem {
  id: string;
  dataUrl: string;
  capturedAt: number;
  facing: 'user' | 'environment';
}

export interface AudioClipItem {
  id: string;
  dataUrl: string;
  durationSec: number;
  capturedAt: number;
}

export interface VideoClipItem {
  id: string;
  dataUrl: string;
  durationSec: number;
  facing: 'user' | 'environment';
  capturedAt: number;
}

export interface PhoneNotification {
  id: string;
  appName: string;
  packageName: string;
  title: string;
  text: string;
  timestamp: number;
}

export type WsIncomingMessage =
  | {
      type: 'join';
      roomCode: string;
      role: ClientRole;
      deviceName?: string;
    }
  | {
      type: 'command:send';
      id: string;
      action: CommandAction;
      payload?: Record<string, unknown>;
    }
  | {
      type: 'command:ack';
      id: string;
      status: 'executed' | 'failed';
      detail?: string;
    }
  | {
      type: 'telemetry:update';
      data: DeviceTelemetry;
    }
  | {
      type: 'notification:new';
      notification: PhoneNotification;
    }
  | {
      type: 'media:frame';
      dataUrl: string;
      facing: 'user' | 'environment';
      ts: number;
    }
  | {
      type: 'media:snapshot';
      id: string;
      dataUrl: string;
      facing: 'user' | 'environment';
      capturedAt: number;
    }
  | {
      type: 'audio:clip';
      id: string;
      dataUrl: string;
      durationSec: number;
      capturedAt: number;
    }
  | {
      type: 'media:video';
      id: string;
      dataUrl: string;
      durationSec: number;
      facing: 'user' | 'environment';
      capturedAt: number;
    }
  | {
      type: 'ping';
      clientTs: number;
    }
  | {
      type: 'target:ping';
      clientTs: number;
    }
  | {
      type: 'target:pong';
      clientTs: number;
    };

export type WsOutgoingMessage =
  | {
      type: 'room:state';
      presence: RoomPresence;
      telemetry: DeviceTelemetry | null;
      history: CommandRecord[];
      notifications: PhoneNotification[];
    }
  | {
      type: 'presence:update';
      presence: RoomPresence;
    }
  | {
      type: 'command:dispatch';
      command: CommandRecord;
    }
  | {
      type: 'command:recorded';
      command: CommandRecord;
    }
  | {
      type: 'command:ack';
      id: string;
      status: 'executed' | 'failed';
      detail?: string;
      ackAt: number;
    }
  | {
      type: 'telemetry:update';
      data: DeviceTelemetry;
    }
  | {
      type: 'notification:new';
      notification: PhoneNotification;
    }
  | {
      type: 'media:frame';
      dataUrl: string;
      facing: 'user' | 'environment';
      ts: number;
    }
  | {
      type: 'media:snapshot';
      id: string;
      dataUrl: string;
      facing: 'user' | 'environment';
      capturedAt: number;
    }
  | {
      type: 'audio:clip';
      id: string;
      dataUrl: string;
      durationSec: number;
      capturedAt: number;
    }
  | {
      type: 'media:video';
      id: string;
      dataUrl: string;
      durationSec: number;
      facing: 'user' | 'environment';
      capturedAt: number;
    }
  | {
      type: 'pong';
      clientTs: number;
      serverTs: number;
    }
  | {
      type: 'target:ping';
      clientTs: number;
    }
  | {
      type: 'target:pong';
      clientTs: number;
    }
  | {
      type: 'error';
      message: string;
    };
