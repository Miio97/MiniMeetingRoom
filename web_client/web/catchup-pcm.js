// Web Audio downmixes the subscribed tracks into this one mono input.
class CatchUpInput extends AudioWorkletProcessor {
  constructor() {
    super();
    this.samples = new Float32Array(4800);
    this.offset = this.pending = 0;
    this.port.onmessage = () => { this.pending--; };
  }
  process(inputs) {
    const input = inputs[0]?.[0];
    if (!input) return true;
    for (const sample of input) {
      this.samples[this.offset++] = Math.max(-1, Math.min(1, sample));
      if (this.offset === this.samples.length) {
        if (this.pending < 8) {
          this.pending++;
          this.port.postMessage({samples:this.samples, time:currentTime});
        }
        this.offset = 0;
      }
    }
    return true;
  }
}
registerProcessor('mmr-catchup', CatchUpInput);
