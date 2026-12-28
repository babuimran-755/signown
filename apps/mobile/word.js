import * as CFB from "cfb";
import { unzipSync, zipSync, strFromU8, strToU8 } from "fflate";
import { canvas } from "./art.js";
import { decode } from "./signing.js";

// Read the Word 97–2003 piece table. Never execute macros, links or embedded code.
function legacy(bytes) {
  const compound = CFB.read(bytes, { type: "array" });
  const stream = (name) => new Uint8Array(CFB.find(compound, name).content);
  const word = stream("WordDocument"),
    d = new DataView(word.buffer);
  const flags = d.getUint16(10, true);
  if (flags & 0x100 || d.getUint16(2, true) < 193)
    throw Error("Unsupported or encrypted DOC");
  const table = stream(flags & 512 ? "1Table" : "0Table");
  const view = new DataView(table.buffer);
  let at = d.getUint32(418, true);
  while (table[at] === 1) at += 3 + view.getUint16(at + 1, true);
  if (table[at] !== 2) throw Error("Missing Word text table");
  const count = (view.getUint32(at + 1, true) - 4) / 12;
  at += 5;
  if (!Number.isInteger(count) || count < 1 || count > 50000)
    throw Error("Unsupported Word text table");
  const total = d.getUint32(76, true);
  let text = "";
  for (let i = 0; i < count; i++) {
    const start = view.getUint32(at + i * 4, true);
    if (start >= total) break;
    const len = Math.min(total, view.getUint32(at + i * 4 + 4, true)) - start;
    const ptr = view.getUint32(at + 4 * (count + 1) + 8 * i + 2, true);
    const compressed = ptr & 0x40000000;
    const offset = compressed ? (ptr & 0x3fffffff) / 2 : ptr;
    const end = offset + len * (compressed ? 1 : 2);
    if (len < 0 || end > word.length || text.length + len > 100000)
      throw Error("Unsupported Word text size");
    text += new TextDecoder(compressed ? "windows-1252" : "utf-16le").decode(
      word.subarray(offset, end),
    );
  }
  return text.replace(/\r/g, "\n").replace(/[\x00-\x09\x0b-\x1f]/g, " ");
}
export function wordPages(bytes) {
  let text;
  if (bytes[0] === 0xd0) text = legacy(bytes);
  else {
    const xml = unzipSync(bytes, {
      filter: (f) => f.name === "word/document.xml" && f.originalSize < 5000000,
    })["word/document.xml"];
    if (!xml || xml.length > 5000000) throw Error("Unsupported Word document");
    const dom = new DOMParser().parseFromString(
      strFromU8(xml),
      "application/xml",
    );
    text = [...dom.getElementsByTagNameNS("*", "p")]
      .map((p) =>
        [...p.getElementsByTagNameNS("*", "t")]
          .map((t) => t.textContent)
          .join(""),
      )
      .join("\n");
  }
  if (!text.trim() || text.length > 100000)
    throw Error("Missing or oversized Word text");
  const g = canvas(10, 10).getContext("2d");
  g.font = "24px serif";
  let lines = [];
  for (const p of text.split("\n")) {
    let line = "";
    for (const token of p.split(/(\s+)/)) {
      if (g.measureText(line + token).width > 990) {
        lines.push(line);
        line = "";
      }
      line += token;
    }
    lines.push(line);
  }
  if (lines.length > 2000) throw Error("Word file too large");
  const pages = [];
  while (lines.length) pages.push(lines.splice(0, 40));
  return pages;
}
export function wordCanvas(lines) {
  const c = canvas(1190, 1684),
    g = c.getContext("2d");
  g.fillStyle = "white";
  g.fillRect(0, 0, c.width, c.height);
  g.font = "24px serif";
  g.fillStyle = "black";
  lines.forEach((l, i) => g.fillText(l, 100, 120 + 36 * i, 990));
  return c;
}
const xml = (s) =>
  strToU8('<?xml version="1.0" encoding="UTF-8" standalone="yes"?>' + s);
const escape = (s) =>
  s.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");
export function editable(pages, marks) {
  const rel =
    "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
  const relationships = (items) =>
    xml(
      '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">' +
        items +
        "</Relationships>",
    );
  const files = {
    "[Content_Types].xml": xml(
      '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="png" ContentType="image/png"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>',
    ),
    "_rels/.rels": relationships(
      '<Relationship Id="main" Type="' +
        rel +
        '/officeDocument" Target="word/document.xml"/>',
    ),
  };
  files["word/_rels/document.xml.rels"] = relationships(
    marks
      .map((m, i) => {
        files["word/media/" + i + ".png"] = decode(m.src.split(",")[1]);
        return (
          '<Relationship Id="img' +
          i +
          '" Type="' +
          rel +
          '/image" Target="media/' +
          i +
          '.png"/>'
        );
      })
      .join(""),
  );
  let body = "";
  pages.forEach((lines, page) =>
    lines.forEach((line, n) => {
      body +=
        "<w:p><w:pPr>" +
        (page && n === 0 ? "<w:pageBreakBefore/>" : "") +
        '<w:spacing w:before="0" w:after="0" w:line="360" w:lineRule="exact"/></w:pPr>';
      if (!n)
        marks.forEach((m, i) => {
          if (m.page !== page) return;
          body +=
            '<w:r><w:pict><v:shape id="mark' +
            i +
            '" stroked="f" style="position:absolute;mso-position-horizontal-relative:page;mso-position-vertical-relative:page;margin-left:' +
            (m.x - m.w / 2) * 595 +
            "pt;margin-top:" +
            (m.y - m.h / 2) * 842 +
            "pt;width:" +
            m.w * 595 +
            "pt;height:" +
            m.h * 842 +
            "pt;rotation:" +
            m.angle +
            ";z-index:" +
            (i + 1) +
            '"><v:imagedata r:id="img' +
            i +
            '"/></v:shape></w:pict></w:r>';
        });
      body +=
        '<w:r><w:rPr><w:rFonts w:ascii="Times New Roman"/><w:sz w:val="24"/></w:rPr><w:t xml:space="preserve">' +
        escape(line) +
        "</w:t></w:r></w:p>";
    }),
  );
  files["word/document.xml"] = xml(
    '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="' +
      rel +
      '" xmlns:v="urn:schemas-microsoft-com:vml"><w:body>' +
      body +
      '<w:sectPr><w:pgSz w:w="11900" w:h="16840"/><w:pgMar w:top="1000" w:left="1000" w:bottom="1000" w:right="1000"/></w:sectPr></w:body></w:document>',
  );
  return zipSync(files);
}
