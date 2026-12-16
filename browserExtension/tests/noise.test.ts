// The TS client against the real util/crypto Wasm, both sides of XX.
import { beforeAll, describe, expect, it } from "vitest";
import { NativeCryptoError } from "@keyguard/browser-shared/noise";
import type { NativeCryptoNoise } from "@keyguard/browser-shared/noise";
import { loadNoise } from "@keyguard/browser-shared/wasm";
import { identityTranscript } from "../src/lib/protocol/identity";
import { SUITES, SIGNED, XX } from "../src/lib/protocol/suites";
import { prologue } from "../src/lib/protocol/session";
import { concatBytes, fromBase64, fromHex, toHex, utf8 } from "@keyguard/browser-shared/bytes";
import { identityVector, hybridVector, vectors } from "./support/vectors";

let noise: NativeCryptoNoise;

beforeAll(async () => {
  noise = await loadNoise();
});

function code(block: () => unknown): string {
  try {
    block();
  } catch (error) {
    if (error instanceof NativeCryptoError) return error.code;
    throw error;
  }
  throw new Error("Expected a failure");
}

function handshake(prologues: [Uint8Array, Uint8Array] = [utf8("p"), utf8("p")], hybrid = false) {
  const extension = noise.generateKeyPair();
  const app = noise.generateKeyPair();
  const pattern = hybrid ? SIGNED.pattern : XX.pattern;
  const initiator = noise.xx({
    pattern,
    initiator: true,
    localPrivateKey: extension.privateKey,
    prologue: prologues[0],
  });
  const responder = noise.xx({ pattern, initiator: false, localPrivateKey: app.privateKey, prologue: prologues[1] });
  return { extension, app, initiator, responder };
}

describe("Noise through the Wasm", () => {
  it("verifies the shared browser identity proof and rejects the extension role", async () => {
    const v = identityVector;
    const seed = fromHex(v.extension_seed);
    const extension = noise.identityKey(seed);
    const app = noise.identityKey(fromHex(v.app_seed));
    const offer = Uint8Array.from(SUITES.offer);
    const hash = await identityTranscript(
      SIGNED,
      "native",
      v.origin,
      fromHex(v.h),
      fromHex(v.extension_static),
      fromHex(v.app_static),
      concatBytes(Uint8Array.of(1), extension, offer),
      concatBytes(app, offer),
    );
    expect(toHex(hash)).toBe(v.transcript);
    expect(noise.verifyAppProof(app, hash, fromBase64(v.app_signature)!)).toBe(true);
    expect(noise.verifyAppProof(extension, hash, noise.signExtensionProof(seed, hash))).toBe(false);
    expect(code(() => noise.signExtensionProof(seed, hash.slice(1)))).toBe("INVALID_ARGUMENT");
  });

  it("derives the public keys of the vectors", () => {
    const vector = vectors.keyguard;
    expect(toHex(noise.keyPairOf(fromHex(vector.init_static)).publicKey)).toBe(vector.init_static_public);
    expect(toHex(noise.keyPairOf(fromHex(vector.resp_static)).publicKey)).toBe(vector.resp_static_public);
    expect(code(() => noise.keyPairOf(new Uint8Array(31)))).toBe("INVALID_ARGUMENT");
  });

  it("builds the prologues of the WebSocket vectors", () => {
    for (const vector of vectors.keyguard_websocket) {
      expect(toHex(prologue(vector.origin))).toBe(vector.init_prologue);
      expect(vector.resp_prologue).toBe(vector.init_prologue);
    }
  });

  it("accepts the shared hybrid first message", () => {
    const bound = prologue(hybridVector.origin, SIGNED);
    expect(SIGNED.id).toBe(hybridVector.suite);
    expect(toHex(bound)).toBe(hybridVector.prologue);
    const responder = noise.xx({
      pattern: SIGNED.pattern,
      initiator: false,
      localPrivateKey: noise.generateKeyPair().privateKey,
      prologue: bound,
    });
    try {
      expect(responder.readMessage(fromHex(hybridVector.message1))).toHaveLength(0);
      expect(responder.writeMessage()).toHaveLength(hybridVector.message2_length);
    } finally {
      responder.close();
    }
  });

  it("generates distinct key pairs", () => {
    const first = noise.generateKeyPair();
    const second = noise.generateKeyPair();
    expect(first.privateKey.length).toBe(32);
    expect(first.publicKey).not.toEqual(second.publicKey);
    expect(noise.keyPairOf(first.privateKey).publicKey).toEqual(first.publicKey);
  });

  it.each([false, true])("runs XX and bidirectional transport with hybrid = %s", (hybrid) => {
    const { extension, app, initiator, responder } = handshake(undefined, hybrid);
    const message1 = initiator.writeMessage();
    expect(message1.length).toBe(hybrid ? 1600 : 32);
    expect(responder.readMessage(message1).length).toBe(0);
    const message2 = responder.writeMessage();
    expect(message2.length).toBe(hybrid ? 1680 : 96);
    expect(initiator.readMessage(message2).length).toBe(0);
    // The initiator knows the app's key before it sends its own.
    expect(initiator.remoteStaticKey()).toEqual(app.publicKey);
    expect(initiator.isFinished()).toBe(false);
    expect(responder.remoteStaticKey()).toBeNull();
    const message3 = initiator.writeMessage();
    expect(message3.length).toBe(64);
    responder.readMessage(message3);
    expect(responder.remoteStaticKey()).toEqual(extension.publicKey);
    expect(initiator.isFinished() && responder.isFinished()).toBe(true);
    expect(initiator.handshakeHash()).toEqual(responder.handshakeHash());

    const sending = initiator.intoTransport();
    const receiving = responder.intoTransport();
    const first = sending.writeMessage(utf8("hello"));
    expect(first.length).toBe(5 + 16);
    expect(receiving.readMessage(first)).toEqual(utf8("hello"));
    expect(sending.readMessage(receiving.writeMessage(utf8("back")))).toEqual(utf8("back"));

    const forged = sending.writeMessage(utf8("x"));
    forged[0]! ^= 1;
    expect(code(() => receiving.readMessage(forged))).toBe("AUTHENTICATION_FAILED");
    // A failed read ends the transport.
    expect(code(() => receiving.readMessage(sending.writeMessage(utf8("y"))))).toBe("INVALID_SESSION");
    sending.close();
    receiving.close();
    // Closing twice is a no-op.
    sending.close();
  });

  it("fails message 2 when the prologues differ", () => {
    const { initiator, responder } = handshake([utf8("keyguard-browser/v1\na"), utf8("keyguard-browser/v1\nb")]);
    responder.readMessage(initiator.writeMessage());
    expect(code(() => initiator.readMessage(responder.writeMessage()))).toBe("AUTHENTICATION_FAILED");
    initiator.close();
    responder.close();
  });

  it("has no hash before the handshake finishes", () => {
    const { initiator, responder } = handshake();
    expect(code(() => initiator.handshakeHash())).toBe("CRYPTO_FAILURE");
    initiator.close();
    responder.close();
    expect(code(() => initiator.writeMessage())).toBe("INVALID_SESSION");
  });
});
