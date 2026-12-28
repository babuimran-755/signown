import { instruction, fit, targets, namedBoxes } from "./placement.js";
import {
  transparentArtwork,
  preserveInk,
  canvas,
  readImage,
  scale,
  clean,
  trim,
  lettering,
} from "./art.js";
import { base64, decode, verify, hash, finalize } from "./signing.js";
import { preview, render, convert } from "./documents.js";
import { editable } from "./word.js";
import {
  phone,
  read,
  write,
  output,
  approve,
  signer,
  backup,
} from "./phone.js";
const $ = (id) => document.getElementById(id),
  app = $("app"),
  dlg = $("dialog");
const esc = (s) =>
  String(s)
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
const uid = () =>
  Array.from(crypto.getRandomValues(new Uint32Array(4))).join("-");
const icons = {
  Home: "M3 10L12 3L21 10V21H15V14H9V21H3Z",
  Library: "M4 4V20M9 4V20M14 5L20 20",
  Verify: "M12 2L21 6V12Q20 19 12 22Q4 19 3 12V6Z M8 12L11 15L16 9",
  Settings: "M3 7H9M14 7H21M3 17H13M18 17H21M9 5H14V9H9ZM13 15H18V19H13Z",
  Sign: "M2 19Q14 -4 12 7T9 17Q19 7 15 16Q17 14 22 15",
  Stamp: "M4 21H20M3 17V13H9L8 6Q8 2 12 2T16 6L15 13H21V17Z",
  Scan: "M3 9V4H8M16 4H21V9M3 15V20H8M16 20H21V15M2 12H22",
};
const icon = (k, n = 22) =>
  `<svg width="${n}" height="${n}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><path d="${icons[k]}"/></svg>`;
let handlers = [],
  state,
  doc,
  stream,
  timeout;
const button = (title, fn, cls = "") =>
  `<button class="${cls}" data-act="${handlers.push(fn) - 1}">${title}</button>`;
const row = (...a) => '<div class="row">' + a.join("") + "</div>";
const tools = (...a) => '<div class="tools">' + a.join("") + "</div>";
function toast(s) {
  $("toast").textContent = s;
  clearTimeout(timeout);
  timeout = setTimeout(() => ($("toast").textContent = ""), 4500);
}
function fail(e) {
  console.error(e);
  if (dlg.open) dlg.close();
  toast(e.message || "Unable to complete operation");
}
window.onunhandledrejection = (e) => fail(e.reason);
document.onclick = async (e) => {
  const el = e.target.closest("[data-act]");
  if (!el) return;
  el.disabled = true;
  try {
    await handlers[el.dataset.act]();
  } catch (err) {
    fail(err);
  } finally {
    el.disabled = false;
  }
};
function ask(title, body = "", ok = "Continue", field = "") {
  return new Promise((resolve) => {
    dlg.innerHTML = `<form method="dialog"><h2>${esc(title)}</h2><p>${esc(body)}</p>${field}<div class="row"><button value="no" type="button" id="cancel">Cancel</button><button value="yes" class="soft">${esc(ok)}</button></div></form>`;
    $("cancel").onclick = () => dlg.close("no");
    dlg.returnValue = "";
    dlg.onclose = () =>
      resolve(dlg.returnValue === "yes" ? ($("answer")?.value ?? true) : null);
    dlg.showModal();
  });
}
const promptText = (label, value = "", password = false) =>
  ask(
    label,
    "",
    "Continue",
    `<input id="answer" aria-label="${esc(label)}" type="${password ? "password" : "text"}" value="${esc(value)}" maxlength="1100" required autocomplete="off">`,
  );
function pick(accept, multiple = false, capture = false) {
  const input = document.createElement("input");
  input.type = "file";
  input.accept = accept;
  input.multiple = multiple;
  if (capture) input.capture = "environment";
  return new Promise((resolve) => {
    input.onchange = () => resolve([...input.files]);
    input.oncancel = () => resolve([]);
    input.click();
  });
}
function screen(title, content, back) {
  stopCamera();
  app.innerHTML = `<header>${back ? button("‹ Back", back) : "<b>" + '<img class="brand-icon" src="signown-icon.svg" alt="">' + "SignOwn</b>"}<span class="secure">● Encrypted on device</span></header>${back ? "<h1>" + esc(title) + "</h1>" : ""}${content}${
    back
      ? ""
      : "<nav>" +
        Object.entries({
          Home: home,
          Library: library,
          Verify: verification,
          Settings: settings,
        })
          .map(([k, fn]) =>
            button(icon(k) + k, fn, k === title ? "active" : ""),
          )
          .join("") +
        "</nav>"
  }`;
  window.scrollTo(0, 0);
}
const save = () => write("index", state);
const assets = () =>
  state.assets.map((a, i) =>
    button(
      `<img src="${a.src}" alt="">${a.star ? "★ " : ""}${esc(a.name)}`,
      () => (doc ? insert(a) : asset(i)),
      "asset",
    ),
  );
const tiles = () =>
  row(
    ...[
      ["Scan", "Scan ink", () => create("Scan")],
      ["Sign", "Draw or type", () => create("Draw")],
      ["Stamp", "Stamp", () => create("Stamp")],
    ].map(([k, l, f]) => button(icon(k, 26) + l, f, "tile")),
  );
