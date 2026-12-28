import { chromium, webkit } from "playwright-core";
import { generateKeyPairSync, sign } from "node:crypto";
import { createServer } from "node:http";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { pathToFileURL } from "node:url";
import assert from "node:assert/strict";
import { PDF } from "@libpdf/core";
import { editable } from "../word.js";
import { verify } from "../signing.js";

const engine = process.argv.includes("--webkit") ? webkit : chromium;
const web = engine === webkit;
const server = createServer((req, res) => {
  const mime = {
    "/index.html": "text/html",
    "/studio.js": "application/javascript",
    "/style.css": "text/css",
  }[req.url];
  if (!mime) {
    res.writeHead(404);
    res.end();
    return;
  }
  res.writeHead(200, { "Content-Type": mime });
  res.end(readFileSync("dist" + req.url));
});
const browser = await engine.launch({
  executablePath: process.env.TEST_BROWSER,
});
try {
  const { privateKey, publicKey } = generateKeyPairSync("ec", {
    namedCurve: "prime256v1",
  });
  const records = new Map(),
    outputs = [];
  let unlocked = false;
  const p = await browser.newPage({ viewport: { width: 390, height: 844 } });
  p.setDefaultTimeout(12000);
  p.on("pageerror", (e) => console.error(e));
  await p.exposeFunction("send", async (raw) => {
    const { id, op, name, value } = JSON.parse(raw);
    let result = "";
    if (op === "exists") result = records.has("index") ? "yes" : "";
    else if (op === "unlock") unlocked = true;
    else if (op === "lock") unlocked = false;
    else {
      assert.ok(unlocked);
      if (op === "write") records.set(name, value);
      if (op === "read") result = records.get(name) || "";
      if (op === "public")
        result = publicKey
          .export({ type: "spki", format: "der" })
          .toString("base64");
      if (op === "approve")
        result = sign(
          "sha256",
          Buffer.from(value, "base64"),
          privateKey,
        ).toString("base64");
      if (op === "export")
        outputs.push(new Uint8Array(Buffer.from(value, "base64")));
    }
    await p.evaluate(([id, r]) => window.receive(id, r, ""), [id, result]);
  });
  await p.addInitScript(() => (window.Phone = { send: (m) => window.send(m) }));
  if (!web)
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  await p.goto(
    web
      ? pathToFileURL(resolve("dist/index.html")).href
      : "http://127.0.0.1:" + server.address().port + "/index.html",
  );
  const click = (name) => p.getByRole("button", { name, exact: true }).click();
  async function pick(name, filename, bytes, mimeType) {
    const [picker] = await Promise.all([
      p.waitForEvent("filechooser"),
      click(name),
    ]);
    await picker.setFiles({
      name: filename,
      mimeType,
      buffer: Buffer.from(bytes),
    });
  }
  await click("Continue offline");
  await click("Stamp");
  await click("Save to library");
  await click("Continue");
  await click("Scan ink");
  const png = await p.evaluate(() => {
    const c = document.createElement("canvas");
    c.width = 400;
    c.height = 200;
    const g = c.getContext("2d");
    const paper = g.createLinearGradient(0, 0, 400, 200);
    paper.addColorStop(0, "#ffffff");
    paper.addColorStop(1, "#b7b7b7");
    g.fillStyle = paper;
    g.fillRect(0, 0, 400, 200);
    g.strokeStyle = "#142648";
    g.lineWidth = 4;
    g.beginPath();
    g.moveTo(70, 100);
    g.bezierCurveTo(220, 30, 170, 190, 330, 80);
    g.stroke();
    return c.toDataURL().split(",")[1];
  });
  await pick(
    "Choose photo",
    "ink.png",
    Buffer.from(png, "base64"),
    "image/png",
  );
  await p.waitForFunction(
    () => document.querySelector("#preview canvas")?.width === 400,
  );
  const stats = await p.evaluate(() => {
    const c = document.querySelector("#preview canvas"),
      d = c.getContext("2d").getImageData(0, 0, c.width, c.height).data;
    return d.filter((x, n) => n % 4 === 3 && x > 180).length;
  });
  assert.ok(stats > 700 && stats < 2000);
  await click("Save to library");
  await click("Continue");
  await p.waitForSelector("text=Recent documents");
  await p.reload();
  await click("Unlock with phone");
  await pick(
    "＋ Choose a file",
    "scan.png",
    Buffer.from(png, "base64"),
    "image/png",
  );
  await click("＋ Mark");
  await click("Stamp 1");
  await click("↻ 5°");
  await click("＋ Mark");
  await p.getByRole("button", { name: "Signature 2", exact: true }).click();
  await p.locator('#sheet img[alt="Signature 2"]').waitFor();
  await click("Review & sign");
  await p.locator("#protect").check();
  for (const field of ["secret", "confirm"])
    await p.locator("#" + field).fill("password123");
  await click("Approve & save PDF");
  await p.waitForSelector("text=Recent documents");
  assert.ok(await verify(outputs[0]));
  const protectedDoc = await PDF.load(outputs[0], {
    credentials: "password123",
  });
  assert.ok(protectedDoc.isAuthenticated && protectedDoc.isEncrypted);
  await pick(
    "＋ Choose a file",
    "Agreement.docx",
    editable([["Contract text"]], []),
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
  );
  await click("Review text");
  await click("＋ Mark");
  await p.getByRole("button", { name: "Signature 2", exact: true }).click();
  await p.locator('#sheet img[alt="Signature 2"]').waitFor();
  await click("Review & sign");
  await click("Editable Word copy");
  await click("Approve");
  await p.waitForSelector("text=Recent documents");
  assert.equal(String.fromCharCode(...outputs[1].slice(0, 2)), "PK");
  console.log(engine.name(), "offline editor smoke test passed");
} finally {
  server.close();
  await browser.close();
}
