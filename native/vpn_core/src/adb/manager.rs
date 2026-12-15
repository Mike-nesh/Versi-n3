use crate::adb::daemon_ops::{deploy_and_start_daemon_via_adb, probe_daemon_status, DaemonOwnerState};
use crate::adb::error::AdbError;
use crate::adb::identity::{AdbIdentityVault, MIN_ADB_PORT, VAULT_KEK_LEN};
use crate::adb::pairing::{pair_wireless_adb, DEFAULT_PAIRING_TIMEOUT};
use crate::adb::session::AdbSession;
use crate::adb::shell_v2::ShellV2Result;
use crate::adb::transport::{connect_legacy_rsa, connect_paired_tls, DEFAULT_CONNECT_TIMEOUT};
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::runtime::{Builder as RuntimeBuilder, Runtime};
use tokio::sync::{Mutex as AsyncMutex, RwLock};
use zeroize::Zeroizing;

pub(crate) const BLOCKER_NONE: u8 = 0;
pub(crate) const BLOCKER_NO_PAIRING: u8 = 1;
pub(crate) const BLOCKER_ENROLLMENT_EXPIRED: u8 = 2;

const MIN_PAIR_INTERVAL: Duration = Duration::from_millis(1_500);
const SHELL_PROOF_TIMEOUT: Duration = Duration::from_secs(5);

struct ActiveSession {
    session: Arc<AdbSession>,
    port: u16,
    generation: u64,
    is_tls: bool,
}

/// Top-level native ADB wireless tunnel manager.
/// Owns the encrypted RSA/X.509 identity vault, a single persistent multiplexed ADB session
/// with isolated pairing vs. transport locks, and a shared multi-threaded Tokio runtime.
pub(crate) struct AdbEngine {
    vault: Mutex<AdbIdentityVault>,
    pairing_lock: AsyncMutex<()>,
    connect_lock: AsyncMutex<()>,
    last_pair_attempt: Mutex<Option<Instant>>,
    active: RwLock<Option<ActiveSession>>,
    generation_seq: AtomicU64,
    runtime: Runtime,
}

impl AdbEngine {
    pub(crate) fn open(
        vault_path: impl AsRef<Path>,
        kek: &[u8; VAULT_KEK_LEN],
    ) -> Result<Self, AdbError> {
        let vault = AdbIdentityVault::open_or_create(vault_path, kek)?;
        let runtime = RuntimeBuilder::new_multi_thread()
            .worker_threads(2)
            .thread_name("gb-adb-rt")
            .enable_all()
            .build()
            .map_err(|err| AdbError::Io(err.to_string()))?;

        Ok(Self {
            vault: Mutex::new(vault),
            pairing_lock: AsyncMutex::new(()),
            connect_lock: AsyncMutex::new(()),
            last_pair_attempt: Mutex::new(None),
            active: RwLock::new(None),
            generation_seq: AtomicU64::new(0),
            runtime,
        })
    }

    pub(crate) fn has_saved_pairing(&self) -> bool {
        self.vault
            .lock()
            .map(|v| v.paired_guid().is_some())
            .unwrap_or(false)
    }

    pub(crate) fn connection_blocker(&self, now_wall_ms: i64, boot_count: i32) -> u8 {
        let Ok(mut vault) = self.vault.lock() else {
            return BLOCKER_NO_PAIRING;
        };
        if vault.paired_guid().is_none() {
            return BLOCKER_NO_PAIRING;
        }
        if vault.pinned_server_sha256().is_some() {
            return BLOCKER_NONE;
        }
        if vault
            .is_enrollment_window_open(now_wall_ms, boot_count)
            .unwrap_or(false)
        {
            BLOCKER_NONE
        } else {
            BLOCKER_ENROLLMENT_EXPIRED
        }
    }

    pub(crate) fn can_auto_reconnect(&self, now_wall_ms: i64, boot_count: i32) -> bool {
        self.connection_blocker(now_wall_ms, boot_count) == BLOCKER_NONE
    }

    pub(crate) fn last_verified_port(&self) -> Option<u16> {
        self.vault.lock().ok().and_then(|v| v.last_verified_port())
    }

    pub(crate) fn is_connected(&self) -> bool {
        self.runtime.block_on(async {
            let guard = self.active.read().await;
            guard.as_ref().is_some_and(|a| a.session.is_alive())
        })
    }

    pub(crate) fn active_port(&self) -> Option<u16> {
        self.runtime.block_on(async {
            let guard = self.active.read().await;
            guard
                .as_ref()
                .filter(|a| a.session.is_alive())
                .map(|a| a.port)
        })
    }

    pub(crate) fn active_generation(&self) -> u64 {
        self.runtime.block_on(async {
            let guard = self.active.read().await;
            guard
                .as_ref()
                .filter(|a| a.session.is_alive())
                .map(|a| a.generation)
                .unwrap_or(0)
        })
    }

