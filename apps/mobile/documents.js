import { PDF } from "@libpdf/core";
import * as viewer from "pdfjs-dist/legacy/build/pdf.mjs";
import worker from "pdfjs-dist/legacy/build/pdf.worker.min.mjs?raw";
import { canvas, readImage, scale } from "./art.js";
import { wordPages, wordCanvas } from "./word.js";
import { decode } from "./signing.js";
viewer.GlobalWorkerOptions.workerSrc = URL.createObjectURL(
  new Blob([worker], { type: "text/javascript" }),
);
export async function preview(bytes, password) {
  // Local-file WebKit blocks module workers from opaque origins. Load the same bundled
  // handler directly, which avoids a failing worker request before PDF.js falls back.
  if (location.protocol === "file:" && !globalThis.pdfjsWorker) {
    globalThis.pdfjsWorker = await import(
      /* @vite-ignore */ viewer.GlobalWorkerOptions.workerSrc
    );
  }
  return viewer.getDocument({
    data: bytes.slice(),
    password,
    isEvalSupported: false,
    enableXfa: false,
    stopAtErrors: true,
    maxImageSize: 24000000,
  }).promise;
}
export async function render(pdf, index) {
  const page = await pdf.getPage(index + 1);
  const box = page.getViewport({ scale: 1 });
  const viewport = page.getViewport({
    scale: 1680 / Math.max(box.width, box.height),
  });
  const c = canvas(viewport.width, viewport.height);
  await page.render({ viewport, canvasContext: c.getContext("2d") }).promise;
  page.cleanup();
  return c;
}
export async function convert(files) {
  if (files.reduce((n, f) => n + f.size, 0) > 24000000)
    throw Error("Choose files under 24 MB combined.");
  const first = files[0];
  if (files.length === 1 && /\.pdf$/i.test(first.name))
    return { bytes: new Uint8Array(await first.arrayBuffer()) };
  const pdf = PDF.create();
  function add(c) {
    const image = pdf.embedJpeg(
      decode(c.toDataURL("image/jpeg", 0.94).split(",")[1]),
    );
    const factor = 842 / Math.max(c.width, c.height),
      width = c.width * factor,
      height = c.height * factor;
    pdf
      .addPage({ width, height })
      .drawImage(image, { x: 0, y: 0, width, height });
  }
  let pages;
  if (files.length === 1 && /\.docx?$/i.test(first.name)) {
    pages = wordPages(new Uint8Array(await first.arrayBuffer()));
    for (const lines of pages) add(wordCanvas(lines));
  } else
    for (const f of files) {
      if (!/^image\/(jpeg|png|webp|heic|heif)$/.test(f.type))
        throw Error("Choose one PDF, Word file or a set of images.");
      const url = URL.createObjectURL(f);
      try {
        add(scale(await readImage(url)));
      } finally {
        URL.revokeObjectURL(url);
      }
    }
  return { bytes: await pdf.save(), pages };
}
