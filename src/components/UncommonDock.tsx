import { useRef, useState } from 'react';
import {
  Bot,
  Calculator,
  Check,
  Copy,
  EyeOff,
  Loader2,
  LockOpen,
  Radio,
  Send,
  ShieldAlert,
  Sparkles,
} from 'lucide-react';
import { decodeMorseToken } from '../utils/uncommonEngines';

interface UncommonDockProps {
  text: string;
  flightTimesMs: number[];
  onEvaluateInline: () => string | null;
  onHideStego: (coverText: string, secret: string) => void;
  onExtractStego: () => string | null;
  onInsertMorseChar: (ch: string) => void;
  onTriggerPanicDecoy: () => void;
  onConvertSmallCaps: () => void;
  onInsertAiText: (aiText: string, replaceAll?: boolean) => void;
}

export function UncommonDock({
  text,
  flightTimesMs,
  onEvaluateInline,
  onHideStego,
  onExtractStego,
  onInsertMorseChar,
  onTriggerPanicDecoy,
  onConvertSmallCaps,
  onInsertAiText,
}: UncommonDockProps) {
  const [activeTab, setActiveTab] = useState<'ai' | 'calc' | 'stego' | 'morse' | 'dna'>('ai');
  const [feedback, setFeedback] = useState<string>('');
  const [coverInput, setCoverInput] = useState<string>('আজকে সন্ধ্যায় মিটিং আছে।');
  const [secretInput, setSecretInput] = useState<string>('PIN: 8492');
  const [morseBuffer, setMorseBuffer] = useState<string>('');
  const pressStartRef = useRef<number>(0);

  // AI State
  const [aiPrompt, setAiPrompt] = useState<string>('');
  const [aiAnswer, setAiAnswer] = useState<string>('');
  const [aiError, setAiError] = useState<string>('');
  const [aiLoading, setAiLoading] = useState<boolean>(false);
  const [aiCopied, setAiCopied] = useState<boolean>(false);

  const avgCadence =
    flightTimesMs.length > 0
      ? Math.round(flightTimesMs.reduce((a, b) => a + b, 0) / flightTimesMs.length)
      : 0;

  const callAiEndpoint = async (mode: 'ask' | 'polish' | 'translate' | 'reply') => {
    if (mode === 'ask' && !aiPrompt.trim()) {
      setAiError('আগে AI-কে করার জন্য একটি প্রশ্ন লিখুন।');
      return;
    }
    if (mode !== 'ask' && !text.trim()) {
      setAiError('স্ক্র্যাচপ্যাডে আগে কিছু টেক্সট লিখুন।');
      return;
    }

    setAiLoading(true);
    setAiError('');
    setAiAnswer('');
    try {
      const response = await fetch('/api/ai/ask', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          mode,
          prompt: aiPrompt.trim(),
          contextText: text,
        }),
      });
      const data = (await response.json()) as { answer?: string; error?: string };
      if (!response.ok || !data.answer) {
        setAiError(data.error || 'AI উত্তর দিতে পারেনি। অনুগ্রহ করে আবার চেষ্টা করুন।');
      } else {
        setAiAnswer(data.answer);
      }
    } catch {
      setAiError('সার্ভারের সাথে সংযোগ পাওয়া যাচ্ছে না।');
    } finally {
      setAiLoading(false);
    }
  };

  const handleCopyAi = async () => {
    if (!aiAnswer) return;
    try {
      await navigator.clipboard.writeText(aiAnswer);
      setAiCopied(true);
      setTimeout(() => setAiCopied(false), 1500);
    } catch {
      // Ignore
    }
  };

  const handleMorseDown = () => {
    pressStartRef.current = performance.now();
  };

  const handleMorseUp = () => {
    const heldMs = performance.now() - pressStartRef.current;
    const symbol = heldMs >= 180 ? '-' : '.';
    setMorseBuffer((prev) => prev + symbol);
  };

  const handleCommitMorse = () => {
    if (!morseBuffer) return;
    const decoded = decodeMorseToken(morseBuffer);
    if (decoded) {
      onInsertMorseChar(decoded);
      setFeedback(`Morse "${morseBuffer}" → ${decoded}`);
    } else {
      setFeedback(`Unknown Morse "${morseBuffer}"`);
    }
    setMorseBuffer('');
  };

  return (
    <div className="rounded-xl border border-white/10 bg-[#131720] p-4 space-y-3.5">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between border-b border-white/10 pb-3">
        <div className="flex items-center gap-2">
          <Sparkles className="h-4 w-4 text-amber-400" />
          <h2 className="font-display text-sm font-semibold text-white">
            Uncommon Feature Deck & Inline AI
          </h2>
        </div>

        <div className="flex flex-wrap items-center gap-1 rounded-lg bg-[#0B0D11] p-1 border border-white/10">
          {(
            [
              { id: 'ai', label: 'Ask AI' },
              { id: 'calc', label: 'Inline Math & /Cmd' },
              { id: 'stego', label: 'Invisible Stego' },
              { id: 'morse', label: 'Single-Tap Morse' },
              { id: 'dna', label: 'Typing DNA & Panic' },
            ] as const
          ).map((tab) => (
            <button
              key={tab.id}
              type="button"
              onClick={() => {
                setActiveTab(tab.id);
                setFeedback('');
              }}
              className={`px-2.5 py-1 text-xs font-medium rounded transition-colors whitespace-nowrap shrink-0 cursor-pointer ${
                activeTab === tab.id
                  ? 'bg-amber-500 text-slate-950 font-semibold'
                  : 'text-slate-300 hover:text-white'
              }`}
            >
              {tab.label}
            </button>
          ))}
        </div>
      </div>

      {activeTab === 'ai' && (
        <div className="space-y-3">
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void callAiEndpoint('ask');
            }}
            className="flex flex-col gap-2 sm:flex-row sm:items-center"
          >
            <div className="relative flex-1">
              <input
                type="text"
                value={aiPrompt}
                onChange={(e) => setAiPrompt(e.target.value)}
                placeholder="AI-কে যেকোনো প্রশ্ন করুন (বাংলা বা ইংরেজিতে)..."
                className="w-full rounded-lg border border-white/15 bg-[#090B0F] px-3.5 py-2 text-xs sm:text-sm text-white placeholder:text-slate-500 focus:border-amber-400 focus:outline-none"
              />
            </div>
            <button
              type="submit"
              disabled={aiLoading}
              className="inline-flex items-center justify-center gap-1.5 rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400 disabled:opacity-60 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
            >
              {aiLoading ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Send className="h-3.5 w-3.5" />}
              {aiLoading ? 'Thinking...' : 'Ask AI'}
            </button>
          </form>

          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-1.5">
              <button
                type="button"
                disabled={aiLoading}
                onClick={() => void callAiEndpoint('polish')}
                className="rounded-md border border-white/10 bg-[#0B0D11] px-2.5 py-1 text-xs text-slate-300 hover:border-amber-400/50 hover:text-white disabled:opacity-50 cursor-pointer"
              >
                Polish Scratchpad
              </button>
              <button
                type="button"
                disabled={aiLoading}
                onClick={() => void callAiEndpoint('translate')}
                className="rounded-md border border-white/10 bg-[#0B0D11] px-2.5 py-1 text-xs text-slate-300 hover:border-amber-400/50 hover:text-white disabled:opacity-50 cursor-pointer"
              >
                Translate EN ↔ বাংলা
              </button>
              <button
                type="button"
                disabled={aiLoading}
                onClick={() => void callAiEndpoint('reply')}
                className="rounded-md border border-white/10 bg-[#0B0D11] px-2.5 py-1 text-xs text-slate-300 hover:border-amber-400/50 hover:text-white disabled:opacity-50 cursor-pointer"
              >
                Draft Smart Reply
              </button>
            </div>

            <span className="text-[11px] text-slate-400">
              API Key: Managed securely in Settings → Secrets
            </span>
          </div>

          {aiError && (
            <div className="rounded-lg border border-red-500/30 bg-red-500/10 px-3 py-2 text-xs text-red-200">
              {aiError}
            </div>
          )}

          {aiAnswer && (
            <div className="rounded-lg border border-sky-400/25 bg-[#090B0F] p-3.5 space-y-2.5">
              <div className="flex items-center justify-between gap-2 border-b border-white/10 pb-2">
                <span className="inline-flex items-center gap-1.5 text-xs font-medium text-sky-300">
                  <Bot className="h-3.5 w-3.5" />
                  AI Response
                </span>
                <div className="flex items-center gap-1.5">
                  <button
                    type="button"
                    onClick={handleCopyAi}
                    className="inline-flex items-center gap-1 rounded border border-white/10 bg-[#131720] px-2 py-1 text-[11px] text-slate-300 hover:text-white cursor-pointer"
                  >
                    {aiCopied ? <Check className="h-3 w-3 text-emerald-400" /> : <Copy className="h-3 w-3" />}
                    {aiCopied ? 'Copied' : 'Copy'}
                  </button>
                  <button
                    type="button"
                    onClick={() => onInsertAiText(aiAnswer, false)}
                    className="rounded bg-amber-500 px-2.5 py-1 text-[11px] font-semibold text-slate-950 hover:bg-amber-400 cursor-pointer"
                  >
                    Insert into Keyboard
                  </button>
                  <button
                    type="button"
                    onClick={() => onInsertAiText(aiAnswer, true)}
                    className="rounded border border-white/15 bg-[#131720] px-2.5 py-1 text-[11px] text-slate-200 hover:border-amber-400/50 cursor-pointer"
                  >
                    Replace Text
                  </button>
                </div>
              </div>
              <p className="text-sm leading-relaxed text-slate-100 whitespace-pre-wrap">
                {aiAnswer}
              </p>
            </div>
          )}
        </div>
      )}

      {activeTab === 'calc' && (
        <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div className="text-xs text-slate-300 space-y-1">
            <p>
              স্ক্র্যাচপ্যাডের শেষে <code className="text-amber-300">=450*3+120</code> বা{' '}
              <code className="text-amber-300">=100usd</code> বা{' '}
              <code className="text-amber-300">=36c</code> লিখে <strong className="text-white">Evaluate</strong> চাপুন — অ্যাপ না পাল্টেই উত্তর বসে যাবে।
            </p>
            <p className="text-slate-400">
              স্ল্যাশ কমান্ড: টাইপ করুন <code className="text-sky-300">/pass</code>,{' '}
              <code className="text-sky-300">/inv</code>, <code className="text-sky-300">/date</code> বা{' '}
              <code className="text-sky-300">/time</code> + <strong className="text-white">Space</strong> দিলে অটো-এক্সপ্যান্ড হবে!
            </p>
          </div>
          <div className="flex items-center gap-2 shrink-0">
            <button
              type="button"
              onClick={() => {
                const res = onEvaluateInline();
                setFeedback(res ? `Evaluated: ${res}` : 'Type =formula at end of text first (e.g. =25*4)');
              }}
              className="inline-flex items-center gap-1.5 rounded-lg bg-amber-500 px-3.5 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400 transition-colors cursor-pointer"
            >
              <Calculator className="h-3.5 w-3.5" />
              Evaluate =Expr
            </button>
            <button
              type="button"
              onClick={onConvertSmallCaps}
              className="rounded-lg border border-white/10 bg-[#0B0D11] px-3 py-2 text-xs font-medium text-slate-200 hover:border-amber-400/50 transition-colors cursor-pointer"
            >
              SᴍᴀʟʟCᴀᴘs
            </button>
          </div>
        </div>
      )}

      {activeTab === 'stego' && (
        <div className="grid grid-cols-1 gap-3 lg:grid-cols-12 lg:items-end">
          <div className="lg:col-span-5 space-y-1">
            <label className="block text-[11px] text-slate-400">
              Normal Cover Sentence (বাইরে থেকে সবাই এটা দেখবে)
            </label>
            <input
              type="text"
              value={coverInput}
              onChange={(e) => setCoverInput(e.target.value)}
              className="w-full rounded-lg border border-white/10 bg-[#0B0D11] px-3 py-1.5 text-xs text-white focus:border-amber-400 focus:outline-none"
            />
          </div>
          <div className="lg:col-span-4 space-y-1">
            <label className="block text-[11px] text-slate-400">
              Hidden Secret (অদৃশ্য ইউনিকোড হয়ে ভেতরে লুকাবে)
            </label>
            <input
              type="text"
              value={secretInput}
              onChange={(e) => setSecretInput(e.target.value)}
              className="w-full rounded-lg border border-white/10 bg-[#0B0D11] px-3 py-1.5 text-xs font-mono text-amber-300 focus:border-amber-400 focus:outline-none"
            />
          </div>
          <div className="lg:col-span-3 flex items-center gap-2">
            <button
              type="button"
              onClick={() => {
                onHideStego(coverInput, secretInput);
                setFeedback('Secret hidden inside invisible zero-width characters in Scratchpad!');
              }}
              className="flex-1 inline-flex items-center justify-center gap-1.5 rounded-lg bg-amber-500 px-3 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400 cursor-pointer"
            >
              <EyeOff className="h-3.5 w-3.5" />
              Hide Secret
            </button>
            <button
              type="button"
              onClick={() => {
                const decoded = onExtractStego();
                setFeedback(
                  decoded
                    ? `Decoded Secret: "${decoded}"`
                    : text.length > 0
                      ? 'No hidden zero-width payload found in Scratchpad.'
                      : 'Scratchpad is empty.'
                );
              }}
              className="flex-1 inline-flex items-center justify-center gap-1.5 rounded-lg border border-white/15 bg-[#0B0D11] px-3 py-2 text-xs font-medium text-sky-300 hover:border-sky-400/50 cursor-pointer"
            >
              <LockOpen className="h-3.5 w-3.5" />
              Decode
            </button>
          </div>
        </div>
      )}

      {activeTab === 'morse' && (
        <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div className="space-y-1">
            <div className="text-xs text-slate-300">
              একটা বাটনেই টাইপ করুন: <strong className="text-white">শর্ট ট্যাপ = Dot (.)</strong> এবং{' '}
              <strong className="text-white">চেপে ধরে ছাড়লে = Dash (-)</strong>। যেমন <code className="text-amber-300">.-</code> = A, <code className="text-amber-300">...</code> = S
            </div>
            <div className="font-mono text-sm text-amber-300">
              Buffer: {morseBuffer || '(waiting for taps)'}
            </div>
          </div>

          <div className="flex items-center gap-2 shrink-0">
            <button
              type="button"
              onMouseDown={handleMorseDown}
              onMouseUp={handleMorseUp}
              onTouchStart={(e) => {
                e.preventDefault();
                handleMorseDown();
              }}
              onTouchEnd={(e) => {
                e.preventDefault();
                handleMorseUp();
              }}
              className="inline-flex items-center gap-2 rounded-lg border border-amber-400/40 bg-amber-500/15 px-4 py-2 text-xs font-semibold text-amber-300 active:scale-95 transition-transform select-none cursor-pointer"
            >
              <Radio className="h-3.5 w-3.5" />
              Tap / Hold Morse Key
            </button>
            <button
              type="button"
              onClick={handleCommitMorse}
              className="rounded-lg bg-amber-500 px-3 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400 cursor-pointer"
            >
              Commit Letter
            </button>
            <button
              type="button"
              onClick={() => setMorseBuffer('')}
              className="rounded-lg border border-white/10 bg-[#0B0D11] px-2.5 py-2 text-xs text-slate-400 hover:text-white cursor-pointer"
            >
              Clear
            </button>
          </div>
        </div>
      )}

      {activeTab === 'dna' && (
        <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <div className="flex-1 space-y-2">
            <div className="flex items-center gap-3 text-xs text-slate-300">
              <span>Live Typing Cadence (Keystroke Flight-Time DNA):</span>
              <span className="font-mono text-sky-300 tabular-nums">
                {avgCadence > 0 ? `${avgCadence} ms avg gap` : 'Type to capture rhythm'}
              </span>
            </div>
            <div className="flex h-8 items-end gap-1 rounded-md border border-white/10 bg-[#090B0F] px-2 py-1">
              {flightTimesMs.length === 0 ? (
                <span className="text-[11px] text-slate-500 self-center">
                  Keystroke biometric bars appear as you type...
                </span>
              ) : (
                flightTimesMs.slice(-28).map((ms, i) => {
                  const h = Math.min(100, Math.max(15, Math.round((ms / 350) * 100)));
                  return (
                    <div
                      key={i}
                      style={{ height: `${h}%` }}
                      title={`${ms}ms`}
                      className="w-1.5 rounded-t bg-sky-400/80"
                    />
                  );
                })
              )}
            </div>
          </div>

          <button
            type="button"
            onClick={() => {
              onTriggerPanicDecoy();
              setFeedback('Panic Decoy triggered — sensitive draft swapped with safe text.');
            }}
            className="inline-flex items-center gap-1.5 rounded-lg border border-red-500/40 bg-red-500/15 px-3.5 py-2 text-xs font-semibold text-red-300 hover:bg-red-500/25 shrink-0 cursor-pointer"
          >
            <ShieldAlert className="h-3.5 w-3.5" />
            Panic Decoy Swap
          </button>
        </div>
      )}

      {feedback && (
        <div className="rounded-lg border border-sky-400/25 bg-sky-500/10 px-3 py-1.5 font-mono text-xs text-sky-200">
          {feedback}
        </div>
      )}
    </div>
  );
}
