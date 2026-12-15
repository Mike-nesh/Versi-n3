use crate::adb::error::AdbError;
use crate::adb::shell_v2::{ShellV2Decoder, ShellV2Result};
use crate::adb::sync::{
    encode_data_chunk, encode_done_frame, encode_send_frame, SyncReply, SyncReplyDecoder,
    DEFAULT_DAEMON_SYNC_MODE, MAX_SYNC_FILE_BYTES, SYNC_CHUNK_SIZE,
};
use crate::adb::transport::EstablishedTransport;
use crate::adb::wire::{
    AdbFrame, AdbFrameDecoder, CMD_AUTH, CMD_CLSE, CMD_CNXN, CMD_OKAY, CMD_OPEN, CMD_STLS,
    CMD_WRTE, LOCAL_MAX_DATA,
};
use bytes::{Bytes, BytesMut};
use std::collections::HashMap;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, UNIX_EPOCH};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::sync::{mpsc, oneshot, watch, Semaphore};
use tokio::time::timeout;

const MAX_CONCURRENT_STREAMS: usize = 32;
const OUTBOUND_QUEUE_CAPACITY: usize = 256;
const STREAM_INCOMING_CAPACITY: usize = 64;
const MAX_DESTINATION_LEN: usize = 2_048;

struct StreamSlot {
    remote_id: u32,
    opened_tx: Option<oneshot::Sender<Result<u32, AdbError>>>,
    incoming_tx: mpsc::Sender<Bytes>,
    write_permits: Arc<Semaphore>,
}

pub(crate) struct AdbSession {
    max_remote_data: usize,
    use_checksums: bool,
    closed: AtomicBool,
    next_local_id: AtomicU32,
    streams: Mutex<HashMap<u32, StreamSlot>>,
    last_error: Mutex<Option<AdbError>>,
    outbound_tx: mpsc::Sender<AdbFrame>,
    shutdown_tx: watch::Sender<bool>,
}

impl AdbSession {
    pub(crate) fn spawn(transport: EstablishedTransport) -> Arc<Self> {
        let (outbound_tx, mut outbound_rx) = mpsc::channel::<AdbFrame>(OUTBOUND_QUEUE_CAPACITY);
        let (shutdown_tx, mut writer_stop_rx) = watch::channel(false);
        let mut reader_stop_rx = shutdown_tx.subscribe();

        let use_checksums = transport.use_checksums;
        let max_remote_data = transport.max_remote_data;
        let initial_rx = transport.initial_rx;

        let session = Arc::new(Self {
            max_remote_data,
            use_checksums,
            closed: AtomicBool::new(false),
            next_local_id: AtomicU32::new(1),
            streams: Mutex::new(HashMap::new()),
            last_error: Mutex::new(None),
            outbound_tx,
            shutdown_tx,
        });

        let (mut reader, mut writer) = tokio::io::split(transport.io);

        let writer_session = Arc::clone(&session);
        tokio::spawn(async move {
            let mut encode_buf = BytesMut::with_capacity(8192);
            loop {
                let frame = tokio::select! {
                    biased;
                    changed = writer_stop_rx.changed() => {
                        if changed.is_err() || *writer_stop_rx.borrow() {
                            break;
                        }
                        continue;
                    }
                    maybe_frame = outbound_rx.recv() => {
                        match maybe_frame {
                            Some(f) => f,
                            None => break,
                        }
                    }
                };
                encode_buf.clear();
                if let Err(err) = frame.encode_into(&mut encode_buf, writer_session.use_checksums) {
                    writer_session.fail_and_close(err);
                    break;
                }
                if let Err(io_err) = writer.write_all(&encode_buf).await {
                    writer_session.fail_and_close(AdbError::from(io_err));
                    break;
                }
                if outbound_rx.is_empty() {
                    if let Err(io_err) = writer.flush().await {
                        writer_session.fail_and_close(AdbError::from(io_err));
                        break;
                    }
                }
            }
            let _ = writer.shutdown().await;
        });

        let reader_session = Arc::clone(&session);
        tokio::spawn(async move {
            let mut decoder = AdbFrameDecoder::new();
            let mut rx_buf = if initial_rx.is_empty() {
                BytesMut::with_capacity(64 * 1024)
            } else {
                initial_rx
            };
            let mut chunk = vec![0u8; 32 * 1024];

            loop {
                match decoder.try_decode(&mut rx_buf, reader_session.use_checksums) {
                    Ok(Some(frame)) => {
                        if let Err(err) = reader_session.dispatch_inbound(frame).await {
                            reader_session.fail_and_close(err);
                            break;
                        }
                        continue;
                    }
                    Ok(None) => {}
                    Err(err) => {
                        reader_session.fail_and_close(err);
                        break;
                    }
                }

                let read_res = tokio::select! {
                    biased;
                    changed = reader_stop_rx.changed() => {
                        if changed.is_err() || *reader_stop_rx.borrow() {
                            break;
                        }
                        continue;
                    }
                    res = reader.read(&mut chunk) => res,
                };

                match read_res {
                    Ok(0) => {
                        reader_session.fail_and_close(AdbError::StreamClosed);
                        break;
                    }
                    Ok(n) => {
                        rx_buf.extend_from_slice(&chunk[..n]);
                    }
                    Err(io_err) => {
                        reader_session.fail_and_close(AdbError::from(io_err));
                        break;
                    }
                }
            }
        });

        session
    }

