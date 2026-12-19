import fs from 'fs';
import path from 'path';
import type {
  CommandAction,
  CommandRecord,
  DeviceTelemetry,
  OnlineDeviceSummary,
  PhoneNotification,
  TelegramPairedChat,
  TelegramStatus,
} from '../src/types.ts';

interface TelegramBridgeDeps {
  getRoomInfo: (roomCode: string) => {
    exists: boolean;
    targetCount: number;
    telemetry: DeviceTelemetry | null;
    notifications: PhoneNotification[];
  };
  listOnlineDevices: () => OnlineDeviceSummary[];
  dispatchCommand: (
    roomCode: string,
    action: CommandAction,
    payload: Record<string, unknown> | undefined
  ) => { ok: boolean; targetsConnected: number; record?: CommandRecord };
}

interface TgUpdate {
  update_id: number;
  message?: {
    message_id: number;
    chat: { id: number; first_name?: string; username?: string; title?: string };
    from?: { id: number; first_name?: string; username?: string };
    text?: string;
  };
  callback_query?: {
    id: string;
    from: { id: number; first_name?: string; username?: string };
    message?: { chat: { id: number }; message_id: number };
    data?: string;
  };
}

function normalizeCode(raw: string): string {
  return raw.toUpperCase().replace(/[^A-Z0-9]/g, '').slice(0, 8);
}

function dataUrlToBlob(dataUrl: string): { blob: Blob; ext: string } | null {
  const match = dataUrl.match(/^data:([^;]+);base64,(.+)$/);
  if (!match) return null;
  const mime = match[1];
  const base64 = match[2];
  const buffer = Buffer.from(base64, 'base64');
  const ext = mime.includes('jpeg') || mime.includes('jpg')
    ? 'jpg'
    : mime.includes('png')
    ? 'png'
    : mime.includes('mp4')
    ? 'mp4'
    : mime.includes('ogg')
    ? 'ogg'
    : 'webm';
  return { blob: new Blob([buffer], { type: mime }), ext };
}

type MenuPage = 'home' | 'camera' | 'screen_audio' | 'alarms' | 'notifs';
type PromptMode = 'say' | 'alert' | 'open';

interface BotConfigFile {
  telegramBotToken?: string;
  telegramAllowedChatIds?: string;
  defaultRoom?: string;
}

function loadBotConfigFile(): BotConfigFile {
  try {
    const cfgPath = path.resolve(process.cwd(), 'bot.config.json');
    if (!fs.existsSync(cfgPath)) return {};
    const parsed = JSON.parse(fs.readFileSync(cfgPath, 'utf8')) as BotConfigFile;
    return parsed && typeof parsed === 'object' ? parsed : {};
  } catch {
    return {};
  }
}

export class TelegramBotBridge {
  private token: string;
  private defaultRoom: string;
  private allowedChatIds: Set<string>;
  private deps: TelegramBridgeDeps;
  private pairedChats = new Map<string, TelegramPairedChat>();
  private mutedNotifChats = new Set<string>();
  private pendingGpsChats = new Set<string>();
  private pendingPrompts = new Map<string, { mode: PromptMode; roomCode: string }>();
  private running = false;
  private botUsername: string | null = null;
  private botName: string | null = null;
  private lastError: string | null = null;
  private offset = 0;

  constructor(deps: TelegramBridgeDeps) {
    const fileCfg = loadBotConfigFile();
    this.token = (process.env.TELEGRAM_BOT_TOKEN || fileCfg.telegramBotToken || '').trim();
    this.defaultRoom =
      normalizeCode(process.env.TELEGRAM_DEFAULT_ROOM || fileCfg.defaultRoom || 'DURALINK') ||
      'DURALINK';
    const rawAllowed = (
      process.env.TELEGRAM_ALLOWED_CHAT_IDS ||
      fileCfg.telegramAllowedChatIds ||
      ''
    ).trim();
    this.allowedChatIds = new Set(
      rawAllowed
        .split(',')
        .map((s) => s.trim())
        .filter(Boolean)
    );
    this.deps = deps;
  }

  public start(): void {
    if (!this.token) return;
    this.running = true;
    void this.initAndPoll();
  }

  public stop(): void {
    this.running = false;
  }

  public getStatus(): TelegramStatus {
    return {
      configured: Boolean(this.token),
      running: this.running && Boolean(this.botUsername),
      botUsername: this.botUsername,
      botName: this.botName,
      lastError: this.lastError,
      defaultRoom: this.defaultRoom,
      autoConnectEnabled: true,
      pairedChats: Array.from(this.pairedChats.values()),
      onlineDevices: this.deps.listOnlineDevices(),
    };
  }

  public unpairChat(chatId: string): boolean {
    return this.pairedChats.delete(chatId);
  }

  public async onSnapshot(roomCode: string, dataUrl: string, facing: string): Promise<void> {
    if (!this.token) return;
    const targets = this.getChatsForRoom(roomCode);
    if (targets.length === 0) return;

    const converted = dataUrlToBlob(dataUrl);
    if (!converted) return;

    for (const chat of targets) {
      try {
        const form = new FormData();
        form.append('chat_id', chat.chatId);
        form.append('photo', converted.blob, `duralink_${Date.now()}.${converted.ext}`);
        form.append(
          'caption',
          `Camera snapshot (${facing === 'user' ? 'Front' : 'Rear'}) · Room ${roomCode}`
        );
        await fetch(`https://api.telegram.org/bot${this.token}/sendPhoto`, {
          method: 'POST',
          body: form,
        });
      } catch {
        // Ignore single upload errors
      }
    }
  }

