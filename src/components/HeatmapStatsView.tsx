import { RotateCcw } from 'lucide-react';
import { KEYBOARD_ROWS } from '../data/keyboardData';

interface HeatmapStatsViewProps {
  keyHeatMap: Record<string, number>;
  totalKeystrokes: number;
  wpm: number;
  peakWpm: number;
  onResetTelemetry: () => void;
}

export function HeatmapStatsView({
  keyHeatMap,
  totalKeystrokes,
  wpm,
  peakWpm,
  onResetTelemetry,
}: HeatmapStatsViewProps) {
  const flatKeys = KEYBOARD_ROWS.flat();
  const rankedKeys = Object.entries(keyHeatMap)
    .map(([code, count]) => {
      const def = flatKeys.find((k) => k.code === code);
      return {
        code,
        label: def ? def.label : code,
        bangla: def?.banglaLabel ?? '-',
        count,
      };
    })
    .sort((a, b) => b.count - a.count);

  const topKeys = rankedKeys.slice(0, 12);
  const maxCount = Math.max(1, topKeys[0]?.count ?? 1);

  return (
    <div className="space-y-8">
      <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between border-b border-white/10 pb-6">
        <div>
          <h1 className="font-display text-2xl sm:text-3xl font-semibold tracking-tight text-white">
            Keystroke Telemetry & Heatmap
          </h1>
          <p className="mt-1.5 text-sm text-slate-400 max-w-2xl">
            Live typing cadence and per-key actuation counts captured directly from your Studio sessions. Switch lighting to Heatmap mode on the keyboard to visualize wear patterns.
          </p>
        </div>

        <button
          type="button"
          onClick={onResetTelemetry}
          className="inline-flex items-center gap-1.5 rounded-lg border border-white/10 bg-[#131720] px-3.5 py-2 text-xs font-medium text-slate-300 hover:text-white hover:border-white/20 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
        >
          <RotateCcw className="h-3.5 w-3.5" />
          Reset Stats
        </button>
      </div>

      {/* 4-column metric strip */}
      <div className="grid grid-cols-2 gap-4 lg:grid-cols-4">
        <div className="rounded-xl border border-white/10 bg-[#131720] p-4">
          <div className="text-xs text-slate-400">Live Speed</div>
          <div className="mt-1 font-mono text-2xl font-bold text-white tabular-nums">
            {wpm} <span className="text-sm font-normal text-slate-400">WPM</span>
          </div>
        </div>
        <div className="rounded-xl border border-white/10 bg-[#131720] p-4">
          <div className="text-xs text-slate-400">Peak Speed</div>
          <div className="mt-1 font-mono text-2xl font-bold text-amber-400 tabular-nums">
            {peakWpm} <span className="text-sm font-normal text-slate-400">WPM</span>
          </div>
        </div>
        <div className="rounded-xl border border-white/10 bg-[#131720] p-4">
          <div className="text-xs text-slate-400">Total Actuations</div>
          <div className="mt-1 font-mono text-2xl font-bold text-white tabular-nums">
            {totalKeystrokes}
          </div>
        </div>
        <div className="rounded-xl border border-white/10 bg-[#131720] p-4">
          <div className="text-xs text-slate-400">Unique Keys Hit</div>
          <div className="mt-1 font-mono text-2xl font-bold text-sky-400 tabular-nums">
            {rankedKeys.length} <span className="text-sm font-normal text-slate-400">/ {flatKeys.length}</span>
          </div>
        </div>
      </div>

      {/* Top keys table */}
      <div className="rounded-xl border border-white/10 bg-[#131720] overflow-hidden">
        <div className="border-b border-white/10 px-5 py-3.5 flex items-center justify-between">
          <h2 className="font-display text-base font-semibold text-white">
            Most Actuated Switches
          </h2>
          <span className="text-xs text-slate-400 font-mono tabular-nums">
            Top {topKeys.length} keys
          </span>
        </div>

        {topKeys.length === 0 ? (
          <div className="px-5 py-10 text-center text-sm text-slate-400">
            Type in the Keyboard Studio to record per-key actuation frequency.
          </div>
        ) : (
          <div className="divide-y divide-white/10">
            {topKeys.map((item, idx) => {
              const sharePct = Math.round((item.count / Math.max(1, totalKeystrokes)) * 100);
              const barPct = Math.round((item.count / maxCount) * 100);
              return (
                <div
                  key={item.code}
                  className="grid grid-cols-12 items-center gap-4 px-5 py-3 text-sm hover:bg-white/[0.02]"
                >
                  <div className="col-span-1 font-mono text-xs text-slate-500 tabular-nums">
                    {String(idx + 1).padStart(2, '0')}
                  </div>
                  <div className="col-span-3 flex items-center gap-2.5">
                    <span className="inline-flex min-w-[44px] justify-center rounded border border-white/15 bg-[#0B0D11] px-2 py-0.5 font-mono text-xs font-semibold text-white">
                      {item.label}
                    </span>
                    <span className="text-xs text-slate-400">{item.bangla}</span>
                  </div>
                  <div className="col-span-5">
                    <div className="h-2 w-full rounded-full bg-[#0B0D11] overflow-hidden">
                      <div
                        className="h-full rounded-full bg-amber-500 transition-all duration-150"
                        style={{ width: `${barPct}%` }}
                      />
                    </div>
                  </div>
                  <div className="col-span-3 text-right font-mono text-xs text-slate-200 tabular-nums">
                    {item.count} hits <span className="text-slate-500">({sharePct}%)</span>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
}
