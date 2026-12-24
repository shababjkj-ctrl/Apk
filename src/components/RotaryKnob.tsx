import { RotateCcw, RotateCw } from 'lucide-react';
import { playKnobDetent } from '../utils/soundSynth';

export type KnobMode = 'volume' | 'brightness' | 'pitch';

interface RotaryKnobProps {
  mode: KnobMode;
  value: number; // 0 to 100
  onCycleMode: () => void;
  onChangeValue: (next: number) => void;
  soundVolume: number;
}

const MODE_LABELS: Record<KnobMode, string> = {
  volume: 'Sound Vol',
  brightness: 'RGB Glow',
  pitch: 'Switch Pitch',
};

export function RotaryKnob({
  mode,
  value,
  onCycleMode,
  onChangeValue,
  soundVolume,
}: RotaryKnobProps) {
  const rotationDeg = -135 + (value / 100) * 270;

  const stepValue = (delta: number) => {
    const next = Math.min(100, Math.max(0, value + delta));
    if (next !== value) {
      playKnobDetent(soundVolume);
      onChangeValue(next);
    }
  };

  return (
    <div className="flex items-center gap-3 rounded-lg border border-white/10 bg-[#0D1017] px-3 py-2">
      <button
        type="button"
        onClick={() => stepValue(-10)}
        title="Rotate counter-clockwise"
        aria-label={`Decrease ${MODE_LABELS[mode]}`}
        className="flex h-8 w-8 items-center justify-center rounded-md border border-white/10 bg-white/5 text-slate-300 hover:bg-white/10 hover:text-white transition-colors"
      >
        <RotateCcw className="h-3.5 w-3.5" />
      </button>

      <button
        type="button"
        onClick={onCycleMode}
        onWheel={(e) => {
          e.preventDefault();
          stepValue(e.deltaY < 0 ? 5 : -5);
        }}
        title="Click to switch encoder function · Scroll to adjust"
        className="group relative flex h-12 w-12 shrink-0 items-center justify-center rounded-full border-2 border-slate-500/60 bg-gradient-to-b from-slate-700 to-slate-900 shadow-md transition-transform active:scale-95 focus-visible:outline-2 focus-visible:outline-amber-400"
      >
        <div
          className="absolute inset-1.5 rounded-full border border-white/15 bg-gradient-to-tr from-slate-900 via-slate-800 to-slate-700 transition-transform duration-100"
          style={{ transform: `rotate(${rotationDeg}deg)` }}
        >
          <span className="absolute left-1/2 top-1 h-2 w-0.5 -translate-x-1/2 rounded-full bg-amber-400" />
        </div>
      </button>

      <button
        type="button"
        onClick={() => stepValue(10)}
        title="Rotate clockwise"
        aria-label={`Increase ${MODE_LABELS[mode]}`}
        className="flex h-8 w-8 items-center justify-center rounded-md border border-white/10 bg-white/5 text-slate-300 hover:bg-white/10 hover:text-white transition-colors"
      >
        <RotateCw className="h-3.5 w-3.5" />
      </button>

      <div className="min-w-[82px]">
        <button
          type="button"
          onClick={onCycleMode}
          className="text-left text-[11px] font-medium text-slate-400 hover:text-amber-400 transition-colors whitespace-nowrap"
        >
          {MODE_LABELS[mode]}
        </button>
        <div className="font-mono text-sm font-semibold text-slate-100 tabular-nums">
          {value}%
        </div>
      </div>
    </div>
  );
}
