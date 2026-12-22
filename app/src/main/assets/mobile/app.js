(function () {
  'use strict';

  var TARGET_RATE = 48000;
  // iOS Safari 上 AudioWorklet 在无输出图的场景可能不触发 process，
  // 因此默认使用实测稳定的 ScriptProcessor（512 帧 @48kHz 仅约 10.7ms）。
  var ENABLE_WORKLET = false;
  var statusBar = document.getElementById('statusBar');
  var statusText = document.getElementById('statusText');
  var talkBtn = document.getElementById('talkBtn');
  var talkText = document.getElementById('talkText');
  var meterFill = document.getElementById('meterFill');
  var volText = document.getElementById('volText');
  var hint = document.getElementById('hint');
  var gainRange = document.getElementById('gainRange');
  var gainText = document.getElementById('gainText');
  var presetBtns = document.querySelectorAll('.gain-presets button');

  var gain = parseFloat(localStorage.getItem('wm_gain') || '3');
  if (!isFinite(gain) || gain < 1 || gain > 8) gain = 3;

  function applyGainUi() {
    gainRange.value = String(gain);
    gainText.textContent = gain.toFixed(1) + '×';
    for (var i = 0; i < presetBtns.length; i++) {
      var g = parseFloat(presetBtns[i].getAttribute('data-gain'));
      presetBtns[i].classList.toggle('on', Math.abs(g - gain) < 0.01);
    }
    localStorage.setItem('wm_gain', String(gain));
    if (workletNode) workletNode.port.postMessage({ type: 'gain', value: gain });
  }
  gainRange.addEventListener('input', function () {
    gain = parseFloat(gainRange.value);
    applyGainUi();
  });
  for (var pi = 0; pi < presetBtns.length; pi++) {
    presetBtns[pi].addEventListener('click', function () {
      gain = parseFloat(this.getAttribute('data-gain'));
      applyGainUi();
    });
  }

  var ws = null;
  var audioCtx = null;
  var source = null;
  var processor = null;
  var workletNode = null;
  var stream = null;
  var talking = false;
  var useWorklet = false;
  var inRate = TARGET_RATE;
  var sentFrames = 0;

  function setStatus(text, isConnected) {
    statusText.textContent = text;
    statusBar.className = 'status ' + (isConnected ? 'connected' : 'disconnected');
  }

  function connect() {
    if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) return;
    var scheme = location.protocol === 'https:' ? 'wss:' : 'ws:';
    var url = scheme + '//' + location.host + '/ws';
    try {
      ws = new WebSocket(url);
      ws.binaryType = 'arraybuffer';
      ws.onopen = function () {
        setStatus('已连接电视', true);
        hint.textContent = '点下方按钮开始唱歌（低延迟 48kHz）';
      };
      ws.onclose = function () {
        setStatus('连接断开，重试中…', false);
        setTimeout(connect, 1500);
      };
      ws.onerror = function () {};
    } catch (e) {
      setStatus('连接失败', false);
      setTimeout(connect, 2000);
    }
  }

  function sendPcm(buffer) {
    if (!talking || !buffer || buffer.byteLength < 2) return;
    var samples = new Int16Array(buffer);
    var peak = 0;
    for (var k = 0; k < samples.length; k += 4) {
      var a = Math.abs(samples[k]);
      if (a > peak) peak = a;
    }
    var level = Math.min(1, peak / 32767);
    meterFill.style.width = Math.round(level * 100) + '%';
    volText.textContent = Math.round(level * 100) + '%';

    if (ws && ws.readyState === WebSocket.OPEN && ws.bufferedAmount < 16384) {
      ws.send(buffer);
      sentFrames++;
      if (sentFrames === 1) hint.textContent = '话筒已开启 · 切到麦动KTV即可开唱';
    }
  }

  // 若 AudioContext 采样率不是 48kHz，线性插值重采样，避免音调偏移
  function resamplePcm16(samples, from, to) {
    if (from === to) return samples.buffer;
    var ratio = from / to;
    var outLen = Math.floor(samples.length / ratio);
    if (outLen < 1) return null;
    var out = new Int16Array(outLen);
    for (var i = 0; i < outLen; i++) {
      var p = i * ratio;
      var i0 = Math.floor(p);
      var f = p - i0;
      var a = samples[i0] || 0;
      var b = samples[i0 + 1] || a;
      out[i] = (a + (b - a) * f) | 0;
    }
    return out.buffer;
  }

  async function startAudio() {
    if (audioCtx) return;
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      hint.textContent = '无法使用麦克风：请确认已通过 HTTPS 打开并信任证书';
      throw new Error('insecure context');
    }
    hint.textContent = '正在请求麦克风权限…';
    stream = await navigator.mediaDevices.getUserMedia({
      audio: {
        echoCancellation: false,
        noiseSuppression: false,
        autoGainControl: false,
        channelCount: 1
      }
    });
    var AC = window.AudioContext || window.webkitAudioContext;
    try {
      audioCtx = new AC({ latencyHint: 'interactive', sampleRate: TARGET_RATE });
    } catch (e) {
      audioCtx = new AC({ latencyHint: 'interactive' });
    }
    if (audioCtx.state === 'suspended') await audioCtx.resume();
    inRate = audioCtx.sampleRate;
    source = audioCtx.createMediaStreamSource(stream);

    var mute = audioCtx.createGain();
    // 极小非零增益，避免 iOS 认为音频图无输出而暂停采集处理（听感完全静音）
    mute.gain.value = 0.00001;
    mute.connect(audioCtx.destination);

    // 可选 AudioWorklet（默认关闭，iOS 下优先用稳定的 ScriptProcessor）
    if (ENABLE_WORKLET && audioCtx.audioWorklet && audioCtx.audioWorklet.addModule) {
      try {
        await audioCtx.audioWorklet.addModule('/worklet.js');
        workletNode = new AudioWorkletNode(audioCtx, 'wm-mic-processor');
        workletNode.port.onmessage = function (e) {
          sendPcm(resamplePcm16(new Int16Array(e.data), inRate, TARGET_RATE));
        };
        workletNode.port.postMessage({ type: 'gain', value: gain });
        source.connect(workletNode);
        workletNode.connect(mute);
        useWorklet = true;
        hint.textContent = '低延迟模式已启用（48kHz · AudioWorklet）';
        return;
      } catch (e) {
        hint.textContent = '已兼容模式运行（ScriptProcessor）';
      }
    }

    // 兜底：ScriptProcessor，512 帧约 10.7ms
    var hpA = 1 / (1 + 2 * Math.PI * (85 / inRate));
    var hpX = 0, hpY = 0;
    processor = audioCtx.createScriptProcessor(512, 1, 1);
    processor.onaudioprocess = function (ev) {
      if (!talking) return;
      var input = ev.inputBuffer.getChannelData(0);
      var out = new Int16Array(input.length);
      for (var i = 0; i < input.length; i++) {
        var y = hpA * (hpY + input[i] - hpX);
        hpX = input[i];
        hpY = y;
        var s = Math.tanh(y * gain);
        out[i] = (s < 0 ? s * 0x8000 : s * 0x7fff) | 0;
      }
      sendPcm(resamplePcm16(out, inRate, TARGET_RATE));
    };
    source.connect(processor);
    processor.connect(mute);
  }

  function beginTalk() {
    talking = true;
    talkBtn.classList.add('active');
    talkText.textContent = '点击 停止';
    if (useWorklet && workletNode) workletNode.port.postMessage({ type: 'start' });
  }

  function endTalk() {
    talking = false;
    if (useWorklet && workletNode) workletNode.port.postMessage({ type: 'stop' });
    talkBtn.classList.remove('active');
    talkText.textContent = '点击 开始唱歌';
    meterFill.style.width = '0%';
    volText.textContent = '0%';
  }

  function toggleTalk(ev) {
    ev.preventDefault();
    if (talking) {
      endTalk();
      return;
    }
    startAudio().then(function () {
      beginTalk();
      hint.textContent = '采集已启动，等待首帧音频…';
      setTimeout(function () {
        if (talking && sentFrames === 0) {
          hint.textContent = '未收到音频：请确认 Safari 已允许麦克风，或关闭标签页重新扫码';
        }
      }, 2500);
    }).catch(function (err) {
      hint.textContent = '麦克风启动失败：' + (err && err.message ? err.message : '未知错误');
      endTalk();
    });
  }

  talkBtn.addEventListener('click', toggleTalk);
  applyGainUi();
  connect();
})();
