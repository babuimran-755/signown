// All targets use the displayed page, including PDF crop and rotation.
const signature =
  /\b(signature|sign here|signed by|signatory|signed electronically by)\b/i;
const normalize = (s) =>
  s
    .toLowerCase()
    .replace(/[^\p{L}\p{N}]+/gu, " ")
    .trim();

export function instruction(text, current, count) {
  let s = normalize(text);
  const pages = [
    ...s.matchAll(
      /\b(?:page (\d+|one|two|three|four|five|last)|((?:last|first)) page)\b/g,
    ),
  ];
  if (pages.length > 1) throw Error("Choose a single page.");
  let page = current;
  if (pages.length) {
    const [part, n, ordinal] = pages[0];
    const value = n || ordinal;
    const index =
      { first: 1, one: 1, two: 2, three: 3, four: 4, five: 5, last: count }[
        value
      ] ?? Number(value);
    if (!Number.isInteger(index) || index < 1 || index > count)
      throw Error("Choose a page from 1 to " + count + ".");
    page = index - 1;
    s = s
      .replace(part, "")
      .replace(/\s+on\s*$/, "")
      .trim();
  }
  const anchor = s.match(
    /\b(above|below|beside|next to|right of|left of) (?:the )?(.+)$/,
  );
  if (anchor) return { page, side: anchor[1], label: anchor[2] };
  s = s
    .replace(
      /\b(?:please|put|place|sign|my|me|it|signature|on|at|corner|in|the|of|to|page|centre of|side)\b/g,
      " ",
    )
    .trim();
  const tokens = s.split(/\s+/);
  if (!s && /\b(sign|signature)\b/i.test(text)) return { page, auto: true };
  if (
    !s ||
    tokens.some(
      (t) =>
        ![
          "top",
          "middle",
          "bottom",
          "left",
          "right",
          "center",
          "centre",
        ].includes(t),
    ) ||
    (tokens.includes("left") && tokens.includes("right")) ||
    (tokens.includes("top") && tokens.includes("bottom"))
  )
    throw Error("Try “bottom right on page 2” or “above Client name”.");
  return {
    page,
    x: tokens.includes("left") ? 0 : tokens.includes("right") ? 1 : 0.5,
    y: tokens.includes("top") ? 0 : tokens.includes("bottom") ? 1 : 0.5,
  };
}

export function fit(mark, box) {
  const k = Math.min(box.w / mark.w, box.h / mark.h);
  return {
    ...mark,
    x: box.x,
    y: box.y,
    w: mark.w * k,
    h: mark.h * k,
    angle: 0,
    field: box.field,
  };
}

export function anchorTarget(r, side = "beside") {
  const w = Math.min(
    0.29,
    side === "left of"
      ? r.left - 0.025
      : side === "above" || side === "below"
        ? 0.29
        : 1 - r.right - 0.025,
  );
  const h = 0.068;
  if (w < 0.08) return null;
  if (side === "above" || side === "below")
    return {
      x: r.left + w / 2,
      y: side === "above" ? r.top - h / 2 - 0.004 : r.bottom + h / 2 + 0.004,
      w,
      h,
    };
  return {
    x: side === "left of" ? r.left - w / 2 - 0.01 : r.right + w / 2 + 0.01,
    y: r.bottom - h / 2,
    w,
    h,
  };
}

// A straight rule is a suggestion, never evidence of the signer's identity.
export function rules(c) {
  const { width: w, height: h } = c;
  const data = c.getContext("2d").getImageData(0, 0, w, h).data;
  const lines = [];
  for (let y = 1; y < h - 1; y++) {
    let start = 0;
    for (let x = 0; x <= w; x++) {
      const j = 4 * (y * w + x);
      if (x < w && data[j] + data[j + 1] + data[j + 2] < 495) continue;
      const width = (x - start) / w;
      if (
        width > 0.105 &&
        width < 0.56 &&
        y > h * 0.055 &&
        !lines.some(
          (l) =>
            Math.abs(l.base - y / h) < 0.012 &&
            Math.abs(l.left - start / w) < 0.018,
        )
      ) {
        lines.push({
          left: start / w,
          right: x / w,
          base: y / h,
          x: (start + x) / 2 / w,
          y: y / h - 0.035,
          w: width * 0.96,
          h: 0.067,
        });
        if (lines.length >= 40) return lines;
      }
      start = x + 1;
    }
  }
  return lines;
}

