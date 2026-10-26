// Cuts the microphone into 20 ms frames (960 samples at 48 kHz), the only frame size the voice chat mod decodes.
const FRAME = 960;

class MicFrames extends AudioWorkletProcessor {
    constructor() {
        super();
        this.frame = new Float32Array(FRAME);
        this.filled = 0;
    }

    process(inputs) {
        const samples = inputs[0][0];
        if (samples) {
            for (let i = 0; i < samples.length; i++) {
                this.frame[this.filled++] = samples[i];
                if (this.filled === FRAME) {
                    this.port.postMessage(this.frame, [this.frame.buffer]);
                    this.frame = new Float32Array(FRAME);
                    this.filled = 0;
                }
            }
        }
        return true;
    }
}

registerProcessor('mic-frames', MicFrames);