    pub(crate) fn is_alive(&self) -> bool {
        !self.closed.load(Ordering::Acquire)
    }

    pub(crate) fn last_error(&self) -> Option<AdbError> {
        self.last_error.lock().ok().and_then(|g| g.clone())
    }

    pub(crate) fn close(&self) {
        if self.closed.swap(true, Ordering::AcqRel) {
            return;
        }
        let _ = self.shutdown_tx.send(true);
        if let Ok(mut guard) = self.streams.lock() {
            for (_, mut slot) in guard.drain() {
                if let Some(tx) = slot.opened_tx.take() {
                    let _ = tx.send(Err(AdbError::StreamClosed));
                }
                slot.write_permits.close();
            }
        }
    }

    fn fail_and_close(&self, err: AdbError) {
        if let Ok(mut guard) = self.last_error.lock() {
            if guard.is_none() {
                *guard = Some(err.clone());
            }
        }
        if self.closed.swap(true, Ordering::AcqRel) {
            return;
        }
        let _ = self.shutdown_tx.send(true);
        if let Ok(mut guard) = self.streams.lock() {
            for (_, mut slot) in guard.drain() {
                if let Some(tx) = slot.opened_tx.take() {
                    let _ = tx.send(Err(err.clone()));
                }
                slot.write_permits.close();
            }
        }
    }

    async fn dispatch_inbound(&self, frame: AdbFrame) -> Result<(), AdbError> {
        match frame.command {
            CMD_OKAY => {
                let remote_id = frame.arg0;
                let local_id = frame.arg1;
                let mut should_send_clse = None;
                if let Ok(mut guard) = self.streams.lock() {
                    if let Some(slot) = guard.get_mut(&local_id) {
                        if remote_id == 0 || (slot.remote_id != 0 && slot.remote_id != remote_id) {
                            let removed = guard.remove(&local_id);
                            if let Some(mut s) = removed {
                                if let Some(tx) = s.opened_tx.take() {
                                    let _ = tx.send(Err(AdbError::Protocol("mismatched remote stream ID")));
                                }
                                s.write_permits.close();
                            }
                            should_send_clse = Some((local_id, remote_id));
                        } else {
                            if slot.remote_id == 0 {
                                slot.remote_id = remote_id;
                                if let Some(tx) = slot.opened_tx.take() {
                                    let _ = tx.send(Ok(remote_id));
                                }
                            }
                            if slot.write_permits.available_permits() < 8 {
                                slot.write_permits.add_permits(1);
                            }
                        }
                    }
                }
                if let Some((lid, rid)) = should_send_clse {
                    let _ = self
                        .outbound_tx
                        .try_send(AdbFrame::new(CMD_CLSE, lid, rid, Bytes::new()));
                }
                Ok(())
            }
            CMD_WRTE => {
                let remote_id = frame.arg0;
                let local_id = frame.arg1;
                if frame.payload.len() > LOCAL_MAX_DATA {
                    self.remove_and_close_stream(local_id, remote_id);
                    return Ok(());
                }
                let sender = {
                    let guard = self
                        .streams
                        .lock()
                        .map_err(|_| AdbError::Protocol("stream table lock poisoned"))?;
                    match guard.get(&local_id) {
                        Some(slot) if slot.remote_id != 0 && slot.remote_id == remote_id => {
                            Some(slot.incoming_tx.clone())
                        }
                        Some(_) => None,
                        None => return Ok(()),
                    }
                };
                match sender {
                    Some(tx) => {
                        if tx.send(frame.payload).await.is_err() {
                            self.remove_and_close_stream(local_id, remote_id);
                        }
                    }
                    None => {
                        self.remove_and_close_stream(local_id, remote_id);
                    }
                }
                Ok(())
            }
            CMD_CLSE => {
                let local_id = frame.arg1;
                if let Ok(mut guard) = self.streams.lock() {
                    if let Some(mut slot) = guard.remove(&local_id) {
                        if let Some(tx) = slot.opened_tx.take() {
                            let _ = tx.send(Err(AdbError::StreamClosed));
                        }
                        slot.write_permits.close();
                    }
                }
                Ok(())
            }
            CMD_OPEN | CMD_STLS | CMD_AUTH | CMD_CNXN => {
                Err(AdbError::Protocol("unexpected unsolicited ADB control frame"))
            }
            _ => Err(AdbError::Protocol("unknown ADB frame command")),
        }
    }

