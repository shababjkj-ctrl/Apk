export type SwitchProfile = 'thock' | 'clicky' | 'topre' | 'brass' | 'synth';

let audioCtx: AudioContext | null = null;
let noiseBuffer: AudioBuffer | null = null;

function getAudioContext(): AudioContext | null {
  if (typeof window === 'undefined') return null;
  if (!audioCtx) {
    const AudioContextClass =
      window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    if (!AudioContextClass) return null;
    audioCtx = new AudioContextClass();
  }
  if (audioCtx.state === 'suspended') {
    audioCtx.resume().catch(() => {});
  }
  return audioCtx;
}

function getNoiseBuffer(ctx: AudioContext): AudioBuffer {
  if (noiseBuffer && noiseBuffer.sampleRate === ctx.sampleRate) {
    return noiseBuffer;
  }
  const length = Math.floor(ctx.sampleRate * 0.08);
  const buffer = ctx.createBuffer(1, length, ctx.sampleRate);
  const data = buffer.getChannelData(0);
  for (let i = 0; i < length; i++) {
    data[i] = Math.random() * 2 - 1;
  }
  noiseBuffer = buffer;
  return buffer;
}

const PENTATONIC_HZ = [261.63, 293.66, 329.63, 392.0, 440.0, 523.25, 587.33, 659.25, 783.99, 880.0];

export function playKeySound(
  profile: SwitchProfile,
  volume: number,
  options: { isSpaceOrEnter?: boolean; pitchShift?: number; keyIndex?: number } = {}
): void {
  if (volume <= 0.01) return;
  const ctx = getAudioContext();
  if (!ctx) return;

  const now = ctx.currentTime;
  const gainScale = Math.min(1, Math.max(0, volume));
  const pitchFactor = options.pitchShift ?? 1;
  const isHeavyKey = options.isSpaceOrEnter ?? false;

  if (profile === 'synth') {
    const osc = ctx.createOscillator();
    const gain = ctx.createGain();
    const noteIndex = (options.keyIndex ?? 0) % PENTATONIC_HZ.length;
    const baseFreq = isHeavyKey ? 130.81 : PENTATONIC_HZ[noteIndex];
    osc.type = 'triangle';
    osc.frequency.setValueAtTime(baseFreq * pitchFactor, now);
    osc.frequency.exponentialRampToValueAtTime(baseFreq * 0.98 * pitchFactor, now + 0.09);

    gain.gain.setValueAtTime(0.18 * gainScale, now);
    gain.gain.exponentialRampToValueAtTime(0.001, now + 0.11);

    osc.connect(gain);
    gain.connect(ctx.destination);
    osc.start(now);
    osc.stop(now + 0.12);
    return;
  }

  // Body / bottom-out oscillator
  const osc = ctx.createOscillator();
  const oscGain = ctx.createGain();

  // Transient noise burst for stem friction / click bar
  const noise = ctx.createBufferSource();
  noise.buffer = getNoiseBuffer(ctx);
  const filter = ctx.createBiquadFilter();
  const noiseGain = ctx.createGain();

  const jitter = 0.95 + Math.random() * 0.1;

  if (profile === 'thock') {
    osc.type = 'sine';
    const startFreq = (isHeavyKey ? 125 : 165) * jitter * pitchFactor;
    osc.frequency.setValueAtTime(startFreq, now);
    osc.frequency.exponentialRampToValueAtTime(52, now + 0.055);
    oscGain.gain.setValueAtTime(0.32 * gainScale, now);
    oscGain.gain.exponentialRampToValueAtTime(0.001, now + 0.065);

    filter.type = 'lowpass';
    filter.frequency.setValueAtTime(isHeavyKey ? 750 : 1050, now);
    noiseGain.gain.setValueAtTime(0.16 * gainScale, now);
    noiseGain.gain.exponentialRampToValueAtTime(0.001, now + 0.03);
  } else if (profile === 'clicky') {
    osc.type = 'triangle';
    const startFreq = (isHeavyKey ? 280 : 390) * jitter * pitchFactor;
    osc.frequency.setValueAtTime(startFreq, now);
    osc.frequency.exponentialRampToValueAtTime(110, now + 0.03);
    oscGain.gain.setValueAtTime(0.22 * gainScale, now);
    oscGain.gain.exponentialRampToValueAtTime(0.001, now + 0.035);

    filter.type = 'bandpass';
    filter.frequency.setValueAtTime(3200 * jitter, now);
    filter.Q.setValueAtTime(2.4, now);
    noiseGain.gain.setValueAtTime(0.34 * gainScale, now);
    noiseGain.gain.exponentialRampToValueAtTime(0.001, now + 0.022);
  } else if (profile === 'topre') {
    osc.type = 'sine';
    const startFreq = (isHeavyKey ? 140 : 195) * jitter * pitchFactor;
    osc.frequency.setValueAtTime(startFreq, now);
    osc.frequency.exponentialRampToValueAtTime(75, now + 0.045);
    oscGain.gain.setValueAtTime(0.25 * gainScale, now);
    oscGain.gain.exponentialRampToValueAtTime(0.001, now + 0.05);

    filter.type = 'lowpass';
    filter.frequency.setValueAtTime(620, now);
    noiseGain.gain.setValueAtTime(0.09 * gainScale, now);
    noiseGain.gain.exponentialRampToValueAtTime(0.001, now + 0.025);
  } else {
    // brass typewriter
    osc.type = 'square';
    const startFreq = (isHeavyKey ? 420 : 620) * jitter * pitchFactor;
    osc.frequency.setValueAtTime(startFreq, now);
    osc.frequency.exponentialRampToValueAtTime(180, now + 0.04);
    oscGain.gain.setValueAtTime(0.11 * gainScale, now);
    oscGain.gain.exponentialRampToValueAtTime(0.001, now + 0.045);

    filter.type = 'highpass';
    filter.frequency.setValueAtTime(1800, now);
    noiseGain.gain.setValueAtTime(0.28 * gainScale, now);
    noiseGain.gain.exponentialRampToValueAtTime(0.001, now + 0.032);
  }

  osc.connect(oscGain);
  oscGain.connect(ctx.destination);

  noise.connect(filter);
  filter.connect(noiseGain);
  noiseGain.connect(ctx.destination);

  osc.start(now);
  osc.stop(now + 0.075);
  noise.start(now);
  noise.stop(now + 0.045);
}

export function playKnobDetent(volume: number): void {
  if (volume <= 0.01) return;
  const ctx = getAudioContext();
  if (!ctx) return;

  const now = ctx.currentTime;
  const osc = ctx.createOscillator();
  const gain = ctx.createGain();

  osc.type = 'sine';
  osc.frequency.setValueAtTime(920, now);
  osc.frequency.exponentialRampToValueAtTime(420, now + 0.018);

  gain.gain.setValueAtTime(0.08 * Math.min(1, volume), now);
  gain.gain.exponentialRampToValueAtTime(0.001, now + 0.02);

  osc.connect(gain);
  gain.connect(ctx.destination);
  osc.start(now);
  osc.stop(now + 0.025);
}
