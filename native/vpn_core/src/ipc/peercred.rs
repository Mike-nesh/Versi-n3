use crate::ipc::protocol::{MIN_AUTHORIZED_APP_UID, ROOT_UID, SHELL_UID};

#[repr(C)]
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct PeerCredentials {
    pub pid: i32,
    pub uid: u32,
    pub gid: u32,
}

/// Validates that a connecting client socket belongs to the authorized app UID or root.
#[inline]
pub const fn is_client_authorized(peer: PeerCredentials, authorized_app_uid: u32) -> bool {
    authorized_app_uid >= MIN_AUTHORIZED_APP_UID
        && peer.pid > 0
        && (peer.uid == authorized_app_uid || peer.uid == ROOT_UID)
}

/// Validates that the daemon server socket is owned by root (0) or ADB shell (2000).
#[inline]
pub const fn is_daemon_authorized(peer: PeerCredentials) -> bool {
    peer.pid > 0 && (peer.uid == ROOT_UID || peer.uid == SHELL_UID)
}

/// Reads kernel-authenticated `SO_PEERCRED` once on a connected Unix domain socket.
#[cfg(any(target_os = "linux", target_os = "android"))]
pub fn read_peer_credentials(fd: libc::c_int) -> Result<PeerCredentials, i32> {
    if fd < 0 {
        return Err(libc::EBADF);
    }
    let mut cred = libc::ucred {
        pid: 0,
        uid: 0,
        gid: 0,
    };
    let mut len = std::mem::size_of::<libc::ucred>() as libc::socklen_t;
    // SAFETY: `cred` is properly aligned writable memory of `len` bytes for `SO_PEERCRED`.
    let rc = unsafe {
        libc::getsockopt(
            fd,
            libc::SOL_SOCKET,
            libc::SO_PEERCRED,
            (&mut cred as *mut libc::ucred).cast::<libc::c_void>(),
            &mut len,
        )
    };
    if rc != 0 {
        let errno = std::io::Error::last_os_error()
            .raw_os_error()
            .unwrap_or(libc::EINVAL);
        return Err(errno);
    }
    if len as usize != std::mem::size_of::<libc::ucred>() || cred.pid <= 0 {
        return Err(libc::EPERM);
    }
    Ok(PeerCredentials {
        pid: cred.pid,
        uid: cred.uid,
        gid: cred.gid,
    })
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
pub fn read_peer_credentials(_fd: i32) -> Result<PeerCredentials, i32> {
    Err(libc::ENOSYS)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn client_authorization_enforces_app_uid_floor_and_root_override() {
        let app_peer = PeerCredentials {
            pid: 512,
            uid: 10_234,
            gid: 10_234,
        };
        let root_peer = PeerCredentials {
            pid: 1,
            uid: ROOT_UID,
            gid: ROOT_UID,
        };
        let shell_peer = PeerCredentials {
            pid: 777,
            uid: SHELL_UID,
            gid: SHELL_UID,
        };
        let other_app = PeerCredentials {
            pid: 888,
            uid: 10_999,
            gid: 10_999,
        };

        assert!(is_client_authorized(app_peer, 10_234));
        assert!(is_client_authorized(root_peer, 10_234));
        assert!(!is_client_authorized(shell_peer, 10_234));
        assert!(!is_client_authorized(other_app, 10_234));
        assert!(!is_client_authorized(app_peer, 9_999));
        assert!(!is_client_authorized(
            PeerCredentials {
                pid: 0,
                uid: 10_234,
                gid: 10_234
            },
            10_234
        ));
    }

    #[test]
    fn daemon_authorization_accepts_only_root_or_shell() {
        assert!(is_daemon_authorized(PeerCredentials {
            pid: 100,
            uid: ROOT_UID,
            gid: 0
        }));
        assert!(is_daemon_authorized(PeerCredentials {
            pid: 101,
            uid: SHELL_UID,
            gid: 2_000
        }));
        assert!(!is_daemon_authorized(PeerCredentials {
            pid: 102,
            uid: 10_123,
            gid: 10_123
        }));
        assert!(!is_daemon_authorized(PeerCredentials {
            pid: -1,
            uid: ROOT_UID,
            gid: 0
        }));
    }
}
