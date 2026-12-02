use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use zeroize::Zeroize;

use crate::{Bookmark, Preferences};

const CONFIG_JSON: &str = include_str!("../firebase-config.json");
const KEYRING_SERVICE: &str = "nagi-browser-firebase";
const KEYRING_ACCOUNT: &str = "refresh-token";

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Config {
    api_key: String,
    project_id: String,
    app_id: String,
}

impl Config {
    pub fn load() -> Result<Self, String> {
        let config: Self = serde_json::from_str(CONFIG_JSON)
            .map_err(|_| "Firebase configuration is invalid.".to_owned())?;
        if config.api_key.trim().is_empty()
            || config.project_id.trim().is_empty()
            || config.app_id.trim().is_empty()
        {
            return Err("Firebase is not configured for this build.".to_owned());
        }
        Ok(config)
    }
}

pub struct Session {
    pub uid: String,
    pub email: String,
    id_token: String,
    pub refresh_token: String,
}

pub fn clone_session_for_task(session: &Session) -> Session {
    clone_session(session)
}

#[derive(Clone, Serialize, Deserialize)]
pub struct Snapshot {
    pub bookmarks: Vec<Bookmark>,
    pub preferences: Preferences,
}

#[derive(Deserialize)]
struct AuthReply {
    #[serde(rename = "localId", default)]
    uid: String,
    #[serde(default)]
    email: String,
    #[serde(rename = "idToken", default)]
    id_token: String,
    #[serde(rename = "refreshToken", default)]
    refresh_token: String,
    #[serde(rename = "user_id", default)]
    refreshed_uid: String,
    #[serde(rename = "id_token", default)]
    refreshed_id_token: String,
    #[serde(rename = "refresh_token", default)]
    refreshed_refresh_token: String,
}

impl AuthReply {
    fn into_session(self) -> Result<Session, String> {
        let uid = if self.uid.is_empty() {
            self.refreshed_uid
        } else {
            self.uid
        };
        let id_token = if self.id_token.is_empty() {
            self.refreshed_id_token
        } else {
            self.id_token
        };
        let refresh_token = if self.refresh_token.is_empty() {
            self.refreshed_refresh_token
        } else {
            self.refresh_token
        };
        if uid.is_empty() || id_token.is_empty() || refresh_token.is_empty() {
            return Err("Firebase returned an incomplete sign-in response.".to_owned());
        }
        Ok(Session {
            uid,
            email: self.email,
            id_token,
            refresh_token,
        })
    }
}

pub fn sign_up(email: &str, password: &mut String) -> Result<Session, String> {
    let result = Config::load().and_then(|config| {
        post_auth(
            &config,
            "accounts:signUp",
            &json!({"email": email, "password": password, "returnSecureToken": true}),
        )
    });
    password.zeroize();
    parse_auth_reply(result?)
}

pub fn sign_in(email: &str, password: &mut String) -> Result<Session, String> {
    let result = Config::load().and_then(|config| {
        post_auth(
            &config,
            "accounts:signInWithPassword",
            &json!({"email": email, "password": password, "returnSecureToken": true}),
        )
    });
    password.zeroize();
    parse_auth_reply(result?)
}

pub fn send_password_reset(email: &str) -> Result<(), String> {
    let config = Config::load()?;
    post_auth(
        &config,
        "accounts:sendOobCode",
        &json!({
            "requestType": "PASSWORD_RESET",
            "email": email,
        }),
    )?;
    Ok(())
}

pub fn store_refresh_token(token: &str) -> Result<(), String> {
    let entry = keyring::Entry::new(KEYRING_SERVICE, KEYRING_ACCOUNT)
        .map_err(|_| "The system secure storage is unavailable.".to_owned())?;
    entry
        .set_secret(token.as_bytes())
        .map_err(|_| "Nagi could not save the session in the system secure storage.".to_owned())
}

