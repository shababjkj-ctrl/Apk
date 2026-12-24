import { useState } from 'react';
import { Check, Clipboard, Play, Plus, RotateCcw, Trash2 } from 'lucide-react';
import type { MacroDefinition } from '../data/keyboardData';

interface MacroVaultViewProps {
  macros: MacroDefinition[];
  clipboardVault: string[];
  onUpdateMacro: (id: string, updates: Partial<MacroDefinition>) => void;
  onResetMacros: () => void;
  onTriggerMacro: (payload: string) => void;
  onAddClipboardPin: (text: string) => void;
  onRemoveClipboardPin: (index: number) => void;
}

export function MacroVaultView({
  macros,
  clipboardVault,
  onUpdateMacro,
  onResetMacros,
  onTriggerMacro,
  onAddClipboardPin,
  onRemoveClipboardPin,
}: MacroVaultViewProps) {
  const [filterCategory, setFilterCategory] = useState<'All' | 'Code' | 'Bangla' | 'Productivity'>('All');
  const [newPinText, setNewPinText] = useState('');
  const [copiedId, setCopiedId] = useState<string | null>(null);

  const visibleMacros =
    filterCategory === 'All' ? macros : macros.filter((m) => m.category === filterCategory);

  const handleCopyPayload = async (id: string, text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      setCopiedId(id);
      setTimeout(() => setCopiedId(null), 1500);
    } catch {
      // Clipboard API fallback ignored cleanly
    }
  };

  return (
    <div className="space-y-8">
      <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between border-b border-white/10 pb-6">
        <div>
          <h1 className="font-display text-2xl sm:text-3xl font-semibold tracking-tight text-white">
            Macro & Snippet Vault
          </h1>
          <p className="mt-1.5 text-sm text-slate-400 max-w-2xl">
            Customize all 12 hardware macro keys (active in Layer 3) and manage pinned clipboard snippets for instant one-click insertion.
          </p>
        </div>

        <div className="flex items-center gap-3">
          <div className="flex items-center gap-1 rounded-lg bg-[#131720] p-1 border border-white/10">
            {(['All', 'Code', 'Bangla', 'Productivity'] as const).map((cat) => (
              <button
                key={cat}
                type="button"
                onClick={() => setFilterCategory(cat)}
                className={`px-3 py-1.5 text-xs font-medium rounded-md transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                  filterCategory === cat
                    ? 'bg-amber-500 text-slate-950'
                    : 'text-slate-300 hover:text-white'
                }`}
              >
                {cat}
              </button>
            ))}
          </div>
          <button
            type="button"
            onClick={onResetMacros}
            className="inline-flex items-center gap-1.5 rounded-lg border border-white/10 bg-[#131720] px-3 py-2 text-xs font-medium text-slate-300 hover:text-white hover:border-white/20 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
          >
            <RotateCcw className="h-3.5 w-3.5" />
            Reset Defaults
          </button>
        </div>
      </div>

      <div className="grid grid-cols-1 gap-4 md:grid-cols-2 lg:grid-cols-3">
        {visibleMacros.map((macro) => (
          <div
            key={macro.id}
            className="flex flex-col justify-between rounded-xl border border-white/10 bg-[#131720] p-4"
          >
            <div className="space-y-3">
              <div className="flex items-center justify-between gap-2">
                <div className="flex items-center gap-2 text-xs text-slate-400">
                  <span className="font-mono font-semibold text-amber-400">{macro.shortcutLabel}</span>
                  <span aria-hidden="true">·</span>
                  <span>{macro.category}</span>
                </div>
                <div className="flex items-center gap-1.5">
                  <button
                    type="button"
                    onClick={() => handleCopyPayload(macro.id, macro.payload)}
                    title="Copy snippet"
                    className="rounded-md p-1.5 text-slate-400 hover:bg-white/5 hover:text-white transition-colors cursor-pointer"
                  >
                    {copiedId === macro.id ? (
                      <Check className="h-3.5 w-3.5 text-emerald-400" />
                    ) : (
                      <Clipboard className="h-3.5 w-3.5" />
                    )}
                  </button>
                  <button
                    type="button"
                    onClick={() => onTriggerMacro(macro.payload)}
                    className="inline-flex items-center gap-1 rounded-md bg-white/5 px-2.5 py-1 text-xs font-medium text-slate-200 hover:bg-amber-500 hover:text-slate-950 transition-colors cursor-pointer"
                  >
                    <Play className="h-3 w-3" />
                    Insert
                  </button>
                </div>
              </div>

              <input
                type="text"
                value={macro.name}
                onChange={(e) => onUpdateMacro(macro.id, { name: e.target.value })}
                aria-label={`Macro ${macro.shortcutLabel} name`}
                className="w-full rounded-lg border border-white/10 bg-[#0B0D11] px-3 py-1.5 text-sm font-medium text-white focus:border-amber-400 focus:outline-none"
              />

              <textarea
                rows={3}
                value={macro.payload}
                onChange={(e) => onUpdateMacro(macro.id, { payload: e.target.value })}
                aria-label={`Macro ${macro.shortcutLabel} payload`}
                className="w-full rounded-lg border border-white/10 bg-[#0B0D11] px-3 py-2 font-mono text-xs text-slate-200 focus:border-amber-400 focus:outline-none resize-none studio-scroll"
              />
            </div>
          </div>
        ))}
      </div>

      {/* Pinned Clipboard Vault */}
      <div className="rounded-xl border border-white/10 bg-[#131720] p-5 space-y-4">
        <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div>
            <h2 className="font-display text-lg font-semibold text-white">
              Pinned Clipboard History
            </h2>
            <p className="text-xs text-slate-400">
              Save frequently used Bangla phrases, addresses, or terminal commands for single-click pasting into the scratchpad.
            </p>
          </div>
          <form
            onSubmit={(e) => {
              e.preventDefault();
              if (!newPinText.trim()) return;
              onAddClipboardPin(newPinText.trim());
              setNewPinText('');
            }}
            className="flex items-center gap-2"
          >
            <input
              type="text"
              value={newPinText}
              onChange={(e) => setNewPinText(e.target.value)}
              placeholder="Add new clipboard pin..."
              className="w-56 rounded-lg border border-white/10 bg-[#0B0D11] px-3 py-1.5 text-xs text-white placeholder:text-slate-500 focus:border-amber-400 focus:outline-none"
            />
            <button
              type="submit"
              className="inline-flex items-center gap-1 rounded-lg bg-amber-500 px-3 py-1.5 text-xs font-semibold text-slate-950 hover:bg-amber-400 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
            >
              <Plus className="h-3.5 w-3.5" />
              Pin Item
            </button>
          </form>
        </div>

        {clipboardVault.length === 0 ? (
          <p className="text-sm text-slate-500 py-4">
            No pinned clipboard items yet. Add one above or pin text from the Studio scratchpad.
          </p>
        ) : (
          <div className="divide-y divide-white/10 border-t border-white/10">
            {clipboardVault.map((item, idx) => (
              <div key={idx} className="flex items-center justify-between gap-4 py-3">
                <p className="text-sm text-slate-200 truncate font-mono">{item}</p>
                <div className="flex items-center gap-2 shrink-0">
                  <button
                    type="button"
                    onClick={() => onTriggerMacro(item)}
                    className="rounded-md border border-white/10 bg-white/5 px-2.5 py-1 text-xs font-medium text-slate-200 hover:bg-amber-500 hover:text-slate-950 transition-colors cursor-pointer"
                  >
                    Paste to Editor
                  </button>
                  <button
                    type="button"
                    onClick={() => onRemoveClipboardPin(idx)}
                    aria-label="Remove pinned item"
                    className="rounded-md p-1.5 text-slate-400 hover:bg-red-500/15 hover:text-red-400 transition-colors cursor-pointer"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
