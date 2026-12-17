//! Credential storage port for torrent client passwords.
//!
//! The repository already protects secrets with Windows DPAPI (`commands::secrets`).
//! The `keyring` crate is not present in the offline dependency graph, so the concrete
//! store below is an encrypted-at-rest file fallback backed by the same DPAPI layer.
//! It sits behind [`CredentialStore`] so an OS keyring implementation can replace it
//! without touching callers or persisted settings.

use std::collections::BTreeMap;
use std::fmt;
use std::fs;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use thiserror::Error;

use crate::commands::secrets::{protect_secret_bytes, unprotect_secret_bytes};

pub const UTORRENT_SERVICE: &str = "nexo.desktop.utorrent";

const FILE_MAGIC: &[u8] = b"NEXO-CREDENTIALS-V1\n";
const MAX_KEY_BYTES: usize = 256;
const MAX_PASSWORD_BYTES: usize = 4096;

#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum CredentialError {
    #[error("credential storage is unavailable: {0}")]
    Unavailable(String),

    #[error("credential storage I/O failed: {0}")]
    Io(String),

    #[error("stored credentials could not be decrypted or are corrupt: {0}")]
    Corrupt(String),

    #[error("invalid credential key or value: {0}")]
    InvalidInput(String),
}

/// Port for storing torrent client passwords outside plain `app_settings`.
pub trait CredentialStore: Send + Sync {
    fn save_password(
        &self,
        service: &str,
        account: &str,
        password: &str,
    ) -> Result<(), CredentialError>;

    fn load_password(
        &self,
        service: &str,
        account: &str,
    ) -> Result<Option<String>, CredentialError>;

    fn delete_password(&self, service: &str, account: &str) -> Result<(), CredentialError>;
}

#[derive(Serialize, Deserialize, Default)]
struct Vault {
    services: BTreeMap<String, BTreeMap<String, String>>,
}

/// DPAPI-encrypted-at-rest credential store. On Windows the ciphertext is bound to
/// the current user's logon credentials; on other platforms DPAPI is unavailable
/// and operations fail closed with [`CredentialError::Unavailable`].
pub struct DpapiFileCredentialStore {
    path: PathBuf,
}

impl DpapiFileCredentialStore {
    pub fn new(path: impl Into<PathBuf>) -> Self {
        Self { path: path.into() }
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    fn read_vault(&self) -> Result<Vault, CredentialError> {
        let bytes = match fs::read(&self.path) {
            Ok(bytes) => bytes,
            Err(err) if err.kind() == std::io::ErrorKind::NotFound => return Ok(Vault::default()),
            Err(err) => return Err(CredentialError::Io(err.kind().to_string())),
        };
        let cipher = bytes.strip_prefix(FILE_MAGIC).ok_or_else(|| {
            CredentialError::Corrupt("credential file header is invalid".to_string())
        })?;
        if cipher.is_empty() {
            return Err(CredentialError::Corrupt("credential file is truncated".to_string()));
        }
        let plain = unprotect_secret_bytes(cipher).map_err(classify_crypto_error)?;
        serde_json::from_slice(&plain)
            .map_err(|_| CredentialError::Corrupt("credential vault is not valid JSON".to_string()))
    }

    fn write_vault(&self, vault: &Vault) -> Result<(), CredentialError> {
        let plain = serde_json::to_vec(vault).map_err(|_| {
            CredentialError::Corrupt("could not serialize credential vault".to_string())
        })?;
        let cipher = protect_secret_bytes(&plain).map_err(classify_crypto_error)?;
        if let Some(parent) = self.path.parent() {
            if !parent.as_os_str().is_empty() {
                fs::create_dir_all(parent)
                    .map_err(|err| CredentialError::Io(err.kind().to_string()))?;
            }
        }
        let mut payload = Vec::with_capacity(FILE_MAGIC.len() + cipher.len());
        payload.extend_from_slice(FILE_MAGIC);
        payload.extend_from_slice(&cipher);
        let temp_path = temp_path_for(&self.path);
        fs::write(&temp_path, payload)
            .map_err(|err| CredentialError::Io(err.kind().to_string()))?;
        if fs::rename(&temp_path, &self.path).is_err() {
            let _ = fs::remove_file(&temp_path);
            return Err(CredentialError::Io("could not replace credential file".to_string()));
        }
        Ok(())
    }
}

impl fmt::Debug for DpapiFileCredentialStore {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("DpapiFileCredentialStore").field("path", &self.path).finish()
    }
}