pub fn load_refresh_token() -> Result<String, String> {
    let entry = keyring::Entry::new(KEYRING_SERVICE, KEYRING_ACCOUNT)
        .map_err(|_| "The system secure storage is unavailable.".to_owned())?;
    let secret = entry
        .get_secret()
        .map_err(|_| "No saved Nagi account session.".to_owned())?;
    String::from_utf8(secret).map_err(|_| "The saved Nagi account session is invalid.".to_owned())
}

pub fn clear_refresh_token() -> Result<(), String> {
    let entry = keyring::Entry::new(KEYRING_SERVICE, KEYRING_ACCOUNT)
        .map_err(|_| "The system secure storage is unavailable.".to_owned())?;
    match entry.delete_credential() {
        Ok(()) => Ok(()),
        Err(keyring::Error::NoEntry) => Ok(()),
        Err(_) => Err("Nagi could not remove the saved account session.".to_owned()),
    }
}

pub fn refresh_session(refresh_token: &str) -> Result<Session, String> {
    let config = Config::load()?;
    let form = url::form_urlencoded::Serializer::new(String::new())
        .append_pair("grant_type", "refresh_token")
        .append_pair("refresh_token", refresh_token)
        .finish();
    let url = format!(
        "https://securetoken.googleapis.com/v1/token?key={}",
        config.api_key
    );
    let value = request_json(|| {
        agent()
            .post(&url)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .send(form.clone())
    })?;
    let mut reply: AuthReply = serde_json::from_value(value)
        .map_err(|_| "Firebase returned an invalid session response.".to_owned())?;
    if reply.email.is_empty() {
        reply.email = user_email(&config, &reply.refreshed_id_token)?;
    }
    reply.into_session()
}

pub fn sync_snapshot(
    session: &Session,
    local: Snapshot,
    prefer_local_preferences: bool,
) -> Result<(Session, Snapshot), String> {
    let config = Config::load()?;
    let session = clone_session(session);
    match sync_snapshot_with_session(&config, &session, local.clone(), prefer_local_preferences) {
        Ok(snapshot) => Ok((session, snapshot)),
        Err(_) => {
            let refreshed = refresh_session(&session.refresh_token)?;
            let snapshot =
                sync_snapshot_with_session(&config, &refreshed, local, prefer_local_preferences)?;
            Ok((refreshed, snapshot))
        }
    }
}

fn sync_snapshot_with_session(
    config: &Config,
    session: &Session,
    mut snapshot: Snapshot,
    prefer_local_preferences: bool,
) -> Result<Snapshot, String> {
    if let Some(remote) = firestore_read(&config, &session.id_token, &session.uid)? {
        let mut merged = remote;
        for bookmark in snapshot.bookmarks.drain(..) {
            if crate::is_web_url(&bookmark.url)
                && !merged
                    .bookmarks
                    .iter()
                    .any(|existing| existing.url == bookmark.url)
            {
                merged.bookmarks.push(bookmark);
            }
        }
        merged.bookmarks.truncate(5000);
        if prefer_local_preferences {
            merged.preferences = snapshot.preferences.clone();
        }
        snapshot = merged;
    }
    firestore_write(&config, &session.id_token, &session.uid, &snapshot)?;
    Ok(snapshot)
}

fn clone_session(session: &Session) -> Session {
    Session {
        uid: session.uid.clone(),
        email: session.email.clone(),
        id_token: session.id_token.clone(),
        refresh_token: session.refresh_token.clone(),
    }
}

fn user_email(config: &Config, id_token: &str) -> Result<String, String> {
    let value = post_auth(config, "accounts:lookup", &json!({"idToken": id_token}))?;
    value["users"][0]["email"]
        .as_str()
        .map(str::to_owned)
        .ok_or_else(|| "Firebase could not read the account email.".to_owned())
}

fn post_auth(config: &Config, method: &str, body: &Value) -> Result<Value, String> {
    let url = format!(
        "https://identitytoolkit.googleapis.com/v1/{method}?key={}",
        config.api_key
    );
    request_json(|| agent().post(&url).send_json(body))
}

fn parse_auth_reply(value: Value) -> Result<Session, String> {
    let reply: AuthReply = serde_json::from_value(value)
        .map_err(|_| "Firebase returned an invalid sign-in response.".to_owned())?;
    reply.into_session()
}

