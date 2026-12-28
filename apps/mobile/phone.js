import { base64, decode, deviceCertificate, hash } from "./signing.js";
import { argon2idAsync } from "@noble/hashes/argon2";
import { gcm } from "@noble/ciphers/aes";
import { concatBytes } from "@noble/hashes/utils";
let seq = 0;
const waiting = new Map();
window.receive = (id, value, error) => {
  const p = waiting.get(id);
  waiting.delete(id);
  if (p) error ? p.reject(Error(error)) : p.resolve(value);
};
export function phone(op, name, value = "", mime = "") {
  return new Promise((resolve, reject) => {
    const id = ++seq,
      msg = { op, name, value, mime };
    msg.id = id;
    waiting.set(id, { resolve, reject });
    if (window.Phone) window.Phone.send(JSON.stringify(msg));
    else if (window.webkit?.messageHandlers?.phone)
      window.webkit.messageHandlers.phone.postMessage(msg);
    else reject(Error("Open SignOwn on your phone."));
  });
}
export const read = async (key) =>
  JSON.parse((await phone("read", key)) || "null");
let writes = Promise.resolve();
export function write(key, obj) {
  const data = JSON.stringify(obj);
  const result = writes.then(() => phone("write", key, data));
  writes = result.catch(() => {});
  return result;
}
export const output = (name, bytes, mime = "application/pdf") =>
  phone("export", name, base64(bytes), mime);
export const approve = async (bytes, reason) =>
  decode(await phone("approve", reason, base64(bytes)));
export const publicKey = async () =>
  decode(await phone("public", "SignOwn device key"));
export async function signer() {
  const spki = await publicKey(),
    id = hash(spki);
  let stored = await read("certificate");
  if (stored?.id !== id) {
    const cert = await deviceCertificate(spki, (b) =>
      approve(b, "Set up your signing key • one time"),
    );
    stored = { id, cert: base64(cert) };
    await write("certificate", stored);
  }
  return {
    spki,
    certificate: decode(stored.cert),
    keyType: "EC",
    signatureAlgorithm: "ECDSA",
    sign: (b) => approve(b, "Approve this PDF signature"),
  };
}
export async function backup(data, password, restore = false) {
  if (password.length < 10)
    throw Error("Use a backup passphrase of at least 10 characters.");
  const header = restore
    ? data.slice(0, 28)
    : crypto.getRandomValues(new Uint8Array(28));
  const key = await argon2idAsync(password, header.slice(0, 16), {
    m: 32768,
    t: 3,
    p: 1,
    dkLen: 32,
  });
  try {
    const cipher = gcm(key, header.slice(16));
    return restore
      ? JSON.parse(new TextDecoder().decode(cipher.decrypt(data.slice(28))))
      : concatBytes(
          header,
          cipher.encrypt(new TextEncoder().encode(JSON.stringify(data))),
        );
  } finally {
    key.fill(0);
  }
}
