import { useState } from 'react';
import { Check, Copy, Download, Loader2 } from 'lucide-react';
import { BUILD_ROADMAP, QMK_SNIPPET, UNCOMMON_FEATURES } from '../data/blueprintData';
import { downloadProjectZip } from '../utils/projectZip';

interface BuildBlueprintViewProps {
  selectedFeatures: string[];
  onToggleFeature: (id: string) => void;
  onExportSpec: () => void;
}

export function BuildBlueprintView({
  selectedFeatures,
  onToggleFeature,
  onExportSpec,
}: BuildBlueprintViewProps) {
  const [copiedCode, setCopiedCode] = useState(false);
  const [zipLoading, setZipLoading] = useState(false);

  const selectedItems = UNCOMMON_FEATURES.filter((f) => selectedFeatures.includes(f.id));
  const totalHardwareBdt = selectedItems.reduce((sum, item) => sum + item.estCostBdt, 0);

  const handleCopyCode = async () => {
    try {
      await navigator.clipboard.writeText(QMK_SNIPPET);
      setCopiedCode(true);
      setTimeout(() => setCopiedCode(false), 1600);
    } catch {
      // Ignore clipboard failure
    }
  };

  return (
    <div className="space-y-10">
      <div className="flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between border-b border-white/10 pb-6">
        <div>
          <h1 className="font-display text-2xl sm:text-3xl font-semibold tracking-tight text-white">
            কিভাবে বানাবেন আনকমন স্মার্ট কীবোর্ড (Build Blueprint)
          </h1>
          <p className="mt-2 text-sm text-slate-300 max-w-3xl leading-relaxed">
            আপনি চাইলে আসল <strong className="text-white">Custom Hardware Mechanical Keyboard</strong> (RP2040 / ESP32-S3 + QMK/ZMK দিয়ে) অথবা <strong className="text-white">Android / Mobile Smart Keyboard App</strong> (Kotlin IME দিয়ে) বানাতে পারেন। নিচে আপনার পছন্দের আনকমন ফিচারগুলো সিলেক্ট করে নিজের কীবোর্ডের স্পেক ও রোডম্যাপ তৈরি করুন।
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2.5 shrink-0">
          <button
            type="button"
            disabled={zipLoading}
            onClick={async () => {
              setZipLoading(true);
              try {
                await downloadProjectZip();
              } finally {
                setZipLoading(false);
              }
            }}
            className="inline-flex items-center gap-2 rounded-lg bg-amber-500 px-4 py-2 text-xs font-semibold text-slate-950 hover:bg-amber-400 disabled:opacity-60 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
          >
            {zipLoading ? <Loader2 className="h-4 w-4 animate-spin" /> : <Download className="h-4 w-4" />}
            {zipLoading ? 'Packaging ZIP...' : 'Download APK Project ZIP'}
          </button>
          <button
            type="button"
            onClick={onExportSpec}
            className="inline-flex items-center gap-2 rounded-lg border border-white/15 bg-[#131720] px-4 py-2 text-xs font-semibold text-slate-100 hover:border-amber-400/50 transition-colors whitespace-nowrap shrink-0 cursor-pointer"
          >
            <Download className="h-4 w-4" />
            Download Spec
          </button>
        </div>
      </div>

      {/* Interactive Feature Selector & BOM Estimator */}
      <section className="space-y-4">
        <div className="flex flex-col gap-2 sm:flex-row sm:items-center sm:justify-between">
          <div>
            <h2 className="font-display text-lg font-semibold text-white">
              ১. আনকমন ফিচার সিলেক্টর ও আনুমানিক খরচ (Feature & BOM Picker)
            </h2>
            <p className="text-xs text-slate-400">
              যেসব ফিচার আপনার কীবোর্ডে রাখতে চান সেগুলোতে ক্লিক করুন — নিচে স্বয়ংক্রিয়ভাবে কম্পোনেন্ট ও খরচ হিসাব হবে।
            </p>
          </div>
          <div className="text-right font-mono text-sm text-slate-200 tabular-nums">
            Selected: <span className="text-amber-400 font-semibold">{selectedItems.length}</span> features
            <span className="mx-2 text-slate-600">·</span>
            Est. Parts: <span className="text-emerald-400 font-semibold">৳{totalHardwareBdt.toLocaleString()}</span>
          </div>
        </div>

        <div className="grid grid-cols-1 gap-3.5 md:grid-cols-2">
          {UNCOMMON_FEATURES.map((feat) => {
            const active = selectedFeatures.includes(feat.id);
            return (
              <button
                key={feat.id}
                type="button"
                onClick={() => onToggleFeature(feat.id)}
                className={`text-left rounded-xl border p-4 transition-colors cursor-pointer ${
                  active
                    ? 'border-amber-500/70 bg-amber-500/10'
                    : 'border-white/10 bg-[#131720] hover:border-white/25'
                }`}
              >
                <div className="flex items-start justify-between gap-3">
                  <div className="space-y-1">
                    <div className="flex items-center gap-2 text-xs text-slate-400">
                      <span className={active ? 'text-amber-300 font-medium' : 'text-slate-400'}>
                        {feat.category}
                      </span>
                      <span aria-hidden="true">·</span>
                      <span>{feat.difficulty}</span>
                      <span aria-hidden="true">·</span>
                      <span className="font-mono tabular-nums">
                        {feat.estCostBdt > 0 ? `~৳${feat.estCostBdt}` : 'Free (Software)'}
                      </span>
                    </div>
                    <h3 className="font-display text-base font-semibold text-white">
                      {feat.titleBn}
                    </h3>
                    <div className="text-xs font-mono text-slate-400">{feat.titleEn}</div>
                  </div>

                  <span
                    className={`mt-0.5 flex h-5 w-5 shrink-0 items-center justify-center rounded border text-xs ${
                      active
                        ? 'border-amber-400 bg-amber-500 text-slate-950'
                        : 'border-white/20 bg-[#0B0D11] text-transparent'
                    }`}
                  >
                    <Check className="h-3.5 w-3.5" />
                  </span>
                </div>

                <p className="mt-2.5 text-xs leading-relaxed text-slate-300">
                  {feat.descriptionBn}
                </p>
                <div className="mt-2.5 text-[11px] font-mono text-sky-300/90">
                  Parts / Stack: {feat.componentNeeded}
                </div>
              </button>
            );
          })}
        </div>
      </section>

      {/* 4-Step Hardware & Software Roadmap */}
      <section className="space-y-4">
        <h2 className="font-display text-lg font-semibold text-white">
          ২. ধাপে ধাপে বানানোর গাইড (Hardware vs Software IME)
        </h2>

        <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
          {BUILD_ROADMAP.map((phase) => (
            <div
              key={phase.step}
              className="rounded-xl border border-white/10 bg-[#131720] p-5 space-y-3"
            >
              <div className="flex items-baseline justify-between gap-2 border-b border-white/10 pb-2.5">
                <h3 className="font-display text-base font-semibold text-white">
                  {phase.step}. {phase.titleBn}
                </h3>
                <span className="text-xs font-mono text-slate-400">{phase.subtitleEn}</span>
              </div>

              <div className="space-y-2.5 text-xs leading-relaxed">
                <div>
                  <span className="font-semibold text-amber-400">Hardware Path (PCB & QMK): </span>
                  <span className="text-slate-300">{phase.hardwareAction}</span>
                </div>
                <div>
                  <span className="font-semibold text-sky-400">Software App Path (Android IME): </span>
                  <span className="text-slate-300">{phase.softwareAction}</span>
                </div>
              </div>
            </div>
          ))}
        </div>
      </section>

      {/* Implementation Code Example */}
      <section className="rounded-xl border border-white/10 bg-[#131720] overflow-hidden">
        <div className="flex items-center justify-between border-b border-white/10 px-5 py-3">
          <div>
            <h2 className="font-display text-sm font-semibold text-white">
              App-Aware Context Switching Hook (Android Kotlin IME)
            </h2>
            <p className="text-xs text-slate-400">
              Automatically morphs keyboard layers based on which app is open (Termux, WhatsApp, Browser)
            </p>
          </div>
          <button
            type="button"
            onClick={handleCopyCode}
            className="inline-flex items-center gap-1.5 rounded-md border border-white/10 bg-[#0B0D11] px-3 py-1.5 text-xs font-medium text-slate-200 hover:border-amber-400/50 transition-colors cursor-pointer"
          >
            {copiedCode ? <Check className="h-3.5 w-3.5 text-emerald-400" /> : <Copy className="h-3.5 w-3.5" />}
            {copiedCode ? 'Copied' : 'Copy Code'}
          </button>
        </div>
        <pre className="p-5 font-mono text-xs leading-relaxed text-sky-200 overflow-x-auto bg-[#07090D]">
          <code>{QMK_SNIPPET}</code>
        </pre>
      </section>

      {/* GitHub to Android APK Guide */}
      <section className="rounded-xl border border-white/10 bg-[#131720] p-5 space-y-3">
        <h2 className="font-display text-base font-semibold text-white">
          ৩. Native Android System Keyboard APK — নতুন ফ্ল্যাগশিপ আপগ্রেড (<code className="text-sky-300">android-keyboard/</code>)
        </h2>
        <div className="grid grid-cols-1 gap-3 md:grid-cols-3 text-xs leading-relaxed text-slate-300">
          <div className="rounded-lg border border-white/10 bg-[#0B0D11] p-3.5 space-y-1">
            <div className="font-semibold text-amber-400">3D Keycap ডিজাইন ও ৫টি থিম</div>
            <p>
              Obsidian, AMOLED, Retro 84, Matcha ও Cobalt থিমে <code className="text-sky-300">LayerDrawable</code> 3D কী-ক্যাপ, ফ্লোটিং কী পপআপ প্রিভিউ, হ্যাপটিক, ক্লিক সাউন্ড, ওয়ান-হ্যান্ড মোড এবং হাইট অ্যাডজাস্টমেন্ট।
            </p>
          </div>
          <div className="rounded-lg border border-white/10 bg-[#0B0D11] p-3.5 space-y-1">
            <div className="font-semibold text-amber-400">৭টি ইন-কীবোর্ড পাওয়ার ড্রয়ার</div>
            <p>
              Inline AI (Ask/Polish/EN↔BN/Reply), Clipboard Vault (Auto-capture & Pin), Emoji/Kaomoji/বাংলা Reply, ৭টি Fancy Unicode ফন্ট, Edit D-Pad, Zero-Width Stego এবং Single-Tap Morse।
            </p>
          </div>
          <div className="rounded-lg border border-white/10 bg-[#0B0D11] p-3.5 space-y-1">
            <div className="font-semibold text-amber-400">GitHub Actions ও স্মার্ট শর্টকাট</div>
            <p>
              <code className="text-sky-300">/pass</code>, <code className="text-sky-300">/inv</code>, <code className="text-sky-300">/date</code>, <code className="text-sky-300">/time</code>, <code className="text-sky-300">/bd</code>, <code className="text-sky-300">/id</code> + Spacebar কার্সার সোয়াইপ + ⌫ সোয়াইপ ওয়ার্ড ডিলিট + ডাবল-ট্যাপ Caps Lock।
            </p>
          </div>
        </div>
      </section>
    </div>
  );
}