  public async onAudioClip(roomCode: string, dataUrl: string, durationSec: number): Promise<void> {
    if (!this.token) return;
    const targets = this.getChatsForRoom(roomCode);
    if (targets.length === 0) return;

    const converted = dataUrlToBlob(dataUrl);
    if (!converted) return;

    for (const chat of targets) {
      try {
        const form = new FormData();
        form.append('chat_id', chat.chatId);
        form.append('document', converted.blob, `duralink_mic_${Date.now()}.${converted.ext}`);
        form.append('caption', `Microphone clip (${durationSec}s) · Room ${roomCode}`);
        await fetch(`https://api.telegram.org/bot${this.token}/sendDocument`, {
          method: 'POST',
          body: form,
        });
      } catch {
        // Ignore single upload errors
      }
    }
  }

  public async onVideoClip(
    roomCode: string,
    dataUrl: string,
    durationSec: number,
    facing: string
  ): Promise<void> {
    if (!this.token) return;
    const targets = this.getChatsForRoom(roomCode);
    if (targets.length === 0) return;

    const converted = dataUrlToBlob(dataUrl);
    if (!converted) return;

    for (const chat of targets) {
      try {
        const form = new FormData();
        form.append('chat_id', chat.chatId);
        form.append('video', converted.blob, `duralink_video_${Date.now()}.${converted.ext}`);
        form.append(
          'caption',
          `Video clip (${durationSec}s, ${facing === 'user' ? 'Front' : 'Rear'}) · Room ${roomCode}`
        );
        const res = await fetch(`https://api.telegram.org/bot${this.token}/sendVideo`, {
          method: 'POST',
          body: form,
        });
        if (!res.ok) {
          const fallbackForm = new FormData();
          fallbackForm.append('chat_id', chat.chatId);
          fallbackForm.append(
            'document',
            converted.blob,
            `duralink_video_${Date.now()}.${converted.ext}`
          );
          fallbackForm.append('caption', `Video clip (${durationSec}s) · Room ${roomCode}`);
          await fetch(`https://api.telegram.org/bot${this.token}/sendDocument`, {
            method: 'POST',
            body: fallbackForm,
          });
        }
      } catch {
        // Ignore single upload errors
      }
    }
  }

  public async onTelemetryUpdate(roomCode: string, telemetry: DeviceTelemetry): Promise<void> {
    if (!this.token || telemetry.latitude == null || telemetry.longitude == null) return;
    const targets = this.getChatsForRoom(roomCode);
    for (const chat of targets) {
      if (this.pendingGpsChats.has(chat.chatId)) {
        this.pendingGpsChats.delete(chat.chatId);
        await this.callApi('sendLocation', {
          chat_id: chat.chatId,
          latitude: telemetry.latitude,
          longitude: telemetry.longitude,
        });
      }
    }
  }

  public async onNotification(roomCode: string, notif: PhoneNotification): Promise<void> {
    if (!this.token) return;
    const targets = this.getChatsForRoom(roomCode);
    if (targets.length === 0) return;

    const app = notif.appName || notif.packageName || 'App';
    const title = notif.title?.trim() || '(No title)';
    const body = notif.text?.trim() || '';
    const msg = [
      `Notification (${app})`,
      title,
      ...(body ? [body] : []),
    ].join('\n');

    for (const chat of targets) {
      if (this.mutedNotifChats.has(chat.chatId)) continue;
      await this.sendMessage(chat.chatId, msg);
    }
  }

  public async onCommandAck(roomCode: string, command: CommandRecord): Promise<void> {
    if (!this.token || command.source !== 'telegram') return;
    const targets = this.getChatsForRoom(roomCode);
    const statusText =
      command.status === 'executed'
        ? `Executed: ${command.action}${command.detail ? ` (${command.detail})` : ''}`
        : `Failed: ${command.action}${command.detail ? ` (${command.detail})` : ''}`;
    for (const chat of targets) {
      await this.sendMessage(chat.chatId, statusText);
    }
  }

  private getChatsForRoom(roomCode: string): TelegramPairedChat[] {
    const out: TelegramPairedChat[] = [];
    for (const chat of this.pairedChats.values()) {
      if (chat.roomCode === roomCode) out.push(chat);
    }
    return out;
  }

  private resolveTargetRoom(
    chatId: string,
    userLabel?: string
  ): { roomCode: string; autoSelected: boolean } {
    const existing = this.pairedChats.get(chatId);
    if (existing) {
      const info = this.deps.getRoomInfo(existing.roomCode);
      if (info.targetCount > 0) {
        return { roomCode: existing.roomCode, autoSelected: false };
      }
      // If paired room is offline, check if another target phone is online and auto-switch if default
      const online = this.deps.listOnlineDevices();
      if (online.length > 0 && existing.roomCode === this.defaultRoom) {
        const best = online[0];
        this.pairedChats.set(chatId, {
          ...existing,
          roomCode: best.roomCode,
          pairedAt: Date.now(),
        });
        return { roomCode: best.roomCode, autoSelected: true };
      }
      return { roomCode: existing.roomCode, autoSelected: false };
    }

    // Zero-/pair auto-connect: pick default room if online, else newest online target phone, else defaultRoom
    const online = this.deps.listOnlineDevices();
    const defaultOnline = online.find((d) => d.roomCode === this.defaultRoom);
    const chosenCode = defaultOnline
      ? defaultOnline.roomCode
      : online.length > 0
      ? online[0].roomCode
      : this.defaultRoom;

    this.pairedChats.set(chatId, {
      chatId,
      label: userLabel || `Chat ${chatId}`,
      roomCode: chosenCode,
      pairedAt: Date.now(),
    });
    return { roomCode: chosenCode, autoSelected: true };
  }

