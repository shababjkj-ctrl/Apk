import type { LayerId, LightingMode } from '../data/keyboardData';
import type { SwitchProfile } from '../utils/soundSynth';

interface OledDisplayProps {
  layer: LayerId;
  wpm: number;
  totalKeystrokes: number;
  lastKeyLabel: string;
  switchProfile: SwitchProfile;
  lightingMode: LightingMode;
  banglaPhoneticMode: boolean;
  phoneticBuffer: string;
}

const LAYER_BADGES: Record<LayerId, string> = {
  qwerty: 'L0: QWERTY EN',
  bangla: 'L1: বাংলা BN',
  dev: 'L2: DEV/SYM',
  macro: 'L3: MACRO PAD',
};

export function OledDisplay({
  layer,
  wpm,
  totalKeystrokes,
  lastKeyLabel,
  switchProfile,
  lightingMode,
  banglaPhoneticMode,
  phoneticBuffer,
}: OledDisplayProps) {
  return (
    <div
      className="relative flex flex-col justify-between rounded-lg border border-sky-400/25 bg-[#05080D] px-3.5 py-2.5 text-sky-200 shadow-inner select-none min-w-[240px]"
      aria-label="Keyboard OLED Display"
    >
      <div className="flex items-center justify-between gap-4 border-b border-sky-400/15 pb-1.5">
        <span className="font-mono text-[11px] font-semibold tracking-wider text-sky-300">
          {LAYER_BADGES[layer]}
        </span>
        <span className="font-mono text-[10px] text-sky-400/80 uppercase">
          {switchProfile} · {lightingMode}
        </span>
      </div>

      <div className="mt-2 flex items-end justify-between gap-4">
        <div>
          <div className="font-mono text-[10px] text-sky-400/70">SPEED / KEYS</div>
          <div className="font-mono text-base font-bold leading-tight text-white tabular-nums">
            {wpm} <span className="text-[11px] font-normal text-sky-300/80">WPM</span>
            <span className="mx-1.5 text-sky-500/40">/</span>
            {totalKeystrokes}
          </div>
        </div>

        <div className="text-right">
          <div className="font-mono text-[10px] text-sky-400/70">
            {layer === 'bangla' && banglaPhoneticMode && phoneticBuffer ? 'PHONETIC' : 'LAST KEY'}
          </div>
          <div className="font-mono text-sm font-semibold text-amber-300 truncate max-w-[100px]">
            {layer === 'bangla' && banglaPhoneticMode && phoneticBuffer
              ? phoneticBuffer
              : lastKeyLabel || 'READY'}
          </div>
        </div>
      </div>
    </div>
  );
}
