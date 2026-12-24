import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Check,
  Copy,
  Download,
  Loader2,
  Pin,
  Trash2,
  Volume2,
  VolumeX,
} from 'lucide-react';
import { BuildBlueprintView } from './components/BuildBlueprintView';
import { HeatmapStatsView } from './components/HeatmapStatsView';
import { KeyboardChassis, type LayoutMorph } from './components/KeyboardChassis';
import { MacroVaultView } from './components/MacroVaultView';
import { OledDisplay } from './components/OledDisplay';
import { RotaryKnob, type KnobMode } from './components/RotaryKnob';
import { UncommonDock } from './components/UncommonDock';
import { UNCOMMON_FEATURES } from './data/blueprintData';
import {
  BANGLA_KAR_STRIP,
  CHASSIS_STYLES,
  DEFAULT_MACROS,
  KEYBOARD_ROWS,
  SWITCH_PROFILES,
  type ChassisTheme,
  type KeyDefinition,
  type LayerId,
  type LightingMode,
  type MacroDefinition,
} from './data/keyboardData';
import { BANGLA_QUICK_SUGGESTIONS, convertPhoneticToBangla } from './utils/banglaPhonetic';
import { playKeySound, type SwitchProfile } from './utils/soundSynth';
import {
  evaluateInlineAtEnd,
  extractSecretFromText,
  hideSecretInCover,
  toSmallCaps,
  tryExpandSlashCommand,
} from './utils/uncommonEngines';
import { downloadProjectZip } from './utils/projectZip';

type StudioView = 'studio' | 'macros' | 'stats' | 'blueprint';

const STORAGE_KEYS = {
  macros: 'keyforge_macros_v1',
  clipboard: 'keyforge_clipboard_v1',
  features: 'keyforge_blueprint_features_v2',
  heatmap: 'keyforge_heatmap_v1',
};

function loadJson<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key);
    if (!raw) return fallback;
    return JSON.parse(raw) as T;
  } catch {
    return fallback;
  }
}

