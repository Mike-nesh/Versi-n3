use crate::adb::error::AdbError;
use crate::adb::session::AdbSession;
use crate::ipc::client::{probe_master_daemon, DaemonProbeOwner};
use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

const SUPPORTED_DAEMON_ABIS: &[&str] = &["arm64-v8a", "armeabi-v7a", "x86_64", "x86"];
const READY_POLL_ATTEMPTS: usize = 12;
const READY_POLL_INTERVAL: Duration = Duration::from_millis(250);

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum DaemonOwnerState {
    Absent,
    Shell(String),
    Root(String),
    AccessDenied,
    Unverified,
}

/// Probes `@gamebooster_master_v1_<client_uid>` directly via Rust `ipc::client` (`SO_PEERCRED` + framing).
pub(crate) fn probe_daemon_status(client_uid: u32) -> DaemonOwnerState {
    let outcome = probe_master_daemon(client_uid);
    match outcome.owner {
        DaemonProbeOwner::Absent => DaemonOwnerState::Absent,
        DaemonProbeOwner::Shell => DaemonOwnerState::Shell(outcome.status),
        DaemonProbeOwner::Root => DaemonOwnerState::Root(outcome.status),
        DaemonProbeOwner::AccessDenied => DaemonOwnerState::AccessDenied,
        DaemonProbeOwner::Unverified => DaemonOwnerState::Unverified,
    }
}

/// Deploys (when needed), verifies SHA-256, launches detached as `UID 2000`, and confirms
/// readiness of `gb_masterd` over the already-authenticated persistent ADB session.
pub(crate) async fn deploy_and_start_daemon_via_adb(
    session: &Arc<AdbSession>,
    local_binary: &Path,
    abi: &str,
    expected_sha256: &str,
    in_native_lib_dir: bool,
    client_uid: u32,
) -> Result<String, AdbError> {
    if client_uid < 10_000 {
        return Err(AdbError::InvalidInput("invalid Android application UID"));
    }
    if !SUPPORTED_DAEMON_ABIS.contains(&abi) {
        return Err(AdbError::InvalidInput("unsupported daemon ABI"));
    }
    if expected_sha256.len() != 64 || !expected_sha256.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(AdbError::InvalidInput("invalid daemon SHA-256 digest"));
    }

    if let Some(status) = check_existing_shell_daemon(client_uid)? {
        return Ok(status);
    }

    let id_res = session
        .exec_shell_v2("id -u", Duration::from_secs(5), 256)
        .await?;
    if id_res.exit_code != 0 || id_res.stdout.trim() != "2000" {
        return Err(AdbError::AuthRejected);
    }

    let native_candidate = if in_native_lib_dir {
        local_binary.to_str()
    } else {
        None
    };

    let launch_target = if let Some(candidate) = native_candidate {
        let check_cmd = format!("sha256sum {}", shell_quote(candidate));
        let check = session
            .exec_shell_v2(&check_cmd, Duration::from_secs(10), 4_096)
            .await?;
        if check.exit_code == 0 && matches_sha256_output(&check.stdout, expected_sha256, candidate) {
            candidate.to_string()
        } else {
            stage_and_verify_via_sync(session, local_binary, abi, expected_sha256, client_uid)
                .await?
        }
    } else {
        stage_and_verify_via_sync(session, local_binary, abi, expected_sha256, client_uid).await?
    };

    if let Some(status) = check_existing_shell_daemon(client_uid)? {
        return Ok(status);
    }

    let quoted_target = shell_quote(&launch_target);
    let launch_cmd = format!(
        "(nohup {quoted_target} --client-uid {client_uid} </dev/null >/dev/null 2>&1 || \
         {quoted_target} --client-uid {client_uid} </dev/null >/dev/null 2>&1) &"
    );
    let started = session
        .exec_shell_v2(&launch_cmd, Duration::from_secs(10), 4_096)
        .await?;
    if started.exit_code != 0 {
        return Err(AdbError::DaemonError(
            "shell did not launch gb_masterd".to_string(),
        ));
    }

    for _ in 0..READY_POLL_ATTEMPTS {
        tokio::time::sleep(READY_POLL_INTERVAL).await;
        match probe_daemon_status(client_uid) {
            DaemonOwnerState::Shell(status) => return Ok(status),
            DaemonOwnerState::Absent => continue,
            DaemonOwnerState::Root(_) => {
                return Err(AdbError::DaemonError(
                    "existing daemon reports ROOT instead of shell 2000".to_string(),
                ));
            }
            DaemonOwnerState::AccessDenied => {
                return Err(AdbError::DaemonError(
                    "SELinux/Android denied access to daemon socket".to_string(),
                ));
            }
            DaemonOwnerState::Unverified => {
                return Err(AdbError::DaemonError(
                    "daemon responded with unverified identity".to_string(),
                ));
            }
        }
    }

    Err(AdbError::DaemonError(
        "ADB daemon did not confirm its identity on the authorized socket".to_string(),
    ))
}

