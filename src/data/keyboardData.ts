export type LayerId = 'qwerty' | 'bangla' | 'dev' | 'macro';
export type ChassisTheme = 'obsidian' | 'retro' | 'matcha' | 'cobalt';
export type LightingMode = 'ripple' | 'aurora' | 'heatmap' | 'stealth';

export interface KeyDefinition {
  id: string;
  code: string;
  label: string;
  shiftLabel?: string;
  banglaLabel?: string;
  banglaShiftLabel?: string;
  devLabel?: string;
  macroSlot?: number;
  width?: number; // key unit multiplier (default 1)
  type?: 'char' | 'modifier' | 'action' | 'space' | 'fn' | 'arrow';
  accent?: boolean;
}

export interface MacroDefinition {
  id: string;
  slot: number;
  name: string;
  shortcutLabel: string;
  payload: string;
  category: 'Code' | 'Bangla' | 'Productivity';
}

export const DEFAULT_MACROS: MacroDefinition[] = [
  {
    id: 'm1',
    slot: 1,
    name: 'Bangla Greeting',
    shortcutLabel: 'M1',
    payload: 'আসসালামু আলাইকুম, কেমন আছেন? ',
    category: 'Bangla',
  },
  {
    id: 'm2',
    slot: 2,
    name: 'Signature Block',
    shortcutLabel: 'M2',
    payload: '\n— Sent via KeyForge Custom 65%',
    category: 'Productivity',
  },
  {
    id: 'm3',
    slot: 3,
    name: 'Arrow Function',
    shortcutLabel: 'M3',
    payload: 'const handler = async () => {\n  return true;\n};',
    category: 'Code',
  },
  {
    id: 'm4',
    slot: 4,
    name: 'Console Inspect',
    shortcutLabel: 'M4',
    payload: 'console.log("[debug]", { timestamp: Date.now() });',
    category: 'Code',
  },
  {
    id: 'm5',
    slot: 5,
    name: 'ISO Timestamp',
    shortcutLabel: 'M5',
    payload: '__TIMESTAMP__',
    category: 'Productivity',
  },
  {
    id: 'm6',
    slot: 6,
    name: 'QMK Layer Macro',
    shortcutLabel: 'M6',
    payload: 'MO(_FN_LAYER)',
    category: 'Code',
  },
  {
    id: 'm7',
    slot: 7,
    name: 'Thanks Bangla',
    shortcutLabel: 'M7',
    payload: 'অসংখ্য ধন্যবাদ! ',
    category: 'Bangla',
  },
  {
    id: 'm8',
    slot: 8,
    name: 'Email Wrap',
    shortcutLabel: 'M8',
    payload: 'Best regards,\nKeyForge Hardware Team',
    category: 'Productivity',
  },
  {
    id: 'm9',
    slot: 9,
    name: 'BDT Price Tag',
    shortcutLabel: 'M9',
    payload: '৳ ৪,৫০০',
    category: 'Bangla',
  },
  {
    id: 'm10',
    slot: 10,
    name: 'React Effect',
    shortcutLabel: 'M10',
    payload: 'useEffect(() => {\n  \n}, []);',
    category: 'Code',
  },
  {
    id: 'm11',
    slot: 11,
    name: 'Bangla Keyboard Note',
    shortcutLabel: 'M11',
    payload: 'কাস্টম স্মার্ট কীবোর্ড প্রোটোটাইপ',
    category: 'Bangla',
  },
  {
    id: 'm12',
    slot: 12,
    name: 'Markdown Table',
    shortcutLabel: 'M12',
    payload: '| Feature | Spec |\n| --- | --- |\n| MCU | RP2040 |',
    category: 'Productivity',
  },
];