    fn remove_and_close_stream(&self, local_id: u32, remote_id: u32) {
        if let Ok(mut guard) = self.streams.lock() {
            if let Some(mut slot) = guard.remove(&local_id) {
                if let Some(tx) = slot.opened_tx.take() {
                    let _ = tx.send(Err(AdbError::StreamClosed));
                }
                slot.write_permits.close();
            }
        }
        if self.is_alive() {
            let _ = self
                .outbound_tx
                .try_send(AdbFrame::new(CMD_CLSE, local_id, remote_id, Bytes::new()));
        }
    }

    pub(crate) async fn open_stream(
        self: &Arc<Self>,
        destination: &str,
        open_timeout: Duration,
    ) -> Result<AdbStream, AdbError> {
        if destination.is_empty()
            || destination.len() > MAX_DESTINATION_LEN
            || !destination.bytes().all(|b| (32..=126).contains(&b))
        {
            return Err(AdbError::InvalidInput("invalid ADB stream destination"));
        }
        if !self.is_alive() {
            return Err(self.last_error().unwrap_or(AdbError::StreamClosed));
        }

        let local_id = self.next_local_id.fetch_add(1, Ordering::AcqRel);
        if local_id == 0 {
            self.close();
            return Err(AdbError::Protocol("ADB local stream IDs exhausted"));
        }

        let (opened_tx, opened_rx) = oneshot::channel();
        let (incoming_tx, incoming_rx) = mpsc::channel(STREAM_INCOMING_CAPACITY);
        let write_permits = Arc::new(Semaphore::new(0));

        {
            let mut guard = self
                .streams
                .lock()
                .map_err(|_| AdbError::Protocol("stream table lock poisoned"))?;
            if guard.len() >= MAX_CONCURRENT_STREAMS {
                return Err(AdbError::StreamLimitReached);
            }
            guard.insert(
                local_id,
                StreamSlot {
                    remote_id: 0,
                    opened_tx: Some(opened_tx),
                    incoming_tx,
                    write_permits: Arc::clone(&write_permits),
                },
            );
        }

        let mut payload = Vec::with_capacity(destination.len() + 1);
        payload.extend_from_slice(destination.as_bytes());
        payload.push(0);

        if self
            .outbound_tx
            .send(AdbFrame::new(CMD_OPEN, local_id, 0, Bytes::from(payload)))
            .await
            .is_err()
        {
            self.remove_and_close_stream(local_id, 0);
            return Err(self.last_error().unwrap_or(AdbError::StreamClosed));
        }

        let remote_id = match timeout(open_timeout, opened_rx).await {
            Ok(Ok(Ok(rid))) => rid,
            Ok(Ok(Err(err))) => {
                self.remove_and_close_stream(local_id, 0);
                return Err(err);
            }
            Ok(Err(_)) => {
                self.remove_and_close_stream(local_id, 0);
                return Err(self.last_error().unwrap_or(AdbError::StreamClosed));
            }
            Err(_) => {
                let observed_remote = self
                    .streams
                    .lock()
                    .ok()
                    .and_then(|g| g.get(&local_id).map(|s| s.remote_id))
                    .unwrap_or(0);
                self.remove_and_close_stream(local_id, observed_remote);
                return Err(AdbError::Timeout);
            }
        };

        Ok(AdbStream {
            session: Arc::clone(self),
            local_id,
            remote_id,
            incoming_rx,
            write_permits,
            closed: AtomicBool::new(false),
        })
    }

