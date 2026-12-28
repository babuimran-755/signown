import { unzipSync } from "fflate";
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
    "/signown-icon.svg": "image/svg+xml",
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
      if (op === "listen") result = "Put my signature bottom right on page two";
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
  await p.locator(".brand-welcome").evaluate(async img=>{await img.decode();if(!img.naturalWidth)throw Error("Missing logo")});
  await p.getByText("Created by Abdullah Imran",{exact:true}).waitFor();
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
    editable(
      [["Contract text", "", "Client signature: _________________"]],
      [],
    ),
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
  );
  await click("Review text");
  await click("Auto place");
  await p.locator('#sheet img[alt="Signature 2"]').waitFor();
  assert.ok(
    await p
      .locator("#sheet img.chosen")
      .evaluate((i) => parseFloat(i.style.top) < 20),
  );
  await click("Tell where");
  await p.locator("#answer").fill("bottom left");
  await click("Place");
  await p.waitForFunction(
    () =>
      parseFloat(document.querySelector("#sheet img.chosen")?.style.top) > 80,
  );
  await click("Review & sign");
  await click("Editable Word copy");
  await click("Approve");
  await p.waitForSelector("text=Recent documents");
  assert.equal(String.fromCharCode(...outputs[1].slice(0, 2)), "PK");
  // A genuine empty /Sig widget with SigFlags=1 is not a previously signed document.
  const objects = [
    "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [4 0 R] /SigFlags 1 >> >>",
    "<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 >>",
    "<< /Type /Page /MediaBox [0 0 600 800] /Parent 2 0 R /Annots [4 0 R] >>",
    "<< /Type /Annot /Subtype /Widget /FT /Sig /T (Customer) /Rect [300 200 500 260] /P 3 0 R /F 4 >>",
    "<< /Type /Page /MediaBox [0 0 600 800] /Parent 2 0 R >>",
  ];
  let fixture = "%PDF-1.7\n",
    offsets = [];
  objects.forEach((s, i) => {
    offsets.push(fixture.length);
    fixture += i + 1 + " 0 obj\n" + s + "\nendobj\n";
  });
  const start = fixture.length;
  fixture +=
    "xref\n0 6\n0000000000 65535 f \n" +
    offsets.map((o) => String(o).padStart(10, "0") + " 00000 n \n").join("") +
    "trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n" +
    start +
    "\n%%EOF";
  await pick("＋ Choose a file", "form.pdf", fixture, "application/pdf");
  await p.locator(".target").waitFor();
  await click("›");
  await p.waitForSelector("text=Page 2 / 2");
  await click("Auto place");
  const mark = p.locator("#sheet img.chosen");
  await mark.waitFor();
  const coords = () =>
    mark.evaluate((i) =>
      [i.style.left, i.style.top, i.style.width].map(parseFloat),
    );
  const [x, y, width] = await coords();
  assert.ok(Math.abs(x - 66.67) < 0.1 && Math.abs(y - 71.25) < 0.1);
  await p.locator(".handle[data-mode=size]").scrollIntoViewIfNeeded();
  const handle = await p.locator(".handle[data-mode=size]").boundingBox();
  await p.mouse.move(handle.x + 18, handle.y + 18);
  await p.mouse.down();
  await p.mouse.move(handle.x + 35, handle.y + 22, { steps: 4 });
  assert.ok((await coords())[2] > width);
  await p.mouse.up();
  await click("Undo");
  await click("Tell where");
  await click("Speak placement");
  await p.waitForFunction(() =>
    document.getElementById("answer")?.value.includes("page two"),
  );
  await click("Place");
  await p.waitForSelector("text=Page 2 / 2");
  await mark.waitFor();
  assert.ok((await coords())[0] > 75 && (await coords())[1] > 85);
  const sheet = await p.locator("#sheet").boundingBox();
  await p.mouse.move(sheet.x + 20, sheet.y + 70);
  await p.mouse.down();
  await p.mouse.move(sheet.x + 140, sheet.y + 120, { steps: 5 });
  assert.ok((await coords())[0] < 40);
  await p.mouse.up();
  await click("Review & sign");
  await click("Approve & save PDF");
  await p.waitForSelector("text=Recent documents");
  assert.ok(await verify(outputs[2]));
  const signed = await PDF.load(outputs[2]);
  assert.equal(
    signed
      .getForm()
      .getSignatureFields()
      .find((f) => f.name === "Customer")
      .isSigned(),
    true,
  );
  const [cutout, photo] = await p.evaluate(() => {
    const c = document.createElement("canvas");
    c.width = 320;
    c.height = 140;
    const g = c.getContext("2d");
    g.fillStyle = "rgba(12,48,131,0.5)";
    g.fillRect(30, 64, 260, 12);
    const cutout = c.toDataURL();
    g.globalCompositeOperation = "destination-over";
    g.fillStyle = "white";
    g.fillRect(0, 0, c.width, c.height);
    return [cutout, c.toDataURL("image/jpeg")].map((s) => s.split(",")[1]);
  });
  for (const format of ["png", "jpeg"]) {
    const transparent = format === "png";
    if (transparent)
      await pick(
        "＋ Choose a file",
        "contract.pdf",
        fixture,
        "application/pdf",
      );
    else {
      await pick(
        "＋ Choose a file",
        "contract.docx",
        editable([["Client signature: __________"]], []),
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
      );
      await click("Review text");
    }
    await pick(
      "Import signature",
      "scan." + format,
      Buffer.from(transparent ? cutout : photo, "base64"),
      "image/" + format,
    );
    await p.getByRole("button", { name: "Save & place" }).waitFor();
    if (transparent) {
      assert.ok(await p.locator("#preserve").isChecked());
      const alpha = await p
        .locator("#preview canvas")
        .evaluate((c) => c.getContext("2d").getImageData(70, 70, 1, 1).data[3]);
      assert.ok(alpha >= 127 && alpha <= 128);
    } else {
      const alpha = await p
        .locator("#preview canvas")
        .evaluate((c) => c.getContext("2d").getImageData(1, 1, 1, 1).data[3]);
      assert.equal(alpha, 0);
    }
    await click("Rotate");
    await click("Save & place");
    await p.locator("#answer").fill("Imported " + format);
    await click("Continue");
    await p.locator('#sheet img[alt="Imported ' + format + '"]').waitFor();
    await click("Auto place");
    await click("Review & sign");
    if (transparent) await click("Approve & save PDF");
    else {
      await click("Editable Word copy");
      await click("Approve");
    }
    await p.waitForSelector("text=Recent documents");
    if (transparent) assert.ok(await verify(outputs.at(-1)));
    else assert.ok(unzipSync(outputs.at(-1))["word/media/0.png"].length > 0);
  }
  console.log(engine.name(), "offline editor smoke test passed");
} finally {
  server.close();
  await browser.close();
}