    pub(crate) fn active_is_tls(&self) -> bool {
        self.runtime.block_on(async {
            let guard = self.active.read().await;
            guard
                .as_ref()
                .filter(|a| a.session.is_alive())
                .map(|a| a.is_tls)
                .unwrap_or(false)
        })
    }

    pub(crate) fn pair(
        &self,
        port: u16,
        six_digit_code: &str,
        now_wall_ms: i64,
        boot_count: i32,
    ) -> Result<String, AdbError> {
        if port < MIN_ADB_PORT {
            return Err(AdbError::InvalidInput("pairing port must be >= 1024"));
        }
        self.runtime.block_on(async {
            let _pair_guard = self.pairing_lock.lock().await;

            {
                let mut rate_guard = self
                    .last_pair_attempt
                    .lock()
                    .map_err(|_| AdbError::Protocol("rate limit lock poisoned"))?;
                let now = Instant::now();
                if let Some(prev) = *rate_guard {
                    if now.duration_since(prev) < MIN_PAIR_INTERVAL {
                        return Err(AdbError::RateLimited);
                    }
                }
                *rate_guard = Some(now);
            }

            let (cert_der, pkcs8_der, pub_cstr) = {
                let mut vault = self
                    .vault
                    .lock()
                    .map_err(|_| AdbError::VaultCrypto("vault lock poisoned"))?;
                let _ = vault.clear_enrollment_window();
                (
                    vault.cert_der().to_vec(),
                    Zeroizing::new(vault.pkcs8_der().to_vec()),
                    vault.public_key_cstr()?,
                )
            };

            let guid = pair_wireless_adb(
                port,
                six_digit_code,
                &cert_der,
                pkcs8_der.as_slice(),
                &pub_cstr,
                DEFAULT_PAIRING_TIMEOUT,
            )
            .await?;

            {
                let mut vault = self
                    .vault
                    .lock()
                    .map_err(|_| AdbError::VaultCrypto("vault lock poisoned"))?;
                vault.complete_pairing(&guid, now_wall_ms, boot_count)?;
            }

            Ok(guid)
        })
    }

    pub(crate) fn connect_tls(
        &self,
        port: u16,
        now_wall_ms: i64,
        boot_count: i32,
    ) -> Result<u64, AdbError> {
        if port < MIN_ADB_PORT {
            return Err(AdbError::InvalidInput("connect port must be >= 1024"));
        }
        self.runtime.block_on(async {
            let _conn_guard = self.connect_lock.lock().await;

            if let Some(existing) = self.current_live_session().await {
                if existing.is_tls && existing.port == port {
                    if verify_shell_uid(&existing.session).await.is_ok() {
                        return Ok(existing.generation);
                    }
                    existing.session.close();
                }
            }

            let (cert_der, pkcs8_der, pin, enrolling) = {
                let mut vault = self
                    .vault
                    .lock()
                    .map_err(|_| AdbError::VaultCrypto("vault lock poisoned"))?;
                if vault.paired_guid().is_none() {
                    return Err(AdbError::PairingRequired);
                }
                let pin = vault.pinned_server_sha256();
                let enrolling = if pin.is_none() {
                    vault.is_enrollment_window_open(now_wall_ms, boot_count)?
                } else {
                    false
                };
                if pin.is_none() && !enrolling {
                    return Err(AdbError::EnrollmentExpired);
                }
                (
                    vault.cert_der().to_vec(),
                    Zeroizing::new(vault.pkcs8_der().to_vec()),
                    pin,
                    enrolling,
                )
            };

            let established = connect_paired_tls(
                port,
                &cert_der,
                pkcs8_der.as_slice(),
                pin,
                DEFAULT_CONNECT_TIMEOUT,
            )
            .await?;
            let server_fp = established
                .server_sha256
                .ok_or_else(|| AdbError::TlsHandshake("missing ADB server fingerprint".to_string()))?;

            let session = AdbSession::spawn(established);
            if let Err(err) = verify_shell_uid(&session).await {
                session.close();
                return Err(err);
            }

            {
                let mut vault = self
                    .vault
                    .lock()
                    .map_err(|_| AdbError::VaultCrypto("vault lock poisoned"))?;
                if enrolling {
                    vault.pin_verified_server(server_fp)?;
                }
                vault.remember_verified_port(port)?;
            }

            let generation = self.install_active_session(session, port, true).await;
            Ok(generation)
        })
    }

