// A rehearsal link keeps the schedule, current visit and last debrief separate on the same phone.
export function practiceDay() {
  const day = new URLSearchParams(globalThis.location?.search).get('day');
  if (day === null) return '';
  if (!/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(day)) throw Error('Invalid appointment link');
  return day.toLowerCase();
}

// The link is a request to select an entry in the current schedule.
// The caller resolves it against that list before fetching any visit data.
export function requestedVisit() {
  const params = new URLSearchParams(globalThis.location?.search);
  const id = params.get('visit') ?? params.get('visitId');
  if (id === null) return '';
  return /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(id) ? id.toLowerCase() : 'invalid';
}

export function visitKey(key) {
  const day = practiceDay();
  return day ? key + ':' + day : key;
}

export async function visitRequest(url, method, mime, bytes) {
  const day = practiceDay();
  if (day) {
    if (url.endsWith('/visits') || url.endsWith('/checklists')) url += '/days/' + day;
    else url = url.replace(/\/checklists\/([a-f0-9-]{36})$/i, '/checklists/days/' + day + '/$1');
  }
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

// A draft is only written after an explicit Save on this device. Never send
// message text, draft selections or source material to the history/navigation API.
export function visitDraft(visit, command, value) {
  try {
    const key = visitKey('reonic:whatsapp:v1:' + visit);
    if (command === 'read') return localStorage.getItem(key) || '';
    if (command === 'remove') localStorage.removeItem(key);
    else if (command === 'save') localStorage.setItem(key, value);
    else return 'error';
    return 'ok';
  } catch {
    return 'error';
  }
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
