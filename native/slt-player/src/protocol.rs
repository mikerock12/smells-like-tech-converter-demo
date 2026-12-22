use crate::{
    capabilities::capabilities,
    remote::validate_remote,
    session::{REJECTED, Session},
};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};
use std::{
    collections::{HashMap, VecDeque},
    time::Instant,
};

pub const SCHEMA: &str = "slt.player.v1";
pub const MAX_PROTOCOL_BYTES: usize = 64 * 1024;
const REMEMBERED_RESPONSES: usize = 128;

fn monotonic() -> Option<Instant> {
    #[cfg(not(target_arch = "wasm32"))]
    {
        Some(Instant::now())
    }
    #[cfg(target_arch = "wasm32")]
    {
        None
    }
}

fn elapsed(start: Option<Instant>) -> Option<u64> {
    #[cfg(not(target_arch = "wasm32"))]
    {
        start.map(|start| start.elapsed().as_micros() as u64)
    }
    #[cfg(target_arch = "wasm32")]
    {
        let _ = start;
        None
    }
}

#[derive(Debug, Deserialize)]
pub struct PlayerRequest {
    pub schema: String,
    pub request_id: String,
    pub session_id: String,
    pub generation: u32,
    pub command: String,
    #[serde(default)]
    pub payload: Map<String, Value>,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
pub struct LocalMetrics {
    pub open_us: Option<u64>,
    pub last_seek_us: Option<u64>,
    pub dropped_frames: u64,
    pub buffered_bytes: u64,
    pub estimated_memory_bytes: u64,
}

#[derive(Default)]
pub struct Protocol {
    session: Session,
    session_id: String,
    generation: u32,
    metrics: LocalMetrics,
    opening: Option<Instant>,
    seeking: Option<Instant>,
    responses: HashMap<String, String>,
    order: VecDeque<String>,
}

impl Protocol {
    fn response(
        &self,
        request_id: &str,
        event: &str,
        payload: Value,
        error: Option<(&str, &str, &str)>,
    ) -> String {
        let mut response = json!({
            "schema": SCHEMA,
            "request_id": request_id,
            "session_id": self.session_id,
            "generation": self.generation,
            "event": event,
            "payload": payload,
        });
        let object = response.as_object_mut().expect("objeto de resposta");
        if let Some((code, message, recovery)) = error {
            object.insert(
                "error".into(),
                json!({
                    "code": code,
                    "message": message,
                    "recovery": recovery,
                    "diagnostic": "sem caminho, URL, nome de arquivo ou conteúdo da mídia",
                }),
            );
        }
        response.to_string()
    }

    fn reject(&self, request_id: &str, code: &str, message: &str, recovery: &str) -> String {
        self.response(
            request_id,
            "CommandRejected",
            Value::Null,
            Some((code, message, recovery)),
        )
    }

    fn remember(&mut self, request_id: &str, response: String) -> String {
        if valid_id(request_id) {
            if self
                .responses
                .insert(request_id.into(), response.clone())
                .is_none()
            {
                self.order.push_back(request_id.into());
            }
            while self.order.len() > REMEMBERED_RESPONSES {
                if let Some(oldest) = self.order.pop_front() {
                    self.responses.remove(&oldest);
                }
            }
        }
        response
    }

    pub fn execute(&mut self, input: &[u8]) -> String {
        if input.len() > MAX_PROTOCOL_BYTES {
            return self.reject(
                "",
                "ResourceLimit",
                "O comando excede 64 KiB.",
                "Envie somente referências e comandos, sem mídia no JSON.",
            );
        }
        let request = match serde_json::from_slice::<PlayerRequest>(input) {
            Ok(request) => request,
            Err(_) => {
                return self.reject(
                    "",
                    "InvalidMedia",
                    "O comando JSON é inválido.",
                    "Use o contrato slt.player.v1.",
                );
            }
        };
        if let Some(response) = self.responses.get(&request.request_id) {
            return response.clone();
        }
        let request_id = request.request_id.clone();
        let response = self.execute_request(request);
        self.remember(&request_id, response)
    }