    pub(crate) fn connect_legacy(&self, port: u16) -> Result<u64, AdbError> {
        if port < MIN_ADB_PORT {
            return Err(AdbError::InvalidInput("legacy connect port must be >= 1024"));
        }
        self.runtime.block_on(async {
            let _conn_guard = self.connect_lock.lock().await;

            if let Some(existing) = self.current_live_session().await {
                if !existing.is_tls && existing.port == port {
                    if verify_shell_uid(&existing.session).await.is_ok() {
                        return Ok(existing.generation);
                    }
                    existing.session.close();
                }
            }

            let pub_cstr = {
                let vault = self
                    .vault
                    .lock()
                    .map_err(|_| AdbError::VaultCrypto("vault lock poisoned"))?;
                vault.public_key_cstr()?
            };

            let established = connect_legacy_rsa(
                port,
                |token| {
                    let vault = self
                        .vault
                        .lock()
                        .map_err(|_| AdbError::VaultCrypto("vault lock poisoned"))?;
                    vault.sign_legacy_auth_token(token)
                },
                &pub_cstr,
                DEFAULT_CONNECT_TIMEOUT,
            )
            .await?;

            let session = AdbSession::spawn(established);
            if let Err(err) = verify_shell_uid(&session).await {
                session.close();
                return Err(err);
            }

            let generation = self.install_active_session(session, port, false).await;
            Ok(generation)
        })
    }

    pub(crate) fn verify_connection(&self) -> Result<bool, AdbError> {
        self.runtime.block_on(async {
            let Some(active) = self.current_live_session().await else {
                return Ok(false);
            };
            match verify_shell_uid(&active.session).await {
                Ok(()) => Ok(true),
                Err(AdbError::AuthRejected) => {
                    self.clear_active_session().await;
                    Err(AdbError::AuthRejected)
                }
                Err(_) => {
                    self.clear_active_session().await;
                    Ok(false)
                }
            }
        })
    }

    pub(crate) fn exec_shell(
        &self,
        command: &str,
        timeout_ms: u64,
        max_output_bytes: usize,
    ) -> Result<ShellV2Result, AdbError> {
        if !(250..=120_000).contains(&timeout_ms) {
            return Err(AdbError::InvalidInput("shell timeout out of bounds"));
        }
        self.runtime.block_on(async {
            let active = self
                .current_live_session()
                .await
                .ok_or(AdbError::StreamClosed)?;
            let res = active
                .session
                .exec_shell_v2(command, Duration::from_millis(timeout_ms), max_output_bytes)
                .await;
            if let Err(AdbError::StreamClosed) = &res {
                if !active.session.is_alive() {
                    self.clear_active_session().await;
                }
            }
            res
        })
    }

    pub(crate) fn deploy_and_start_daemon(
        &self,
        local_binary: &Path,
        abi: &str,
        expected_sha256: &str,
        in_native_lib_dir: bool,
        client_uid: u32,
    ) -> Result<String, AdbError> {
        self.runtime.block_on(async {
            let active = self
                .current_live_session()
                .await
                .ok_or(AdbError::StreamClosed)?;
            deploy_and_start_daemon_via_adb(
                &active.session,
                local_binary,
                abi,
                expected_sha256,
                in_native_lib_dir,
                client_uid,
            )
            .await
        })
    }

    pub(crate) fn probe_daemon(&self, client_uid: u32) -> DaemonOwnerState {
        probe_daemon_status(client_uid)
    }

    pub(crate) fn disconnect(&self) {
        self.runtime.block_on(async {
            self.clear_active_session().await;
        });
    }

    async fn current_live_session(&self) -> Option<ActiveSession> {
        let guard = self.active.read().await;
        guard
            .as_ref()
            .filter(|a| a.session.is_alive())
            .map(|a| ActiveSession {
                session: Arc::clone(&a.session),
                port: a.port,
                generation: a.generation,
                is_tls: a.is_tls,
            })
    }

    async fn install_active_session(
        &self,
        session: Arc<AdbSession>,
        port: u16,
        is_tls: bool,
    ) -> u64 {
        let generation = self.generation_seq.fetch_add(1, Ordering::AcqRel) + 1;
        let mut guard = self.active.write().await;
        if let Some(previous) = guard.replace(ActiveSession {
            session,
            port,
            generation,
            is_tls,
        }) {
            previous.session.close();
        }
        generation
    }

    async fn clear_active_session(&self) {
        let mut guard = self.active.write().await;
        if let Some(previous) = guard.take() {
            previous.session.close();
        }
    }
}

impl Drop for AdbEngine {
    fn drop(&mut self) {
        if let Ok(mut guard) = self.active.try_write() {
            if let Some(previous) = guard.take() {
                previous.session.close();
            }
        }
    }
}

async fn verify_shell_uid(session: &Arc<AdbSession>) -> Result<(), AdbError> {
    let proof = session
        .exec_shell_v2("id -u", SHELL_PROOF_TIMEOUT, 256)
        .await?;
    if proof.exit_code == 0 && proof.stdout.trim() == "2000" {
        Ok(())
    } else {
        Err(AdbError::AuthRejected)
    }
}
