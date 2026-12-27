// Tap the first channel only. Never relay captured audio to the worklet output.
class AssistantInput extends AudioWorkletProcessor {
  constructor() {
    super();
    this.pending = 0;
    this.samples = new Float32Array(2048);
    this.offset = 0;
    this.port.onmessage = () => { this.pending--; };
  }
  process(inputs) {
    const input = inputs[0]?.[0];
    // Keep recording while a previous block awaits the main thread.
    if (!input || this.pending >= 3) return true;
    for (const sample of input) {
      this.samples[this.offset++] = sample;
      if (this.offset === this.samples.length) {
        this.pending++;
        this.port.postMessage(this.samples);
        this.offset = 0;
        break;
      }
    }
    return true;
  }
}
registerProcessor('mmr-assistant', AssistantInput);
