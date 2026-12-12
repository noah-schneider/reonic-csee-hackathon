// A rehearsal link keeps the schedule, current visit and last debrief separate on the same phone.
export function practiceDay() {
  const day = new URLSearchParams(globalThis.location?.search).get('day');
  if (day === null) return '';
  if (!/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(day)) throw Error('Invalid appointment link');
  return day.toLowerCase();
}

export function visitKey(key) {
  const day = practiceDay();
  return day ? key + ':' + day : key;
}

export async function visitRequest(url, method, mime, bytes) {
  const day = practiceDay();
  if (day && url.endsWith('/visits')) url += '/days/' + day;
  const response = await fetch(url, {
    method,
    redirect: 'error',
    cache: 'no-store',
    signal: AbortSignal.timeout(45000),
    ...(bytes.length ? {headers: {'Content-Type': mime}, body: bytes} : {}),
  });
  if (!response.ok) {
    const problem = await response.json().catch(() => null);
    throw problem?.detail || 'Visit API returned HTTP ' + response.status;
  }
  return response.arrayBuffer();
}

export async function copyDraft(text) {
  await navigator.clipboard.writeText(text);
}

export function canShareDraft() {
  if (typeof navigator.share !== 'function') return false;
  return !navigator.canShare || navigator.canShare({text: 'Message'});
}

export async function shareDraft(text) {
  try {
    await navigator.share({text});
  } catch (error) {
    // Closing the chooser leaves the draft exactly as it was.
    if (error?.name !== 'AbortError') throw error;
  }
}
