import test from "node:test";
import assert from "node:assert/strict";
import {
  instruction,
  fit,
  namedBoxes,
  suggestions,
  rules,
} from "../placement.js";
test("Placement commands resolve pages and reject guesses", () => {
  assert.deepEqual(
    instruction("Put my signature on the bottom right of page two.", 0, 3),
    { page: 1, x: 1, y: 1 },
  );
  assert.deepEqual(instruction("top center on last page", 0, 4), {
    page: 3,
    x: 0.5,
    y: 0,
  });
  assert.deepEqual(instruction("Sign above the Client Name on page 2", 0, 3), {
    page: 1,
    side: "above",
    label: "client name",
  });
  assert.deepEqual(instruction("sign last page", 0, 3), {
    page: 2,
    auto: true,
  });
  assert.throws(() => instruction("page 8 left", 0, 1));
  assert.throws(() => instruction("somewhere", 0, 1));
});
test("Prefer PDF fields, associate rules with labels, keep scanned lines tentative", () => {
  const c = { width: 400, height: 400 };
  const data = new Uint8Array(4 * 400 * 400).fill(255);
  data.fill(0, 4 * (400 * 300 + 100), 4 * (400 * 300 + 210));
  c.getContext = () => ({ getImageData: () => ({ data }) });
  const lines = rules(c);
  assert.equal(lines.length, 1);
  assert.ok(suggestions([], [], lines)[0].uncertain);
  const labels = [
    {
      text: "Client signature",
      left: 0.05,
      right: 0.24,
      top: 0.72,
      bottom: 0.75,
    },
  ];
  const [box] = suggestions([], labels, lines);
  assert.equal(box.x, 0.3875);
  assert.ok(box.y < 0.75);
  assert.equal(suggestions([{ field: "Sig" }], labels, lines)[0].field, "Sig");
  assert.equal(
    namedBoxes({ labels }, { side: "above", label: "client signature" }).length,
    1,
  );
  const m = fit({ w: 0.3, h: 0.1, angle: 45 }, box);
  assert.ok(m.w <= box.w && m.h <= box.h);
  assert.ok(Math.abs(m.w / m.h - 3) < 0.0001);
});
