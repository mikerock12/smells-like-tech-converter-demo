import assert from "node:assert/strict";

export const PLAYER_SCHEMA = "slt.player.v1";
export const HANDOFF_SCHEMA = "slt.player.handoff.v1";
export const MAX_PROTOCOL_BYTES = 64 * 1024;
export const MAX_REMOTE_BYTES = 64 * 1024 * 1024;

export function assertSubset(actual, expected, path = "resposta") {
  if (expected === null || typeof expected !== "object") {
    assert.deepEqual(actual, expected, path);
    return;
  }
  assert.ok(actual !== null && typeof actual === "object", `${path} deve ser objeto`);
  if (Array.isArray(expected)) {
    assert.deepEqual(actual, expected, path);
    return;
  }
  for (const [key, value] of Object.entries(expected)) {
    assert.ok(Object.hasOwn(actual, key), `${path}.${key} ausente`);
    assertSubset(actual[key], value, `${path}.${key}`);
  }
}

export function validateProtocolResponse(response, request) {
  assert.ok(response && typeof response === "object");
  assert.equal(response.schema, PLAYER_SCHEMA);
  assert.equal(response.request_id, request.request_id);
  assert.ok(["CommandApplied", "CommandRejected", "MediaProbed", "CapabilitiesChanged", "ResourceStats", "StateChanged", "Position", "RecoverableError", "FatalError"].includes(response.event));
  if (response.error) {
    assert.ok(["UnsupportedContainer", "UnsupportedCodec", "PermissionDenied", "InvalidMedia", "DrmProtected", "ResourceLimit", "DecodeFailure", "NetworkFailure", "ModelUnavailable", "CapabilityUnavailable", "EditorUnavailable", "Cancelled"].includes(response.error.code));
    assert.equal(typeof response.error.message, "string");
    assert.equal(typeof response.error.recovery, "string");
    assert.equal(typeof response.error.diagnostic, "string");
    assert.doesNotMatch(response.error.diagnostic, /[A-Za-z]:\\|https?:\/\//);
  }
}

export function runProtocolFixture(protocol, fixture) {
  assert.equal(fixture.schema, "slt.player.contract-tests.v1");
  const responses = [];
  for (const step of fixture.steps) {
    const response = protocol.execute(step.request);
    validateProtocolResponse(response, step.request);
    assertSubset(response, step.expect);
    responses.push(response);
  }
  return responses;
}
