// Template requests are independent of visit recordings. Audio never enters
// the visit media queue, IndexedDB, localStorage or the browser history.
const limit = 15 * 1024 * 1024;
const tooLarge = 'Choose a recording of up to 15 MiB.';
let current;

export function stopRequestAudio(send) {
  current?.stop(send);
}

export function requestAudio(record) {
  stopRequestAudio(false);
  return new Promise((resolve, reject) => {
    let stream, recorder, picker;
    const chunks = [];
    let total = 0, accepted = false, done = false;
    const leave = () => finish();
    const hidden = () => { if (document.hidden) leave(); };
    const cleanup = () => {
      if (current === active) current = null;
      window.removeEventListener('pagehide', leave);
      document.removeEventListener('visibilitychange', hidden);
      picker?.remove();
      if (recorder?.state === 'recording') recorder.stop();
      stream?.getTracks().forEach(track => track.stop());
    };
    function finish(error, bytes) {
      if (done) return;
      done = true;
      cleanup();
      if (error) reject(error);
      else resolve(bytes || new Uint8Array());
    }
    async function read(blob) {
      if (done) return;
      if (!blob?.size) return finish('The recording is empty. Try again.');
      if (blob.size > limit) return finish(tooLarge);
      try {
        finish(null, new Uint8Array(await blob.arrayBuffer()));
      } catch {
        finish('Could not read the recording. Try again.');
      }
    }
    const active = {
      stop(send) {
        if (send && recorder?.state === 'recording') {
          accepted = true;
          recorder.stop();
        } else if (!send || !accepted) {
          finish();
        }
      },
    };
    current = active;
    window.addEventListener('pagehide', leave);
    if (!record) {
      // System file pickers can briefly put the browser in the background.
      picker = document.createElement('input');
      picker.type = 'file';
      picker.accept = 'audio/*,.wav,.mp3,.ogg,.mp4,.m4a,.flac,.webm';
      picker.hidden = true;
      picker.onchange = () => picker.files?.length ? read(picker.files[0]) : finish();
      picker.oncancel = leave;
      document.body.append(picker);
      try { picker.click(); } catch { finish('Could not open files. Type your request instead.'); }
      return;
    }
    if (!navigator.mediaDevices?.getUserMedia || !globalThis.MediaRecorder) {
      finish('Recording is unavailable. Use an audio file or type your request.');
      return;
    }
    document.addEventListener('visibilitychange', hidden);
    navigator.mediaDevices.getUserMedia({audio: true}).then(input => {
      if (done) { input.getTracks().forEach(track => track.stop()); return; }
      stream = input;
      const mimeType = ['audio/webm;codecs=opus', 'audio/mp4', 'audio/ogg;codecs=opus']
        .find(mime => MediaRecorder.isTypeSupported(mime));
      recorder = new MediaRecorder(stream, mimeType ? {mimeType} : undefined);
      recorder.ondataavailable = ({data}) => {
        if (done || !data.size) return;
        total += data.size;
        if (total > limit) return finish(tooLarge);
        chunks.push(data);
      };
      recorder.onerror = () => finish('Recording failed. Try again or type your request.');
      recorder.onstop = () => {
        if (done) return;
        if (!accepted) return finish('Recording stopped. Try again or type your request.');
        stream.getTracks().forEach(track => track.stop());
        read(new Blob(chunks, {type: recorder.mimeType}));
      };
      recorder.start(1000);
    }).catch(() => finish('Microphone unavailable. Use an audio file or type your request.'));
  });
}