export function suggestions(fields, labels, lines) {
  if (fields.length) return fields;
  const found = [];
  for (const r of labels.filter((r) => signature.test(r.text))) {
    const near = lines.filter(
      (l) =>
        Math.abs(l.base - r.bottom) < 0.04 &&
        l.right >= r.left - 0.015 &&
        l.left < r.right + 0.08,
    );
    const line = near.sort(
      (a, b) => Math.abs(a.base - r.bottom) - Math.abs(b.base - r.bottom),
    )[0];
    const target = line || anchorTarget(r) || anchorTarget(r, "above");
    if (
      !found.some(
        (t) =>
          Math.abs(t.x - target.x) < 0.025 && Math.abs(t.y - target.y) < 0.025,
      )
    )
      found.push({ ...target, title: r.text });
  }
  if (found.length) return found;
  return lines.length <= 8 ? lines.map((l) => ({ ...l, uncertain: true })) : [];
}

export async function targets(doc, index, c) {
  const page = await doc.pdf.getPage(index + 1),
    v = page.getViewport({ scale: 1 });
  const fields = [];
  const annotations = await page.getAnnotations();
  for (const a of annotations) {
    if (a.fieldType !== "Sig" || a.fieldValue || a.hidden || !a.rect) continue;
    const [x, y, u, t] = v.convertToViewportRectangle(a.rect);
    const w = Math.abs(u - x) / v.width,
      h = Math.abs(t - y) / v.height;
    if (w > 0.01 && h > 0.004)
      fields.push({
        x: (x + u) / 2 / v.width,
        y: (y + t) / 2 / v.height,
        w,
        h,
        field: a.fieldName,
        title: a.alternativeText || a.fieldName,
      });
  }
  let labels = [];
  if (doc.pages) {
    const g = document.createElement("canvas").getContext("2d");
    g.font = "24px serif";
    labels = doc.pages[index].map((text, i) => ({
      text,
      left: 100 / 1190,
      right:
        (100 +
          Math.min(
            990,
            g.measureText(text.trimEnd().replace(/_+$/, "")).width,
          )) /
        1190,
      top: (96 + i * 36) / 1684,
      bottom: (120 + i * 36) / 1684,
    }));
  } else {
    const { items } = await page.getTextContent().catch(() => ({ items: [] }));
    for (const item of items) {
      if (!item.str?.trim()) continue;
      const [a, b, , , tx, ty] = item.transform;
      const [x, y] = v.convertToViewportPoint(tx, ty);
      const k = item.width / Math.hypot(a, b);
      const [u, t] = v.convertToViewportPoint(tx + a * k, ty + b * k);
      if (!Number.isFinite(u) || Math.abs(t - y) > 1) continue;
      const text = item.str.trim(),
        fraction = text.replace(/_+$/, "").length / text.length;
      const entry = {
        text,
        left: x / v.width,
        right: (x + (u - x) * fraction) / v.width,
        top: (y - item.height) / v.height,
        bottom: y / v.height,
      };
      const last = labels.at(-1);
      if (
        last &&
        Math.abs(last.bottom - entry.bottom) < 0.003 &&
        entry.left >= last.right &&
        entry.left - last.right < 0.014 &&
        !/^_+$/.test(text)
      ) {
        last.text += " " + text;
        last.right = entry.right;
      } else labels.push(entry);
    }
  }
  const lines = c ? rules(c) : [];
  return { labels, boxes: suggestions(fields, labels, lines) };
}
export function namedBoxes(info, cmd) {
  const matches = info.labels.filter((r) =>
    normalize(r.text).includes(cmd.label),
  );
  const text = matches.map((r) => anchorTarget(r, cmd.side)).filter(Boolean);
  if (text.length) return text;
  return (
    info.boxes?.filter(
      (b) => b.field && normalize(b.title || b.field).includes(cmd.label),
    ) || []
  );
}