export default function App() {
  const [activeView, setActiveView] = useState<StudioView>('studio');

  // Hardware & Studio State
  const [layer, setLayer] = useState<LayerId>('qwerty');
  const [banglaPhoneticMode, setBanglaPhoneticMode] = useState<boolean>(true);
  const [phoneticBuffer, setPhoneticBuffer] = useState<string>('');
  const [switchProfile, setSwitchProfile] = useState<SwitchProfile>('thock');
  const [chassisTheme, setChassisTheme] = useState<ChassisTheme>('obsidian');
  const [lightingMode, setLightingMode] = useState<LightingMode>('ripple');
  const [layoutMorph, setLayoutMorph] = useState<LayoutMorph>('standard');

  // Rotary Encoder Knob State
  const [knobMode, setKnobMode] = useState<KnobMode>('volume');
  const [soundVolume, setSoundVolume] = useState<number>(75);
  const [brightness, setBrightness] = useState<number>(85);
  const [pitchPct, setPitchPct] = useState<number>(50);
  const [isMuted, setIsMuted] = useState<boolean>(false);

  // Typing & Scratchpad State
  const [text, setText] = useState<string>(
    'Try uncommon features: type =450*3+120 or /pass + Space, or hide an invisible secret message below!'
  );
  const [pressedCodes, setPressedCodes] = useState<Set<string>>(new Set());
  const [shiftActive, setShiftActive] = useState<boolean>(false);
  const [capsLock, setCapsLock] = useState<boolean>(false);
  const [lastKeyLabel, setLastKeyLabel] = useState<string>('READY');
  const [rippleOrigin, setRippleOrigin] = useState<{ row: number; col: number; ts: number } | null>(
    null
  );
  const [copiedNotice, setCopiedNotice] = useState<boolean>(false);
  const [pinnedNotice, setPinnedNotice] = useState<boolean>(false);
  const [zipDownloading, setZipDownloading] = useState<boolean>(false);

  // Uncommon Engine States
  const [invoiceCounter, setInvoiceCounter] = useState<number>(101);
  const [flightTimesMs, setFlightTimesMs] = useState<number[]>([]);
  const lastKeystrokeTimeRef = useRef<number | null>(null);

  // Telemetry State
  const [keyHeatMap, setKeyHeatMap] = useState<Record<string, number>>(() =>
    loadJson<Record<string, number>>(STORAGE_KEYS.heatmap, {})
  );
  const [wpm, setWpm] = useState<number>(0);
  const [peakWpm, setPeakWpm] = useState<number>(0);
  const keyTimestampsRef = useRef<number[]>([]);
  const editorRef = useRef<HTMLTextAreaElement | null>(null);

  // Persisted Macros, Clipboard Vault & Blueprint Features
  const [macros, setMacros] = useState<MacroDefinition[]>(() =>
    loadJson<MacroDefinition[]>(STORAGE_KEYS.macros, DEFAULT_MACROS)
  );
  const [clipboardVault, setClipboardVault] = useState<string[]>(() =>
    loadJson<string[]>(STORAGE_KEYS.clipboard, [
      'আসসালামু আলাইকুম — কাস্টম কীবোর্ড টেস্টিং',
      'https://keyforge.local/qmk-keymap',
    ])
  );
  const [selectedFeatures, setSelectedFeatures] = useState<string[]>(() =>
    loadJson<string[]>(STORAGE_KEYS.features, [
      'zero-width-stego',
      'inline-math-eval',
      'typing-dna',
      'app-aware-layer',
    ])
  );

  // Sync persisted states to localStorage
  useEffect(() => {
    try {
      localStorage.setItem(STORAGE_KEYS.macros, JSON.stringify(macros));
    } catch {
      // Ignore storage quota issues
    }
  }, [macros]);

  useEffect(() => {
    try {
      localStorage.setItem(STORAGE_KEYS.clipboard, JSON.stringify(clipboardVault));
    } catch {
      // Ignore
    }
  }, [clipboardVault]);

  useEffect(() => {
    try {
      localStorage.setItem(STORAGE_KEYS.features, JSON.stringify(selectedFeatures));
    } catch {
      // Ignore
    }
  }, [selectedFeatures]);

  useEffect(() => {
    try {
      localStorage.setItem(STORAGE_KEYS.heatmap, JSON.stringify(keyHeatMap));
    } catch {
      // Ignore
    }
  }, [keyHeatMap]);

  const totalKeystrokes = useMemo(
    () => Object.values(keyHeatMap).reduce((sum, n) => sum + n, 0),
    [keyHeatMap]
  );

  // Update rolling 10-second WPM every 1s
  useEffect(() => {
    const timer = window.setInterval(() => {
      const now = Date.now();
      const windowMs = 10000;
      keyTimestampsRef.current = keyTimestampsRef.current.filter((ts) => now - ts <= windowMs);
      const charsInWindow = keyTimestampsRef.current.length;
      const computedWpm = Math.round((charsInWindow / 5) * (60000 / windowMs));
      setWpm(computedWpm);
      setPeakWpm((prev) => (computedWpm > prev ? computedWpm : prev));
    }, 1000);
    return () => window.clearInterval(timer);
  }, []);

  const effectiveVolume = isMuted ? 0 : soundVolume / 100;
  const pitchShift = 0.75 + (pitchPct / 100) * 0.5;

  const insertIntoEditor = useCallback((chunk: string) => {
    const el = editorRef.current;
    if (!el) {
      setText((prev) => prev + chunk);
      return;
    }
    const start = el.selectionStart ?? el.value.length;
    const end = el.selectionEnd ?? el.value.length;
    setText((prev) => prev.slice(0, start) + chunk + prev.slice(end));
    requestAnimationFrame(() => {
      if (editorRef.current) {
        const nextPos = start + chunk.length;
        editorRef.current.selectionStart = nextPos;
        editorRef.current.selectionEnd = nextPos;
      }
    });
  }, []);

  const backspaceEditor = useCallback(() => {
    const el = editorRef.current;
    if (!el) {
      setText((prev) => prev.slice(0, -1));
      return;
    }
    const start = el.selectionStart ?? el.value.length;
    const end = el.selectionEnd ?? el.value.length;
    if (start !== end) {
      setText((prev) => prev.slice(0, start) + prev.slice(end));
      requestAnimationFrame(() => {
        if (editorRef.current) {
          editorRef.current.selectionStart = start;
          editorRef.current.selectionEnd = start;
        }
      });
      return;
    }
    if (start === 0) return;
    setText((prev) => prev.slice(0, start - 1) + prev.slice(end));
    requestAnimationFrame(() => {
      if (editorRef.current) {
        const nextPos = start - 1;
        editorRef.current.selectionStart = nextPos;
        editorRef.current.selectionEnd = nextPos;
      }
    });
  }, []);

  const commitPhoneticBuffer = useCallback(
    (suffix = '') => {
      if (!phoneticBuffer) {
        if (suffix) insertIntoEditor(suffix);
        return;
      }
      const banglaWord = convertPhoneticToBangla(phoneticBuffer);
      insertIntoEditor(banglaWord + suffix);
      setPhoneticBuffer('');
    },
    [phoneticBuffer, insertIntoEditor]
  );

  const cycleLayer = useCallback(() => {
    setPhoneticBuffer('');
    setLayer((prev) => {
      if (prev === 'qwerty') return 'bangla';
      if (prev === 'bangla') return 'dev';
      if (prev === 'dev') return 'macro';
      return 'qwerty';
    });
  }, []);

  const executeKeyAction = useCallback(
    (keyDef: KeyDefinition, rowIdx: number, colIdx: number, isShifted: boolean) => {
      const nowPerf = performance.now();
      if (lastKeystrokeTimeRef.current !== null) {
        const delta = Math.round(nowPerf - lastKeystrokeTimeRef.current);
        if (delta > 15 && delta < 1500) {
          setFlightTimesMs((prev) => [...prev.slice(-39), delta]);
        }
      }
      lastKeystrokeTimeRef.current = nowPerf;

      const flatIndex = rowIdx * 15 + colIdx;
      const isHeavy = keyDef.code === 'Space' || keyDef.code === 'Enter' || keyDef.code === 'Backspace';
      playKeySound(switchProfile, effectiveVolume, {
        isSpaceOrEnter: isHeavy,
        pitchShift,
        keyIndex: flatIndex,
      });

      setRippleOrigin({ row: rowIdx, col: colIdx, ts: Date.now() });
      setKeyHeatMap((prev) => ({ ...prev, [keyDef.code]: (prev[keyDef.code] ?? 0) + 1 }));
      keyTimestampsRef.current.push(Date.now());
      setLastKeyLabel(keyDef.label);

      if (keyDef.code === 'CapsLock') {
        setCapsLock((prev) => !prev);
        return;
      }
      if (keyDef.code === 'ShiftLeft' || keyDef.code === 'ShiftRight') {
        setShiftActive((prev) => !prev);
        return;
      }
      if (keyDef.code === 'ContextMenu' || keyDef.code === 'ControlRight') {
        cycleLayer();
        return;
      }
      if (
        keyDef.code === 'ControlLeft' ||
        keyDef.code === 'MetaLeft' ||
        keyDef.code === 'AltLeft' ||
        keyDef.code === 'AltRight' ||
        keyDef.code === 'Escape'
      ) {
        if (keyDef.code === 'Escape' && phoneticBuffer) {
          setPhoneticBuffer('');
        }
        return;
      }

      if (keyDef.code === 'Backspace') {
        if (layer === 'bangla' && banglaPhoneticMode && phoneticBuffer.length > 0) {
          setPhoneticBuffer((prev) => prev.slice(0, -1));
        } else {
          backspaceEditor();
        }
        return;
      }

      if (keyDef.code === 'Enter') {
        if (layer === 'bangla' && banglaPhoneticMode) {
          commitPhoneticBuffer('\n');
        } else {
          insertIntoEditor('\n');
        }
        return;
      }

      if (keyDef.code === 'Tab') {
        if (layer === 'bangla' && banglaPhoneticMode && phoneticBuffer) {
          commitPhoneticBuffer(' ');
        } else {
          insertIntoEditor('  ');
        }
        return;
      }

      if (keyDef.code === 'Space') {
        if (layer === 'bangla' && banglaPhoneticMode) {
          commitPhoneticBuffer(' ');
          return;
        }
        // Smart Slash-Command auto-expander (/pass, /inv, /date, /time) + Space
        const expanded = tryExpandSlashCommand(text, invoiceCounter);
        if (expanded) {
          setText(expanded.nextText + ' ');
          setLastKeyLabel(expanded.expandedLabel);
          if (expanded.incrementInvoice) {
            setInvoiceCounter((prev) => prev + 1);
          }
          return;
        }
        insertIntoEditor(' ');
        return;
      }

      if (['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown'].includes(keyDef.code)) {
        const el = editorRef.current;
        if (el) {
          const pos = el.selectionStart ?? 0;
          const nextPos =
            keyDef.code === 'ArrowLeft'
              ? Math.max(0, pos - 1)
              : keyDef.code === 'ArrowRight'
                ? Math.min(el.value.length, pos + 1)
                : pos;
          el.focus();
          el.selectionStart = nextPos;
          el.selectionEnd = nextPos;
        }
        return;
      }

      // Layer 3: Macros
      if (layer === 'macro' && keyDef.macroSlot) {
        const macro = macros.find((m) => m.slot === keyDef.macroSlot);
        if (macro) {
          const resolved =
            macro.payload === '__TIMESTAMP__'
              ? new Date().toISOString()
              : macro.payload;
          insertIntoEditor(resolved);
          setLastKeyLabel(macro.shortcutLabel);
        }
        return;
      }

      // Layer 2: Developer & Symbols
      if (layer === 'dev') {
        const out = keyDef.devLabel ?? keyDef.label.toLowerCase();
        insertIntoEditor(out);
        setLastKeyLabel(out);
        return;
      }

      // Layer 1: Bangla
      if (layer === 'bangla') {
        if (banglaPhoneticMode) {
          const rawChar =
            keyDef.label.length === 1
              ? isShifted || shiftActive
                ? keyDef.shiftLabel ?? keyDef.label.toUpperCase()
                : keyDef.label.toLowerCase()
              : '';
          if (rawChar && /[a-zA-Z0-9.+:^,]/.test(rawChar)) {
            setPhoneticBuffer((prev) => prev + rawChar);
            if (shiftActive) setShiftActive(false);
            return;
          }
        }
        const glyph =
          (isShifted || shiftActive) && keyDef.banglaShiftLabel
            ? keyDef.banglaShiftLabel
            : keyDef.banglaLabel ?? keyDef.label;
        if (glyph.length <= 3) {
          insertIntoEditor(glyph);
          setLastKeyLabel(glyph);
        }
        if (shiftActive) setShiftActive(false);
        return;
      }

      // Layer 0: QWERTY English
      let charOut = '';
      if (isShifted || shiftActive) {
        charOut = keyDef.shiftLabel ?? keyDef.label.toUpperCase();
      } else if (keyDef.label.length === 1 && /[A-Z]/.test(keyDef.label)) {
        charOut = capsLock ? keyDef.label.toUpperCase() : keyDef.label.toLowerCase();
      } else if (keyDef.label.length === 1) {
        charOut = keyDef.label;
      }

      if (charOut) {
        insertIntoEditor(charOut);
        setLastKeyLabel(charOut);
      }
      if (shiftActive) setShiftActive(false);
    },
    [
      switchProfile,
      effectiveVolume,
      pitchShift,
      cycleLayer,
      phoneticBuffer,
      layer,
      banglaPhoneticMode,
      backspaceEditor,
      commitPhoneticBuffer,
      insertIntoEditor,
      text,
      invoiceCounter,
      macros,
      shiftActive,
      capsLock,
    ]
  );

  // Physical Keyboard Sync Listener
  useEffect(() => {
    if (activeView !== 'studio') return;

    const findKeyPosition = (code: string) => {
      for (let r = 0; r < KEYBOARD_ROWS.length; r++) {
        for (let c = 0; c < KEYBOARD_ROWS[r].length; c++) {
          if (KEYBOARD_ROWS[r][c].code === code) {
            return { keyDef: KEYBOARD_ROWS[r][c], rowIdx: r, colIdx: c };
          }
        }
      }
      return null;
    };

    const handleKeyDown = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      const isOtherInput =
        target &&
        (target.tagName === 'INPUT' || target.tagName === 'SELECT' || target.tagName === 'TEXTAREA') &&
        target !== editorRef.current;
      if (isOtherInput) return;

      if ((e.ctrlKey || e.metaKey) && ['c', 'v', 'x', 'a', 'z'].includes(e.key.toLowerCase())) {
        return;
      }

      const found = findKeyPosition(e.code);
      if (!found) return;

      setPressedCodes((prev) => {
        const next = new Set(prev);
        next.add(e.code);
        return next;
      });

      if (
        target === editorRef.current ||
        target === document.body ||
        target?.tagName === 'BUTTON'
      ) {
        if (!e.ctrlKey && !e.metaKey && !e.altKey) {
          e.preventDefault();
        }
      }

      if (e.repeat && (e.code === 'ShiftLeft' || e.code === 'ShiftRight' || e.code === 'CapsLock')) {
        return;
      }

      if (!e.ctrlKey && !e.metaKey && !e.altKey) {
        executeKeyAction(found.keyDef, found.rowIdx, found.colIdx, e.shiftKey);
      }
    };

    const handleKeyUp = (e: KeyboardEvent) => {
      setPressedCodes((prev) => {
        if (!prev.has(e.code)) return prev;
        const next = new Set(prev);
        next.delete(e.code);
        return next;
      });
    };

    window.addEventListener('keydown', handleKeyDown);
    window.addEventListener('keyup', handleKeyUp);
    return () => {
      window.removeEventListener('keydown', handleKeyDown);
      window.removeEventListener('keyup', handleKeyUp);
    };
  }, [activeView, executeKeyAction]);

  const handleVirtualKeyPress = (keyDef: KeyDefinition, rowIdx: number, colIdx: number) => {
    setPressedCodes((prev) => {
      const next = new Set(prev);
      next.add(keyDef.code);
      return next;
    });
    window.setTimeout(() => {
      setPressedCodes((prev) => {
        const next = new Set(prev);
        next.delete(keyDef.code);
        return next;
      });
    }, 110);

    executeKeyAction(keyDef, rowIdx, colIdx, shiftActive);
  };

  const handleKnobCycleMode = () => {
    setKnobMode((prev) => {
      if (prev === 'volume') return 'brightness';
      if (prev === 'brightness') return 'pitch';
      return 'volume';
    });
  };

  const activeKnobValue =
    knobMode === 'volume' ? soundVolume : knobMode === 'brightness' ? brightness : pitchPct;

  const handleKnobValueChange = (next: number) => {
    if (knobMode === 'volume') {
      setSoundVolume(next);
      if (next > 0 && isMuted) setIsMuted(false);
    } else if (knobMode === 'brightness') {
      setBrightness(next);
    } else {
      setPitchPct(next);
    }
  };

  const handleCopyText = async () => {
    try {
      await navigator.clipboard.writeText(text);
      setCopiedNotice(true);
      window.setTimeout(() => setCopiedNotice(false), 1600);
    } catch {
      // Ignore
    }
  };

  const handleDownloadText = () => {
    const blob = new Blob([text], { type: 'text/plain;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'keyforge-notes.txt';
    a.click();
    URL.revokeObjectURL(url);
  };

  const handleExportSpec = () => {
    const picked = UNCOMMON_FEATURES.filter((f) => selectedFeatures.includes(f.id));
    const totalBdt = picked.reduce((sum, f) => sum + f.estCostBdt, 0);
    const lines = [
      'KEYFORGE LAB — UNCOMMON KEYBOARD SPECIFICATION',
      '==============================================',
      `Chassis Theme: ${CHASSIS_STYLES[chassisTheme].name}`,
      `Ergonomic Morph: ${layoutMorph.toUpperCase()}`,
      `Switch Profile: ${SWITCH_PROFILES.find((s) => s.id === switchProfile)?.label ?? switchProfile}`,
      `Lighting Engine: ${lightingMode.toUpperCase()}`,
      '',
      'SELECTED UNCOMMON FEATURES:',
      ...picked.map(
        (f, i) =>
          `${i + 1}. ${f.titleEn} (${f.titleBn})\n   Parts/Stack: ${f.componentNeeded} | Est: ${
            f.estCostBdt > 0 ? `BDT ${f.estCostBdt}` : 'Software Free'
          }`
      ),
      '',
      `Estimated Hardware Parts Cost: BDT ${totalBdt.toLocaleString()}`,
    ];
    const blob = new Blob([lines.join('\n')], { type: 'text/plain;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'uncommon-keyboard-blueprint.txt';
    a.click();
    URL.revokeObjectURL(url);
  };

  const handleTriggerMacroFromVault = (payload: string) => {
    const resolved = payload === '__TIMESTAMP__' ? new Date().toISOString() : payload;
    insertIntoEditor(resolved);
    setActiveView('studio');
  };

  const phoneticPreview = useMemo(() => convertPhoneticToBangla(phoneticBuffer), [phoneticBuffer]);

  return (
    <div className="min-h-screen bg-[#090B10] text-slate-100 flex flex-col">
      {/* Strict 3-Zone Top Bar Contract */}
      <header className="border-b border-white/[0.08] bg-[#090B10]/95 backdrop-blur-md">
        <div className="mx-auto flex max-w-[1360px] items-center justify-between gap-8 px-4 sm:px-8 py-4">
          <button
            type="button"
            onClick={() => setActiveView('studio')}
            className="font-display text-lg font-bold tracking-tight text-white whitespace-nowrap shrink-0 cursor-pointer"
          >
            KeyForge Lab
          </button>

          <nav className="hidden md:flex items-center gap-7 text-sm font-medium">
            {(
              [
                { id: 'studio', label: 'Keyboard Studio' },
                { id: 'macros', label: 'Macro Vault' },
                { id: 'stats', label: 'Heatmap & Stats' },
                { id: 'blueprint', label: 'Build Blueprint' },
              ] as const
            ).map((navItem) => (
              <button
                key={navItem.id}
                type="button"
                onClick={() => setActiveView(navItem.id)}
                className={`whitespace-nowrap shrink-0 pb-0.5 transition-colors cursor-pointer ${
                  activeView === navItem.id
                    ? 'text-amber-400 border-b border-amber-400'
                    : 'text-slate-400 hover:text-white'
                }`}
              >
                {navItem.label}
              </button>
            ))}
          </nav>

          <div className="flex items-center gap-3 shrink-0">
            <button
              type="button"
              disabled={zipDownloading}
              onClick={async () => {
                setZipDownloading(true);
                try {
                  await downloadProjectZip();
                } finally {
                  setZipDownloading(false);
                }
              }}
              className="inline-flex items-center gap-1.5 rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400 disabled:opacity-60 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
            >
              {zipDownloading ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Download className="h-3.5 w-3.5" />
              )}
              {zipDownloading ? 'Zipping...' : 'Download ZIP'}
            </button>
          </div>
        </div>

        {/* Mobile navigation row */}
        <div className="flex md:hidden items-center gap-4 overflow-x-auto border-t border-white/5 px-4 py-2 text-xs font-medium studio-scroll">
          {(
            [
              { id: 'studio', label: 'Studio' },
              { id: 'macros', label: 'Macros' },
              { id: 'stats', label: 'Heatmap' },
              { id: 'blueprint', label: 'How to Build' },
            ] as const
          ).map((navItem) => (
            <button
              key={navItem.id}
              type="button"
              onClick={() => setActiveView(navItem.id)}
              className={`whitespace-nowrap shrink-0 px-2 py-1 rounded ${
                activeView === navItem.id ? 'bg-amber-500/15 text-amber-400' : 'text-slate-400'
              }`}
            >
              {navItem.label}
            </button>
          ))}
        </div>
      </header>

      <main className="mx-auto w-full max-w-[1360px] flex-1 px-4 sm:px-8 py-6 sm:py-8">
        {activeView === 'studio' && (
          <div className="space-y-5">
            {/* Compact Workspace Header & Hardware Toolbar */}
            <div className="flex flex-col gap-4 lg:flex-row lg:items-center lg:justify-between">
              <div>
                <h1 className="font-display text-xl sm:text-2xl font-semibold tracking-tight text-white">
                  Uncommon Smart Keyboard Workbench
                </h1>
                <div className="mt-1 flex flex-wrap items-center gap-2 text-xs text-slate-400">
                  <span>Zero-Width Steganography</span>
                  <span aria-hidden="true">·</span>
                  <span>Inline =Math Evaluator</span>
                  <span aria-hidden="true">·</span>
                  <span>Single-Tap Morse & Split Morph</span>
                  <span aria-hidden="true">·</span>
                  <button
                    type="button"
                    onClick={() => setActiveView('blueprint')}
                    className="text-amber-400 hover:underline cursor-pointer"
                  >
                    কিভাবে বানাবেন দেখুন →
                  </button>
                </div>
              </div>

              {/* Functional Segmented Controls */}
              <div className="flex flex-wrap items-center gap-2">
                <div className="flex items-center gap-1 rounded-lg border border-white/10 bg-[#131720] p-1">
                  {(
                    [
                      { id: 'qwerty', label: 'QWERTY' },
                      { id: 'bangla', label: 'বাংলা BN' },
                      { id: 'dev', label: 'Dev Sym' },
                      { id: 'macro', label: 'Macro' },
                    ] as const
                  ).map((item) => (
                    <button
                      key={item.id}
                      type="button"
                      onClick={() => {
                        setPhoneticBuffer('');
                        setLayer(item.id);
                      }}
                      className={`px-2.5 py-1.5 text-xs font-medium rounded-md transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                        layer === item.id
                          ? 'bg-amber-500 text-slate-950 font-semibold'
                          : 'text-slate-300 hover:text-white'
                      }`}
                    >
                      {item.label}
                    </button>
                  ))}
                </div>

                <select
                  aria-label="Ergonomic layout morph"
                  value={layoutMorph}
                  onChange={(e) => setLayoutMorph(e.target.value as LayoutMorph)}
                  className="rounded-lg border border-white/10 bg-[#131720] px-2.5 py-2 text-xs font-medium text-slate-200 focus:border-amber-400 focus:outline-none cursor-pointer"
                >
                  <option value="standard">Morph: Standard 65%</option>
                  <option value="apk">Morph: Mobile APK View</option>
                  <option value="split">Morph: Split Ergonomic</option>
                  <option value="compact">Morph: One-Hand Compact</option>
                </select>

                <select
                  aria-label="Switch sound profile"
                  value={switchProfile}
                  onChange={(e) => setSwitchProfile(e.target.value as SwitchProfile)}
                  className="rounded-lg border border-white/10 bg-[#131720] px-2.5 py-2 text-xs font-medium text-slate-200 focus:border-amber-400 focus:outline-none cursor-pointer"
                >
                  {SWITCH_PROFILES.map((sp) => (
                    <option key={sp.id} value={sp.id}>
                      {sp.label}
                    </option>
                  ))}
                </select>

                <select
                  aria-label="Lighting mode"
                  value={lightingMode}
                  onChange={(e) => setLightingMode(e.target.value as LightingMode)}
                  className="rounded-lg border border-white/10 bg-[#131720] px-2.5 py-2 text-xs font-medium text-slate-200 focus:border-amber-400 focus:outline-none cursor-pointer"
                >
                  <option value="ripple">RGB: Ripple</option>
                  <option value="aurora">RGB: Aurora</option>
                  <option value="heatmap">RGB: Heatmap</option>
                  <option value="stealth">RGB: Stealth</option>
                </select>

                <select
                  aria-label="Chassis theme"
                  value={chassisTheme}
                  onChange={(e) => setChassisTheme(e.target.value as ChassisTheme)}
                  className="rounded-lg border border-white/10 bg-[#131720] px-2.5 py-2 text-xs font-medium text-slate-200 focus:border-amber-400 focus:outline-none cursor-pointer"
                >
                  <option value="obsidian">Case: Obsidian</option>
                  <option value="retro">Case: Retro 1984</option>
                  <option value="matcha">Case: Matcha</option>
                  <option value="cobalt">Case: Cobalt</option>
                </select>
              </div>
            </div>

            {/* Live Scratchpad Output & Quick Tooling */}
            <div className="rounded-xl border border-white/10 bg-[#131720] overflow-hidden">
              <div className="flex flex-wrap items-center justify-between gap-3 border-b border-white/10 px-4 py-2.5">
                <div className="flex items-center gap-3 text-xs text-slate-400">
                  <span className="font-medium text-slate-200">Live Scratchpad</span>
                  <span aria-hidden="true">·</span>
                  <span className="font-mono tabular-nums">{text.length} chars</span>
                  <span aria-hidden="true">·</span>
                  <span className="font-mono tabular-nums">
                    {text.trim() ? text.trim().split(/\s+/).length : 0} words
                  </span>
                </div>

                <div className="flex flex-wrap items-center gap-1.5">
                  {layer === 'bangla' && (
                    <button
                      type="button"
                      onClick={() => {
                        setPhoneticBuffer('');
                        setBanglaPhoneticMode((prev) => !prev);
                      }}
                      className={`rounded-md px-2.5 py-1 text-xs font-medium border transition-colors cursor-pointer ${
                        banglaPhoneticMode
                          ? 'border-sky-400/50 bg-sky-500/15 text-sky-300'
                          : 'border-white/10 bg-[#0B0D11] text-slate-300'
                      }`}
                    >
                      {banglaPhoneticMode ? 'Phonetic: ON' : 'Direct Bangla Keys'}
                    </button>
                  )}

                  <button
                    type="button"
                    onClick={() => setText((prev) => prev.toUpperCase())}
                    className="rounded-md border border-white/10 bg-[#0B0D11] px-2.5 py-1 text-xs text-slate-300 hover:text-white transition-colors cursor-pointer"
                  >
                    UPPER
                  </button>
                  <button
                    type="button"
                    onClick={() => setText((prev) => prev.toLowerCase())}
                    className="rounded-md border border-white/10 bg-[#0B0D11] px-2.5 py-1 text-xs text-slate-300 hover:text-white transition-colors cursor-pointer"
                  >
                    lower
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      if (!text.trim()) return;
                      setClipboardVault((prev) => [text.trim().slice(0, 140), ...prev.slice(0, 9)]);
                      setPinnedNotice(true);
                      window.setTimeout(() => setPinnedNotice(false), 1500);
                    }}
                    className="inline-flex items-center gap-1 rounded-md border border-white/10 bg-[#0B0D11] px-2.5 py-1 text-xs text-slate-300 hover:text-white transition-colors cursor-pointer"
                  >
                    <Pin className="h-3 w-3" />
                    {pinnedNotice ? 'Pinned' : 'Pin'}
                  </button>
                  <button
                    type="button"
                    onClick={handleCopyText}
                    className="inline-flex items-center gap-1 rounded-md border border-white/10 bg-[#0B0D11] px-2.5 py-1 text-xs text-slate-200 hover:border-amber-400/40 transition-colors cursor-pointer"
                  >
                    {copiedNotice ? (
                      <Check className="h-3 w-3 text-emerald-400" />
                    ) : (
                      <Copy className="h-3 w-3" />
                    )}
                    {copiedNotice ? 'Copied' : 'Copy'}
                  </button>
                  <button
                    type="button"
                    onClick={handleDownloadText}
                    aria-label="Download scratchpad text"
                    className="inline-flex items-center gap-1 rounded-md border border-white/10 bg-[#0B0D11] px-2.5 py-1 text-xs text-slate-300 hover:text-white transition-colors cursor-pointer"
                  >
                    <Download className="h-3 w-3" />
                  </button>
                  <button
                    type="button"
                    onClick={() => {
                      setText('');
                      setPhoneticBuffer('');
                    }}
                    aria-label="Clear scratchpad"
                    className="inline-flex items-center gap-1 rounded-md border border-white/10 bg-[#0B0D11] px-2.5 py-1 text-xs text-slate-400 hover:text-red-400 transition-colors cursor-pointer"
                  >
                    <Trash2 className="h-3 w-3" />
                  </button>
                </div>
              </div>

              <textarea
                ref={editorRef}
                rows={3}
                value={text}
                onChange={(e) => setText(e.target.value)}
                placeholder="Start typing on your physical keyboard or click keys below..."
                className="w-full bg-[#090B0F] px-4 py-3 text-base leading-relaxed text-slate-100 placeholder:text-slate-600 focus:outline-none resize-y studio-scroll"
              />

              {/* Bangla Phonetic Live Preview + Kar Bar */}
              {layer === 'bangla' && (
                <div className="flex flex-wrap items-center justify-between gap-3 border-t border-white/10 bg-[#0F131B] px-4 py-2">
                  <div className="flex items-center gap-2 text-xs">
                    {banglaPhoneticMode ? (
                      <>
                        <span className="text-slate-400">Phonetic Buffer:</span>
                        <span className="font-mono text-amber-300">
                          {phoneticBuffer || '(type e.g. ami, bangla, kemon)'}
                        </span>
                        {phoneticPreview && (
                          <>
                            <span className="text-slate-500">→</span>
                            <button
                              type="button"
                              onClick={() => commitPhoneticBuffer(' ')}
                              className="rounded bg-amber-500/20 px-2 py-0.5 text-sm font-medium text-amber-200 hover:bg-amber-500/30 cursor-pointer"
                            >
                              {phoneticPreview}
                            </button>
                          </>
                        )}
                        <div className="hidden sm:flex items-center gap-1.5 ml-2 border-l border-white/10 pl-3">
                          {BANGLA_QUICK_SUGGESTIONS.map((item) => (
                            <button
                              key={item.latin}
                              type="button"
                              onClick={() => insertIntoEditor(item.bangla + ' ')}
                              className="rounded border border-white/10 bg-[#090B0F] px-2 py-0.5 text-xs text-slate-300 hover:border-amber-400/50 hover:text-white cursor-pointer"
                            >
                              {item.bangla}
                            </button>
                          ))}
                        </div>
                      </>
                    ) : (
                      <div className="flex flex-wrap items-center gap-1">
                        <span className="text-slate-400 mr-2">কার চিহ্ন:</span>
                        {BANGLA_KAR_STRIP.map((kar) => (
                          <button
                            key={kar}
                            type="button"
                            onClick={() => insertIntoEditor(kar)}
                            className="h-7 min-w-[28px] rounded border border-white/10 bg-[#090B0F] px-1.5 text-sm text-slate-100 hover:border-amber-400/60 hover:text-amber-300 cursor-pointer"
                          >
                            {kar}
                          </button>
                        ))}
                      </div>
                    )}
                  </div>
                </div>
              )}
            </div>

            {/* Uncommon Feature Deck (Inline Math, Invisible Stego, Morse, Typing DNA & Panic) */}
            <UncommonDock
              text={text}
              flightTimesMs={flightTimesMs}
              onEvaluateInline={() => {
                const res = evaluateInlineAtEnd(text);
                if (!res) return null;
                setText(res.replacedText);
                setLastKeyLabel(res.summary);
                return res.summary;
              }}
              onHideStego={(cover, secret) => {
                const carrier = hideSecretInCover(cover, secret);
                setText(carrier);
                setLastKeyLabel('STEGO HIDDEN');
              }}
              onExtractStego={() => {
                const decoded = extractSecretFromText(text);
                if (decoded) setLastKeyLabel('STEGO DECODED');
                return decoded;
              }}
              onInsertMorseChar={(ch) => {
                insertIntoEditor(ch);
                setLastKeyLabel(`MORSE:${ch}`);
              }}
              onTriggerPanicDecoy={() => {
                setText('Meeting agenda: Quarterly budget review at 4:00 PM.');
                setLastKeyLabel('PANIC DECOY');
              }}
              onConvertSmallCaps={() => {
                setText((prev) => toSmallCaps(prev));
                setLastKeyLabel('SMALLCAPS');
              }}
              onInsertAiText={(aiText, replaceAll) => {
                if (replaceAll) {
                  setText(aiText);
                } else {
                  insertIntoEditor((text && !text.endsWith('\n') ? '\n' : '') + aiText);
                }
                setLastKeyLabel('AI INSERT');
              }}
            />

            {/* Hardware Deck Header: OLED Screen + Rotary Encoder + Quick Macros */}
            <div className="flex flex-col gap-3 lg:flex-row lg:items-center lg:justify-between">
              <div className="flex flex-wrap items-center gap-3">
                <OledDisplay
                  layer={layer}
                  wpm={wpm}
                  totalKeystrokes={totalKeystrokes}
                  lastKeyLabel={lastKeyLabel}
                  switchProfile={switchProfile}
                  lightingMode={lightingMode}
                  banglaPhoneticMode={banglaPhoneticMode}
                  phoneticBuffer={phoneticBuffer}
                />

                <RotaryKnob
                  mode={knobMode}
                  value={activeKnobValue}
                  onCycleMode={handleKnobCycleMode}
                  onChangeValue={handleKnobValueChange}
                  soundVolume={effectiveVolume}
                />

                <button
                  type="button"
                  onClick={() => setIsMuted((prev) => !prev)}
                  aria-label={isMuted ? 'Unmute switch sound' : 'Mute switch sound'}
                  className="flex h-12 items-center gap-2 rounded-lg border border-white/10 bg-[#0D1017] px-3.5 text-xs font-medium text-slate-300 hover:text-white hover:border-white/25 transition-colors cursor-pointer"
                >
                  {isMuted ? (
                    <>
                      <VolumeX className="h-4 w-4 text-slate-500" />
                      <span>Muted</span>
                    </>
                  ) : (
                    <>
                      <Volume2 className="h-4 w-4 text-amber-400" />
                      <span>Audio On</span>
                    </>
                  )}
                </button>
              </div>

              <div className="flex flex-wrap items-center gap-1.5">
                {macros.slice(0, 4).map((m) => (
                  <button
                    key={m.id}
                    type="button"
                    onClick={() => {
                      const payload =
                        m.payload === '__TIMESTAMP__' ? new Date().toISOString() : m.payload;
                      insertIntoEditor(payload);
                    }}
                    className="rounded-lg border border-white/10 bg-[#131720] px-2.5 py-2 text-xs text-slate-300 hover:border-amber-400/50 hover:text-white transition-colors whitespace-nowrap cursor-pointer"
                  >
                    <span className="font-mono text-amber-400 mr-1.5">{m.shortcutLabel}</span>
                    {m.name}
                  </button>
                ))}
              </div>
            </div>

            {/* 65% Interactive Mechanical Keyboard with Split / Compact Morph */}
            <KeyboardChassis
              layer={layer}
              chassisTheme={chassisTheme}
              lightingMode={lightingMode}
              layoutMorph={layoutMorph}
              brightness={brightness}
              pressedCodes={pressedCodes}
              rippleOrigin={rippleOrigin}
              shiftActive={shiftActive}
              capsLock={capsLock}
              keyHeatMap={keyHeatMap}
              macros={macros}
              onVirtualKeyPress={handleVirtualKeyPress}
            />
          </div>
        )}

        {activeView === 'macros' && (
          <MacroVaultView
            macros={macros}
            clipboardVault={clipboardVault}
            onUpdateMacro={(id, updates) =>
              setMacros((prev) => prev.map((m) => (m.id === id ? { ...m, ...updates } : m)))
            }
            onResetMacros={() => setMacros(DEFAULT_MACROS)}
            onTriggerMacro={handleTriggerMacroFromVault}
            onAddClipboardPin={(item) => setClipboardVault((prev) => [item, ...prev])}
            onRemoveClipboardPin={(idx) =>
              setClipboardVault((prev) => prev.filter((_, i) => i !== idx))
            }
          />
        )}

        {activeView === 'stats' && (
          <HeatmapStatsView
            keyHeatMap={keyHeatMap}
            totalKeystrokes={totalKeystrokes}
            wpm={wpm}
            peakWpm={peakWpm}
            onResetTelemetry={() => {
              setKeyHeatMap({});
              setWpm(0);
              setPeakWpm(0);
              keyTimestampsRef.current = [];
              setFlightTimesMs([]);
            }}
          />
        )}

        {activeView === 'blueprint' && (
          <BuildBlueprintView
            selectedFeatures={selectedFeatures}
            onToggleFeature={(id) =>
              setSelectedFeatures((prev) =>
                prev.includes(id) ? prev.filter((item) => item !== id) : [...prev, id]
              )
            }
            onExportSpec={handleExportSpec}
          />
        )}
      </main>
    </div>
  );
}
