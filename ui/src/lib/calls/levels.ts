/** Watch the loudness of a stream's audio, to show who is speaking. Returns a function that stops watching. */
export function watchSpeaking(stream: MediaStream, onChange: (speaking: boolean) => void, threshold = 0.02): () => void {
  if (!stream.getAudioTracks().length || typeof AudioContext === 'undefined') return () => {};
  let context: AudioContext;
  try { context = new AudioContext(); } catch { return () => {}; }
  const analyser = context.createAnalyser();
  analyser.fftSize = 512;
  let source: MediaStreamAudioSourceNode;
  try { source = context.createMediaStreamSource(stream); } catch { void context.close(); return () => {}; }
  source.connect(analyser);
  const data = new Float32Array(analyser.fftSize);
  let speaking = false; let quietSince = 0;
  const timer = setInterval(() => {
    analyser.getFloatTimeDomainData(data);
    let sum = 0;
    for (const v of data) sum += v * v;
    const loud = Math.sqrt(sum / data.length) > threshold;
    const now = performance.now();
    if (loud) { quietSince = 0; if (!speaking) { speaking = true; onChange(true); } }
    else if (speaking) { quietSince ||= now; if (now - quietSince > 600) { speaking = false; onChange(false); } }
  }, 150);
  return () => { clearInterval(timer); source.disconnect(); void context.close(); if (speaking) onChange(false); };
}
