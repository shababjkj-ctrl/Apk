import 'dotenv/config';
import express from 'express';
import http from 'http';
import path from 'path';
import { fileURLToPath } from 'url';
import { WebSocketServer, WebSocket } from 'ws';
import { TelegramBotBridge } from './server/telegramBot.ts';
import { buildApkProjectZip } from './server/zipBuilder.ts';
import type {
  ClientRole,
  CommandAction,
  CommandRecord,
  DeviceTelemetry,
  PhoneNotification,
  RoomPresence,
  WsIncomingMessage,
  WsOutgoingMessage,
} from './src/types.ts';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const PORT = Number(process.env.PORT) || 3000;
const IS_PROD =
  process.env.NODE_ENV === 'production' ||
  Boolean(process.env.RAILWAY_ENVIRONMENT) ||
  Boolean(process.env.RENDER);

interface ClientMeta {
  ws: WebSocket;
  roomCode: string;
  role: ClientRole;
  deviceName: string;
}

interface RoomState {
  code: string;
  controllers: Set<WebSocket>;
  targets: Set<WebSocket>;
  telemetry: DeviceTelemetry | null;
  history: CommandRecord[];
  notifications: PhoneNotification[];
  createdAt: number;
  lastActivityAt: number;
}

const rooms = new Map<string, RoomState>();
const clientRegistry = new Map<WebSocket, ClientMeta>();

const CODE_ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';

function generateRoomCode(): string {
  let code = '';
  for (let i = 0; i < 6; i++) {
    code += CODE_ALPHABET[Math.floor(Math.random() * CODE_ALPHABET.length)];
  }
  return code;
}

function normalizeCode(raw: string): string {
  return raw.toUpperCase().replace(/[^A-Z0-9]/g, '').slice(0, 8);
}

function getOrCreateRoom(code: string): RoomState {
  const normalized = normalizeCode(code);
  let room = rooms.get(normalized);
  if (!room) {
    room = {
      code: normalized,
      controllers: new Set(),
      targets: new Set(),
      telemetry: null,
      history: [],
      notifications: [],
      createdAt: Date.now(),
      lastActivityAt: Date.now(),
    };
    rooms.set(normalized, room);
  }
  room.lastActivityAt = Date.now();
  return room;
}

function getPresence(room: RoomState): RoomPresence {
  return {
    roomCode: room.code,
    controllerCount: room.controllers.size,
    targetCount: room.targets.size,
  };
}

function sendJson(ws: WebSocket, msg: WsOutgoingMessage): void {
  if (ws.readyState === WebSocket.OPEN) {
    ws.send(JSON.stringify(msg));
  }
}

function broadcastToSet(clients: Set<WebSocket>, msg: WsOutgoingMessage): void {
  const raw = JSON.stringify(msg);
  for (const client of clients) {
    if (client.readyState === WebSocket.OPEN) {
      client.send(raw);
    }
  }
}

function broadcastPresence(room: RoomState): void {
  const msg: WsOutgoingMessage = {
    type: 'presence:update',
    presence: getPresence(room),
  };
  broadcastToSet(room.controllers, msg);
  broadcastToSet(room.targets, msg);
}

function detachClient(ws: WebSocket): void {
  const meta = clientRegistry.get(ws);
  if (!meta) return;
  clientRegistry.delete(ws);

  const room = rooms.get(meta.roomCode);
  if (!room) return;

  if (meta.role === 'controller') {
    room.controllers.delete(ws);
  } else {
    room.targets.delete(ws);
  }

  broadcastPresence(room);
}

function dispatchCommandToRoom(
  room: RoomState,
  id: string,
  action: CommandAction,
  payload: Record<string, unknown> | undefined,
  source: 'console' | 'webhook' | 'telegram'
): CommandRecord {
  const record: CommandRecord = {
    id,
    action,
    payload,
    source,
    status: 'sent',
    createdAt: Date.now(),
  };

  room.history = [record, ...room.history].slice(0, 60);
  room.lastActivityAt = Date.now();

  broadcastToSet(room.targets, {
    type: 'command:dispatch',
    command: record,
  });

  broadcastToSet(room.controllers, {
    type: 'command:recorded',
    command: record,
  });

  return record;
}

// Cleanup stale empty rooms every 10 minutes
setInterval(() => {
  const now = Date.now();
  for (const [code, room] of rooms.entries()) {
    if (
      room.controllers.size === 0 &&
      room.targets.size === 0 &&
      now - room.lastActivityAt > 1000 * 60 * 60 * 4
    ) {
      rooms.delete(code);
    }
  }
}, 1000 * 60 * 10);