export const KEYBOARD_ROWS: KeyDefinition[][] = [
  // Row 0: Number row (total 16u: 13*1 + 2 + 1 = 16u)
  [
    { id: 'esc', code: 'Escape', label: 'ESC', banglaLabel: 'ESC', devLabel: '~', type: 'action', accent: true },
    { id: 'd1', code: 'Digit1', label: '1', shiftLabel: '!', banglaLabel: '১', banglaShiftLabel: '!', devLabel: '!', macroSlot: 1 },
    { id: 'd2', code: 'Digit2', label: '2', shiftLabel: '@', banglaLabel: '২', banglaShiftLabel: '@', devLabel: '@', macroSlot: 2 },
    { id: 'd3', code: 'Digit3', label: '3', shiftLabel: '#', banglaLabel: '৩', banglaShiftLabel: '#', devLabel: '#', macroSlot: 3 },
    { id: 'd4', code: 'Digit4', label: '4', shiftLabel: '$', banglaLabel: '৪', banglaShiftLabel: '৳', devLabel: '$', macroSlot: 4 },
    { id: 'd5', code: 'Digit5', label: '5', shiftLabel: '%', banglaLabel: '৫', banglaShiftLabel: '%', devLabel: '%', macroSlot: 5 },
    { id: 'd6', code: 'Digit6', label: '6', shiftLabel: '^', banglaLabel: '৬', banglaShiftLabel: 'ঁ', devLabel: '^', macroSlot: 6 },
    { id: 'd7', code: 'Digit7', label: '7', shiftLabel: '&', banglaLabel: '৭', banglaShiftLabel: '&', devLabel: '&', macroSlot: 7 },
    { id: 'd8', code: 'Digit8', label: '8', shiftLabel: '*', banglaLabel: '৮', banglaShiftLabel: '*', devLabel: '*', macroSlot: 8 },
    { id: 'd9', code: 'Digit9', label: '9', shiftLabel: '(', banglaLabel: '৯', banglaShiftLabel: '(', devLabel: '(', macroSlot: 9 },
    { id: 'd0', code: 'Digit0', label: '0', shiftLabel: ')', banglaLabel: '০', banglaShiftLabel: ')', devLabel: ')', macroSlot: 10 },
    { id: 'minus', code: 'Minus', label: '-', shiftLabel: '_', banglaLabel: '-', banglaShiftLabel: '_', devLabel: '->', macroSlot: 11 },
    { id: 'equal', code: 'Equal', label: '=', shiftLabel: '+', banglaLabel: '=', banglaShiftLabel: '্', devLabel: '=>', macroSlot: 12 },
    { id: 'backspace', code: 'Backspace', label: 'BKSP', banglaLabel: 'মুছুন', devLabel: 'DEL', width: 2, type: 'action' },
    { id: 'del', code: 'Delete', label: 'INS', banglaLabel: '৳', devLabel: 'λ', type: 'action' },
  ],
  // Row 1: Top alpha row (1.5 + 12*1 + 1.5 + 1 = 16u)
  [
    { id: 'tab', code: 'Tab', label: 'TAB', banglaLabel: 'TAB', devLabel: '  ', width: 1.5, type: 'action' },
    { id: 'q', code: 'KeyQ', label: 'Q', banglaLabel: 'ঙ', banglaShiftLabel: 'ং', devLabel: '{' },
    { id: 'w', code: 'KeyW', label: 'W', banglaLabel: 'য', banglaShiftLabel: 'য়', devLabel: '}' },
    { id: 'e', code: 'KeyE', label: 'E', banglaLabel: 'এ', banglaShiftLabel: 'ে', devLabel: '[' },
    { id: 'r', code: 'KeyR', label: 'R', banglaLabel: 'র', banglaShiftLabel: 'ড়', devLabel: ']' },
    { id: 't', code: 'KeyT', label: 'T', banglaLabel: 'ত', banglaShiftLabel: 'ট', devLabel: '===' },
    { id: 'y', code: 'KeyY', label: 'Y', banglaLabel: 'য়', banglaShiftLabel: 'য', devLabel: '!==' },
    { id: 'u', code: 'KeyU', label: 'U', banglaLabel: 'উ', banglaShiftLabel: 'ু', devLabel: '&&' },
    { id: 'i', code: 'KeyI', label: 'I', banglaLabel: 'ই', banglaShiftLabel: 'ি', devLabel: '||' },
    { id: 'o', code: 'KeyO', label: 'O', banglaLabel: 'অ', banglaShiftLabel: 'ও', devLabel: '??' },
    { id: 'p', code: 'KeyP', label: 'P', banglaLabel: 'প', banglaShiftLabel: 'ফ', devLabel: 'π' },
    { id: 'lbracket', code: 'BracketLeft', label: '[', shiftLabel: '{', banglaLabel: 'ৃ', devLabel: '<' },
    { id: 'rbracket', code: 'BracketRight', label: ']', shiftLabel: '}', banglaLabel: 'ৌ', devLabel: '>' },
    { id: 'bslash', code: 'Backslash', label: '\\', shiftLabel: '|', banglaLabel: 'ঃ', devLabel: '|', width: 1.5 },
    { id: 'pgup', code: 'PageUp', label: 'PGUP', banglaLabel: 'া', devLabel: '∑', type: 'action' },
  ],
  // Row 2: Home row (1.75 + 11*1 + 2.25 + 1 = 16u)
  [
    { id: 'caps', code: 'CapsLock', label: 'CAPS', banglaLabel: 'LOCK', devLabel: 'MOD', width: 1.75, type: 'modifier' },
    { id: 'a', code: 'KeyA', label: 'A', banglaLabel: 'আ', banglaShiftLabel: 'া', devLabel: 'α' },
    { id: 's', code: 'KeyS', label: 'S', banglaLabel: 'স', banglaShiftLabel: 'শ', devLabel: 'β' },
    { id: 'd', code: 'KeyD', label: 'D', banglaLabel: 'দ', banglaShiftLabel: 'ড', devLabel: 'Δ' },
    { id: 'f', code: 'KeyF', label: 'F', banglaLabel: 'ফ', banglaShiftLabel: 'ঋ', devLabel: 'fn' },
    { id: 'g', code: 'KeyG', label: 'G', banglaLabel: 'গ', banglaShiftLabel: 'ঘ', devLabel: '>=' },
    { id: 'h', code: 'KeyH', label: 'H', banglaLabel: 'হ', banglaShiftLabel: 'ঃ', devLabel: '<=' },
    { id: 'j', code: 'KeyJ', label: 'J', banglaLabel: 'জ', banglaShiftLabel: 'ঝ', devLabel: '!=' },
    { id: 'k', code: 'KeyK', label: 'K', banglaLabel: 'ক', banglaShiftLabel: 'খ', devLabel: '::' },
    { id: 'l', code: 'KeyL', label: 'L', banglaLabel: 'ল', banglaShiftLabel: 'ৈ', devLabel: '√' },
    { id: 'semi', code: 'Semicolon', label: ';', shiftLabel: ':', banglaLabel: 'ে', devLabel: ';' },
    { id: 'quote', code: 'Quote', label: "'", shiftLabel: '"', banglaLabel: 'ো', devLabel: '`' },
    { id: 'enter', code: 'Enter', label: 'ENTER', banglaLabel: 'এন্টার', devLabel: 'RUN', width: 2.25, type: 'action', accent: true },
    { id: 'pgdn', code: 'PageDown', label: 'PGDN', banglaLabel: 'ি', devLabel: '≈', type: 'action' },
  ],
  // Row 3: Bottom alpha row (2.25 + 10*1 + 1.75 + 1 + 1 = 16u)
  [
    { id: 'lshift', code: 'ShiftLeft', label: 'SHIFT', banglaLabel: 'SHIFT', devLabel: 'SHIFT', width: 2.25, type: 'modifier' },
    { id: 'z', code: 'KeyZ', label: 'Z', banglaLabel: 'য', banglaShiftLabel: 'য়', devLabel: '!=' },
    { id: 'x', code: 'KeyX', label: 'X', banglaLabel: 'ক্ষ', banglaShiftLabel: 'ক্স', devLabel: '×' },
    { id: 'c', code: 'KeyC', label: 'C', banglaLabel: 'চ', banglaShiftLabel: 'ছ', devLabel: '©' },
    { id: 'v', code: 'KeyV', label: 'V', banglaLabel: 'ভ', banglaShiftLabel: 'ব', devLabel: '™' },
    { id: 'b', code: 'KeyB', label: 'B', banglaLabel: 'ব', banglaShiftLabel: 'ভ', devLabel: '÷' },
    { id: 'n', code: 'KeyN', label: 'N', banglaLabel: 'ন', banglaShiftLabel: 'ণ', devLabel: '≠' },
    { id: 'm', code: 'KeyM', label: 'M', banglaLabel: 'ম', banglaShiftLabel: 'ং', devLabel: 'μ' },
    { id: 'comma', code: 'Comma', label: ',', shiftLabel: '<', banglaLabel: ',', devLabel: '<-' },
    { id: 'period', code: 'Period', label: '.', shiftLabel: '>', banglaLabel: '।', devLabel: '->' },
    { id: 'slash', code: 'Slash', label: '/', shiftLabel: '?', banglaLabel: '/', devLabel: '//' },
    { id: 'rshift', code: 'ShiftRight', label: 'SHIFT', banglaLabel: 'SHIFT', devLabel: 'SHIFT', width: 1.75, type: 'modifier' },
    { id: 'up', code: 'ArrowUp', label: '▲', banglaLabel: '▲', devLabel: '▲', type: 'arrow' },
    { id: 'end', code: 'End', label: 'END', banglaLabel: 'ী', devLabel: '∞', type: 'action' },
  ],
  // Row 4: Modifiers & spacebar (1.25 + 1.25 + 1.25 + 6.25 + 1 + 1 + 1 + 1 + 1 + 1 = 16u)
  [
    { id: 'lctrl', code: 'ControlLeft', label: 'CTRL', banglaLabel: 'CTRL', devLabel: 'CTRL', width: 1.25, type: 'modifier' },
    { id: 'lwin', code: 'MetaLeft', label: 'CMD', banglaLabel: 'CMD', devLabel: 'CMD', width: 1.25, type: 'modifier' },
    { id: 'lalt', code: 'AltLeft', label: 'ALT', banglaLabel: 'ALT', devLabel: 'ALT', width: 1.25, type: 'modifier' },
    { id: 'space', code: 'Space', label: 'KEYFORGE 65', banglaLabel: 'স্পেস · বাংলা', devLabel: 'SPACE', width: 6.25, type: 'space' },
    { id: 'ralt', code: 'AltRight', label: 'ALT', banglaLabel: 'ALT', devLabel: 'ALT', width: 1, type: 'modifier' },
    { id: 'fn', code: 'ContextMenu', label: 'FN', banglaLabel: 'FN', devLabel: 'FN', width: 1, type: 'fn', accent: true },
    { id: 'rctrl', code: 'ControlRight', label: 'LAYER', banglaLabel: 'LAYER', devLabel: 'LAYER', width: 1, type: 'fn' },
    { id: 'left', code: 'ArrowLeft', label: '◀', banglaLabel: '◀', devLabel: '◀', type: 'arrow' },
    { id: 'down', code: 'ArrowDown', label: '▼', banglaLabel: '▼', devLabel: '▼', type: 'arrow' },
    { id: 'right', code: 'ArrowRight', label: '▶', banglaLabel: '▶', devLabel: '▶', type: 'arrow' },
  ],
];

