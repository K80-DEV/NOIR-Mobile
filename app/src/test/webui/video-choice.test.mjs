import assert from "node:assert/strict";
import fs from "node:fs";
import test from "node:test";
import vm from "node:vm";
import { h } from "../../main/assets/webui/vendor/preact.mjs";
import htm from "../../main/assets/webui/vendor/htm.mjs";

const source = fs.readFileSync(new URL("../../main/assets/webui/attachments.js", import.meta.url), "utf8");
const nodes = tree => Array.isArray(tree) ? tree.flatMap(nodes)
  : tree?.props ? [tree, ...nodes(tree.props.children)] : [];
const text = node => [node.props.children].flat(9).filter(child => typeof child === "string").join("");

function editor(attachment, onClose) {
  const hooks = [], sent = [];
  let cursor = 0;
  const context = vm.createContext({
    html: htm.bind(h), icon: () => null, Spinner() {}, sliderStyle: () => ({}),
    t: { delivery: "Send As", sendVideo: "Send video", fullVideo: "Full video", fullVideoHint: "With sound",
      fullVideoUnsupported: "On-device", fullVideoScope: n => `whole ${n}`, silentFrames: "Pictures only", cancel: "Cancel",
      applyMode: "Apply", byFrameCount: "count", byInterval: "interval", embed: { video: "Snapshots" },
      embedScope: { video: n => `frames ${n}` }, linkMode: "Link", frames: n => `${n} frames`, betweenFrames: v => v,
      duration: v => v, interval: v => `${v}`, extractFrames: n => `Extract ${n}` },
    sync: { attachmentUrl: () => "/video", attachmentTarget: () => "owner",
      attachmentCommand: (type, id, config) => sent.push([type, id, { ...config }]) },
    useDialog: (_, done) => done,
    useRef(value) { const i = cursor++; return hooks[i] ??= { current: value }; },
    useState(value) { const i = cursor++; if (!(i in hooks)) hooks[i] = typeof value === "function" ? value() : value;
      return [hooks[i], next => { hooks[i] = typeof next === "function" ? next(hooks[i]) : next; }]; },
    useLayoutEffect() {},
  });
  vm.runInContext(source.replace(/^import\b[\s\S]*?;\r?\n/gm, "").replace(/\bexport /g, ""), context);
  const render = () => { cursor = 0; return nodes(context.AttachmentEditor({ attachment, editable: true, onClose })); };
  const press = label => render().filter(n => n.type === "button" && text(n) === label).at(-1).props.onClick();
  return { render, press, sent, labels: () => render().filter(n => n.type === "button").map(text) };
}

const clip = { id: "clip", type: "video", state: "PROCESSING", storage: "APP_PRIVATE", durationMs: 12000,
  defaultFrameCount: 5, canFullVideo: true, canEmbed: true, fullVideoTokens: 3600 };

test("a new video asks for Full video or Snapshots", () => {
  const f = editor(clip);
  assert.deepEqual(f.labels(), ["Full video", "Snapshots", "count", "interval", "Cancel", "Extract 5"]);
  f.press("Extract 5");
  f.press("Full video");
  assert.deepEqual(f.labels(), ["Full video", "Snapshots", "Cancel", "Full video"]);
  f.press("Full video");
  assert.deepEqual(f.sent, [["attachment_video", "clip", { frameCount: 5, intervalMs: 2400 }],
    ["attachment_video", "clip", { frameCount: 5, intervalMs: 2400, fullVideo: true }]]);
});

test("the last choice is preselected and a phone model has no Full video", () => {
  assert.equal(editor({ ...clip, preferFullVideo: true }).labels().at(-1), "Full video");
  assert.ok(!editor({ ...clip, canFullVideo: false, preferFullVideo: true }).labels().includes("Full video"));
});

test("a ready Full video can become Snapshots", () => {
  const f = editor({ ...clip, state: "READY", fullVideo: true, frameCount: 5, intervalMs: 2400 }, () => {});
  f.press("Snapshots");
  f.press("Apply");
  assert.deepEqual(f.sent, [["attachment_embed", "clip", { frameCount: 5, intervalMs: 2400 }]]);
});