async function startServer() {
  const telegramBot = new TelegramBotBridge({
    getRoomInfo: (code) => {
      const normalized = normalizeCode(code);
      const room = rooms.get(normalized);
      return {
        exists: Boolean(room),
        targetCount: room ? room.targets.size : 0,
        telemetry: room ? room.telemetry : null,
        notifications: room ? room.notifications : [],
      };
    },
    listOnlineDevices: () => {
      const list = [];
      for (const room of rooms.values()) {
        if (room.targets.size > 0) {
          list.push({
            roomCode: room.code,
            targetCount: room.targets.size,
            deviceName: room.telemetry?.deviceName || `Phone (${room.code})`,
            batteryLevel: room.telemetry?.batteryLevel ?? null,
            lastActivityAt: room.lastActivityAt,
          });
        }
      }
      return list.sort((a, b) => b.lastActivityAt - a.lastActivityAt);
    },
    dispatchCommand: (code, action, payload) => {
      const room = getOrCreateRoom(code);
      const cmdId = `tg_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`;
      const record = dispatchCommandToRoom(room, cmdId, action, payload, 'telegram');
      return {
        ok: true,
        targetsConnected: room.targets.size,
        record,
      };
    },
  });
  telegramBot.start();

  const app = express();
  app.use(express.json({ limit: '2mb' }));

  app.get('/api/health', (_req, res) => {
    res.json({
      ok: true,
      activeRooms: rooms.size,
      timestamp: Date.now(),
    });
  });

  app.get('/api/telegram/status', (_req, res) => {
    res.json(telegramBot.getStatus());
  });

  app.delete('/api/telegram/pair/:chatId', (req, res) => {
    const removed = telegramBot.unpairChat(req.params.chatId);
    res.json({ ok: removed });
  });

  app.get(['/api/apk-source', '/api/apk-source.zip'], (_req, res) => {
    try {
      const zipBuffer = buildApkProjectZip(__dirname);
      res.setHeader('Content-Type', 'application/zip');
      res.setHeader('Content-Disposition', 'attachment; filename="duralink-full-project.zip"');
      res.setHeader('Content-Length', String(zipBuffer.length));
      res.send(zipBuffer);
    } catch (err) {
      res.status(500).json({ error: err instanceof Error ? err.message : 'ZIP build failed' });
    }
  });

  app.post('/api/rooms', (_req, res) => {
    let code = generateRoomCode();
    while (rooms.has(code)) {
      code = generateRoomCode();
    }
    const room = getOrCreateRoom(code);
    res.json({
      roomCode: room.code,
      createdAt: room.createdAt,
    });
  });

  app.get('/api/rooms/:code/status', (req, res) => {
    const code = normalizeCode(req.params.code);
    const room = rooms.get(code);
    if (!room) {
      res.status(404).json({ error: 'Room not found or inactive' });
      return;
    }
    res.json({
      presence: getPresence(room),
      telemetry: room.telemetry,
      recentCommands: room.history.slice(0, 15),
    });
  });

  app.post('/api/rooms/:code/command', (req, res) => {
    const code = normalizeCode(req.params.code);
    if (!code || code.length < 4) {
      res.status(400).json({ error: 'Invalid room code' });
      return;
    }

    const { action, payload } = req.body as {
      action?: CommandAction;
      payload?: Record<string, unknown>;
    };

    if (!action || typeof action !== 'string') {
      res.status(400).json({ error: 'Missing required "action" field' });
      return;
    }

    const room = getOrCreateRoom(code);
    const cmdId = `wh_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`;
    const record = dispatchCommandToRoom(room, cmdId, action, payload, 'webhook');

    res.json({
      ok: true,
      dispatched: record,
      targetsConnected: room.targets.size,
    });
  });

  const server = http.createServer(app);
  const wss = new WebSocketServer({ server, path: '/ws' });

  wss.on('connection', (ws: WebSocket) => {
    ws.on('message', (rawData) => {
      let msg: WsIncomingMessage;
      try {
        msg = JSON.parse(rawData.toString()) as WsIncomingMessage;
      } catch {
        sendJson(ws, { type: 'error', message: 'Invalid JSON payload' });
        return;
      }

      if (msg.type === 'join') {
        const normalized = normalizeCode(msg.roomCode);
        if (!normalized || normalized.length < 4) {
          sendJson(ws, { type: 'error', message: 'Room code must be at least 4 characters' });
          return;
        }

        detachClient(ws);
        const room = getOrCreateRoom(normalized);
        const role: ClientRole = msg.role === 'target' ? 'target' : 'controller';
        const deviceName = (msg.deviceName || (role === 'target' ? 'Target Phone' : 'Controller')).slice(0, 60);

        clientRegistry.set(ws, {
          ws,
          roomCode: room.code,
          role,
          deviceName,
        });

        if (role === 'controller') {
          room.controllers.add(ws);
        } else {
          room.targets.add(ws);
        }

        sendJson(ws, {
          type: 'room:state',
          presence: getPresence(room),
          telemetry: room.telemetry,
          history: room.history,
          notifications: room.notifications,
        });

        broadcastPresence(room);
        return;
      }

      const meta = clientRegistry.get(ws);
      if (!meta) {
        sendJson(ws, { type: 'error', message: 'Join a room first' });
        return;
      }

      const room = rooms.get(meta.roomCode);
      if (!room) return;
      room.lastActivityAt = Date.now();

      switch (msg.type) {
        case 'command:send': {
          if (meta.role !== 'controller') return;
          dispatchCommandToRoom(room, msg.id, msg.action, msg.payload, 'console');
          break;
        }
        case 'command:ack': {
          if (meta.role !== 'target') return;
          const ackAt = Date.now();
          let updatedRecord: CommandRecord | undefined;
          room.history = room.history.map((item) => {
            if (item.id === msg.id) {
              updatedRecord = { ...item, status: msg.status, detail: msg.detail, ackAt };
              return updatedRecord;
            }
            return item;
          });
          broadcastToSet(room.controllers, {
            type: 'command:ack',
            id: msg.id,
            status: msg.status,
            detail: msg.detail,
            ackAt,
          });
          if (updatedRecord) {
            void telegramBot.onCommandAck(room.code, updatedRecord);
          }
          break;
        }
        case 'telemetry:update': {
          if (meta.role !== 'target') return;
          room.telemetry = msg.data;
          broadcastToSet(room.controllers, {
            type: 'telemetry:update',
            data: msg.data,
          });
          void telegramBot.onTelemetryUpdate(room.code, msg.data);
          break;
        }
        case 'notification:new': {
          if (meta.role !== 'target') return;
          const n = msg.notification;
          if (!n || !n.id) return;
          room.notifications = [n, ...room.notifications.filter((x) => x.id !== n.id || x.timestamp !== n.timestamp)].slice(0, 50);
          broadcastToSet(room.controllers, {
            type: 'notification:new',
            notification: n,
          });
          void telegramBot.onNotification(room.code, n);
          break;
        }
        case 'media:frame': {
          if (meta.role !== 'target' || room.controllers.size === 0) return;
          broadcastToSet(room.controllers, {
            type: 'media:frame',
            dataUrl: msg.dataUrl,
            facing: msg.facing,
            ts: msg.ts,
          });
          break;
        }
        case 'media:snapshot': {
          if (meta.role !== 'target') return;
          broadcastToSet(room.controllers, {
            type: 'media:snapshot',
            id: msg.id,
            dataUrl: msg.dataUrl,
            facing: msg.facing,
            capturedAt: msg.capturedAt,
          });
          void telegramBot.onSnapshot(room.code, msg.dataUrl, msg.facing);
          break;
        }
        case 'audio:clip': {
          if (meta.role !== 'target') return;
          broadcastToSet(room.controllers, {
            type: 'audio:clip',
            id: msg.id,
            dataUrl: msg.dataUrl,
            durationSec: msg.durationSec,
            capturedAt: msg.capturedAt,
          });
          void telegramBot.onAudioClip(room.code, msg.dataUrl, msg.durationSec);
          break;
        }
        case 'media:video': {
          if (meta.role !== 'target') return;
          broadcastToSet(room.controllers, {
            type: 'media:video',
            id: msg.id,
            dataUrl: msg.dataUrl,
            durationSec: msg.durationSec,
            facing: msg.facing,
            capturedAt: msg.capturedAt,
          });
          void telegramBot.onVideoClip(room.code, msg.dataUrl, msg.durationSec, msg.facing);
          break;
        }
        case 'ping': {
          sendJson(ws, {
            type: 'pong',
            clientTs: msg.clientTs,
            serverTs: Date.now(),
          });
          break;
        }
        case 'target:ping': {
          if (meta.role !== 'controller') return;
          broadcastToSet(room.targets, {
            type: 'target:ping',
            clientTs: msg.clientTs,
          });
          break;
        }
        case 'target:pong': {
          if (meta.role !== 'target') return;
          broadcastToSet(room.controllers, {
            type: 'target:pong',
            clientTs: msg.clientTs,
          });
          break;
        }
      }
    });

    ws.on('close', () => {
      detachClient(ws);
    });

    ws.on('error', () => {
      detachClient(ws);
    });
  });

  if (!IS_PROD) {
    const { createServer: createViteServer } = await import('vite');
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  } else {
    const distPath = path.resolve(__dirname, 'dist');
    app.use(express.static(distPath));
    app.get('*', (_req, res) => {
      res.sendFile(path.join(distPath, 'index.html'));
    });
  }

  server.listen(PORT, '0.0.0.0', () => {
    console.log(`DuraLink server listening on http://0.0.0.0:${PORT}`);
  });
}

startServer().catch((err) => {
  console.error('Failed to start DuraLink server:', err);
  process.exit(1);
});