  private isAllowed(chatId: string): boolean {
    if (this.allowedChatIds.size === 0) return true;
    return this.allowedChatIds.has(chatId);
  }

  private async callApi<T = unknown>(
    method: string,
    body?: Record<string, unknown>
  ): Promise<{ ok: boolean; result?: T; description?: string }> {
    const res = await fetch(`https://api.telegram.org/bot${this.token}/${method}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: body ? JSON.stringify(body) : undefined,
    });
    return (await res.json()) as { ok: boolean; result?: T; description?: string };
  }

  private async sendMessage(
    chatId: string,
    text: string,
    replyMarkup?: Record<string, unknown>
  ): Promise<void> {
    await this.callApi('sendMessage', {
      chat_id: chatId,
      text,
      ...(replyMarkup ? { reply_markup: replyMarkup } : {}),
    });
  }

  private async editOrSendMessage(
    chatId: string,
    messageId: number | undefined,
    text: string,
    replyMarkup?: Record<string, unknown>
  ): Promise<void> {
    if (messageId) {
      const res = await this.callApi('editMessageText', {
        chat_id: chatId,
        message_id: messageId,
        text,
        ...(replyMarkup ? { reply_markup: replyMarkup } : {}),
      });
      if (res.ok || (res.description && res.description.includes('message is not modified'))) {
        return;
      }
    }
    await this.sendMessage(chatId, text, replyMarkup);
  }

  private buildMenuMessage(
    chatId: string,
    roomCode: string,
    page: MenuPage = 'home'
  ): { text: string; replyMarkup: Record<string, unknown> } {
    const info = this.deps.getRoomInfo(roomCode);
    const tel = info.telemetry;
    const online = info.targetCount > 0;
    const muted = this.mutedNotifChats.has(chatId);
    const onlineCount = this.deps.listOnlineDevices().length;

    const statusLine = tel
      ? `${tel.deviceName} · ${online ? 'Online' : 'Offline'}\nBattery: ${
          tel.batteryLevel ?? '?'
        }% (${tel.batteryCharging ? 'Charging' : 'Battery'}) · Net: ${
          tel.networkType ?? '—'
        }\nLock: ${tel.screenLocked ? 'Locked' : 'Unlocked'} · Torch: ${
          tel.torchActive ? 'ON' : 'OFF'
        } · Live Notif: ${muted ? 'Muted' : 'ON'}`
      : `Channel ${roomCode} · ${online ? 'Online' : 'Offline'}\nLive Notif: ${
          muted ? 'Muted' : 'ON'
        } · Waiting for phone telemetry`;

    const sectionTitle =
      page === 'camera'
        ? 'Camera & Video Recorder'
        : page === 'screen_audio'
        ? 'Screen Recorder & Mic Audio'
        : page === 'alarms'
        ? 'Alarms, Haptics, Light & Lock'
        : page === 'notifs'
        ? 'Phone Notifications'
        : 'Control Hub';

    const text = `DuraLink · ${sectionTitle}\n${statusLine}`;

    if (page === 'camera') {
      return {
        text,
        replyMarkup: {
          inline_keyboard: [
            [
              { text: '📷 Rear Photo', callback_data: 'act:camera_snapshot' },
              { text: '🤳 Front Photo', callback_data: 'act:front_photo' },
            ],
            [
              { text: '🎥 5s Rear', callback_data: 'act:rear_video_5' },
              { text: '🎥 15s Rear', callback_data: 'act:rear_video_15' },
              { text: '🎥 30s Rear', callback_data: 'act:rear_video_30' },
            ],
            [
              { text: '🤳 5s Front', callback_data: 'act:front_video_5' },
              { text: '🤳 15s Front', callback_data: 'act:front_video_15' },
              { text: '🤳 30s Front', callback_data: 'act:front_video_30' },
            ],
            [
              { text: '⏱ Custom Time Tip', callback_data: 'tip:video' },
              { text: '⬅️ Main Menu', callback_data: 'page:home' },
            ],
          ],
        },
      };
    }

    if (page === 'screen_audio') {
      return {
        text,
        replyMarkup: {
          inline_keyboard: [
            [
              { text: '🖥 5s Screen', callback_data: 'act:screen_record_5' },
              { text: '🖥 10s Screen', callback_data: 'act:screen_record_10' },
            ],
            [
              { text: '🖥 20s Screen', callback_data: 'act:screen_record_20' },
              { text: '🖥 30s Screen', callback_data: 'act:screen_record_30' },
            ],
            [
              { text: '🎙 5s Mic Audio', callback_data: 'act:audio_record' },
              { text: '🎙 10s Mic Audio', callback_data: 'act:audio_record_10' },
            ],
            [{ text: '⬅️ Main Menu', callback_data: 'page:home' }],
          ],
        },
      };
    }

    if (page === 'alarms') {
      return {
        text,
        replyMarkup: {
          inline_keyboard: [
            [
              { text: '🚨 Siren ON', callback_data: 'act:siren_start' },
              { text: '🔇 Siren OFF', callback_data: 'act:siren_stop' },
            ],
            [
              { text: '📞 Ringtone ON', callback_data: 'act:ring_start' },
              { text: '🔕 Ringtone OFF', callback_data: 'act:ring_stop' },
            ],
            [
              { text: '📳 Vibrate', callback_data: 'act:vibrate_pulse' },
              { text: '🆘 SOS Vibrate', callback_data: 'act:vibrate_sos' },
            ],
            [
              { text: '🔦 Torch Toggle', callback_data: 'act:torch_toggle' },
              { text: '⚡ Screen Flash', callback_data: 'act:screen_flash' },
            ],
            [
              { text: '🔒 Lock', callback_data: 'act:lock_screen' },
              { text: '🔓 Unlock', callback_data: 'act:unlock_screen' },
              { text: '☀️ Wake Lock', callback_data: 'act:wake_lock_toggle' },
            ],
            [{ text: '⬅️ Main Menu', callback_data: 'page:home' }],
          ],
        },
      };
    }

    if (page === 'notifs') {
      return {
        text,
        replyMarkup: {
          inline_keyboard: [
            [{ text: `📩 View Last ${Math.min(10, info.notifications.length || 10)} Notifications`, callback_data: 'act:notifications' }],
            [
              {
                text: muted ? '🔔 Enable Live Forwarding' : '🔕 Mute Live Forwarding',
                callback_data: 'act:toggle_notif',
              },
            ],
            [{ text: '⬅️ Main Menu', callback_data: 'page:home' }],
          ],
        },
      };
    }

    return {
      text,
      replyMarkup: {
        inline_keyboard: [
          [
            { text: '📊 Status', callback_data: 'act:status' },
            { text: '🔋 Battery', callback_data: 'act:battery' },
            { text: '📍 GPS Pin', callback_data: 'act:gps_request' },
          ],
          [
            { text: '📷 Camera & Video', callback_data: 'page:camera' },
            { text: '🖥 Screen & Audio', callback_data: 'page:screen_audio' },
          ],
          [
            { text: '🚨 Alarms, Light & Lock', callback_data: 'page:alarms' },
            {
              text: `🔔 Notifs (${info.notifications.length})`,
              callback_data: 'page:notifs',
            },
          ],
          [
            { text: '🗣 Speak Voice', callback_data: 'prompt:say' },
            { text: '⚠️ Send Alert', callback_data: 'prompt:alert' },
            { text: '🔗 Open Link', callback_data: 'prompt:open' },
          ],
          [
            { text: `📱 Phones (${onlineCount})`, callback_data: 'act:devices' },
            {
              text: `🔄 Refresh (${online ? 'Online' : 'Offline'})`,
              callback_data: 'page:home',
            },
          ],
        ],
      },
    };
  }

  private async initAndPoll(): Promise<void> {
    try {
      const me = await this.callApi<{ username: string; first_name: string }>('getMe');
      if (!me.ok || !me.result) {
        this.lastError = me.description || 'Invalid TELEGRAM_BOT_TOKEN';
        this.running = false;
        return;
      }
      this.botUsername = me.result.username;
      this.botName = me.result.first_name;
      this.lastError = null;

      await this.callApi('setMyCommands', {
        commands: [
          { command: 'menu', description: 'Open main DuraLink control hub' },
          { command: 'notifications', description: 'View recent phone notifications' },
          { command: 'notif_on', description: 'Enable live notification forwarding' },
          { command: 'notif_off', description: 'Mute live notification forwarding' },
          { command: 'status', description: 'Live battery, network & GPS' },
          { command: 'devices', description: 'List & switch connected phones' },
          { command: 'photo', description: 'Capture rear camera photo' },
          { command: 'frontphoto', description: 'Capture front selfie photo' },
          { command: 'rearvideo', description: 'Rear video (/rearvideo 15)' },
          { command: 'frontvideo', description: 'Front video (/frontvideo 15)' },
          { command: 'screenrecord', description: 'Record screen (/screenrecord 10)' },
          { command: 'videoclip', description: 'Video (/videoclip 20 front)' },
          { command: 'audio', description: 'Record 5s mic audio' },
          { command: 'audio10', description: 'Record 10s mic audio' },
          { command: 'gps', description: 'Send live GPS location pin' },
          { command: 'siren', description: 'Sound loud siren alarm' },
          { command: 'stopsiren', description: 'Stop siren alarm' },
          { command: 'ring', description: 'Play phone ringtone' },
          { command: 'stopring', description: 'Stop phone ringtone' },
          { command: 'say', description: 'Speak text (/say Hello)' },
          { command: 'alert', description: 'Show alert (/alert Msg)' },
          { command: 'vibrate', description: 'Vibrate phone' },
          { command: 'sos', description: 'Vibrate SOS Morse code' },
          { command: 'torch', description: 'Toggle flashlight' },
          { command: 'flash', description: 'Strobe screen flash' },
          { command: 'wakelock', description: 'Keep screen awake' },
          { command: 'lock', description: 'Lock phone screen' },
          { command: 'unlock', description: 'Unlock phone screen' },
          { command: 'open', description: 'Send link (/open https://...)' },
        ],
      });
    } catch (err) {
      this.lastError = err instanceof Error ? err.message : 'Telegram connection error';
      this.running = false;
      return;
    }

    while (this.running) {
      try {
        const res = await fetch(`https://api.telegram.org/bot${this.token}/getUpdates`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            offset: this.offset,
            timeout: 25,
            allowed_updates: ['message', 'callback_query'],
          }),
        });
        const data = (await res.json()) as {
          ok: boolean;
          result?: TgUpdate[];
          description?: string;
        };

        if (!data.ok) {
          this.lastError = data.description || 'Telegram polling error';
          await new Promise((r) => setTimeout(r, 4000));
          continue;
        }

        this.lastError = null;
        if (Array.isArray(data.result)) {
          for (const upd of data.result) {
            this.offset = Math.max(this.offset, upd.update_id + 1);
            await this.handleUpdate(upd);
          }
        }
      } catch (err) {
        this.lastError = err instanceof Error ? err.message : 'Network error';
        await new Promise((r) => setTimeout(r, 4000));
      }
    }
  }

  private async handleUpdate(upd: TgUpdate): Promise<void> {
    if (upd.callback_query) {
      const cq = upd.callback_query;
      const chatId = String(cq.message?.chat.id || cq.from.id);
      if (!this.isAllowed(chatId)) {
        await this.callApi('answerCallbackQuery', {
          callback_query_id: cq.id,
          text: 'Unauthorized chat ID.',
        });
        return;
      }

      const label = cq.from.username ? `@${cq.from.username}` : cq.from.first_name;
      const dataStr = cq.data || '';
      const messageId = cq.message?.message_id;

      if (dataStr.startsWith('switch:')) {
        const targetCode = normalizeCode(dataStr.replace(/^switch:/, ''));
        this.pairedChats.set(chatId, {
          chatId,
          label: label || `Chat ${chatId}`,
          roomCode: targetCode,
          pairedAt: Date.now(),
        });
        await this.callApi('answerCallbackQuery', {
          callback_query_id: cq.id,
          text: `Switched to ${targetCode}`,
        });
        const menu = this.buildMenuMessage(chatId, targetCode, 'home');
        await this.editOrSendMessage(chatId, messageId, menu.text, menu.replyMarkup);
        return;
      }

      const { roomCode } = this.resolveTargetRoom(chatId, label);

      if (dataStr.startsWith('page:')) {
        const page = dataStr.replace(/^page:/, '') as MenuPage;
        await this.callApi('answerCallbackQuery', { callback_query_id: cq.id });
        const menu = this.buildMenuMessage(chatId, roomCode, page);
        await this.editOrSendMessage(chatId, messageId, menu.text, menu.replyMarkup);
        return;
      }

      if (dataStr === 'tip:video') {
        await this.callApi('answerCallbackQuery', {
          callback_query_id: cq.id,
          text: 'Send /rearvideo 25 or /frontvideo 40 (3–45s)',
          show_alert: true,
        });
        return;
      }

      if (dataStr === 'prompt:cancel') {
        this.pendingPrompts.delete(chatId);
        await this.callApi('answerCallbackQuery', { callback_query_id: cq.id, text: 'Cancelled' });
        const menu = this.buildMenuMessage(chatId, roomCode, 'home');
        await this.editOrSendMessage(chatId, messageId, menu.text, menu.replyMarkup);
        return;
      }

      if (dataStr.startsWith('prompt:')) {
        const mode = dataStr.replace(/^prompt:/, '') as PromptMode;
        this.pendingPrompts.set(chatId, { mode, roomCode });
        await this.callApi('answerCallbackQuery', { callback_query_id: cq.id });

        if (mode === 'say') {
          await this.sendMessage(
            chatId,
            '🗣 ফোনে যা বলতে চান তা এখন লিখে পাঠান (বাংলা বা ইংরেজি) — অথবা নিচের কুইক বাটন চাপুন:',
            {
              inline_keyboard: [
                [
                  { text: 'Call me now', callback_data: 'quick:say:Call me now' },
                  { text: 'Where are you?', callback_data: 'quick:say:Where are you?' },
                ],
                [{ text: 'ফোনটি এখনই হাতে নাও', callback_data: 'quick:say:ফোনটি এখনই হাতে নাও' }],
                [{ text: '✖ Cancel', callback_data: 'prompt:cancel' }],
              ],
            }
          );
        } else if (mode === 'alert') {
          await this.sendMessage(
            chatId,
            '⚠️ ফোনের স্ক্রিনে যে মেসেজ দেখাতে চান তা লিখে পাঠান — অথবা কুইক বাটন চাপুন:',
            {
              inline_keyboard: [
                [
                  { text: 'Urgent: Call back', callback_data: 'quick:alert:Urgent: Call back' },
                  { text: 'Check Telegram', callback_data: 'quick:alert:Please check Telegram' },
                ],
                [{ text: '✖ Cancel', callback_data: 'prompt:cancel' }],
              ],
            }
          );
        } else if (mode === 'open') {
          await this.sendMessage(
            chatId,
            '🔗 ফোনে যে ওয়েবসাইট লিংক বা নম্বর খুলতে চান তা পাঠান (যেমন https://google.com বা tel:+8801...):',
            {
              inline_keyboard: [
                [
                  { text: 'Google Maps', callback_data: 'quick:open:https://maps.google.com' },
                  { text: 'Google.com', callback_data: 'quick:open:https://google.com' },
                ],
                [{ text: '✖ Cancel', callback_data: 'prompt:cancel' }],
              ],
            }
          );
        }
        return;
      }

      if (dataStr.startsWith('quick:')) {
        const rest = dataStr.slice('quick:'.length);
        const sep = rest.indexOf(':');
        const mode = rest.slice(0, sep) as PromptMode;
        const val = rest.slice(sep + 1);
        this.pendingPrompts.delete(chatId);
        await this.callApi('answerCallbackQuery', { callback_query_id: cq.id });
        if (mode === 'say') {
          await this.dispatchAndReport(chatId, roomCode, 'speak_tts', { text: val });
        } else if (mode === 'alert') {
          await this.dispatchAndReport(chatId, roomCode, 'push_alert', { message: val });
        } else if (mode === 'open') {
          await this.dispatchAndReport(chatId, roomCode, 'open_url', { url: val });
        }
        return;
      }

      const actionKey = dataStr.replace(/^act:/, '');
      await this.callApi('answerCallbackQuery', { callback_query_id: cq.id });
      await this.executeBotAction(chatId, roomCode, actionKey, messageId);
      return;
    }

    const msg = upd.message;
    if (!msg?.text) return;

    const chatId = String(msg.chat.id);
    if (!this.isAllowed(chatId)) {
      await this.sendMessage(chatId, 'Access denied: this Telegram account is not authorized.');
      return;
    }

    const label = msg.from?.username
      ? `@${msg.from.username}`
      : msg.from?.first_name || `Chat ${chatId}`;

    const text = msg.text.trim();
    const parts = text.split(/\s+/);
    const cmd = parts[0].toLowerCase().split('@')[0];
    const arg = text.slice(parts[0].length).trim();

    if (!cmd.startsWith('/') && this.pendingPrompts.has(chatId)) {
      const prompt = this.pendingPrompts.get(chatId)!;
      this.pendingPrompts.delete(chatId);
      if (prompt.mode === 'say') {
        await this.dispatchAndReport(chatId, prompt.roomCode, 'speak_tts', { text });
      } else if (prompt.mode === 'alert') {
        await this.dispatchAndReport(chatId, prompt.roomCode, 'push_alert', { message: text });
      } else if (prompt.mode === 'open') {
        const normalizedUrl =
          text.startsWith('http://') ||
          text.startsWith('https://') ||
          text.startsWith('tel:')
            ? text
            : `https://${text}`;
        await this.dispatchAndReport(chatId, prompt.roomCode, 'open_url', {
          url: normalizedUrl,
        });
      }
      return;
    }

    if (cmd === '/pair') {
      const code = normalizeCode(arg);
      if (code.length < 4) {
        await this.sendMessage(chatId, 'Provide a valid room code, e.g. /pair DURALINK');
        return;
      }
      this.pairedChats.set(chatId, {
        chatId,
        label,
        roomCode: code,
        pairedAt: Date.now(),
      });
      const menu = this.buildMenuMessage(chatId, code, 'home');
      await this.sendMessage(chatId, menu.text, menu.replyMarkup);
      return;
    }

    if (cmd === '/unpair') {
      this.pairedChats.delete(chatId);
      await this.sendMessage(chatId, 'Disconnected. Next command will auto-connect to default phone.');
      return;
    }

    const { roomCode } = this.resolveTargetRoom(chatId, label);

    if (cmd === '/start' || cmd === '/help' || cmd === '/menu') {
      this.pendingPrompts.delete(chatId);
      const menu = this.buildMenuMessage(chatId, roomCode, 'home');
      await this.sendMessage(chatId, menu.text, menu.replyMarkup);
      return;
    }

    switch (cmd) {
      case '/notifications':
        await this.executeBotAction(chatId, roomCode, 'notifications');
        break;
      case '/notif_on':
        this.mutedNotifChats.delete(chatId);
        await this.sendMessage(chatId, 'Live notification forwarding enabled.');
        break;
      case '/notif_off':
        this.mutedNotifChats.add(chatId);
        await this.sendMessage(chatId, 'Live notification forwarding muted.');
        break;
      case '/devices':
        await this.executeBotAction(chatId, roomCode, 'devices');
        break;
      case '/status':
        await this.executeBotAction(chatId, roomCode, 'status');
        break;
      case '/battery':
        await this.executeBotAction(chatId, roomCode, 'battery');
        break;
      case '/siren':
        await this.executeBotAction(chatId, roomCode, 'siren_start');
        break;
      case '/stopsiren':
        await this.executeBotAction(chatId, roomCode, 'siren_stop');
        break;
      case '/ring':
        await this.executeBotAction(chatId, roomCode, 'ring_start');
        break;
      case '/stopring':
        await this.executeBotAction(chatId, roomCode, 'ring_stop');
        break;
      case '/vibrate':
        await this.executeBotAction(chatId, roomCode, 'vibrate_pulse');
        break;
      case '/sos':
        await this.executeBotAction(chatId, roomCode, 'vibrate_sos');
        break;
      case '/photo':
      case '/rearphoto':
        await this.executeBotAction(chatId, roomCode, 'camera_snapshot');
        break;
      case '/frontphoto':
        await this.executeBotAction(chatId, roomCode, 'front_photo');
        break;
      case '/videoclip':
      case '/rearvideo':
      case '/frontvideo': {
        const tokens = arg.toLowerCase().split(/\s+/).filter(Boolean);
        let facing: 'user' | 'environment' = cmd === '/frontvideo' ? 'user' : 'environment';
        let sec = 10;
        for (const tok of tokens) {
          if (tok === 'front' || tok === 'user' || tok === 'selfie') facing = 'user';
          else if (tok === 'rear' || tok === 'back' || tok === 'environment') facing = 'environment';
          else {
            const parsed = Number(tok);
            if (!Number.isNaN(parsed) && parsed > 0) sec = parsed;
          }
        }
        const durationSec = Math.max(3, Math.min(45, Math.round(sec)));
        await this.dispatchAndReport(chatId, roomCode, 'video_clip', {
          facing,
          durationSec,
        });
        break;
      }
      case '/screenrecord': {
        const parsed = Number(arg.trim());
        const durationSec =
          !Number.isNaN(parsed) && parsed > 0 ? Math.max(3, Math.min(30, Math.round(parsed))) : 10;
        await this.dispatchAndReport(chatId, roomCode, 'screen_record', { durationSec });
        break;
      }
      case '/audio':
        await this.executeBotAction(chatId, roomCode, 'audio_record');
        break;
      case '/audio10':
        await this.executeBotAction(chatId, roomCode, 'audio_record_10');
        break;
      case '/torch':
        await this.executeBotAction(chatId, roomCode, 'torch_toggle');
        break;
      case '/flash':
        await this.executeBotAction(chatId, roomCode, 'screen_flash');
        break;
      case '/wakelock':
        await this.executeBotAction(chatId, roomCode, 'wake_lock_toggle');
        break;
      case '/gps':
        await this.executeBotAction(chatId, roomCode, 'gps_request');
        break;
      case '/say':
        if (!arg) {
          await this.sendMessage(chatId, 'Usage: /say Hello from Telegram');
          return;
        }
        await this.dispatchAndReport(chatId, roomCode, 'speak_tts', { text: arg });
        break;
      case '/alert':
        if (!arg) {
          await this.sendMessage(chatId, 'Usage: /alert Urgent message');
          return;
        }
        await this.dispatchAndReport(chatId, roomCode, 'push_alert', { message: arg });
        break;
      case '/open':
        if (!arg) {
          await this.sendMessage(chatId, 'Usage: /open https://example.com or tel:+8801...');
          return;
        }
        await this.dispatchAndReport(chatId, roomCode, 'open_url', { url: arg });
        break;
      case '/lock':
        await this.dispatchAndReport(chatId, roomCode, 'lock_screen', {
          message: arg || 'This phone has been remotely locked via Telegram.',
        });
        break;
      case '/unlock':
        await this.dispatchAndReport(chatId, roomCode, 'unlock_screen');
        break;
      default:
        await this.sendMessage(chatId, 'Send /menu to open all controls.');
    }
  }

  private async executeBotAction(
    chatId: string,
    roomCode: string,
    actionKey: string,
    messageId?: number
  ): Promise<void> {
    if (actionKey === 'menu') {
      const menu = this.buildMenuMessage(chatId, roomCode, 'home');
      await this.editOrSendMessage(chatId, messageId, menu.text, menu.replyMarkup);
      return;
    }

    if (actionKey === 'toggle_notif') {
      if (this.mutedNotifChats.has(chatId)) {
        this.mutedNotifChats.delete(chatId);
      } else {
        this.mutedNotifChats.add(chatId);
      }
      const menu = this.buildMenuMessage(chatId, roomCode, 'notifs');
      await this.editOrSendMessage(chatId, messageId, menu.text, menu.replyMarkup);
      return;
    }

    if (actionKey === 'devices') {
      const online = this.deps.listOnlineDevices();
      if (online.length === 0) {
        await this.editOrSendMessage(
          chatId,
          messageId,
          `No phones currently online.\nDefault APK room is ${this.defaultRoom}. Open the DuraLink app/APK on your phone to connect automatically.`,
          {
            inline_keyboard: [[{ text: '⬅️ Main Menu', callback_data: 'page:home' }]],
          }
        );
        return;
      }
      const rows = online.map((d) => [
        {
          text: `${d.deviceName} · ${d.roomCode} (${d.batteryLevel ?? '?'}%)`,
          callback_data: `switch:${d.roomCode}`,
        },
      ]);
      rows.push([{ text: '⬅️ Main Menu', callback_data: 'page:home' }]);
      await this.editOrSendMessage(
        chatId,
        messageId,
        'Online Target Phones (tap to switch):',
        { inline_keyboard: rows }
      );
      return;
    }

    if (actionKey === 'notifications') {
      const info = this.deps.getRoomInfo(roomCode);
      const list = info.notifications.slice(0, 10);
      if (list.length === 0) {
        await this.sendMessage(
          chatId,
          `No notifications received yet for ${roomCode}.\nMake sure Notification Access is enabled in the DuraLink APK.`
        );
        return;
      }
      const formatted = list
        .map((n, i) => {
          const time = new Date(n.timestamp).toLocaleTimeString([], {
            hour: '2-digit',
            minute: '2-digit',
          });
          return `${i + 1}. [${n.appName}] ${n.title}${n.text ? ` — ${n.text}` : ''} (${time})`;
        })
        .join('\n');
      await this.sendMessage(chatId, `Recent Notifications (${roomCode}):\n\n${formatted}`);
      return;
    }

    if (actionKey === 'status') {
      const info = this.deps.getRoomInfo(roomCode);
      const tel = info.telemetry;
      if (!tel) {
        await this.sendMessage(
          chatId,
          `Device ${roomCode}\nOnline targets: ${info.targetCount}\nTelemetry: Waiting for phone connection.`
        );
        return;
      }
      const lines = [
        `Device ${roomCode} · ${info.targetCount > 0 ? 'Online' : 'Offline'}`,
        `Model: ${tel.deviceName}`,
        `Battery: ${tel.batteryLevel !== null ? `${tel.batteryLevel}%` : 'N/A'} (${
          tel.batteryCharging ? 'Charging' : 'On battery'
        })`,
        `Network: ${tel.networkType || 'N/A'}`,
        `Screen Lock: ${tel.screenLocked ? 'Locked' : 'Unlocked'} · Torch: ${
          tel.torchActive ? 'ON' : 'OFF'
        }`,
        `GPS: ${
          tel.latitude != null && tel.longitude != null
            ? `${tel.latitude.toFixed(5)}, ${tel.longitude.toFixed(5)} (±${tel.accuracyMeters ?? '?'}m)`
            : 'Unavailable'
        }`,
      ];
      await this.sendMessage(chatId, lines.join('\n'));
      return;
    }

    if (actionKey === 'battery') {
      const info = this.deps.getRoomInfo(roomCode);
      const tel = info.telemetry;
      if (!tel || tel.batteryLevel === null) {
        await this.sendMessage(chatId, `Battery info unavailable for ${roomCode}.`);
        return;
      }
      await this.sendMessage(
        chatId,
        `Battery: ${tel.batteryLevel}% (${tel.batteryCharging ? 'Charging' : 'On battery'}) · ${tel.deviceName}`
      );
      return;
    }

    if (actionKey === 'vibrate_pulse') {
      await this.dispatchAndReport(chatId, roomCode, 'vibrate', { pattern: 'pulse' });
      return;
    }

    if (actionKey === 'vibrate_sos') {
      await this.dispatchAndReport(chatId, roomCode, 'vibrate', { pattern: 'sos' });
      return;
    }

    if (actionKey === 'front_photo') {
      await this.dispatchAndReport(chatId, roomCode, 'camera_snapshot', { facing: 'user' });
      return;
    }

    if (actionKey === 'rear_video_5') {
      await this.dispatchAndReport(chatId, roomCode, 'video_clip', { facing: 'environment', durationSec: 5 });
      return;
    }

    if (actionKey === 'front_video_5') {
      await this.dispatchAndReport(chatId, roomCode, 'video_clip', { facing: 'user', durationSec: 5 });
      return;
    }

    if (actionKey === 'rear_video_15') {
      await this.dispatchAndReport(chatId, roomCode, 'video_clip', { facing: 'environment', durationSec: 15 });
      return;
    }

    if (actionKey === 'front_video_15') {
      await this.dispatchAndReport(chatId, roomCode, 'video_clip', { facing: 'user', durationSec: 15 });
      return;
    }

    if (actionKey === 'rear_video_30') {
      await this.dispatchAndReport(chatId, roomCode, 'video_clip', { facing: 'environment', durationSec: 30 });
      return;
    }

    if (actionKey === 'front_video_30') {
      await this.dispatchAndReport(chatId, roomCode, 'video_clip', { facing: 'user', durationSec: 30 });
      return;
    }

    if (actionKey === 'screen_record_5') {
      await this.dispatchAndReport(chatId, roomCode, 'screen_record', { durationSec: 5 });
      return;
    }

    if (actionKey === 'screen_record_10') {
      await this.dispatchAndReport(chatId, roomCode, 'screen_record', { durationSec: 10 });
      return;
    }

    if (actionKey === 'screen_record_20') {
      await this.dispatchAndReport(chatId, roomCode, 'screen_record', { durationSec: 20 });
      return;
    }

    if (actionKey === 'screen_record_30') {
      await this.dispatchAndReport(chatId, roomCode, 'screen_record', { durationSec: 30 });
      return;
    }

    if (actionKey === 'gps_request') {
      const info = this.deps.getRoomInfo(roomCode);
      this.pendingGpsChats.add(chatId);
      if (info.telemetry?.latitude != null && info.telemetry?.longitude != null) {
        await this.callApi('sendLocation', {
          chat_id: chatId,
          latitude: info.telemetry.latitude,
          longitude: info.telemetry.longitude,
        });
      }
      await this.dispatchAndReport(chatId, roomCode, 'gps_request');
      return;
    }

    if (actionKey === 'lock_screen') {
      await this.dispatchAndReport(chatId, roomCode, 'lock_screen', {
        message: 'This phone has been remotely locked via Telegram.',
      });
      return;
    }

    const allowedDirect: CommandAction[] = [
      'siren_start',
      'siren_stop',
      'ring_start',
      'ring_stop',
      'camera_snapshot',
      'video_clip',
      'audio_record',
      'audio_record_10',
      'torch_toggle',
      'screen_flash',
      'wake_lock_toggle',
      'unlock_screen',
    ];
    if (allowedDirect.includes(actionKey as CommandAction)) {
      await this.dispatchAndReport(chatId, roomCode, actionKey as CommandAction);
    }
  }

  private async dispatchAndReport(
    chatId: string,
    roomCode: string,
    action: CommandAction,
    payload?: Record<string, unknown>
  ): Promise<void> {
    const res = this.deps.dispatchCommand(roomCode, action, payload);
    if (res.targetsConnected === 0) {
      await this.sendMessage(
        chatId,
        `Command queued (${action}), waiting for phone (${roomCode}) to come online.`
      );
    }
  }
}
