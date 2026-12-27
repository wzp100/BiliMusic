//! Seekable media transport for decoders which cannot set HTTP headers.
//! No session cookies are ever attached to CDN requests. Keep a single
//! response open across sequential reads and re-open only on a seek.
use super::*;
use std::{
    collections::VecDeque,
    sync::atomic::{AtomicBool, Ordering},
};
use tokio::{runtime::Runtime, sync::Notify};

pub struct MediaStream {
    runtime: Runtime,
    api: Api,
    url: String,
    cursor: Mutex<Cursor>,
    closed: AtomicBool,
    closing: Notify,
}
#[derive(Default)]
struct Cursor {
    body: Option<Response>,
    position: u64,
    length: Option<u64>,
    // Exclusive end of this HTTP response. May be smaller than the file length.
    block_end: u64,
    pending: VecDeque<u8>,
}

impl MediaStream {
    pub fn new(source: &str) -> Result<Self> {
        let url = media_url(source).ok_or(Error::Access)?;
        Self::open(url)
    }

    fn open(url: String) -> Result<Self> {
        Ok(Self {
            runtime: tokio::runtime::Builder::new_current_thread()
                .enable_all()
                .build()?,
            api: Api::new("")?,
            url,
            cursor: Mutex::default(),
            closing: Notify::new(),
            closed: AtomicBool::new(false),
        })
    }

    async fn position(&self, cur: &mut Cursor, offset: u64) -> Result<()> {
        if cur.body.is_some() && offset == cur.position && offset < cur.block_end {
            return Ok(());
        }
        let request = self
            .api
            .client
            .get(&self.url)
            .header(header::REFERER, REFERER)
            .header(header::ACCEPT_ENCODING, "identity")
            .header(header::RANGE, format!("bytes={offset}-"));
        let response = self.api.execute(request, false, true).await?;
        let (length, block_end) = match response.status().as_u16() {
            200 if offset == 0 => {
                let size = response.content_length().ok_or(Error::Response)?;
                (size, size)
            }
            206 => {
                let range = response
                    .headers()
                    .get(header::CONTENT_RANGE)
                    .and_then(|h| h.to_str().ok())
                    .and_then(|h| h.strip_prefix("bytes "))
                    .ok_or(Error::Response)?;
                let (slice, full) = range.split_once('/').ok_or(Error::Response)?;
                let (start, end) = slice.split_once('-').ok_or(Error::Response)?;
                let full = full.parse::<u64>().map_err(|_| Error::Response)?;
                let end = end.parse::<u64>().map_err(|_| Error::Response)?;
                if start.parse() != Ok(offset)
                    || end >= full
                    || end < offset
                    || response
                        .content_length()
                        .is_some_and(|n| n != end - offset + 1)
                {
                    return Err(Error::Response);
                }
                (full, end + 1)
            }
            _ => return Err(Error::Response),
        };
        if length == 0 || length > i64::MAX as u64 || cur.length.is_some_and(|n| n != length) {
            return Err(Error::Response);
        }
        cur.body = Some(response);
        cur.length = Some(length);
        cur.position = offset;
        cur.block_end = block_end;
        cur.pending.clear();
        Ok(())
    }

    /// Synchronous for the OS's decoder thread. Close may occur on another
    /// thread and must interrupt a stalled network read immediately.
    fn wait<T>(&self, f: impl std::future::Future<Output = Result<T>>) -> Result<T> {
        if self.closed.load(Ordering::Acquire) {
            return Err(Error::Cancelled);
        }
        self.runtime.block_on(async {
            tokio::select! {
                biased;
                _ = self.closing.notified() => Err(Error::Cancelled),
                value = f => value,
            }
        })
    }
    pub fn length(&self) -> Result<u64> {
        let mut cur = self.cursor.lock().map_err(|_| Error::Cancelled)?;
        if self.closed.load(Ordering::Acquire) {
            return Err(Error::Cancelled);
        }
        if let Some(length) = cur.length {
            return Ok(length);
        }
        self.wait(self.position(&mut cur, 0))?;
        cur.length.ok_or(Error::Response)
    }