    pub(crate) async fn exec_shell_v2(
        self: &Arc<Self>,
        command: &str,
        exec_timeout: Duration,
        max_output_bytes: usize,
    ) -> Result<ShellV2Result, AdbError> {
        if command.is_empty() || command.len() > 2_000 {
            return Err(AdbError::InvalidInput("ADB shell command length out of bounds"));
        }
        let destination = format!("shell,v2,raw:{command}");
        timeout(exec_timeout, async {
            let mut stream = self.open_stream(&destination, exec_timeout).await?;
            let mut decoder = ShellV2Decoder::new(max_output_bytes)?;
            while !decoder.has_exited() {
                match stream.read(exec_timeout).await? {
                    Some(bytes) => decoder.feed(&bytes)?,
                    None => {
                        return Err(AdbError::Protocol("ADB shell,v2 closed without EXIT status"));
                    }
                }
            }
            stream.close_gracefully().await;
            decoder.finish()
        })
        .await
        .map_err(|_| AdbError::Timeout)?
    }

    pub(crate) async fn sync_push_file(
        self: &Arc<Self>,
        local_path: &Path,
        remote_path: &str,
        push_timeout: Duration,
    ) -> Result<(), AdbError> {
        let metadata = tokio::fs::metadata(local_path)
            .await
            .map_err(AdbError::from)?;
        if !metadata.is_file() || metadata.len() == 0 || metadata.len() > MAX_SYNC_FILE_BYTES {
            return Err(AdbError::InvalidInput("invalid local binary for ADB sync push"));
        }
        let mtime_secs = metadata
            .modified()
            .ok()
            .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
            .map(|d| d.as_secs().min(u64::from(u32::MAX)) as u32)
            .unwrap_or(0);

        let send_frame = encode_send_frame(remote_path, DEFAULT_DAEMON_SYNC_MODE)?;

        timeout(push_timeout, async {
            let mut stream = self.open_stream("sync:", Duration::from_secs(5)).await?;
            stream.write_all(&send_frame, push_timeout).await?;

            let mut file = tokio::fs::File::open(local_path)
                .await
                .map_err(AdbError::from)?;
            let mut buf = vec![0u8; SYNC_CHUNK_SIZE];
            loop {
                let n = file.read(&mut buf).await.map_err(AdbError::from)?;
                if n == 0 {
                    break;
                }
                let data_frame = encode_data_chunk(&buf[..n])?;
                stream.write_all(&data_frame, push_timeout).await?;
            }

            let done = encode_done_frame(mtime_secs);
            stream.write_all(&done, push_timeout).await?;

            let mut reply_decoder = SyncReplyDecoder::new();
            loop {
                let chunk = stream
                    .read(Duration::from_secs(15))
                    .await?
                    .ok_or(AdbError::Protocol("ADB sync stream ended before OKAY"))?;
                if let Some(reply) = reply_decoder.feed(&chunk)? {
                    stream.close_gracefully().await;
                    return match reply {
                        SyncReply::Okay => Ok(()),
                        SyncReply::Fail(reason) => Err(AdbError::SyncRejected(reason)),
                    };
                }
            }
        })
        .await
        .map_err(|_| AdbError::Timeout)?
    }
}

pub(crate) struct AdbStream {
    session: Arc<AdbSession>,
    local_id: u32,
    remote_id: u32,
    incoming_rx: mpsc::Receiver<Bytes>,
    write_permits: Arc<Semaphore>,
    closed: AtomicBool,
}

impl AdbStream {
    pub(crate) async fn read(&mut self, read_timeout: Duration) -> Result<Option<Bytes>, AdbError> {
        let received = timeout(read_timeout, self.incoming_rx.recv())
            .await
            .map_err(|_| AdbError::Timeout)?;
        let Some(data) = received else {
            return Ok(None);
        };
        if !self.closed.load(Ordering::Acquire) && self.session.is_alive() {
            let _ = self
                .session
                .outbound_tx
                .send(AdbFrame::new(
                    CMD_OKAY,
                    self.local_id,
                    self.remote_id,
                    Bytes::new(),
                ))
                .await;
        }
        Ok(Some(data))
    }

    pub(crate) async fn write_all(
        &mut self,
        data: &[u8],
        write_timeout: Duration,
    ) -> Result<(), AdbError> {
        let mut offset = 0usize;
        while offset < data.len() {
            if self.closed.load(Ordering::Acquire) || !self.session.is_alive() {
                return Err(AdbError::StreamClosed);
            }
            let permit = timeout(write_timeout, self.write_permits.acquire())
                .await
                .map_err(|_| AdbError::Timeout)?
                .map_err(|_| AdbError::StreamClosed)?;
            permit.forget();

            let chunk_len = (data.len() - offset)
                .min(self.session.max_remote_data)
                .min(LOCAL_MAX_DATA);
            let payload = Bytes::copy_from_slice(&data[offset..offset + chunk_len]);
            self.session
                .outbound_tx
                .send(AdbFrame::new(
                    CMD_WRTE,
                    self.local_id,
                    self.remote_id,
                    payload,
                ))
                .await
                .map_err(|_| AdbError::StreamClosed)?;
            offset += chunk_len;
        }
        Ok(())
    }