    fn execute_request(&mut self, request: PlayerRequest) -> String {
        if request.schema != SCHEMA
            || !valid_id(&request.request_id)
            || !valid_id(&request.session_id)
        {
            return self.reject(
                &request.request_id,
                "InvalidMedia",
                "O envelope não segue slt.player.v1.",
                "Confira schema, request_id e session_id.",
            );
        }
        if request.command == "Open" {
            if request.generation != 0 {
                return self.reject(
                    &request.request_id,
                    "PermissionDenied",
                    "A abertura exige geração zero.",
                    "Feche a sessão anterior e comece outra.",
                );
            }
            let Some(generation) = self.session.open() else {
                return self.reject(
                    &request.request_id,
                    "ResourceLimit",
                    "A geração da sessão chegou ao limite.",
                    "Crie outra sessão.",
                );
            };
            self.generation = generation;
            self.session_id = request.session_id;
            self.opening = monotonic();
            self.metrics = LocalMetrics::default();
            return self.response(
                &request.request_id,
                "CommandApplied",
                json!({ "command": "Open", "generation": generation }),
                None,
            );
        }
        if request.session_id != self.session_id || request.generation != self.generation {
            return self.reject(
                &request.request_id,
                "PermissionDenied",
                "O evento pertence a uma sessão ou geração antiga.",
                "Reabra a mídia e use a geração atual.",
            );
        }
        if request.command == "GetCapabilities" {
            let platform = request
                .payload
                .get("platform")
                .and_then(Value::as_str)
                .unwrap_or("web");
            let backend = request
                .payload
                .get("backend")
                .and_then(Value::as_str)
                .unwrap_or("html-media");
            return match capabilities(platform, backend) {
                Some(set) => self.response(
                    &request.request_id,
                    "CapabilitiesChanged",
                    serde_json::to_value(set).unwrap_or(Value::Null),
                    None,
                ),
                None => self.reject(
                    &request.request_id,
                    "CapabilityUnavailable",
                    "Esta plataforma ou backend não existe.",
                    "Escolha um backend anunciado pela plataforma.",
                ),
            };
        }
        if request.command == "GetMetrics" {
            return self.response(
                &request.request_id,
                "ResourceStats",
                serde_json::to_value(&self.metrics).unwrap_or(Value::Null),
                None,
            );
        }
        if request.command == "ValidateRemote" {
            let url = request
                .payload
                .get("url")
                .and_then(Value::as_str)
                .unwrap_or("");
            return match validate_remote(url) {
                Ok(policy) => self.response(
                    &request.request_id,
                    "CommandApplied",
                    serde_json::to_value(policy).unwrap_or(Value::Null),
                    None,
                ),
                Err(error) => self.reject(
                    &request.request_id,
                    error.code(),
                    "A URL remota não é pública e segura.",
                    "Use HTTP(S) público, sem credenciais nem endereços locais.",
                ),
            };
        }
        if request.command == "ResourceStats" {
            self.metrics.dropped_frames = integer(
                &request.payload,
                "dropped_frames",
                self.metrics.dropped_frames,
            );
            self.metrics.buffered_bytes = integer(
                &request.payload,
                "buffered_bytes",
                self.metrics.buffered_bytes,
            );
            self.metrics.estimated_memory_bytes = integer(
                &request.payload,
                "estimated_memory_bytes",
                self.metrics.estimated_memory_bytes,
            );
            return self.response(
                &request.request_id,
                "ResourceStats",
                serde_json::to_value(&self.metrics).unwrap_or(Value::Null),
                None,
            );
        }
        let operation = match request.command.as_str() {
            "Close" => 2,
            "MediaProbed" | "Ready" => 3,
            "Play" => 4,
            "Pause" => 5,
            "Buffering" => 6,
            "Position" => 7,
            "Ended" => 8,
            "FatalError" => 9,
            "Seek" => 10,
            "Seeked" => 11,
            "SeekRejected" => 12,
            "SeekTimedOut" => 13,
            "GetState" => 14,
            "GetPosition" => 15,
            "StepFrame" | "SetRate" | "SetPitch" | "SetPitchMode" | "SetEq" | "SetTrack"
            | "SetSubtitle" | "SetDelay" | "SetVideoTransform" | "SetLoop" | "SetOutput"
            | "QueueUpdate" | "StartAsr" | "Translate" | "CancelJob" | "Handoff" | "Stop" => {
                return self.reject(
                    &request.request_id,
                    "CapabilityUnavailable",
                    "O backend ativo não confirmou este comando.",
                    "Use o adaptador da plataforma e consulte as capabilities.",
                );
            }
            _ => {
                return self.reject(
                    &request.request_id,
                    "InvalidMedia",
                    "Comando desconhecido.",
                    "Use um comando do contrato slt.player.v1.",
                );
            }
        };
        let value = match operation {
            3 => request
                .payload
                .get("duration_us")
                .and_then(Value::as_i64)
                .unwrap_or(-1),
            7 | 10 | 11 | 12 | 13 => request
                .payload
                .get("position_us")
                .and_then(Value::as_i64)
                .unwrap_or(-1),
            _ => 0,
        };
        if operation == 10 {
            self.seeking = monotonic();
        }
        let result = self.session.command(operation, request.generation, value);
        if result == REJECTED {
            return self.reject(
                &request.request_id,
                "CapabilityUnavailable",
                "O estado da sessão recusou o comando.",
                "Aguarde a mídia ficar pronta ou reabra a sessão.",
            );
        }
        match operation {
            2 => self.session_id.clear(),
            3 => {
                self.metrics.open_us = elapsed(self.opening.take());
            }
            11 => {
                self.metrics.last_seek_us = elapsed(self.seeking.take());
            }
            _ => {}
        }
        let event = match request.command.as_str() {
            "MediaProbed" | "Ready" => "MediaProbed",
            "GetState" => "StateChanged",
            "GetPosition" | "Position" => "Position",
            "ResourceStats" => "ResourceStats",
            _ => "CommandApplied",
        };
        self.response(
            &request.request_id,
            event,
            json!({ "command": request.command, "value": result }),
            None,
        )
    }
}

fn valid_id(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 128
        && value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_' | b'.' | b':'))
}

fn integer(payload: &Map<String, Value>, key: &str, fallback: u64) -> u64 {
    payload.get(key).and_then(Value::as_u64).unwrap_or(fallback)
}

pub fn execute_json(input: &[u8]) -> String {
    Protocol::default().execute(input)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn request(id: &str, generation: u32, command: &str, payload: Value) -> String {
        json!({
            "schema": SCHEMA,
            "request_id": id,
            "session_id": "ensaio",
            "generation": generation,
            "command": command,
            "payload": payload,
        })
        .to_string()
    }

    #[test]
    fn commands_are_idempotent_and_old_generations_are_rejected() {
        let mut protocol = Protocol::default();
        let opened: Value = serde_json::from_str(
            &protocol.execute(request("abrir", 0, "Open", json!({})).as_bytes()),
        )
        .unwrap();
        assert_eq!(opened["generation"], 1);
        assert_eq!(
            protocol.execute(request("abrir", 0, "Open", json!({})).as_bytes()),
            opened.to_string()
        );
        let ready: Value = serde_json::from_str(
            &protocol.execute(
                request(
                    "pronto",
                    1,
                    "MediaProbed",
                    json!({"duration_us": 10_000_000}),
                )
                .as_bytes(),
            ),
        )
        .unwrap();
        assert_eq!(ready["event"], "MediaProbed");
        let stale: Value = serde_json::from_str(
            &protocol.execute(request("antigo", 0, "Play", json!({})).as_bytes()),
        )
        .unwrap();
        assert_eq!(stale["error"]["code"], "PermissionDenied");
        let played: Value = serde_json::from_str(
            &protocol.execute(request("tocar", 1, "Play", json!({})).as_bytes()),
        )
        .unwrap();
        assert_eq!(played["event"], "CommandApplied");
        let unsupported: Value = serde_json::from_str(
            &protocol.execute(request("pitch", 1, "SetPitch", json!({"semitones": 2})).as_bytes()),
        )
        .unwrap();
        assert_eq!(unsupported["error"]["code"], "CapabilityUnavailable");
    }

    #[test]
    fn capabilities_remote_and_metrics_use_the_same_envelope() {
        let mut protocol = Protocol::default();
        protocol.execute(request("abrir", 0, "Open", json!({})).as_bytes());
        let caps: Value = serde_json::from_str(
            &protocol.execute(
                request(
                    "caps",
                    1,
                    "GetCapabilities",
                    json!({"platform":"web","backend":"html-media"}),
                )
                .as_bytes(),
            ),
        )
        .unwrap();
        assert_eq!(caps["event"], "CapabilitiesChanged");
        assert_eq!(caps["payload"]["platform"], "web");
        let denied: Value = serde_json::from_str(
            &protocol.execute(
                request(
                    "url",
                    1,
                    "ValidateRemote",
                    json!({"url":"http://127.0.0.1/a"}),
                )
                .as_bytes(),
            ),
        )
        .unwrap();
        assert_eq!(denied["error"]["code"], "PermissionDenied");
        let stats: Value = serde_json::from_str(
            &protocol.execute(
                request(
                    "stats",
                    1,
                    "ResourceStats",
                    json!({"dropped_frames":3,"buffered_bytes":4096,"estimated_memory_bytes":8192}),
                )
                .as_bytes(),
            ),
        )
        .unwrap();
        assert_eq!(stats["payload"]["dropped_frames"], 3);
        let queried: Value = serde_json::from_str(
            &protocol.execute(request("metricas", 1, "GetMetrics", json!({})).as_bytes()),
        )
        .unwrap();
        assert_eq!(queried["payload"]["buffered_bytes"], 4096);
    }

    #[test]
    fn malformed_and_oversized_input_never_panics() {
        let mut protocol = Protocol::default();
        assert!(protocol.execute(b"{").contains("InvalidMedia"));
        assert!(
            protocol
                .execute(&vec![b' '; MAX_PROTOCOL_BYTES + 1])
                .contains("ResourceLimit")
        );
        let mut seed = 0x51a9_2d31u32;
        for _ in 0..4096 {
            let mut input = vec![0u8; (seed as usize) % 128];
            for byte in &mut input {
                seed ^= seed << 13;
                seed ^= seed >> 17;
                seed ^= seed << 5;
                *byte = seed as u8;
            }
            let response = protocol.execute(&input);
            assert!(response.contains("slt.player.v1"));
        }
    }
}
