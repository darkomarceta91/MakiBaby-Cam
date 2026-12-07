/**
 * Lokalni analizator zvuka pomoću Web Audio API (bez slanja na eksterne servise).
 * Izračunava RMS nivo (0..1) i lokalni odnos energije u opsegu 350–650 Hz (karakteristično za plač).
 */
export class LocalSoundAnalyzer {
  private ctx: AudioContext | null = null;
  private analyser: AnalyserNode | null = null;
  private source: MediaStreamAudioSourceNode | null = null;
  private timer: number | null = null;

  start(
    stream: MediaStream,
    onSample: (level: number, likelyCrying: boolean) => void
  ): void {
    this.stop();
    const audioTracks = stream.getAudioTracks();
    if (audioTracks.length === 0) return;

    const AudioCtx = window.AudioContext || (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    this.ctx = new AudioCtx();
    this.analyser = this.ctx.createAnalyser();
    this.analyser.fftSize = 1024;
    this.source = this.ctx.createMediaStreamSource(new MediaStream([audioTracks[0]]));
    this.source.connect(this.analyser);

    const timeData = new Float32Array(this.analyser.fftSize);
    const freqData = new Uint8Array(this.analyser.frequencyBinCount);

    this.timer = window.setInterval(() => {
      if (!this.analyser || !this.ctx) return;
      this.analyser.getFloatTimeDomainData(timeData);
      this.analyser.getByteFrequencyData(freqData);

      let sumSq = 0;
      for (let i = 0; i < timeData.length; i++) {
        sumSq += timeData[i] * timeData[i];
      }
      const rms = Math.sqrt(sumSq / timeData.length);
      const db = rms > 1e-6 ? 20 * Math.log10(rms) : -90;
      const normalized = Math.max(0, Math.min(1, (db + 60) / 58));

      // Procena energije u opsegu 350-650 Hz vs niskofrekventnog šuma (80-200 Hz)
      const binHz = this.ctx.sampleRate / this.analyser.fftSize;
      const bin350 = Math.floor(350 / binHz);
      const bin650 = Math.ceil(650 / binHz);
      const bin80 = Math.floor(80 / binHz);
      const bin200 = Math.ceil(200 / binHz);

      let cryBand = 0;
      for (let b = bin350; b <= bin650 && b < freqData.length; b++) cryBand += freqData[b];
      let lowBand = 0;
      for (let b = bin80; b <= bin200 && b < freqData.length; b++) lowBand += freqData[b];

      const cryAvg = cryBand / Math.max(1, bin650 - bin350 + 1);
      const lowAvg = lowBand / Math.max(1, bin200 - bin80 + 1);
      const likelyCrying = normalized > 0.32 && cryAvg > 85 && cryAvg > lowAvg * 1.35;

      onSample(normalized, likelyCrying);
    }, 140);
  }

  stop(): void {
    if (this.timer !== null) {
      clearInterval(this.timer);
      this.timer = null;
    }
    this.source?.disconnect();
    this.analyser?.disconnect();
    if (this.ctx && this.ctx.state !== 'closed') {
      this.ctx.close().catch(() => {});
    }
    this.ctx = null;
    this.analyser = null;
    this.source = null;
  }
}

/**
 * Lokalni detektor pokreta sa kompenzacijom globalne promene osvetljenja
 * kako paljenje/gašenje svetla ne bi izazivalo lažna upozorenja.
 */
export class LocalMotionAnalyzer {
  private canvas: HTMLCanvasElement;
  private ctx: CanvasRenderingContext2D | null;
  private prevGrid: number[] | null = null;
  private timer: number | null = null;

  constructor() {
    this.canvas = document.createElement('canvas');
    this.canvas.width = 64;
    this.canvas.height = 48;
    this.ctx = this.canvas.getContext('2d', { willReadFrequently: true });
  }

  start(
    videoEl: HTMLVideoElement,
    getSensitivity: () => number,
    onScore: (percent: number) => void
  ): void {
    this.stop();
    this.timer = window.setInterval(() => {
      if (!this.ctx || videoEl.readyState < 2 || videoEl.videoWidth === 0) return;

      this.ctx.drawImage(videoEl, 0, 0, 64, 48);
      const img = this.ctx.getImageData(0, 0, 64, 48).data;

      const cols = 16;
      const rows = 12;
      const cellW = 4;
      const cellH = 4;
      const currentGrid: number[] = [];
      let sumLuma = 0;

      for (let gy = 0; gy < rows; gy++) {
        for (let gx = 0; gx < cols; gx++) {
          const px = gx * cellW + 2;
          const py = gy * cellH + 2;
          const idx = (py * 64 + px) * 4;
          const luma = 0.299 * img[idx] + 0.587 * img[idx + 1] + 0.114 * img[idx + 2];
          currentGrid.push(luma);
          sumLuma += luma;
        }
      }

      const prev = this.prevGrid;
      this.prevGrid = currentGrid;
      if (!prev) return;

      const prevSum = prev.reduce((acc, v) => acc + v, 0);
      const globalDelta = (sumLuma - prevSum) / currentGrid.length;

      const sensitivity = getSensitivity();
      const pixelDiffThreshold = Math.max(8, Math.min(35, 36 - sensitivity * 0.24));

      let changed = 0;
      for (let i = 0; i < currentGrid.length; i++) {
        const compensated = Math.abs(currentGrid[i] - prev[i] - globalDelta);
        if (compensated > pixelDiffThreshold) changed++;
      }

      const percent = Math.round((changed / currentGrid.length) * 100);
      onScore(percent);
    }, 280);
  }

  stop(): void {
    if (this.timer !== null) {
      clearInterval(this.timer);
      this.timer = null;
    }
    this.prevGrid = null;
  }
}