    pub fn read_at(&self, offset: u64, output: &mut [u8]) -> Result<usize> {
        let mut cur = self.cursor.lock().map_err(|_| Error::Cancelled)?;
        if self.closed.load(Ordering::Acquire) {
            return Err(Error::Cancelled);
        }
        if output.is_empty() || cur.length.is_some_and(|n| n <= offset) {
            return Ok(0);
        }
        self.wait(async {
            self.position(&mut cur, offset).await?;
            while cur.pending.is_empty() {
                let next = cur.body.as_mut().ok_or(Error::Response)?.chunk().await?;
                if let Some(bytes) = next {
                    if bytes.len() > 8 * 1024 * 1024
                        || bytes.len() as u64 > cur.block_end - cur.position
                    {
                        cur.body = None;
                        return Err(Error::Response);
                    }
                    cur.pending.extend(bytes);
                } else {
                    // A valid partial response is reopened by position() at
                    // its declared end. An earlier EOF indicates truncation.
                    cur.body = None;
                    return Err(Error::Network);
                }
            }
            let n = cur.pending.len().min(output.len());
            let (a, b) = cur.pending.as_slices();
            let first = a.len().min(n);
            output[..first].copy_from_slice(&a[..first]);
            output[first..n].copy_from_slice(&b[..n - first]);
            cur.pending.drain(..n);
            cur.position += n as u64;
            Ok(n)
        })
    }
    pub fn close(&self) {
        self.closed.store(true, Ordering::Release);
        self.closing.notify_one();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{
        io::{BufRead, BufReader, Write},
        net::{TcpListener, TcpStream},
        sync::mpsc,
        thread,
        time::Instant,
    };

    fn accept(server: &TcpListener, offset: u64) -> TcpStream {
        let (socket, _) = server.accept().unwrap();
        socket
            .set_read_timeout(Some(Duration::from_secs(3)))
            .unwrap();
        let headers = BufReader::new(&socket)
            .lines()
            .map(|s| s.unwrap())
            .take_while(|s| !s.is_empty())
            .collect::<Vec<_>>()
            .join("\n")
            .to_lowercase();
        assert!(headers.contains(&format!("range: bytes={offset}-")));
        assert!(headers.contains(&format!("referer: {REFERER}")));
        assert!(!headers.contains("cookie:"));
        socket
    }
    fn local() -> (MediaStream, TcpListener) {
        let server = TcpListener::bind("127.0.0.1:0").unwrap();
        let reader =
            MediaStream::open(format!("http://{}/clip", server.local_addr().unwrap())).unwrap();
        (reader, server)
    }
    #[test]
    fn windows_range_stream_continues_across_capped_blocks_and_seeks() {
        let (reader, server) = local();
        let worker = thread::spawn(move || {
            for (start, bytes) in [(0, "abc"), (3, "def"), (1, "bcdef")] {
                let mut socket = accept(&server, start);
                write!(socket,"HTTP/1.1 206 Partial Content\r\nContent-Length: {}\r\nContent-Range: bytes {}-{}/6\r\nConnection: close\r\n\r\n{bytes}",bytes.len(),start,start+bytes.len() as u64-1).unwrap();
            }
        });
        assert_eq!(reader.length().unwrap(), 6);
        let mut buf = [0; 4];
        let mut collected = Vec::new();
        while collected.len() < 6 {
            let n = reader.read_at(collected.len() as u64, &mut buf).unwrap();
            assert!(n > 0);
            collected.extend_from_slice(&buf[..n]);
        }
        assert_eq!(collected, b"abcdef");
        assert_eq!(reader.read_at(6, &mut buf).unwrap(), 0);
        let n = reader.read_at(1, &mut buf).unwrap();
        assert!(n > 0);
        assert_eq!(&buf[..n], &b"bcde"[..n]);
        worker.join().unwrap();
    }
    #[test]
    fn windows_range_stream_rejects_size_and_start_mismatches() {
        for range in ["1-2/6", "0-0/6", "0-6/6", "0-1/*"] {
            let (reader, server) = local();
            let worker = thread::spawn(move || {
                let mut socket = accept(&server, 0);
                write!(socket,"HTTP/1.1 206 Partial Content\r\nContent-Length: 2\r\nContent-Range: bytes {range}\r\nConnection: close\r\n\r\nxx").unwrap();
            });
            assert!(matches!(reader.length(), Err(Error::Response)));
            worker.join().unwrap();
        }
    }
    #[test]
    fn windows_range_close_interrupts_an_in_flight_read() {
        let (reader, server) = local();
        let reader = Arc::new(reader);
        let (tx, rx) = mpsc::channel();
        let second = reader.clone();
        let worker = thread::spawn(move || {
            tx.send(second.read_at(0, &mut [0; 5])).unwrap();
        });
        let _socket = accept(&server, 0);
        let start = Instant::now();
        reader.close();
        assert!(matches!(
            rx.recv_timeout(Duration::from_secs(2)),
            Ok(Err(Error::Cancelled))
        ));
        assert!(start.elapsed() < Duration::from_secs(2));
        assert!(matches!(reader.length(), Err(Error::Cancelled)));
        worker.join().unwrap();
    }
}
