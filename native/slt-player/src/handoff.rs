use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::collections::{BTreeMap, HashMap};

pub const SCHEMA: &str = "slt.player.handoff.v1";
pub const MAX_HANDOFF_BYTES: usize = 32 * 1024;
const MAX_LEASES: usize = 128;
const MAX_TTL_MS: u64 = 24 * 60 * 60 * 1000;
const MAX_SAFE_INTEGER: u64 = (1_u64 << 53) - 1;

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Selection {
    pub start_us: u64,
    pub end_us: u64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PreviewSettings {
    pub tempo: f64,
    pub pitch_semitones: f64,
    pub pitch_mode: String,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Handoff {
    pub schema: String,
    pub handoff_id: String,
    pub asset_id: String,
    pub source_kind: String,
    pub media_kind: String,
    pub target: String,
    pub position_us: u64,
    pub selection: Option<Selection>,
    pub tracks: BTreeMap<String, String>,
    pub preview_settings: PreviewSettings,
    pub apply_preview_settings: bool,
    pub subtitle_asset_ids: Vec<String>,
    pub return_session_id: String,
    pub expires_at_ms: u64,
}

#[derive(Debug, PartialEq, Eq)]
pub struct HandoffError(pub &'static str);

fn invalid() -> HandoffError {
    HandoffError("InvalidHandoff")
}

fn valid_id(value: &str) -> bool {
    (8..=96).contains(&value.len())
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
}

impl Handoff {
    pub fn validate(&self, now_ms: u64) -> Result<(), HandoffError> {
        if self.schema != SCHEMA
            || !valid_id(&self.handoff_id)
            || !valid_id(&self.asset_id)
            || !valid_id(&self.return_session_id)
            || !matches!(
                self.source_kind.as_str(),
                "local-token" | "browser-file" | "content-uri" | "windows-file"
            )
            || !matches!(
                self.media_kind.as_str(),
                "audio" | "video" | "image" | "document" | "text"
            )
            || !matches!(
                self.target.as_str(),
                "player" | "converter" | "image-editor" | "video-studio" | "music-studio"
            )
            || self.position_us > MAX_SAFE_INTEGER
            || self.tracks.len() > 8
            || self.tracks.iter().any(|(kind, id)| {
                !matches!(kind.as_str(), "audio" | "video" | "subtitle") || !valid_id(id)
            })
            || self.subtitle_asset_ids.len() > 8
            || self.subtitle_asset_ids.iter().any(|id| !valid_id(id))
            || !(0.25..=4.0).contains(&self.preview_settings.tempo)
            || !(-12.0..=12.0).contains(&self.preview_settings.pitch_semitones)
            || !matches!(
                self.preview_settings.pitch_mode.as_str(),
                "preserve" | "follow" | "independent"
            )
        {
            return Err(invalid());
        }
        if let Some(selection) = &self.selection
            && (selection.start_us >= selection.end_us || selection.end_us > MAX_SAFE_INTEGER)
        {
            return Err(invalid());
        }
        if self.expires_at_ms <= now_ms || self.expires_at_ms > now_ms.saturating_add(MAX_TTL_MS) {
            return Err(HandoffError("HandoffExpired"));
        }
        Ok(())
    }

    pub fn parse(input: &[u8], now_ms: u64) -> Result<Self, HandoffError> {
        if input.is_empty() || input.len() > MAX_HANDOFF_BYTES {
            return Err(HandoffError("ResourceLimit"));
        }
        let handoff: Self = serde_json::from_slice(input).map_err(|_| invalid())?;
        handoff.validate(now_ms)?;
        Ok(handoff)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
enum LeaseState {
    Active,
    Consumed(String),
    Revoked,
}

#[derive(Clone)]
struct Lease {
    handoff: Handoff,
    original: Value,
    state: LeaseState,
}

#[derive(Default)]
pub struct HandoffRegistry {
    leases: HashMap<String, Lease>,
}

impl HandoffRegistry {
    fn response(handoff: &Handoff, state: &str) -> Value {
        json!({ "handoff": handoff, "state": state })
    }

    fn error(code: &str) -> Value {
        json!({ "error": { "code": code } })
    }

    fn state(lease: &Lease, now_ms: u64) -> Result<&'static str, HandoffError> {
        if matches!(lease.state, LeaseState::Revoked) {
            Err(HandoffError("HandoffRevoked"))
        } else if lease.handoff.expires_at_ms <= now_ms {
            Err(HandoffError("HandoffExpired"))
        } else {
            Ok(match &lease.state {
                LeaseState::Active => "active",
                LeaseState::Consumed(_) => "consumed",
                LeaseState::Revoked => unreachable!(),
            })
        }
    }

    pub fn offer(&mut self, input: &[u8], now_ms: u64) -> Value {
        let handoff = match Handoff::parse(input, now_ms) {
            Ok(handoff) => handoff,
            Err(error) => return Self::error(error.0),
        };
        let original = serde_json::to_value(&handoff).expect("handoff serializável");
        if let Some(existing) = self.leases.get(&handoff.handoff_id) {
            if existing.original != original {
                return Self::error("IdempotencyConflict");
            }
            return match Self::state(existing, now_ms) {
                Ok(state) => Self::response(&existing.handoff, state),
                Err(error) => Self::error(error.0),
            };
        }
        if self.leases.len() >= MAX_LEASES {
            self.leases.retain(|_, lease| {
                lease.handoff.expires_at_ms > now_ms && !matches!(lease.state, LeaseState::Revoked)
            });
        }
        if self.leases.len() >= MAX_LEASES {
            return Self::error("ResourceLimit");
        }
        self.leases.insert(
            handoff.handoff_id.clone(),
            Lease {
                handoff: handoff.clone(),
                original,
                state: LeaseState::Active,
            },
        );
        Self::response(&handoff, "active")
    }

    pub fn take(&mut self, id: &str, target: &str, now_ms: u64) -> Value {
        let Some(lease) = self.leases.get_mut(id) else {
            return Self::error("InvalidHandoff");
        };
        match Self::state(lease, now_ms) {
            Ok(_) => {}
            Err(error) => return Self::error(error.0),
        }
        if let LeaseState::Consumed(previous) = &lease.state {
            if previous != target {
                return Self::error("PermissionDenied");
            }
        } else {
            if lease.handoff.target != target {
                return Self::error("PermissionDenied");
            }
            lease.state = LeaseState::Consumed(target.into());
        }
        Self::response(&lease.handoff, "consumed")
    }

    pub fn revoke(&mut self, id: &str, now_ms: u64) -> Value {
        let Some(lease) = self.leases.get_mut(id) else {
            return Self::error("InvalidHandoff");
        };
        if lease.handoff.expires_at_ms <= now_ms {
            return Self::error("HandoffExpired");
        }
        lease.state = LeaseState::Revoked;
        Self::response(&lease.handoff, "revoked")
    }
}

pub fn validation_response(input: &[u8], now_ms: u64) -> Vec<u8> {
    match Handoff::parse(input, now_ms) {
        Ok(handoff) => json!({ "handoff": handoff, "state": "active" }),
        Err(error) => HandoffRegistry::error(error.0),
    }
    .to_string()
    .into_bytes()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fixture_compartilhada_valida_erros_e_ciclo_de_vida() {
        let fixture: Value = serde_json::from_str(include_str!(
            "../../../packages/player-contracts/fixtures/slt-player-handoff-v1.json"
        ))
        .unwrap();
        let now = fixture["now_ms"].as_u64().unwrap();
        let valid = &fixture["valid"];
        Handoff::parse(&serde_json::to_vec(valid).unwrap(), now).unwrap();
        let mut without_selection = valid.clone();
        without_selection
            .as_object_mut()
            .unwrap()
            .remove("selection");
        assert!(
            Handoff::parse(&serde_json::to_vec(&without_selection).unwrap(), now)
                .unwrap()
                .selection
                .is_none()
        );
        let mut null_selection = valid.clone();
        null_selection["selection"] = Value::Null;
        assert!(
            Handoff::parse(&serde_json::to_vec(&null_selection).unwrap(), now)
                .unwrap()
                .selection
                .is_none()
        );
        assert_eq!(
            Handoff::parse(&[], now).unwrap_err(),
            HandoffError("ResourceLimit")
        );
        assert_eq!(
            Handoff::parse(&vec![b' '; MAX_HANDOFF_BYTES + 1], now).unwrap_err(),
            HandoffError("ResourceLimit")
        );
        for case in fixture["invalid"].as_array().unwrap() {
            let mut changed = valid.clone();
            changed[case["field"].as_str().unwrap()] = case["value"].clone();
            let response = validation_response(&serde_json::to_vec(&changed).unwrap(), now);
            let response: Value = serde_json::from_slice(&response).unwrap();
            assert_eq!(response["error"]["code"], case["error"]);
        }
        let mut registry = HandoffRegistry::default();
        let input = serde_json::to_vec(valid).unwrap();
        assert_eq!(registry.offer(&input, now)["state"], "active");
        assert_eq!(registry.offer(&input, now)["state"], "active");
        let id = valid["handoff_id"].as_str().unwrap();
        assert_eq!(
            registry.take(id, "converter", now)["error"]["code"],
            "PermissionDenied"
        );
        assert_eq!(registry.take(id, "music-studio", now)["state"], "consumed");
        assert_eq!(registry.take(id, "music-studio", now)["state"], "consumed");
        assert_eq!(registry.revoke(id, now)["state"], "revoked");
        assert_eq!(
            registry.take(id, "music-studio", now)["error"]["code"],
            "HandoffRevoked"
        );
        assert_eq!(
            registry.take(id, "music-studio", 61000)["error"]["code"],
            "HandoffRevoked"
        );
    }

    #[test]
    fn idempotencia_nao_aceita_outro_conteudo_com_o_mesmo_id() {
        let fixture: Value = serde_json::from_str(include_str!(
            "../../../packages/player-contracts/fixtures/slt-player-handoff-v1.json"
        ))
        .unwrap();
        let mut changed = fixture["valid"].clone();
        changed["position_us"] = json!(1);
        let mut registry = HandoffRegistry::default();
        registry.offer(&serde_json::to_vec(&fixture["valid"]).unwrap(), 1000);
        assert_eq!(
            registry.offer(&serde_json::to_vec(&changed).unwrap(), 1000)["error"]["code"],
            "IdempotencyConflict"
        );
    }
}
