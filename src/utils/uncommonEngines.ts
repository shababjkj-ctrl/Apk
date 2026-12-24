// Safe recursive-descent math parser (no eval / Function) + unit/currency converter + steganography + Morse

function evaluateSafeArithmetic(expr: string): number | null {
  const cleaned = expr.replace(/\s+/g, '');
  if (!cleaned || !/^[0-9+\-*/().%]+$/.test(cleaned)) return null;

  let pos = 0;

  function parseExpression(): number | null {
    let left = parseTerm();
    if (left === null) return null;
    while (pos < cleaned.length && (cleaned[pos] === '+' || cleaned[pos] === '-')) {
      const op = cleaned[pos++];
      const right = parseTerm();
      if (right === null) return null;
      left = op === '+' ? left + right : left - right;
    }
    return left;
  }

  function parseTerm(): number | null {
    let left = parseFactor();
    if (left === null) return null;
    while (pos < cleaned.length && (cleaned[pos] === '*' || cleaned[pos] === '/')) {
      const op = cleaned[pos++];
      const right = parseFactor();
      if (right === null) return null;
      if (op === '/') {
        if (right === 0) return null;
        left = left / right;
      } else {
        left = left * right;
      }
    }
    return left;
  }

  function parseFactor(): number | null {
    if (cleaned[pos] === '(') {
      pos++;
      const val = parseExpression();
      if (val === null || cleaned[pos] !== ')') return null;
      pos++;
      return val;
    }
    let sign = 1;
    if (cleaned[pos] === '-') {
      sign = -1;
      pos++;
    } else if (cleaned[pos] === '+') {
      pos++;
    }
    const start = pos;
    while (pos < cleaned.length && /[0-9.]/.test(cleaned[pos])) {
      pos++;
    }
    if (pos === start) return null;
    let num = Number(cleaned.slice(start, pos));
    if (Number.isNaN(num)) return null;
    if (cleaned[pos] === '%') {
      pos++;
      num = num / 100;
    }
    return sign * num;
  }

  const result = parseExpression();
  if (result === null || pos !== cleaned.length || !Number.isFinite(result)) return null;
  return Math.round(result * 10000) / 10000;
}

export function evaluateInlineAtEnd(text: string): { replacedText: string; summary: string } | null {
  // Match trailing "=..." expression such as "=450*3+120" or "=100usd" or "=72f"
  const match = text.match(/=([a-zA-Z0-9+\-*/().%\s]+)$/);
  if (!match) return null;

  const fullMatch = match[0];
  const rawExpr = match[1].trim();
  const prefix = text.slice(0, text.length - fullMatch.length);

  // Currency & unit shortcuts
  const usdMatch = rawExpr.match(/^(\d+(?:\.\d+)?)\s*usd$/i);
  if (usdMatch) {
    const bdt = Math.round(Number(usdMatch[1]) * 120);
    return {
      replacedText: `${prefix}৳${bdt.toLocaleString()}`,
      summary: `$${usdMatch[1]} → ৳${bdt.toLocaleString()}`,
    };
  }

  const eurMatch = rawExpr.match(/^(\d+(?:\.\d+)?)\s*eur$/i);
  if (eurMatch) {
    const bdt = Math.round(Number(eurMatch[1]) * 130);
    return {
      replacedText: `${prefix}৳${bdt.toLocaleString()}`,
      summary: `€${eurMatch[1]} → ৳${bdt.toLocaleString()}`,
    };
  }

  const kmMatch = rawExpr.match(/^(\d+(?:\.\d+)?)\s*km$/i);
  if (kmMatch) {
    const miles = Math.round(Number(kmMatch[1]) * 0.621371 * 100) / 100;
    return {
      replacedText: `${prefix}${miles} mi`,
      summary: `${kmMatch[1]} km → ${miles} mi`,
    };
  }

  const cMatch = rawExpr.match(/^(-?\d+(?:\.\d+)?)\s*c$/i);
  if (cMatch) {
    const f = Math.round((Number(cMatch[1]) * 9) / 5 + 32);
    return {
      replacedText: `${prefix}${f}°F`,
      summary: `${cMatch[1]}°C → ${f}°F`,
    };
  }

  const val = evaluateSafeArithmetic(rawExpr);
  if (val === null) return null;

  return {
    replacedText: `${prefix}${val}`,
    summary: `${rawExpr} = ${val}`,
  };
}

// Zero-Width Steganography: encodes UTF-8 bytes into invisible Unicode ZWSP/ZWNJ/ZWJ/WJ characters
const ZERO_DIGITS = ['\u200B', '\u200C', '\u200D', '\u2060'] as const;
const STEGO_START = '\uFEFF\u200B\u200D';
const STEGO_END = '\u200D\u200B\uFEFF';