function history(all = false) {
  return (
    state.files
      .slice(0, all ? undefined : 4)
      .map(
        (f) =>
          `<div class="card"><b>${esc(f.name)}</b><p>${f.signed ? "Signed PDF" : "Draft"} · ${new Date(f.time).toLocaleDateString()}</p>${tools(
            button(f.signed ? "Details" : "Resume", () => resume(f), "soft"),
            button("Rename", async () => {
              const n = await promptText("Document name", f.name);
              if (n) {
                f.name = n;
                await save();
                library();
              }
            }),
            button(
              "Delete",
              async () => {
                if (await ask("Delete this local copy?", f.name, "Delete")) {
                  state.files = state.files.filter((a) => a !== f);
                  await save();
                  await phone("delete", f.id);
                  library();
                }
              },
              "danger",
            ),
          )}</div>`,
      )
      .join("") ||
    '<div class="empty">Your drafts and signed copies will appear here.</div>'
  );
}
function home() {
  if (doc) doc.pdf.destroy();
  doc = null;
  handlers = [];
  screen(
    "Home",
    `<section class="hero"><h1>Sign a document</h1><p>PDF, Word or photos · Works offline</p>${button("＋  Choose a file", importFile)} ${button("Scan page", () => camera(true))}</section>${tiles()}<h2>My signatures & stamps</h2><div class="grid">${assets().slice(0, 4).join("")}</div>${state.assets.length ? "" : '<div class="empty">Scan your signature or draw one to get started.</div>'}<h2>Recent documents</h2>${history()}`,
  );
}
function library() {
  screen(
    "Library",
    `<h1>Library</h1>${tiles()}<div class="grid">${assets().join("")}</div><h2>Documents</h2><input id="filter" placeholder="Search documents" aria-label="Search documents">${history(true)}`,
  );
  $("filter").oninput = (e) =>
    app
      .querySelectorAll(".card")
      .forEach(
        (c) =>
          (c.hidden = !c.innerText
            .toLowerCase()
            .includes(e.target.value.toLowerCase())),
      );
}
function asset(i) {
  const a = state.assets[i];
  screen(
    a.name,
    `<div class="asset"><img src="${a.src}" alt="Saved mark"></div>` +
      row(
        button(a.star ? "Unfavorite" : "Favorite", async () => {
          a.star = !a.star;
          state.assets.sort((x, y) => Number(!!y.star) - Number(!!x.star));
          await save();
          library();
        }),
        button("Rename", async () => {
          const n = await promptText("Name", a.name);
          if (n) {
            a.name = n;
            await save();
            library();
          }
        }),
      ) +
      row(
        button("Duplicate", async () => {
          state.assets.push({ ...a, name: a.name + " copy" });
          await save();
          library();
        }),
        button("Export PNG", async () => {
          await authorize(
            decode(a.src.split(",")[1]),
            "Export signature image",
          );
          await output("Mark.png", decode(a.src.split(",")[1]), "image/png");
        }),
      ) +
      (a.design
        ? button("Edit design", () => create(a.kind, null, a), "soft")
        : "") +
      button(
        "Delete",
        async () => {
          if (await ask("Delete this saved mark?", a.name, "Delete")) {
            state.assets.splice(i, 1);
            await save();
            library();
          }
        },
        "danger",
      ),
    library,
  );
}
function stopCamera() {
  stream?.getTracks().forEach((t) => t.stop());
  stream = null;
}
function arrange(files) {
  screen(
    "Scan pages",
    "<p>Arrange your pages before creating the PDF.</p>" +
      files
        .map(
          (f, i) =>
            '<div class="card">' +
            esc(f.name) +
            tools(
              button("Move up", () => {
                if (i) {
                  files.splice(i - 1, 0, ...files.splice(i, 1));
                  arrange(files);
                }
              }),
              button("Move down", () => {
                if (i + 1 < files.length) {
                  files.splice(i + 1, 0, ...files.splice(i, 1));
                  arrange(files);
                }
              }),
              button(
                "Remove",
                () => {
                  files.splice(i, 1);
                  files.length ? arrange(files) : home();
                },
                "danger",
              ),
            ) +
            "</div>",
        )
        .join("") +
      button("Scan another page", () => camera(true, files), "soft") +
      button(
        "Open " + files.length + " pages",
        () => openFiles(files),
        "primary",
      ),
    home,
  );
  app.querySelectorAll(".card").forEach(async (el, i) => {
    const url = URL.createObjectURL(files[i]);
    try {
      el.prepend(scale(await readImage(url), 480));
    } finally {
      URL.revokeObjectURL(url);
    }
  });
}
async function camera(page = false, files = []) {
  const back = () =>
    page ? (files.length ? arrange(files) : home()) : create("Scan");
  screen(
    page ? "Scan document" : "Scan signature",
    '<p>Use even light and fill the frame. Keep the phone parallel to the paper.</p><video autoplay playsinline muted id="video"></video>' +
      button(
        "Capture",
        async () => {
          const v = $("video");
          if (!v.videoWidth) throw Error("Wait for the camera");
          const c = canvas(v.videoWidth, v.videoHeight);
          c.getContext("2d").drawImage(v, 0, 0);
          stopCamera();
          if (page)
            c.toBlob(
              (blob) =>
                arrange([
                  ...files,
                  new File([blob], "Scan " + (files.length + 1) + ".jpg", {
                    type: "image/jpeg",
                  }),
                ]),
              "image/jpeg",
              0.95,
            );
          else create("Scan", scale(c));
        },
        "primary",
      ) +
      button("Choose a photo", async () => {
        const chosen = await pick("image/*", false, true);
        if (chosen.length)
          page ? arrange([...files, ...chosen]) : await fromPhoto(chosen[0]);
      }),
    back,
  );
  stream = await navigator.mediaDevices.getUserMedia({
    video: { facingMode: { ideal: "environment" }, width: { ideal: 2560 } },
  });
  if ($("video")) $("video").srcObject = stream;
  else stopCamera();
}
async function importSignature() {
  const current = doc;
  const [f] = await pick("image/png,image/jpeg,.png,.jpg,.jpeg");
  if (!f || current !== doc || !doc || doc.review) return;
  if (f.size > 24000000) throw Error("Choose a signature smaller than 24 MB.");
  const header = new Uint8Array(await f.slice(0, 8).arrayBuffer());
  if (!(
    (header[0] === 255 && header[1] === 216 && header[2] === 255) ||
    [137, 80, 78, 71, 13, 10, 26, 10].every((n, i) => header[i] === n)
  ))
    throw Error("Choose a PNG or JPEG signature.");
  await fromPhoto(f);
}
async function fromPhoto(f) {
  const url = URL.createObjectURL(f);
  try {
    const current = doc;
    const photo = scale(await readImage(url));
    if (current === doc && state) create("Scan", photo);
  } finally {
    URL.revokeObjectURL(url);
  }
}
const authorize = async (bytes, why) => {
  await phone("public", "Device approval");
  await approve(
    new TextEncoder().encode("SignOwn:export:v1|" + hash(bytes)),
    why,
  );
};
const returnToDoc = () => {
  if (!doc) return home();
  doc.destination = null;
  return editor();
};

