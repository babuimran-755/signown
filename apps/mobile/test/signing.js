import test from "node:test";
import assert from "node:assert/strict";
import { generateKeyPairSync, sign } from "node:crypto";
import { PDF } from "@libpdf/core";
import { finalize, verify, deviceCertificate, hash } from "../signing.js";
const { privateKey, publicKey } = generateKeyPairSync("ec", {
  namedCurve: "prime256v1",
});
const spki = new Uint8Array(publicKey.export({ type: "spki", format: "der" }));
const approve = (b) => new Uint8Array(sign("sha256", b, privateKey));
for (const pass of ["", "Strong fixture password"])
  test(
    "Sign and verify " + (pass ? "protected" : "standard") + " PDF",
    async () => {
      const doc = PDF.create();
      doc.addPage();
      const signer = {
        spki,
        certificate: await deviceCertificate(spki, approve),
        keyType: "EC",
        signatureAlgorithm: "ECDSA",
        sign: async (b) => approve(b),
      };
      const bytes = await finalize(await doc.save(), [], signer, pass);
      assert.equal(await verify(bytes), hash(spki));
      const opened = await PDF.load(bytes, { credentials: pass });
      assert.equal(opened.isEncrypted, !!pass);
      if (pass) {
        assert.ok(opened.isAuthenticated);
        assert.equal(
          (await PDF.load(bytes, { credentials: "wrong" })).isAuthenticated,
          false,
        );
      }
      await assert.rejects(verify(new Uint8Array([...bytes, 0])));
      bytes[9] ^= 1;
      await assert.rejects(verify(bytes));
    },
  );

import { position } from "../signing.js";
import { editable } from "../word.js";
import { unzipSync, strFromU8 } from "fflate";
test("Keep the center of a rotated mark on a rotated crop box", () => {
  const m = { x: 0.2, y: 0.7, w: 0.25, h: 0.1, angle: 25, opacity: 0.8 };
  for (const [r, x, y] of [
    [0, 110, 260],
    [90, 360, 180],
    [180, 410, 580],
    [270, 160, 660],
  ]) {
    const p = position({ x: 10, y: 20, width: 500, height: 800 }, r, m);
    assert.ok(Math.abs(p.x + p.width / 2 - x) < 1e-6);
    assert.ok(Math.abs(p.y + p.height / 2 - y) < 1e-6);
    assert.equal(p.rotate.angle, r - 25);
  }
});
test("Visual Word copy includes escaped editable text, a page break and embedded mark", () => {
  const zip = unzipSync(
    editable(
      [["A & B"], ["<Two>"]],
      [
        {
          page: 1,
          x: 0.4,
          y: 0.2,
          w: 0.2,
          h: 0.1,
          angle: 0,
          src: "data:image/png;base64,YQ==",
        },
      ],
    ),
  );
  const xml = strFromU8(zip["word/document.xml"]);
  assert.match(xml, /A &amp; B/);
  assert.match(xml, /&lt;Two&gt;/);
  assert.ok(xml.indexOf("w:pageBreakBefore") < xml.indexOf('r:id="img0"'));
  assert.equal(zip["word/media/0.png"][0], 97);
});
test("Cancelled approval never produces a signed copy", async () => {
  const pdf = PDF.create();
  pdf.addPage();
  const signer = {
    spki,
    certificate: await deviceCertificate(spki, approve),
    keyType: "EC",
    signatureAlgorithm: "ECDSA",
    sign: async () => {
      throw Error("Cancelled");
    },
  };
  await assert.rejects(finalize(await pdf.save(), [], signer), /Cancelled/);
});
