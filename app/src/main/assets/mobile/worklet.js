// AudioWorklet：低延迟采集 + 高通滤波 + 增益/软限幅，直接输出 16bit PCM
class WmMicProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.active = false;
    this.gain = 3.0;
    this.hpX = 0;
    this.hpY = 0;
    this.chunk = new Int16Array(960); // 20ms @48kHz，攒够一包再发，减少消息开销
    this.chunkPos = 0;
    // 一阶高通，切掉电视伴奏低频与桌面震动（约 85Hz）
    var fc = 85 / sampleRate;
    this.alpha = 1 / (1 + 2 * Math.PI * fc);
    this.port.onmessage = function (e) {
      var d = e.data || {};
      if (d.type === 'start') {
        this.active = true;
        this.chunk = new Int16Array(960);
        this.chunkPos = 0;
      } else if (d.type === 'stop') {
        this.active = false;
        this.chunk = new Int16Array(960);
        this.chunkPos = 0;
      }
      else if (d.type === 'gain') this.gain = d.value;
    }.bind(this);
  }

  process(inputs) {
    var input = inputs[0] && inputs[0][0];
    if (!input || !this.active) return true;
    var n = input.length;
    var g = this.gain;
    var a = this.alpha;
    var xPrev = this.hpX;
    var yPrev = this.hpY;
    var chunk = this.chunk;
    var pos = this.chunkPos;
    for (var i = 0; i < n; i++) {
      var x = input[i];
      var y = a * (yPrev + x - xPrev);
      xPrev = x;
      yPrev = y;
      var s = Math.tanh(y * g);
      var v = s < 0 ? s * 0x8000 : s * 0x7fff;
      chunk[pos++] = v | 0;
      if (pos === chunk.length) {
        this.port.postMessage(chunk.buffer, [chunk.buffer]);
        chunk = new Int16Array(this.chunk.length);
        pos = 0;
      }
    }
    this.hpX = xPrev;
    this.hpY = yPrev;
    this.chunk = chunk;
    this.chunkPos = pos;
    return true;
  }
}

registerProcessor('wm-mic-processor', WmMicProcessor);