function create(kind, photo, existing) {
  const scan = kind === "Scan",
    draw = kind === "Draw",
    stamp = kind === "Stamp",
    d = existing?.design || {};
  let base,
    c = canvas(1400, 580),
    logo,
    mode = "ink",
    undo = [],
    redo = [],
    original = photo;
  const field = (k, label, value = "") =>
    `<label>${label}<input id="${k}" maxlength="80" value="${esc(d[k] ?? value)}"></label>`;
  const select = (k, list) =>
    `<select id="${k}" aria-label="${k}">${list.map((l) => "<option " + (d[k] === l ? "selected" : "") + ">" + l + "</option>").join("")}</select>`;
  function show() {
    $("preview").replaceChildren(c);
    if (draw || scan) brush();
  }
  function refresh() {
    if (scan && photo) {
      if ($("compare").checked) {
        $("preview").replaceChildren(photo);
        return;
      }
      const keep = $("preserve")?.checked;
      $("strength").disabled = $("denoise").disabled = !!keep;
      c = keep
        ? preserveInk(photo, $("original").checked ? null : $("ink").value)
        : clean(
            photo,
            Number($("strength").value),
            $("original").checked ? null : $("ink").value,
            $("denoise").checked,
          );
      base = scale(c);
    }
    if (!draw && !scan) c = lettering({ ...design(), logo });
    show();
  }
  function design() {
    return Object.fromEntries(
      ["text", "ink", "font", "shape", "top", "bottom"].map((k) => [
        k,
        $(k)?.value ?? (k === "shape" ? "Signature" : ""),
      ]),
    );
  }
  function brush() {
    let start, last;
    function pos(e) {
      const r = c.getBoundingClientRect();
      const s = Math.min(r.width / c.width, r.height / c.height);
      return [
        (e.clientX - r.left - r.width / 2) / s + c.width / 2,
        (e.clientY - r.top - r.height / 2) / s + c.height / 2,
      ];
    }
    c.onpointerdown = (e) => {
      if (scan && (!photo || $("compare").checked)) return;
      c.setPointerCapture(e.pointerId);
      start = last = pos(e);
      undo.push(scale(c));
      if (undo.length > 6) undo.shift();
      redo = [];
      c.onpointermove(e);
    };
    c.onpointermove = (e) => {
      if (!last || mode === "crop") return;
      const g = c.getContext("2d"),
        p = pos(e);
      g.save();
      g.lineCap = "round";
      g.strokeStyle = $("ink").value;
      g.lineWidth = Number($("width").value) * (mode === "erase" ? 3 : 1);
      if (mode === "restore" && base) {
        g.beginPath();
        g.arc(...p, g.lineWidth, 0, Math.PI * 2);
        g.clip();
        g.clearRect(0, 0, c.width, c.height);
        g.drawImage(base, 0, 0);
        g.restore();
        last = p;
        return;
      }
      if (mode === "erase") g.globalCompositeOperation = "destination-out";
      g.beginPath();
      g.moveTo(...last);
      g.lineTo(p[0] + 0.01, p[1]);
      g.stroke();
      g.restore();
      last = p;
    };
    c.onpointerup = (e) => {
      last = null;
      if (mode !== "crop" || !start) return;
      const [x, y] = pos(e),
        w = Math.abs(start[0] - x),
        h = Math.abs(start[1] - y);
      if (w < 12 || h < 12 || w > c.width || h > c.height) return;
      const cropped = canvas(w, h);
      cropped
        .getContext("2d")
        .drawImage(c, -Math.min(x, start[0]), -Math.min(y, start[1]));
      c = cropped;
      base = scale(c);
      mode = "erase";
      show();
    };
    c.onpointercancel = () => (last = null);
  }
  async function done() {
    if (scan && (!photo || $("compare").checked))
      throw Error("Choose a photo and turn off Compare.");
    if (!scan && !draw && !$("text").value.trim())
      throw Error("Enter text first.");
    const name = await promptText(
      "Save as",
      existing?.name ||
        (stamp ? "Stamp" : "Signature") + " " + (state.assets.length + 1),
    );
    if (!name) return;
    const a = { name, kind, src: trim(c).toDataURL() };
    if (!draw && !scan) a.design = { ...design(), logo: logo?.toDataURL() };
    if (existing) Object.assign(existing, a);
    else state.assets.unshift(a);
    await save();
    if (doc) {
      const destination = doc.destination;
      doc.destination = null;
      await editor();
      await insert(a, destination);
    } else home();
  }
  screen(
    "Create a mark",
    tools(
      ...["Scan", "Draw", "Type", "Stamp"].map((k) =>
        button(k, () => create(k), k === kind ? "active" : ""),
      ),
    ) +
      (scan
        ? row(
            button("Camera", () => camera()),
            button("Choose photo", async () => {
              const [f] = await pick("image/*");
              if (f) await fromPhoto(f);
            }),
          )
        : "") +
      '<div id="preview"></div>' +
      (scan && photo && transparentArtwork(photo)
        ? '<label><input id="preserve" type="checkbox" checked> Keep PNG transparency</label>'
        : "") +
      (scan
        ? '<label>Background removal<input id="strength" type="range" min="1" max="85" value="18"></label><label><input type="checkbox" id="original" checked> Original ink</label><label><input type="checkbox" id="denoise" checked> Remove specks</label><label><input type="checkbox" id="compare"> Compare original</label><small>Changing cleanup resets manual edits.</small>'
        : "") +
      (draw || scan
        ? tools(
            button("Pen", () => (mode = "ink")),
            button("Erase", () => (mode = "erase")),
            ...(scan
              ? [button("Restore brush", () => (mode = "restore"))]
              : []),
            button("Rotate", () => {
              undo.push(c);
              redo = [];
              const next = canvas(c.height, c.width),
                g = next.getContext("2d");
              g.translate(c.height, 0);
              g.rotate(Math.PI / 2);
              g.drawImage(c, 0, 0);
              c = next;
              base = scale(c);
              show();
            }),
            button("Crop", () => {
              mode = "crop";
              toast("Drag diagonally across the area to keep");
            }),
            button("Undo", () => {
              if (undo.length) {
                redo.push(c);
                c = undo.pop();
                show();
              }
            }),
            button("Redo", () => {
              if (redo.length) {
                undo.push(c);
                c = redo.pop();
                show();
              }
            }),
            button("Reset", () => {
              c = canvas(1400, 580);
              photo = original;
              refresh();
            }),
          ) +
          '<label>Brush size<input type="range" id="width" min="2" max="48" value="10"></label>'
        : (stamp
            ? select("shape", ["Seal", "Rectangle", "Oval"]) +
              field("top", "Upper text", "SIGNOWN")
            : "") +
          field("text", "Main text", stamp ? "APPROVED" : "Your name") +
          (stamp
            ? field("bottom", "Lower text", new Date().toLocaleDateString()) +
              button("Seal logo", async () => {
                const [f] = await pick("image/*");
                if (f) {
                  const url = URL.createObjectURL(f);
                  try {
                    logo = scale(await readImage(url), 400);
                  } finally {
                    URL.revokeObjectURL(url);
                  }
                  $("shape").value = "Seal";
                  refresh();
                }
              })
            : "") +
          select(
            "font",
            stamp
              ? ["sans-serif", "serif", "monospace"]
              : ["cursive", "serif", "sans-serif"],
          )) +
      `<label>Ink color<input type="color" id="ink" value="${esc(d.ink || "#173e87")}"></label>` +
      button(doc ? "Save & place" : "Save to library", done, "primary"),
    returnToDoc,
  );
  app.querySelectorAll("input,select").forEach(
    (el) =>
      (el.oninput = () => {
        if (scan && el.id === "ink") $("original").checked = false;
        if (el.id === "compare") {
          if (el.checked && photo) $("preview").replaceChildren(photo);
          else show();
          return;
        }
        if (el.id !== "width") {
          undo = [];
          redo = [];
          refresh();
        }
      }),
  );
  if (d.logo)
    readImage(d.logo).then((i) => {
      logo = scale(i);
      refresh();
    });
  if (scan) mode = "erase";
  refresh();
}
async function importFile() {
  const files = await pick("application/pdf,.docx,.doc,image/*", true);
  if (files.length > 1 && files.every((f) => f.type.startsWith("image/")))
    return arrange(files);
  if (files.length) await openFiles(files);
}
async function openFiles(files) {
  if (
    /\.docx?$/i.test(files[0].name) &&
    !(await ask(
      "Review Word text conversion",
      "Only body text is rebuilt. Pictures, tables, headers, formatting and page breaks may change or disappear. For exact layout, import a PDF.",
      "Review text",
    ))
  )
    return;
  toast("Preparing pages…");
  const { bytes, pages } = await convert(files);
  await loadDoc({
    name: files[0].name.replace(/\.[^.]+$/, ""),
    id: uid(),
    src: base64(bytes),
    pages,
    marks: [],
    page: 0,
  });
  await draft();
}
async function loadDoc(data) {
  let pdf,
    password = "";
  const bytes = decode(data.src);
  if (/\/ByteRange\s*\[/.test(new TextDecoder("latin1").decode(bytes)))
    throw Error(
      "Existing signature detected. Use Verify or choose the unsigned original.",
    );
  try {
    pdf = await preview(bytes, password);
  } catch (e) {
    if (e.name !== "PasswordException") throw e;
    password = await promptText("PDF password", "", true);
    if (!password) throw Error("Opening cancelled");
    pdf = await preview(bytes, password);
  }
  doc = { ...data, pdf, password, selected: -1, past: [], future: [] };
  toast("");
  await editor();
}
async function record(data, signed) {
  const { id, name } = data;
  await write(id, data);
  state.files = [
    { id, name, signed, time: Date.now() },
    ...state.files.filter((f) => f.id !== id),
  ];
  await save();
}
async function draft() {
  const { id, name, src, pages, marks, page } = doc;
  await record({ id, name, src, pages, marks, page }, false);
}
async function resume(f) {
  const data = await read(f.id);
  if (!data) throw Error("Local copy missing");
  data.name = f.name;
  if (!f.signed) return loadDoc(data);
  const bytes = decode(data.src),
    fp = await verify(bytes);
  screen(
    f.name,
    `<div class="card"><b>Integrity verified</b><p>${new Date(f.time).toLocaleString()} · ${data.protected ? "Password protected" : "Standard PDF"}</p><small>Signing key<br>${fp}<br><br>SHA-256<br>${hash(bytes)}</small></div>` +
      button("Save a copy", () => output(f.name + ".pdf", bytes), "primary") +
      (apiBase
        ? button(
            "Publish verification record",
            () => publish(bytes, fp, data),
            "soft",
          )
        : ""),
    library,
  );
}
async function verification() {
  screen(
    "Verify",
    `<h1>Verify a PDF</h1><p>Check a SignOwn signature directly on your phone. Your file stays here.</p>${button(
      "Choose signed PDF",
      async () => {
        const [f] = await pick("application/pdf");
        if (!f) return;
        $("result").textContent = "Checking signature…";
        try {
          const bytes = new Uint8Array(await f.arrayBuffer()),
            fp = await verify(bytes);
          const own = (await read("certificate"))?.id === fp;
          $("result").innerHTML =
            `<b>Integrity verified</b><p>${own ? "Matches your saved device key" : "Unknown signer · Identity not verified"}</p>Public key fingerprint<br>${fp}<p>Offline check. Current revocation status unavailable.</p>`;
        } catch (e) {
          $("result").textContent = "Could not verify. " + e.message;
        }
      },
      "primary",
    )}<div id="result" class="card">Supports single SignOwn CMS signatures.</div>`,
  );
}

const clamp = (n, min, max) => Math.min(max, Math.max(min, n));
function checkpoint() {
  doc.past.push(structuredClone(doc.marks));
  if (doc.past.length > 40) doc.past.shift();
  doc.future = [];
}
// The same mark object drives the live preview, draft and final export.
function showHandles(img, m) {
  const sheet = $("sheet");
  sheet.querySelectorAll(".handle").forEach((b) => b.remove());
  if (m.locked || doc.review) return;
  const place = () => {
    const r = sheet.getBoundingClientRect();
    const angle = (m.angle * Math.PI) / 180;
    for (const b of sheet.querySelectorAll(".handle")) {
      const dx = (m.w * r.width) / 2,
        dy =
          (b.dataset.mode === "size" ? 1 : -1) *
          Math.max(23, (m.h * r.height) / 2);
      b.style.left =
        clamp(
          m.x * r.width + dx * Math.cos(angle) - dy * Math.sin(angle),
          15,
          r.width - 15,
        ) + "px";
      b.style.top =
        clamp(
          m.y * r.height + dx * Math.sin(angle) + dy * Math.cos(angle),
          15,
          r.height - 15,
        ) + "px";
    }
  };
  for (const mode of ["size", "turn"]) {
    const b = document.createElement("button");
    b.className = "handle";
    b.dataset.mode = mode;
    b.textContent = mode === "size" ? "↘" : "↻";
    b.setAttribute(
      "aria-label",
      mode === "size" ? "Drag to resize" : "Drag to rotate",
    );
    b.onpointerdown = (e) => {
      e.stopPropagation();
      if (!e.isPrimary) return;
      b.setPointerCapture(e.pointerId);
      const start = { ...m },
        r = sheet.getBoundingClientRect();
      const relative = (p) => [
        p.clientX - r.left - r.width * start.x,
        p.clientY - r.top - r.height * start.y,
      ];
      const [x, y] = relative(e);
      checkpoint();
      b.onpointermove = (p) => {
        const [u, v] = relative(p);
        Object.assign(m, start);
        if (mode === "size") {
          const k = clamp(
            Math.hypot(u, v) / Math.max(1, Math.hypot(x, y)),
            0.025 / start.w,
            1 / start.w,
          );
          m.w *= k;
          m.h *= k;
        } else
          m.angle = Math.round(
            start.angle +
              ((Math.atan2(v, u) - Math.atan2(y, x)) * 180) / Math.PI,
          );
        bound(m);
        paint(img, m);
        place();
      };
      b.onpointerup = b.onpointercancel = () => {
        b.onpointermove = null;
        draft();
      };
    };
    sheet.append(b);
  }
  place();
}
function paint(img, m) {
  img.style.cssText =
    "width:" +
    100 * m.w +
    "%;height:" +
    100 * m.h +
    "%;left:" +
    100 * m.x +
    "%;top:" +
    100 * m.y +
    "%;transform:translate(-50%,-50%) rotate(" +
    m.angle +
    "deg);opacity:" +
    m.opacity;
}

function showTargets() {
  const sheet = $("sheet");
  sheet.querySelectorAll(".target").forEach((b) => b.remove());
  if (doc.review || (doc.selected >= 0 && !doc.choices)) return;
  const boxes = doc.choices || doc.info.boxes;
  boxes.forEach((box, i) => {
    if (
      !doc.choices &&
      doc.marks.some(
        (m) =>
          m.page === doc.page &&
          Math.abs(m.x - box.x) < box.w / 2 &&
          Math.abs(m.y - box.y) < box.h / 2,
      )
    )
      return;
    const b = document.createElement("button");
    b.className = "target";
    b.textContent = box.uncertain ? "Line " + (i + 1) : "Sign here";
    b.setAttribute(
      "aria-label",
      "Sign here " + (i + 1) + (box.title ? " " + box.title : ""),
    );
    b.style.cssText =
      "width:" +
      box.w * 100 +
      "%;height:" +
      box.h * 100 +
      "%;left:" +
      box.x * 100 +
      "%;top:" +
      box.y * 100 +
      "%";
    b.onpointerdown = (e) => e.stopPropagation();
    b.onclick = () =>
      applyAt(box, doc.choices ? doc.marks[doc.choiceIndex] : null);
    sheet.append(b);
  });
}
function selectSignature(box) {
  const options = state.assets.filter((a) => a.kind !== "Stamp");
  const apply = (a) => insert(a, box);
  if (options.length === 1) return apply(options[0]);
  dlg.innerHTML =
    '<h2>Choose a signature</h2><div class="grid">' +
    options
      .map((a) =>
        button(
          '<img alt="" src="' + a.src + '">' + esc(a.name),
          () => apply(a),
          "asset",
        ),
      )
      .join("") +
    "</div>" +
    button(
      "Scan, draw or type",
      () => {
        dlg.close();
        doc.destination = box;
        create("Scan");
      },
      "primary",
    ) +
    button("Cancel", () => dlg.close());
  dlg.showModal();
}
function applyAt(box, existing) {
  doc.choices = null;
  if (!existing) return selectSignature(box);
  if (existing.locked) throw Error("Unlock this mark before moving it.");
  return change(() => {
    doc.selected = doc.marks.indexOf(existing);
    if (existing.page !== doc.page)
      existing.h *=
        $("sheet").clientWidth / $("sheet").clientHeight / doc.oldRatio;
    Object.assign(existing, fit(existing, box), { page: doc.page });
    bound(existing);
    reveal();
  });
}
function reveal() {
  const sheet = $("sheet"),
    m = doc.marks[doc.selected],
    scroller = $("scroll");
  scroller.scrollTop = sheet.offsetHeight * m.y - scroller.clientHeight / 2;
  scroller.scrollLeft = sheet.offsetWidth * m.x - scroller.clientWidth / 2;
}
async function locate(byText = false) {
  const d = doc;
  let cmd = { page: d.page, auto: true };
  if (byText) {
    const prompt = ask(
      "Where should it go?",
      "Type or speak in English. Try “bottom right on page 2”, “above Client name” or “sign last page”. Check the instruction before placing.",
      "Place",
      '<input id="answer" required aria-label="Placement" placeholder="Bottom right" maxlength="150"><button type="button" class="soft" id="speak">Speak placement</button><p id="heard" role="status"></p>',
    );
    const speak = $("speak"),
      input = $("answer"),
      status = $("heard");
    let listening = false;
    speak.onclick = async () => {
      if (listening) return;
      speak.disabled = listening = true;
      status.textContent = "Listening on this phone…";
      try {
        const text = await phone("listen", "placement");
        if (text) {
          input.value = text;
          status.textContent = "Review the words, then tap Place.";
        } else status.textContent = "No instruction heard. Type it instead.";
      } catch (err) {
        status.textContent = err.message;
      } finally {
        speak.disabled = listening = false;
      }
    };
    const text = await prompt;
    if (listening) phone("stopSpeech", "placement").catch(() => {});
    if (!text || d !== doc) return;
    cmd = instruction(text, d.page, d.pdf.numPages);
  }
  const choiceIndex = d.selected;
  const selected = d.marks[choiceIndex];
  if (selected?.locked)
    throw Error("Unlock the mark or tap Pan to deselect it.");
  const oldRatio = $("sheet").clientWidth / $("sheet").clientHeight;
  function available(info, index) {
    return info.boxes.filter(
      (b) =>
        !d.marks.some(
          (m) =>
            m !== selected &&
            m.page === index &&
            Math.abs(m.x - b.x) < b.w / 2 &&
            Math.abs(m.y - b.y) < b.h / 2,
        ),
    );
  }
  // Inspect other pages without rendering their pixel buffers. Only render the
  // chosen page, so a long contract doesn't need a stack of full-size canvases.
  if (
    !byText &&
    d.pdf.numPages > 1 &&
    !available(d.info, d.page).some((b) => !b.uncertain)
  ) {
    const choices = [],
      origin = d.page;
    dlg.innerHTML =
      '<p id="searching">Finding signature fields…</p>' +
      button("Cancel", () => dlg.close());
    dlg.showModal();
    try {
      for (let i = 0; i < d.pdf.numPages; i++) {
        if (i === origin) continue;
        if (!dlg.open || doc !== d || d.review) return;
        $("searching").textContent =
          "Checking page " + (i + 1) + " of " + d.pdf.numPages;
        const info = await targets(d, i).catch(() => ({ boxes: [] }));
        if (available(info, i).length) choices.push(i);
      }
      if (!dlg.open || doc !== d) return;
    } finally {
      if ($("searching")) dlg.close();
    }
    if (choices.length === 1) cmd.page = choices[0];
    else if (choices.length > 1) {
      const page = await ask(
        "Choose a signing page",
        "Several pages have open signature areas.",
        "Show page",
        '<select id="answer" aria-label="Signing page">' +
          choices
            .map(
              (i) => '<option value="' + i + '">Page ' + (i + 1) + "</option>",
            )
            .join("") +
          "</select>",
      );
      if (page === null || d !== doc) return;
      cmd.page = Number(page);
    }
  }
  if (cmd.page !== d.page) {
    d.page = cmd.page;
    d.selected = -1;
    await editor();
  }
  if (d !== doc) return;
  d.choiceIndex = choiceIndex;
  d.oldRatio = oldRatio;
  let boxes;
  if (cmd.label) boxes = namedBoxes(d.info, cmd);
  else if (cmd.auto) boxes = available(d.info, d.page);
  else {
    const w = 0.28,
      h = 0.095;
    boxes = [
      {
        x: 0.04 + w / 2 + cmd.x * (0.92 - w),
        y: 0.035 + h / 2 + cmd.y * (0.93 - h),
        w,
        h,
      },
    ];
  }
  if (!boxes.length) {
    toast(
      cmd.label
        ? "No matching text on this page. Try a position or tap Place signature."
        : "No open signature line found. Tap Place signature, then tap or draw a box.",
    );
    return;
  }
  if (boxes.length === 1 && !boxes[0].uncertain)
    return applyAt(boxes[0], selected);
  d.choices = boxes;
  showTargets();
  $("sheet").querySelector(".target")?.scrollIntoView({ block: "nearest" });
  toast("Tap the highlighted area you want.");
}
function refreshMarks() {
  doc.choices = null;
  $("sheet")
    .querySelectorAll(".handle")
    .forEach((b) => b.remove());
  showTargets();
  $("sheet").style.touchAction =
    doc.selected >= 0 && !doc.review ? "none" : "auto";
  const sheet = $("sheet");
  sheet.querySelectorAll("img").forEach((i) => i.remove());
  doc.marks.forEach((m, i) => {
    if (m.page !== doc.page) return;
    const img = new Image();
    img.src = m.src;
    img.alt = m.name;
    img.draggable = false;
    if (i === doc.selected && !doc.review) img.className = "chosen";
    paint(img, m);
    if (i === doc.selected && !doc.review) showHandles(img, m);
    sheet.append(img);
    if (doc.review) return;
    img.onpointerdown = (e) => {
      if (!e.isPrimary) return;
      doc.choices = null;
      e.stopPropagation();
      img.setPointerCapture(e.pointerId);
      sheet.querySelectorAll("img").forEach((el) => (el.className = ""));
      img.className = "chosen";
      doc.selected = i;
      showTargets();
      showHandles(img, m);
      sheet.style.touchAction = "none";
      controls();
      if (m.locked) return;
      checkpoint();
      const { x, y } = m;
      img.onpointermove = (event) => {
        m.x = x + (event.clientX - e.clientX) / sheet.clientWidth;
        m.y = y + (event.clientY - e.clientY) / sheet.clientHeight;
        bound(m);
        paint(img, m);
        showHandles(img, m);
      };
      img.onpointerup = img.onpointercancel = () => {
        img.onpointermove = null;
        if (
          m.field &&
          !doc.info.boxes.some(
            (b) =>
              b.field === m.field &&
              Math.abs(m.x - b.x) <= b.w / 2 &&
              Math.abs(m.y - b.y) <= b.h / 2,
          )
        )
          delete m.field;
        draft();
      };
    };
  });
  controls();
}
function bound(m) {
  const ratio = $("sheet").clientWidth / $("sheet").clientHeight;
  const a = (m.angle * Math.PI) / 180,
    s = Math.abs(Math.sin(a)),
    c = Math.abs(Math.cos(a));
  let w = c * m.w + (s * m.h) / ratio,
    h = c * m.h + s * m.w * ratio;
  const scale = Math.max(1, w, h);
  m.w /= scale;
  m.h /= scale;
  w /= scale;
  h /= scale;
  m.x = clamp(m.x, w / 2, 1 - w / 2);
  m.y = clamp(m.y, h / 2, 1 - h / 2);
}
function change(fn) {
  checkpoint();
  fn();
  refreshMarks();
  return draft();
}
function controls() {
  const ui = $("controls"),
    m = doc.marks[doc.selected];
  if (doc.review || !m || m.page !== doc.page) {
    ui.innerHTML = "";
    return;
  }
  const edit = (fn) => () =>
    change(() => {
      fn();
      bound(m);
    });
  const scale = (n) =>
    edit(() => {
      if (m.w * n > 0.015) {
        m.w *= n;
        m.h *= n;
      }
    });
  const nudge = (x, y) =>
    edit(() => {
      m.x += x * 0.003;
      m.y += y * 0.003;
    });
  ui.innerHTML =
    tools(
      button(
        m.locked ? "Unlock" : "Lock",
        edit(() => (m.locked = !m.locked)),
        "soft",
      ),
      ...(m.locked
        ? []
        : [
            button("− Size", scale(0.9)),
            button("＋ Size", scale(1.1)),
            button(
              "↺ 5°",
              edit(() => (m.angle -= 5)),
            ),
            button(
              "↻ 5°",
              edit(() => (m.angle += 5)),
            ),
            button(
              "Opacity " + Math.round(m.opacity * 100) + "%",
              edit(() => (m.opacity = m.opacity <= 0.3 ? 1 : m.opacity - 0.15)),
            ),
            button(
              "Delete",
              () =>
                change(() => {
                  doc.marks.splice(doc.selected, 1);
                  doc.selected = -1;
                }),
              "danger",
            ),
          ]),
    ) +
    (m.locked
      ? ""
      : tools(
          button("←", nudge(-1, 0)),
          button("↑", nudge(0, -1)),
          button("↓", nudge(0, 1)),
          button("→", nudge(1, 0)),
          button("Copy", () =>
            change(() => {
              const copy = { ...m, x: m.x + 0.04, y: m.y + 0.04 };
              bound(copy);
              doc.selected = doc.marks.push(copy) - 1;
            }),
          ),
          button("Bring forward", () =>
            change(() => {
              doc.marks.splice(doc.selected, 1);
              doc.selected = doc.marks.push(m) - 1;
            }),
          ),
          button("All pages", () =>
            change(() => {
              for (let i = 0; i < doc.pdf.numPages; i++)
                if (i !== doc.page) doc.marks.push({ ...m, page: i });
            }),
          ),
        ));
}
async function insert(asset, box) {
  if (dlg.open) dlg.close();
  const current = doc;
  const im = await readImage(asset.src);
  if (!current || current !== doc || doc.review) return;
  const ratio = $("sheet").clientWidth / $("sheet").clientHeight;
  const w = Math.min(0.32, (0.35 * im.width) / im.height / ratio);
  await change(() => {
    doc.selected =
      doc.marks.push({
        name: asset.name,
        src: asset.src,
        page: doc.page,
        x: 0.5,
        y: 0.5,
        w,
        h: (w * ratio * im.height) / im.width,
        angle: 0,
        opacity: 1,
      }) - 1;
    const m = doc.marks[doc.selected];
    if (box) Object.assign(m, fit(m, box));
    bound(m);
    reveal();
  });
  toast("Drag to move. Use the round handles to resize or rotate.");
}
function chooseMark() {
  dlg.innerHTML =
    '<h2>Place a mark</h2><div class="grid">' +
    assets().join("") +
    "</div>" +
    button(
      "Create new",
      () => {
        dlg.close();
        create("Scan");
      },
      "primary",
    ) +
    button("Cancel", () => dlg.close());
  dlg.showModal();
}
async function label(text) {
  if (!text) return;
  const c = trim(
    lettering({ shape: "Signature", text, font: "sans-serif", ink: "#14213a" }),
  );
  await insert({ name: text, src: c.toDataURL() });
}
async function editor(review = false) {
  const d = doc;
  d.review = review;
  d.choices = null;
  const page = d.page,
    c = await render(d.pdf, page);
  const info = review
    ? { boxes: [], labels: [] }
    : await targets(d, page, c).catch(() => ({ boxes: [], labels: [] }));
  if (d !== doc || page !== d.page || review !== d.review) return;
  d.info = info;
  function move(delta) {
    d.page = clamp(d.page + delta, 0, d.pdf.numPages - 1);
    d.selected = -1;
    return editor(review);
  }
  function step(from, to) {
    if (from.length) {
      to.push(d.marks);
      d.marks = from.pop();
      d.selected = -1;
      refreshMarks();
      return draft();
    }
  }
  screen(
    review ? "Review & sign" : d.name,
    tools(
      button("‹", () => move(-1)),
      `<small>Page ${page + 1} / ${d.pdf.numPages}</small>`,
      button("›", () => move(1)),
      button("Zoom", () => {
        $("sheet").style.width =
          $("sheet").style.width === "175%" ? "100%" : "175%";
        refreshMarks();
        if (d.selected >= 0) reveal();
      }),
      button("Pan", () => {
        d.selected = -1;
        refreshMarks();
      }),
      ...(review
        ? []
        : [
            button("Undo", () => step(d.past, d.future)),
            button("Redo", () => step(d.future, d.past)),
          ]),
    ) +
      (review
        ? ""
        : '<div class="place-actions">' +
          button("Place signature", () => selectSignature()) +
          button("Auto place", () => locate()) +
          button("Tell where", () => locate(true)) +
          "</div>") +
      '<div id="scroll"><div id="sheet"></div></div><div id="controls"></div>' +
      (review
        ? `<div class="card"><b>${d.marks.length} marks · ${d.pdf.numPages} pages</b><p>Approve with your phone. First use requires a separate signing key setup.</p><label><input id="protect" type="checkbox" ${d.password ? "checked" : ""}> Require a PDF password</label><div id="passwords" ${d.password ? "" : "hidden"}><input type="password" id="secret" autocomplete="new-password" placeholder="Password · 8+ characters"><input type="password" id="confirm" autocomplete="new-password" placeholder="Confirm password"><small>Keep this password safe. It cannot be recovered.</small></div><p id="warning">${d.password ? "" : "Anyone with the exported PDF can open it."}</p></div>` +
          button("Approve & save PDF", () => finish("pdf"), "primary") +
          (d.pages
            ? button("Editable Word copy", () => finish("docx"), "soft")
            : "") +
          button("Current page as PNG", () => finish("png"), "soft") +
          "<p>Word and image copies contain visual marks only. PDF protection applies only to PDFs.</p>"
        : tools(
            button("Import signature", importSignature, "soft"),
            button("＋ Mark", chooseMark, "soft"),
            button("Text", async () =>
              label(await promptText("Text or initials")),
            ),
            button("Date", () => label(new Date().toLocaleDateString())),
            button("✓", () => label("✓")),
            button("×", () => label("×")),
          ) +
          "<small>Tap a highlighted line, or place a signature and drag it. Draw a box to fit. Tell where accepts typed or dictated instructions.</small>" +
          button(
            "Review & sign",
            () => {
              if (!d.marks.length) throw Error("Add a mark first.");
              return editor(true);
            },
            "primary",
          )),
    review
      ? () => editor()
      : async () => {
          await draft();
          home();
        },
  );
  const sheet = $("sheet");
  sheet.append(c);
  if (review) {
    $("protect").onchange = () => {
      $("passwords").hidden = !$("protect").checked;
      $("warning").textContent = $("protect").checked
        ? ""
        : "Anyone with the exported PDF can open it.";
    };
  } else {
    sheet.onpointerdown = (e) => {
      const m = d.marks[d.selected];
      if (!e.isPrimary || !m || m.locked || m.page !== page) return;
      const r = sheet.getBoundingClientRect(),
        x = (e.clientX - r.left) / r.width,
        y = (e.clientY - r.top) / r.height;
      const before = { ...m },
        img = sheet.querySelector("img.chosen");
      const box = document.createElement("div");
      sheet.append(box);
      sheet.setPointerCapture(e.pointerId);
      let u = x,
        v = y;
      sheet.onpointermove = (p) => {
        u = clamp((p.clientX - r.left) / r.width, 0, 1);
        v = clamp((p.clientY - r.top) / r.height, 0, 1);
        box.style.cssText = `position:absolute;border:2px dashed #4338ca;background:#4338ca20;left:${100 * Math.min(u, x)}%;top:${100 * Math.min(v, y)}%;width:${100 * Math.abs(u - x)}%;height:${100 * Math.abs(v - y)}%`;
      };
      const updateBox = sheet.onpointermove;
      const preview = () => {
        const rect = {
          x: (x + u) / 2,
          y: (y + v) / 2,
          w: Math.abs(u - x),
          h: Math.abs(v - y),
        };
        const next =
          rect.w > 0.02 && rect.h > 0.01
            ? fit(before, rect)
            : { ...before, x: u, y: v, field: undefined };
        bound(next);
        paint(img, next);
        return next;
      };
      sheet.onpointermove = (p) => {
        updateBox(p);
        preview();
      };
      const end = () => {
        box.remove();
        sheet.onpointermove = sheet.onpointerup = sheet.onpointercancel = null;
      };
      sheet.onpointercancel = () => {
        end();
        refreshMarks();
      };
      sheet.onpointerup = (p) => {
        updateBox(p);
        const next = preview();
        end();
        change(() => Object.assign(m, next));
      };
    };
  }
  refreshMarks();
}
async function finish(type) {
  const d = doc;
  if (!d || !d.review) return;
  const protect = $("protect").checked,
    password = protect ? $("secret").value : "";
  if (new TextEncoder().encode(password).length > 127)
    throw Error("PDF password must fit in 127 UTF-8 bytes.");
  if (protect && type !== "pdf") throw Error("Choose PDF to protect the file.");
  if (protect && (password.length < 8 || password !== $("confirm").value))
    throw Error("Enter matching passwords with at least 8 characters.");
  if (
    type !== "pdf" &&
    !(await ask(
      "Unprotected visual copy",
      "Anyone can access this copy. It will have no digital signature.",
      "Approve",
    ))
  )
    return;
  dlg.innerHTML =
    "<h2>Preparing your copy…</h2><p>Confirm on your phone when prompted.</p>";
  dlg.oncancel = (e) => e.preventDefault();
  dlg.showModal();
  let bytes, mime;
  try {
    if (type === "pdf") {
      bytes = await finalize(
        decode(d.src),
        d.marks,
        await signer(),
        password,
        d.password,
      );
      mime = "application/pdf";
      await record(
        {
          name: d.name + " signed",
          src: base64(bytes),
          id: uid(),
          protected: protect,
        },
        true,
      );
    } else {
      if (type === "docx") {
        bytes = editable(d.pages, d.marks);
        mime =
          "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
      } else {
        const c = await render(d.pdf, d.page),
          g = c.getContext("2d");
        for (const m of d.marks.filter((m) => m.page === d.page)) {
          const i = await readImage(m.src);
          g.save();
          g.translate(m.x * c.width, m.y * c.height);
          g.rotate((m.angle * Math.PI) / 180);
          g.globalAlpha = m.opacity;
          g.drawImage(
            i,
            (-m.w * c.width) / 2,
            (-m.h * c.height) / 2,
            m.w * c.width,
            m.h * c.height,
          );
          g.restore();
        }
        bytes = decode(c.toDataURL().split(",")[1]);
        mime = "image/png";
      }
      await authorize(bytes, "Approve visual copy");
    }
    await output("SignOwn." + type, bytes, mime);
    home();
    toast(
      type === "pdf" ? "Signed, verified and saved." : "Visual copy saved.",
    );
  } finally {
    dlg.close();
    dlg.oncancel = null;
  }
}

import { p256 } from "@noble/curves/p256";
import { sha256 } from "@noble/hashes/sha256";
import QRCode from "qrcode";
import { publicKey } from "./phone.js";
const apiBase = import.meta.env.VITE_SIGNOWN_API_BASE_URL;
const url64 = (b) =>
  base64(b).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
async function api(path, body) {
  if (!apiBase)
    throw Error("Online verification is not configured in this build.");
  const headers = { "Content-Type": "application/json" };
  if (state.session && !path.startsWith("/auth/"))
    headers.Authorization = "Bearer " + state.session.access_token;
  const res = await fetch(apiBase + path, {
    method: body ? "POST" : "GET",
    credentials: "omit",
    headers,
    body: body ? JSON.stringify(body) : undefined,
  });
  if (!res.ok)
    throw Error(
      (await res.json()).error?.message || "Online service unavailable",
    );
  return res.json();
}
async function login() {
  if (!state.session) await phone("unlock", "vault");
  const verifier = url64(crypto.getRandomValues(new Uint8Array(32)));
  const challenge = url64(sha256(new TextEncoder().encode(verifier)));
  const { url } = await api("/auth/clerk/start", { challenge });
  await phone("browser", "Clerk", url);
  const code = (await promptText("Paste your Clerk sign-in code"))?.trim();
  if (!code) return;
  state.session = await api("/auth/clerk", { code, verifier });
  await save();
  settings();
}
async function publish(bytes, fp, data) {
  if (data.url) return showQR(data.url);
  if (!state.session || state.session.expires_at < Date.now()) {
    if (
      !(await ask(
        "Clerk sign-in required",
        "Sign in, then open this receipt again to publish.",
      ))
    )
      return;
    return login();
  }
  if (
    !(await ask(
      "Publish verification?",
      "Share the file hash, device public key and account preview with the verification service. The PDF stays here.",
      "Publish",
    ))
  )
    return;
  const spki = await publicKey();
  if (hash(spki) !== fp) throw Error("Signing key does not match this device");
  async function proof(parts, why) {
    const der = await approve(new TextEncoder().encode(parts.join("|")), why);
    return url64(p256.Signature.fromDER(der).toCompactRawBytes());
  }
  const keys = (await api("/keys")).keys;
  let key = keys.find((k) => k.key_fingerprint === fp);
  if (!key) {
    const ch = await api("/keys/challenge", {});
    const pop_signature = await proof(
      ["SignOwn:reg:v1", ch.challenge_id, ch.nonce, state.session.user.id, fp],
      "Register this public key",
    );
    const result = await api("/keys", {
      challenge_id: ch.challenge_id,
      public_key_spki: url64(spki),
      pop_signature,
      device_label: "SignOwn mobile",
    });
    key = { id: result.key_id };
  }
  const c = await api("/challenges", { key_id: key.id }),
    digest = hash(bytes);
  const signature = await proof(
    ["SignOwn:v1", c.record_id, c.nonce, digest, key.id, c.expires_at],
    "Publish document hash",
  );
  const result = await api("/records", {
    record_id: c.record_id,
    key_id: key.id,
    final_sha256: digest,
    signature,
    idempotency_key: data.id,
    pdf_sig_embedded: true,
  });
  data.url = result.verify_url;
  await write(data.id, data);
  await showQR(data.url);
}
async function showQR(url) {
  const src = await QRCode.toDataURL(url);
  dlg.innerHTML = `<h2>Verification link</h2><img style="width:100%" src="${src}" alt="Verification QR"><input readonly value="${esc(url)}">${button("Close", () => dlg.close())}`;
  dlg.showModal();
}
function settings() {
  screen(
    "Settings",
    `<h1>Settings</h1><div class="card"><img class="brand-icon" src="signown-icon.svg" alt=""><b> SignOwn</b><p>Created and published by Abdullah Imran</p></div><div class="card"><b>Local vault</b><p>Your files and marks stay encrypted on this phone. Exported copies are separate.</p>${button("Lock now", lock, "soft")}<h2>Appearance</h2>${row(
      ...["system", "light", "dark"].map((t) =>
        button(
          t,
          async () => {
            state.theme = t;
            document.documentElement.className = t;
            await save();
            settings();
          },
          state.theme === t ? "active" : "",
        ),
      ),
    )}</div><div class="card"><b>Optional account</b><p>${state.session ? esc(state.session.user.email) : "Use Clerk for public verification. No login is needed to sign."}</p>${
      state.session
        ? button("Sign out", async () => {
            delete state.session;
            await save();
            settings();
          })
        : apiBase
          ? button("Sign in with Clerk", login, "soft")
          : "<small>Online verification is disabled in this build.</small>"
    }</div><div class="card"><b>Encrypted backup</b><p>Includes signatures, stamps and design settings. Device signing keys cannot be transferred.</p><label><input type="checkbox" id="include"> Include documents and drafts</label>${row(
      button("Back up", async () => {
        const pw = await promptText(
          "Backup passphrase (10+ characters)",
          "",
          true,
        );
        if (!pw) return;
        if (pw !== (await promptText("Confirm passphrase", "", true)))
          throw Error("Passphrases do not match");
        const docs = [];
        if ($("include").checked)
          for (const f of state.files) {
            const item = await read(f.id);
            if (item) docs.push({ ...item, name: f.name, signed: f.signed });
          }
        const bytes = await backup({ assets: state.assets, docs }, pw);
        if (bytes.length > 24000000)
          throw Error("Backup exceeds 24 MB. Exclude documents and retry.");
        await authorize(bytes, "Export encrypted marks");
        await output("SignOwn.backup", bytes, "application/octet-stream");
      }),
      button("Restore", async () => {
        const [f] = await pick("*/*");
        if (!f) return;
        if (f.size > 24000000) throw Error("Backup too large");
        const pw = await promptText("Backup passphrase", "", true);
        if (!pw) return;
        const { assets, docs = [] } = await backup(
          new Uint8Array(await f.arrayBuffer()),
          pw,
          true,
        );
        if (
          !Array.isArray(assets) ||
          !assets.every(
            (a) =>
              /^data:image\/png;base64,[A-Za-z0-9+/=]+$/.test(a.src) &&
              typeof a.name === "string",
          )
        )
          throw Error("Invalid backup");
        if (
          !Array.isArray(docs) ||
          !docs.every(
            (d) =>
              typeof d.name === "string" &&
              typeof d.src === "string" &&
              /^[A-Za-z0-9+/=]+$/.test(d.src) &&
              (d.signed || Array.isArray(d.marks)),
          )
        )
          throw Error("Invalid document backup");
        for (const item of docs)
          if (item.signed) await verify(decode(item.src));
        if (
          await ask(
            "Restore backup?",
            assets.length +
              " marks and " +
              docs.length +
              " documents will be added.",
          )
        ) {
          for (const d of docs)
            await record({ ...d, id: uid(), url: undefined }, !!d.signed);
          state.assets.push(...assets);
          await save();
          library();
        }
      }),
    )}</div>`,
  );
}
let last = Date.now();
function lock() {
  stopCamera();
  if (dlg.open) dlg.close("no");
  phone("lock", "vault").catch(fail);
  last = Date.now();
  dlg.replaceChildren();
  if (doc) doc.pdf.destroy();
  state = null;
  doc = null;
  handlers = [];
  app.innerHTML =
    "<h1>SignOwn</h1><p>Vault locked</p>" +
    button(
      "Unlock with phone",
      async () => {
        await phone("unlock", "vault");
        await start(true);
      },
      "primary",
    );
}
async function start(unlocked = false) {
  if (!unlocked && (await phone("exists", "index"))) {
    lock();
    return;
  }
  state = unlocked ? await read("index") : null;
  if (!state) {
    const png = unlocked ? await phone("legacy", "migration") : "";
    state = {
      theme: "system",
      assets: png
        ? [
            {
              src: "data:image/png;base64," + png,
              name: "Imported signature",
              kind: "Scan",
            },
          ]
        : [],
      files: [],
    };
    app.innerHTML = `<section class="hero"><img class="brand-welcome" src="signown-icon.svg" alt="SignOwn"><h1>Welcome to SignOwn</h1><p>Created by Abdullah Imran</p><p>Scan your signature, make a stamp and sign privately on this phone.</p>${button(
      "Continue offline",
      async () => {
        await phone("unlock", "vault");
        await save();
        home();
      },
    )}</section><p>Set up phone authentication before saving. Your phone will ask for approval to reopen the vault and sign each file.</p>${apiBase ? button("Sign in with Clerk", login, "soft") : ""}`;
  } else {
    document.documentElement.className = state.theme;
    home();
  }
}
for (const event of ["pointerdown", "keydown", "pointermove"])
  document.addEventListener(event, () => (last = Date.now()));
function checkLock() {
  if (state && Date.now() - last > 300000) lock();
}
setInterval(checkLock, 15000);
document.addEventListener("visibilitychange", () => {
  if (document.hidden) stopCamera();
  else checkLock();
});
start().catch(fail);
