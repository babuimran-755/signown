export function canvas(w, h) {
  const c = document.createElement("canvas");
  c.width = Math.max(1, Math.round(w));
  c.height = Math.max(1, Math.round(h));
  return c;
}
export async function readImage(src) {
  const i = new Image();
  i.src = src;
  await i.decode();
  return i;
}
export function scale(img, limit = 2200) {
  const s = Math.min(1, limit / Math.max(img.width, img.height));
  const c = canvas(img.width * s, img.height * s);
  c.getContext("2d").drawImage(img, 0, 0, c.width, c.height);
  return c;
}
export function trim(c) {
  const { width: w, height: h } = c;
  const d = c.getContext("2d").getImageData(0, 0, w, h).data;
  let l = w,
    t = h,
    r = -1,
    b = -1;
  for (let y = 0; y < h; y++)
    for (let x = 0; x < w; x++)
      if (d[4 * (y * w + x) + 3] > 32) {
        l = Math.min(x, l);
        t = Math.min(y, t);
        r = Math.max(r, x);
        b = Math.max(b, y);
      }
  if (r < 0)
    throw Error("No ink detected. Adjust the cleanup or try another photo.");
  const out = canvas(r - l + 17, b - t + 17);
  out.getContext("2d").drawImage(c, 8 - l, 8 - t);
  return out;
}
// Estimate local paper brightness with an integral image. Preserve partial coverage at thin edges.
export function clean(c, threshold, color, denoise = true) {
  const { width: w, height: h } = c,
    out = canvas(w, h);
  const pixels = c.getContext("2d").getImageData(0, 0, w, h),
    d = pixels.data;
  const stride = w + 1,
    sum = new Float64Array((h + 1) * stride),
    gray = new Uint8Array(w * h);
  const radius = Math.max(14, Math.round(Math.min(w, h) * 0.065));
  for (let y = 0; y < h; y++) {
    let row = 0;
    for (let x = 0; x < w; x++) {
      const i = y * w + x,
        j = i * 4;
      gray[i] =
        255 -
        ((255 - (d[j] * 0.299 + d[j + 1] * 0.587 + d[j + 2] * 0.114)) *
          d[j + 3]) /
          255;
      row += gray[i];
      sum[(y + 1) * stride + x + 1] = sum[y * stride + x + 1] + row;
    }
  }
  const rgb = parseInt(color?.slice(1), 16);
  for (let y = 0; y < h; y++)
    for (let x = 0; x < w; x++) {
      const l = Math.max(0, x - radius),
        r = Math.min(w, x + radius + 1),
        t = Math.max(0, y - radius),
        b = Math.min(h, y + radius + 1);
      const bg =
        (sum[b * stride + r] -
          sum[t * stride + r] -
          sum[b * stride + l] +
          sum[t * stride + l]) /
        ((r - l) * (b - t));
      const i = y * w + x,
        j = i * 4;
      d[j + 3] = Math.min(255, Math.max(0, (bg - gray[i] - threshold) * 3.6));
      if (color) {
        d[j] = rgb >> 16;
        d[j + 1] = (rgb >> 8) & 255;
        d[j + 2] = rgb & 255;
      }
    }
  if (denoise)
    for (let y = 1; y < h - 1; y++)
      for (let x = 1; x < w - 1; x++) {
        const j = 4 * (y * w + x) + 3;
        if (!d[j]) continue;
        let hits = 0;
        for (let dy = -1; dy <= 1; dy++)
          for (let dx = -1; dx <= 1; dx++)
            if (d[j + 4 * (dy * w + dx)] > 30) hits++;
        if (hits < 2) d[j] = 0;
      }
  out.getContext("2d").putImageData(pixels, 0, 0);
  return out;
}
export function lettering({ text, top, bottom, shape, ink, font, logo }) {
  const round = shape === "Seal",
    stamp = shape !== "Signature";
  const c = canvas(1400, round ? 1400 : 500),
    g = c.getContext("2d");
  g.translate(700, c.height / 2);
  g.fillStyle = g.strokeStyle = ink;
  g.lineWidth = 16;
  g.textAlign = "center";
  g.textBaseline = "middle";
  function label(s, size, y, max = 1240) {
    g.font = (stamp ? "bold " : "italic ") + size + "px " + font;
    g.fillText(s, 0, y, max);
  }
  if (round) {
    for (const r of [670, 625, 465]) {
      g.beginPath();
      g.arc(0, 0, r, 0, Math.PI * 2);
      g.stroke();
    }
    for (const [str, side] of [
      [top, -1],
      [bottom, 1],
    ]) {
      const letters = Array.from(str.toUpperCase());
      const step = Math.min(0.17, 2.62 / letters.length);
      letters.forEach((v, i) => {
        g.save();
        g.rotate(-side * (i - (letters.length - 1) / 2) * step);
        label(v, Math.min(105, step * 560), side * 545, step * 520);
        g.restore();
      });
    }
    for (const x of [-545, 545]) {
      g.save();
      g.translate(x, 0);
      label("★", 96, 0);
      g.restore();
    }
  } else if (stamp) {
    g.beginPath();
    if (shape === "Oval") g.ellipse(0, 0, 682, 235, 0, 0, 2 * Math.PI);
    else g.roundRect(-680, -230, 1360, 460, 40);
    g.stroke();
    label(top, 74, -145, 900);
    label(bottom, 74, 145, 900);
  }
  if (logo) {
    const k = 260 / Math.max(logo.width, logo.height);
    g.drawImage(
      logo,
      (-logo.width * k) / 2,
      -290,
      logo.width * k,
      logo.height * k,
    );
  }
  label(text, stamp ? 165 : 295, logo ? 110 : 0, round ? 810 : 1240);
  return c;
}

// Already-cut-out artwork should keep its antialiased edges and original ink.
export function transparentArtwork(c) {
  const pixels = c.getContext("2d").getImageData(0, 0, c.width, c.height).data;
  let clear = 0;
  for (let i = 3; i < pixels.length; i += 4) {
    if (pixels[i] < 16 && ++clear > c.width * c.height * 0.01) return true;
  }
  return false;
}
export function preserveInk(photo, color) {
  const copy = scale(photo);
  if (color) {
    const g = copy.getContext("2d");
    g.save();
    g.globalCompositeOperation = "source-in";
    g.fillStyle = color;
    g.fillRect(0, 0, copy.width, copy.height);
    g.restore();
  }
  return copy;
}
