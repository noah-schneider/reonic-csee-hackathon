export async function visitRequest(url, method, mime, bytes) {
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