export const BANGLA_KAR_STRIP = [
  'া',
  'ি',
  'ী',
  'ু',
  'ূ',
  'ৃ',
  'ে',
  'ৈ',
  'ো',
  'ৌ',
  'ং',
  'ঃ',
  'ঁ',
  '্',
  '।',
  '৳',
];

export const CHASSIS_STYLES: Record<
  ChassisTheme,
  {
    name: string;
    caseBg: string;
    caseBorder: string;
    plateBg: string;
    keyBg: string;
    keyBorder: string;
    keyText: string;
    keySubText: string;
    modBg: string;
    modText: string;
    accentBg: string;
    accentText: string;
    accentBorder: string;
  }
> = {
  obsidian: {
    name: 'Obsidian Carbon',
    caseBg: 'bg-[#14171F]',
    caseBorder: 'border-white/12',
    plateBg: 'bg-[#090B0F]',
    keyBg: 'bg-[#1E232E]',
    keyBorder: 'border-white/10',
    keyText: 'text-slate-100',
    keySubText: 'text-slate-400',
    modBg: 'bg-[#161A23]',
    modText: 'text-slate-300',
    accentBg: 'bg-amber-500',
    accentText: 'text-slate-950',
    accentBorder: 'border-amber-400/70',
  },
  retro: {
    name: 'Retro 1984',
    caseBg: 'bg-[#CFC8B8]',
    caseBorder: 'border-[#9C9482]',
    plateBg: 'bg-[#4E4A42]',
    keyBg: 'bg-[#EDE7DA]',
    keyBorder: 'border-[#BEB6A4]',
    keyText: 'text-[#23201B]',
    keySubText: 'text-[#6A6356]',
    modBg: 'bg-[#B7AFA0]',
    modText: 'text-[#1F1C18]',
    accentBg: 'bg-[#D95D39]',
    accentText: 'text-white',
    accentBorder: 'border-[#B84524]',
  },
  matcha: {
    name: 'Matcha Botanical',
    caseBg: 'bg-[#1E2621]',
    caseBorder: 'border-emerald-900/60',
    plateBg: 'bg-[#101612]',
    keyBg: 'bg-[#E5EAE0]',
    keyBorder: 'border-[#B6C2AE]',
    keyText: 'text-[#1B261E]',
    keySubText: 'text-[#55695A]',
    modBg: 'bg-[#738F77]',
    modText: 'text-[#0E1710]',
    accentBg: 'bg-[#4F7755]',
    accentText: 'text-white',
    accentBorder: 'border-[#3C5D41]',
  },
  cobalt: {
    name: 'Cobalt Terminal',
    caseBg: 'bg-[#101726]',
    caseBorder: 'border-sky-400/20',
    plateBg: 'bg-[#070B13]',
    keyBg: 'bg-[#17233B]',
    keyBorder: 'border-sky-400/20',
    keyText: 'text-sky-50',
    keySubText: 'text-sky-300/70',
    modBg: 'bg-[#101A2E]',
    modText: 'text-sky-200',
    accentBg: 'bg-sky-500',
    accentText: 'text-slate-950',
    accentBorder: 'border-sky-400',
  },
};

export const SWITCH_PROFILES: Array<{
  id: 'thock' | 'clicky' | 'topre' | 'brass' | 'synth';
  label: string;
  feel: string;
}> = [
  { id: 'thock', label: 'Oil King Linear', feel: 'Deep Thock · 55g' },
  { id: 'clicky', label: 'Box Jade Clicky', feel: 'Crisp Click Bar · 50g' },
  { id: 'topre', label: 'Topre Electro', feel: 'Muted Tactile · 45g' },
  { id: 'brass', label: 'Brass Typewriter', feel: 'Metallic Snap · 62g' },
  { id: 'synth', label: 'Poly Synth', feel: 'Pentatonic Tone' },
];