    pub(crate) async fn close_gracefully(&mut self) {
        if self.closed.swap(true, Ordering::AcqRel) {
            return;
        }
        if let Ok(mut guard) = self.session.streams.lock() {
            guard.remove(&self.local_id);
        }
        if self.session.is_alive() {
            let _ = self
                .session
                .outbound_tx
                .send(AdbFrame::new(
                    CMD_CLSE,
                    self.local_id,
                    self.remote_id,
                    Bytes::new(),
                ))
                .await;
        }
    }
}

impl Drop for AdbStream {
    fn drop(&mut self) {
        if !self.closed.swap(true, Ordering::AcqRel) {
            self.session
                .remove_and_close_stream(self.local_id, self.remote_id);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::adb::shell_v2::{encode_shell_v2_packet, SHELL_V2_ID_EXIT, SHELL_V2_ID_STDOUT};
    use crate::adb::transport::AdbTransportIo;
    use tokio::net::{TcpListener, TcpStream};

    #[tokio::test]
    async fn multiplexes_concurrent_shell_v2_streams_with_burst_backpressure() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();

        let server = tokio::spawn(async move {
            let (mut sock, _) = listener.accept().await.unwrap();
            let mut dec = AdbFrameDecoder::new();
            let mut rx = BytesMut::new();
            let mut tmp = [0u8; 4096];
            let mut next_remote_id = 100u32;

            let mut handled = 0usize;
            while handled < 2 {
                let frame = loop {
                    if let Some(f) = dec.try_decode(&mut rx, false).unwrap() {
                        break f;
                    }
                    let n = sock.read(&mut tmp).await.unwrap();
                    assert!(n > 0);
                    rx.extend_from_slice(&tmp[..n]);
                };
                if frame.command == CMD_OPEN {
                    let local_id = frame.arg0;
                    let remote_id = next_remote_id;
                    next_remote_id += 1;

                    let okay = AdbFrame::new(CMD_OKAY, remote_id, local_id, Bytes::new())
                        .encode(false)
                        .unwrap();
                    sock.write_all(&okay).await.unwrap();

                    for i in 0..8u8 {
                        let msg = format!("line{i}\n");
                        let pkt = encode_shell_v2_packet(SHELL_V2_ID_STDOUT, msg.as_bytes()).unwrap();
                        let wrte = AdbFrame::new(CMD_WRTE, remote_id, local_id, Bytes::from(pkt))
                            .encode(false)
                            .unwrap();
                        sock.write_all(&wrte).await.unwrap();
                    }
                    let exit = encode_shell_v2_packet(SHELL_V2_ID_EXIT, &[0u8]).unwrap();
                    let wrte_exit = AdbFrame::new(CMD_WRTE, remote_id, local_id, Bytes::from(exit))
                        .encode(false)
                        .unwrap();
                    sock.write_all(&wrte_exit).await.unwrap();
                    sock.flush().await.unwrap();
                    handled += 1;
                }
            }
            tokio::time::sleep(Duration::from_millis(100)).await;
        });

        let tcp = TcpStream::connect(addr).await.unwrap();
        let session = AdbSession::spawn(EstablishedTransport {
            io: AdbTransportIo::Plain(tcp),
            initial_rx: BytesMut::new(),
            max_remote_data: 64 * 1024,
            use_checksums: false,
            server_sha256: None,
            is_tls: false,
        });

        let s1 = Arc::clone(&session);
        let s2 = Arc::clone(&session);
        let (r1, r2) = tokio::join!(
            s1.exec_shell_v2("echo a", Duration::from_secs(5), 16_384),
            s2.exec_shell_v2("echo b", Duration::from_secs(5), 16_384),
        );

        let r1 = r1.expect("stream 1");
        let r2 = r2.expect("stream 2");
        assert_eq!(r1.exit_code, 0);
        assert_eq!(r2.exit_code, 0);
        assert!(r1.stdout.contains("line7"));
        assert!(r2.stdout.contains("line7"));

        session.close();
        server.await.unwrap();
    }
}
