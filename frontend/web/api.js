export async function visitRequest(url, method, mime, bytes) {
  const response = await fetch(url, {
    method,
    redirect: 'error',
    cache: 'no-store',
    signal: AbortSignal.timeout(45000),
    ...(bytes.length ? {headers: {'Content-Type': mime}, body: bytes} : {}),
  });
  if (!response.ok) throw 'Visit API returned HTTP ' + response.status;
  return response.arrayBuffer();
}
