import { PDF, degrees } from "@libpdf/core";
import * as asn from "asn1js";
import {
  Certificate,
  AttributeTypeAndValue,
  AlgorithmIdentifier,
  ContentInfo,
  SignedData,
} from "pkijs";
import { sha256 } from "@noble/hashes/sha256";
import { bytesToHex, hexToBytes, concatBytes } from "@noble/hashes/utils";
export const hash = (data) => bytesToHex(sha256(data));
export function base64(bytes) {
  let str = "";
  for (let i = 0; i < bytes.length; i += 16384)
    str += String.fromCharCode(...bytes.subarray(i, i + 16384));
  return btoa(str);
}
export const decode = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));

// A self-issued certificate binds the CMS signature to the device key, not a legal identity.
export async function deviceCertificate(spki, sign) {
  const cert = new Certificate();
  cert.version = 2;
  cert.serialNumber = new asn.Integer({
    valueHex: sha256(spki).slice(0, 16),
  }).convertToDER();
  for (const name of [cert.issuer, cert.subject])
    name.typesAndValues.push(
      new AttributeTypeAndValue({
        type: "2.5.4.3",
        value: new asn.Utf8String({
          value: "SignOwn " + hash(spki).slice(0, 12),
        }),
      }),
    );
  cert.notBefore.value = new Date(Date.now() - 86400000);
  cert.notAfter.value = new Date(Date.now() + 315360000000);
  cert.subjectPublicKeyInfo.fromSchema(asn.fromBER(spki).result);
  cert.signature = cert.signatureAlgorithm = new AlgorithmIdentifier({
    algorithmId: "1.2.840.10045.4.3.2",
  });
  cert.tbsView = new Uint8Array(cert.encodeTBS().toBER(false));
  cert.signatureValue = new asn.BitString({
    valueHex: await sign(cert.tbsView),
  });
  return new Uint8Array(cert.toSchema().toBER(false));
}

// Convert normalized screen center to the unrotated crop box, then rotate about the mark center.
export function position({ x, y, width: w, height: h }, r, m) {
  const [u, v] = {
    0: [m.x, 1 - m.y],
    90: [m.y, m.x],
    180: [1 - m.x, m.y],
    270: [1 - m.y, 1 - m.x],
  }[r];
  const width = m.w * (r % 180 ? h : w),
    height = m.h * (r % 180 ? w : h);
  const angle = r - m.angle;
  return {
    x: x + u * w - width / 2,
    y: y + v * h - height / 2,
    width,
    height,
    rotate: degrees(angle),
    opacity: m.opacity,
  };
}
export async function finalize(
  bytes,
  marks,
  signer,
  password = "",
  inputPassword = "",
) {
  let pdf = await PDF.load(bytes.slice(), { credentials: inputPassword });
  if (pdf.isEncrypted && !pdf.isAuthenticated)
    throw Error("Wrong PDF password");
  if (
    pdf
      .getForm()
      ?.getSignatureFields()
      .some((f) => f.isSigned())
  )
    throw Error(
      "This document is already signed. Use the original unsigned copy.",
    );
  if (pdf.isEncrypted) pdf.removeProtection();
  for (const m of marks) {
    const page = pdf.getPage(m.page);
    page.drawImage(
      pdf.embedPng(decode(m.src.split(",")[1])),
      position(page.getCropBox(), page.rotation, m),
    );
  }
  if (password)
    pdf.setProtection({
      userPassword: password,
      ownerPassword: password,
      algorithm: "AES-256",
    });
  const prepared = await pdf.save();
  pdf = await PDF.load(prepared, { credentials: password });
  const result = await pdf.sign({
    signer,
    reason: "Approved on device",
    fieldName: marks.find((m) => m.field)?.field || "SignOwn",
  });
  const fingerprint = await verify(result.bytes);
  if (fingerprint !== hash(signer.spki)) throw Error("Unexpected signing key");
  return result.bytes;
}
export async function verify(bytes) {
  const raw = new TextDecoder("latin1").decode(bytes);
  const ranges = [
    ...raw.matchAll(/\/ByteRange\s*\[\s*0\s+(\d+)\s+(\d+)\s+(\d+)\s*\]/g),
  ];
  if (!ranges.length) throw Error("No supported signature found");
  if (ranges.length !== 1)
    throw Error("Multiple signatures require external review");
  const [, start, end, len] = ranges[0].map(Number);
  if (end + len !== bytes.length || end <= start)
    throw Error("File changed after signing or incomplete signature");
  const gap = raw.slice(start, end);
  if (
    !/\/Contents\s*$/.test(raw.slice(start - 50, start)) ||
    !/^<[a-fA-F0-9]+>$/.test(gap)
  )
    throw Error("Invalid signature coverage");
  const info = new ContentInfo({
    schema: asn.fromBER(hexToBytes(gap.slice(1, -1))).result,
  });
  const cms = new SignedData({ schema: info.content });
  if (
    cms.encapContentInfo.eContent ||
    cms.signerInfos.length !== 1 ||
    cms.certificates?.length !== 1 ||
    cms.signerInfos[0].digestAlgorithm.algorithmId !== "2.16.840.1.101.3.4.2.1"
  )
    throw Error("Unsupported signature profile");
  const content = concatBytes(bytes.slice(0, start), bytes.slice(end));
  if (
    !(await cms.verify({ signer: 0, data: content.buffer, checkChain: false }))
  )
    throw Error("Invalid document signature");
  return hash(
    new Uint8Array(
      cms.certificates[0].subjectPublicKeyInfo.toSchema().toBER(false),
    ),
  );
}