async fn stage_and_verify_via_sync(
    session: &Arc<AdbSession>,
    local_binary: &Path,
    abi: &str,
    expected_sha256: &str,
    client_uid: u32,
) -> Result<String, AdbError> {
    let dir = format!("/data/local/tmp/gamebooster_adb_{client_uid}");
    let executable = format!("{dir}/gb_masterd_{abi}");
    let pending = format!("{dir}/.gb_masterd_{}.pending", &expected_sha256[..16]);

    let quoted_dir = shell_quote(&dir);
    let prep_cmd = format!(
        "umask 077 && test ! -L {quoted_dir} && mkdir -p {quoted_dir} && chmod 700 {quoted_dir}"
    );
    let prepared = session
        .exec_shell_v2(&prep_cmd, Duration::from_secs(10), 4_096)
        .await?;
    if prepared.exit_code != 0 {
        return Err(AdbError::DaemonError(
            "shell could not prepare private staging directory".to_string(),
        ));
    }

    session
        .sync_push_file(local_binary, &pending, Duration::from_secs(30))
        .await?;

    let quoted_pending = shell_quote(&pending);
    let stage_cmd = format!("chmod 700 {quoted_pending} && sha256sum {quoted_pending}");
    let staged = session
        .exec_shell_v2(&stage_cmd, Duration::from_secs(10), 4_096)
        .await?;
    if staged.exit_code != 0 || !matches_sha256_output(&staged.stdout, expected_sha256, &pending) {
        return Err(AdbError::DaemonError(
            "ADB sync transfer failed SHA-256 verification".to_string(),
        ));
    }

    let quoted_exec = shell_quote(&executable);
    let install_cmd = format!(
        "mv -f {quoted_pending} {quoted_exec} && chmod 700 {quoted_exec} && sha256sum {quoted_exec}"
    );
    let installed = session
        .exec_shell_v2(&install_cmd, Duration::from_secs(10), 4_096)
        .await?;
    if installed.exit_code != 0
        || !matches_sha256_output(&installed.stdout, expected_sha256, &executable)
    {
        return Err(AdbError::DaemonError(
            "could not verify installed daemon binary".to_string(),
        ));
    }

    Ok(executable)
}

fn check_existing_shell_daemon(client_uid: u32) -> Result<Option<String>, AdbError> {
    match probe_daemon_status(client_uid) {
        DaemonOwnerState::Absent => Ok(None),
        DaemonOwnerState::Shell(status) => Ok(Some(status)),
        DaemonOwnerState::Root(_) => Err(AdbError::DaemonError(
            "existing daemon runs as ROOT and cannot be attributed as ADB shell daemon".to_string(),
        )),
        DaemonOwnerState::AccessDenied => Err(AdbError::DaemonError(
            "SELinux/Android denied access to daemon socket".to_string(),
        )),
        DaemonOwnerState::Unverified => Err(AdbError::DaemonError(
            "existing daemon failed identity verification".to_string(),
        )),
    }
}

pub(crate) fn matches_sha256_output(output: &str, expected_hex: &str, path: &str) -> bool {
    let Some(line) = output.trim().lines().last().map(str::trim) else {
        return false;
    };
    if line.len() < 65 {
        return false;
    }
    let (digest, rest) = line.split_at(64);
    let clean_path = rest.trim_start().strip_prefix('*').unwrap_or(rest.trim_start());
    digest.eq_ignore_ascii_case(expected_hex) && clean_path == path
}

pub(crate) fn shell_quote(value: &str) -> String {
    let mut quoted = String::with_capacity(value.len() + 2);
    quoted.push('\'');
    for ch in value.chars() {
        if ch == '\'' {
            quoted.push_str("'\\''");
        } else {
            quoted.push(ch);
        }
    }
    quoted.push('\'');
    quoted
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_sha256sum_output_and_quoting() {
        let hex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        let path = "/data/local/tmp/gamebooster_adb_10123/gb_masterd_arm64-v8a";
        assert!(matches_sha256_output(&format!("{hex}  {path}\n"), hex, path));
        assert!(matches_sha256_output(&format!("{hex} *{path}\n"), hex, path));
        assert!(!matches_sha256_output(&format!("{hex}  /tmp/other\n"), hex, path));
        assert_eq!(shell_quote("a'b"), "'a'\\''b'");
    }
}
