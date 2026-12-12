//! Keep blocking HTTP and response reads off the GPUI thread. A full queue
//! suspends the caller until a worker can take another request.
use super::{Result, endpoint};
use futures_channel::oneshot;
use serde_json::Value;
use std::{sync::LazyLock, time::Duration};

const WORKERS: usize = 4;
type Job = Box<dyn FnOnce() + Send>;

static QUEUE: LazyLock<async_channel::Sender<Job>> = LazyLock::new(worker_queue);

fn worker_queue() -> async_channel::Sender<Job> {
    let (sender, receiver) = async_channel::bounded::<Job>(WORKERS * 2);
    for id in 0..WORKERS {
        let jobs = receiver.clone();
        let worker = std::thread::Builder::new().name(format!("visit-http-{id}"));
        if worker
            .spawn(move || {
                while let Ok(job) = jobs.recv_blocking() {
                    job();
                }
            })
            .is_err()
        {
            break;
        }
    }
    sender
}

pub(crate) async fn request(
    method: &'static str,
    path: &str,
    mime: &str,
    body: Vec<u8>,
) -> Result<Vec<u8>> {
    let url = endpoint(path);
    let mime = mime.to_owned();
    let (tx, rx) = oneshot::channel();
    QUEUE
        .send(Box::new(move || {
            if method != "GET" || !tx.is_canceled() {
                let _ = tx.send(send(method, &url, &mime, &body));
            }
        }))
        .await
        .map_err(|_| "HTTP workers unavailable")?;
    rx.await.map_err(|_| "Request interrupted")?
}

fn send(method: &str, url: &str, mime: &str, body: &[u8]) -> Result<Vec<u8>> {
    static CLIENT: LazyLock<ureq::Agent> = LazyLock::new(|| {
        ureq::Agent::config_builder()
            .timeout_global(Some(Duration::from_secs(45)))
            .max_redirects(0)
            .http_status_as_error(false)
            .build()
            .into()
    });
    match method {
        "GET" => CLIENT.get(url).call(),
        "DELETE" => CLIENT.delete(url).call(),
        "PATCH" => CLIENT.patch(url).header("Content-Type", mime).send(body),
        "POST" => CLIENT.post(url).header("Content-Type", mime).send(body),
        "PUT" => CLIENT.put(url).header("Content-Type", mime).send(body),
        _ => return Err(format!("Unsupported HTTP method {method}")),
    }
    .map_err(|e| e.to_string())
    .and_then(|mut response| {
        let status = response.status();
        let bytes = response
            .body_mut()
            .with_config()
            .limit(50 * 1024 * 1024)
            .read_to_vec()
            .map_err(|e| e.to_string())?;
        if !status.is_success() {
            let detail = serde_json::from_slice::<Value>(&bytes)
                .ok()
                .and_then(|v| v["detail"].as_str().map(str::to_owned));
            return Err(detail.unwrap_or_else(|| format!("Visit API returned HTTP {status}")));
        }
        Ok(bytes)
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{collections::HashSet, sync::mpsc, thread};

    #[test]
    fn workers_are_reused_and_pending_work_is_bounded() {
        let queue = worker_queue();
        let (ready, ids) = mpsc::channel();
        let (release, gate) = async_channel::bounded::<()>(WORKERS);
        for _ in 0..WORKERS {
            let ready = ready.clone();
            let gate = gate.clone();
            queue
                .send_blocking(Box::new(move || {
                    ready.send(thread::current().id()).unwrap();
                    let _ = gate.recv_blocking();
                }))
                .unwrap();
        }
        let next = || ids.recv_timeout(Duration::from_secs(5)).unwrap();
        let workers: HashSet<_> = (0..WORKERS).map(|_| next()).collect();
        assert_eq!(workers.len(), WORKERS);
        let capacity = queue.capacity().unwrap();
        for _ in 0..capacity {
            let ready = ready.clone();
            queue
                .try_send(Box::new(move || {
                    ready.send(thread::current().id()).unwrap()
                }))
                .unwrap();
        }
        assert!(queue.try_send(Box::new(|| {})).unwrap_err().is_full());
        drop(release);
        for _ in 0..capacity {
            assert!(workers.contains(&next()));
        }
    }
}