impl CredentialStore for DpapiFileCredentialStore {
    fn save_password(
        &self,
        service: &str,
        account: &str,
        password: &str,
    ) -> Result<(), CredentialError> {
        validate_key("service", service)?;
        validate_key("account", account)?;
        if password.len() > MAX_PASSWORD_BYTES {
            return Err(CredentialError::InvalidInput("password is too long".to_string()));
        }
        let mut vault = self.read_vault()?;
        vault
            .services
            .entry(service.to_string())
            .or_default()
            .insert(account.to_string(), password.to_string());
        self.write_vault(&vault)
    }

    fn load_password(
        &self,
        service: &str,
        account: &str,
    ) -> Result<Option<String>, CredentialError> {
        validate_key("service", service)?;
        validate_key("account", account)?;
        let vault = self.read_vault()?;
        Ok(vault.services.get(service).and_then(|accounts| accounts.get(account)).cloned())
    }

    fn delete_password(&self, service: &str, account: &str) -> Result<(), CredentialError> {
        validate_key("service", service)?;
        validate_key("account", account)?;
        let mut vault = self.read_vault()?;
        let Some(accounts) = vault.services.get_mut(service) else {
            return Ok(());
        };
        if accounts.remove(account).is_none() {
            return Ok(());
        }
        if accounts.is_empty() {
            vault.services.remove(service);
        }
        self.write_vault(&vault)
    }
}

fn validate_key(label: &str, value: &str) -> Result<(), CredentialError> {
    if value.is_empty() {
        return Err(CredentialError::InvalidInput(format!("{label} must not be empty")));
    }
    if value.len() > MAX_KEY_BYTES {
        return Err(CredentialError::InvalidInput(format!("{label} is too long")));
    }
    if value.bytes().any(|byte| byte.is_ascii_control()) {
        return Err(CredentialError::InvalidInput(format!(
            "{label} must not contain control characters"
        )));
    }
    Ok(())
}

fn classify_crypto_error(error: crate::error::AppError) -> CredentialError {
    let message = error.to_string();
    if message.contains("requires Windows DPAPI") {
        CredentialError::Unavailable(message)
    } else {
        CredentialError::Corrupt(message)
    }
}

fn temp_path_for(path: &Path) -> PathBuf {
    let mut name = path.file_name().map(|name| name.to_os_string()).unwrap_or_default();
    name.push(format!(".tmp.{}", std::process::id()));
    path.with_file_name(name)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_invalid_keys_before_touching_disk() {
        let dir = tempfile::tempdir().unwrap();
        let store = DpapiFileCredentialStore::new(dir.path().join("creds.bin"));
        assert!(matches!(
            store.save_password("", "user", "pass"),
            Err(CredentialError::InvalidInput(_))
        ));
        assert!(matches!(
            store.load_password("svc", "bad\naccount"),
            Err(CredentialError::InvalidInput(_))
        ));
    }

    #[test]
    fn missing_file_loads_as_none() {
        let dir = tempfile::tempdir().unwrap();
        let store = DpapiFileCredentialStore::new(dir.path().join("missing.bin"));
        #[cfg(not(windows))]
        assert!(matches!(store.load_password(UTORRENT_SERVICE, "admin"), Ok(None)));
        #[cfg(windows)]
        assert_eq!(store.load_password(UTORRENT_SERVICE, "admin").unwrap(), None);
    }

    #[cfg(windows)]
    #[test]
    fn round_trips_and_deletes_encrypted_passwords() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("nested").join("credentials.bin");
        let store = DpapiFileCredentialStore::new(&path);
        store.save_password(UTORRENT_SERVICE, "admin", "s3cret-pass").unwrap();
        store.save_password(UTORRENT_SERVICE, "blank", "").unwrap();

        let raw = fs::read(&path).unwrap();
        assert!(!raw.windows("s3cret-pass".len()).any(|part| part == b"s3cret-pass"));
        assert_eq!(
            store.load_password(UTORRENT_SERVICE, "admin").unwrap().as_deref(),
            Some("s3cret-pass")
        );
        assert_eq!(store.load_password(UTORRENT_SERVICE, "blank").unwrap().as_deref(), Some(""));
        assert_eq!(store.load_password(UTORRENT_SERVICE, "other").unwrap(), None);

        store.delete_password(UTORRENT_SERVICE, "admin").unwrap();
        assert_eq!(store.load_password(UTORRENT_SERVICE, "admin").unwrap(), None);
        assert!(store.load_password(UTORRENT_SERVICE, "blank").unwrap().is_some());
    }

    #[cfg(windows)]
    #[test]
    fn corrupt_file_is_reported_not_ignored() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("credentials.bin");
        fs::write(&path, b"not our vault").unwrap();
        let store = DpapiFileCredentialStore::new(&path);
        assert!(matches!(
            store.load_password(UTORRENT_SERVICE, "admin"),
            Err(CredentialError::Corrupt(_))
        ));
    }
}