export function hideSecretInCover(coverText: string, secret: string): string {
  const bytes = new TextEncoder().encode(secret);
  let encoded = '';
  for (const byte of bytes) {
    // 4 base-4 digits per byte
    for (let shift = 6; shift >= 0; shift -= 2) {
      encoded += ZERO_DIGITS[(byte >> shift) & 0x03];
    }
  }
  const safeCover = coverText.trim() || 'আজকে আবহাওয়া বেশ সুন্দর।';
  const insertPos = Math.min(safeCover.length, Math.max(1, Math.floor(safeCover.length / 2)));
  return (
    safeCover.slice(0, insertPos) +
    STEGO_START +
    encoded +
    STEGO_END +
    safeCover.slice(insertPos)
  );
}

export function extractSecretFromText(carrierText: string): string | null {
  const startIdx = carrierText.indexOf(STEGO_START);
  const endIdx = carrierText.indexOf(STEGO_END);
  if (startIdx === -1 || endIdx === -1 || endIdx <= startIdx) return null;

  const payload = carrierText.slice(startIdx + STEGO_START.length, endIdx);
  if (payload.length % 4 !== 0) return null;

  const bytes: number[] = [];
  for (let i = 0; i < payload.length; i += 4) {
    let byte = 0;
    for (let j = 0; j < 4; j++) {
      const digit = ZERO_DIGITS.indexOf(payload[i + j] as (typeof ZERO_DIGITS)[number]);
      if (digit === -1) return null;
      byte = (byte << 2) | digit;
    }
    bytes.push(byte);
  }
  return new TextDecoder().decode(new Uint8Array(bytes));
}

// International Morse Code dictionary
const MORSE_TO_CHAR: Record<string, string> = {
  '.-': 'A', '-...': 'B', '-.-.': 'C', '-..': 'D', '.': 'E',
  '..-.': 'F', '--.': 'G', '....': 'H', '..': 'I', '.---': 'J',
  '-.-': 'K', '.-..': 'L', '--': 'M', '-.': 'N', '---': 'O',
  '.--.': 'P', '--.-': 'Q', '.-.': 'R', '...': 'S', '-': 'T',
  '..-': 'U', '...-': 'V', '.--': 'W', '-..-': 'X', '-.--': 'Y',
  '--..': 'Z', '-----': '0', '.----': '1', '..---': '2', '...--': '3',
  '....-': '4', '.....': '5', '-....': '6', '--...': '7', '---..': '8',
  '----.': '9',
};

export function decodeMorseToken(token: string): string | null {
  return MORSE_TO_CHAR[token.trim()] ?? null;
}

// Generate strong random password without external libs
export function generateStrongPassword(length = 14): string {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%&*';
  const arr = new Uint32Array(length);
  crypto.getRandomValues(arr);
  return Array.from(arr, (n) => chars[n % chars.length]).join('');
}

// Convert text into Unicode Mathematical Sans Bold or Small Caps
const SMALL_CAPS_MAP: Record<string, string> = {
  a: 'ᴀ', b: 'ʙ', c: 'ᴄ', d: 'ᴅ', e: 'ᴇ', f: 'ꜰ', g: 'ɢ', h: 'ʜ', i: 'ɪ',
  j: 'ᴊ', k: 'ᴋ', l: 'ʟ', m: 'ᴍ', n: 'ɴ', o: 'ᴏ', p: 'ᴘ', q: 'ǫ', r: 'ʀ',
  s: 'ꜱ', t: 'ᴛ', u: 'ᴜ', v: 'ᴠ', w: 'ᴡ', x: 'x', y: 'ʏ', z: 'ᴢ',
};

export function toSmallCaps(input: string): string {
  return input
    .split('')
    .map((ch) => SMALL_CAPS_MAP[ch.toLowerCase()] ?? ch)
    .join('');
}

// Smart Slash-Command Expander (runs when user types /cmd + Space)
export function tryExpandSlashCommand(
  text: string,
  invoiceCounter: number
): { nextText: string; expandedLabel: string; incrementInvoice?: boolean } | null {
  if (text.endsWith('/pass')) {
    const pw = generateStrongPassword(14);
    return {
      nextText: text.slice(0, -5) + pw,
      expandedLabel: '/pass → 14-char Password',
    };
  }
  if (text.endsWith('/time')) {
    const stamp = new Date().toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    return {
      nextText: text.slice(0, -5) + stamp,
      expandedLabel: `/time → ${stamp}`,
    };
  }
  if (text.endsWith('/date')) {
    const d = new Date().toISOString().slice(0, 10);
    return {
      nextText: text.slice(0, -5) + d,
      expandedLabel: `/date → ${d}`,
    };
  }
  if (text.endsWith('/inv')) {
    const inv = `INV-${String(invoiceCounter).padStart(4, '0')}`;
    return {
      nextText: text.slice(0, -4) + inv,
      expandedLabel: `/inv → ${inv}`,
      incrementInvoice: true,
    };
  }
  return null;
}