fn agent() -> ureq::Agent {
    ureq::Agent::new_with_config(
        ureq::Agent::config_builder()
            .https_only(true)
            .timeout_global(Some(Duration::from_secs(20)))
            .http_status_as_error(false)
            .build(),
    )
}

fn request_json<F>(request: F) -> Result<Value, String>
where
    F: FnOnce() -> Result<ureq::http::Response<ureq::Body>, ureq::Error>,
{
    let mut response = request()
        .map_err(|_| "Could not reach Firebase. Check your internet connection.".to_owned())?;
    let status = response.status();
    let value: Value = response
        .body_mut()
        .read_json()
        .map_err(|_| "Firebase returned an unreadable response.".to_owned())?;
    if !status.is_success() {
        return Err(friendly_firebase_error(&value));
    }
    Ok(value)
}

fn friendly_firebase_error(value: &Value) -> String {
    match value["error"]["message"].as_str().unwrap_or_default() {
        "EMAIL_EXISTS" => "An account already uses this email address.".to_owned(),
        "EMAIL_NOT_FOUND" | "INVALID_PASSWORD" | "INVALID_LOGIN_CREDENTIALS" => {
            "The email or password is incorrect.".to_owned()
        }
        "WEAK_PASSWORD" => "Choose a password with at least 6 characters.".to_owned(),
        "INVALID_EMAIL" => "Enter a valid email address.".to_owned(),
        "OPERATION_NOT_ALLOWED" => {
            "Email and password sign-in is disabled in Firebase Authentication.".to_owned()
        }
        "TOO_MANY_ATTEMPTS_TRY_LATER" => "Too many attempts. Try again later.".to_owned(),
        "USER_DISABLED" => "This account has been disabled.".to_owned(),
        "INVALID_REFRESH_TOKEN" | "TOKEN_EXPIRED" | "USER_NOT_FOUND" => {
            "Your session expired. Sign in again.".to_owned()
        }
        _ => "Firebase rejected the request. Check Authentication and Firestore configuration."
            .to_owned(),
    }
}

fn firestore_url(config: &Config, uid: &str) -> String {
    format!(
        "https://firestore.googleapis.com/v1/projects/{}/databases/(default)/documents/users/{}/sync/state?key={}",
        config.project_id, uid, config.api_key
    )
}

fn firestore_read(config: &Config, id_token: &str, uid: &str) -> Result<Option<Snapshot>, String> {
    let mut response = agent()
        .get(&firestore_url(config, uid))
        .header("Authorization", &format!("Bearer {id_token}"))
        .call()
        .map_err(|_| "Could not read the Nagi sync document from Firestore.".to_owned())?;
    if response.status().as_u16() == 404 {
        return Ok(None);
    }
    if !response.status().is_success() {
        return Err("Could not read the Nagi sync document from Firestore.".to_owned());
    }
    let value: Value = response
        .body_mut()
        .read_json()
        .map_err(|_| "Firestore returned an unreadable sync document.".to_owned())?;
    let payload = value["fields"]["payload"]["stringValue"]
        .as_str()
        .ok_or_else(|| "The Nagi sync document has an unsupported format.".to_owned())?;
    serde_json::from_str(payload)
        .map(Some)
        .map_err(|_| "The Nagi sync document is invalid.".to_owned())
}

fn firestore_write(
    config: &Config,
    id_token: &str,
    uid: &str,
    snapshot: &Snapshot,
) -> Result<(), String> {
    let payload = serde_json::to_string(snapshot)
        .map_err(|_| "Nagi could not prepare data for synchronization.".to_owned())?;
    let url = format!(
        "{}&updateMask.fieldPaths=payload",
        firestore_url(config, uid)
    );
    let value = request_json(|| {
        agent()
            .patch(&url)
            .header("Authorization", &format!("Bearer {id_token}"))
            .send_json(&json!({"fields":{"payload":{"stringValue":payload}}}))
    });
    value.map(|_| ())
}
