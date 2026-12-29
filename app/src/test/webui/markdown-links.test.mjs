import assert from "node:assert/strict";
import test from "node:test";

// The module's viewer imports read the page language at load; the pure helpers need no DOM.
globalThis.document ??= { documentElement: {} };
globalThis.navigator ??= { language: "en" };
const { embedVideos, linkBarePaths, linkedMediaType, localMediaPath } = await import("../../main/assets/webui/markdown-links.js");

test("local images and videos open in the viewer; other files and devices stay inert", () => {
  assert.equal(linkedMediaType("/home/noir/out/plot.png"), "image");
  assert.equal(linkedMediaType("/home/agora/out/plot.png"), "image");
  assert.equal(linkedMediaType("shell://Local%20Sandbox/home/noir/clip.mp4"), "video");
  assert.equal(linkedMediaType("/storage/emulated/0/Download/a.JPG"), "image");
  assert.equal(linkedMediaType("/home/noir/report.pdf"), null);
  assert.equal(linkedMediaType("/home/noir/icon.svg"), null);
  assert.equal(linkedMediaType("shell://Quantum/F:/a.png"), null);
  assert.equal(linkedMediaType("/home/noir/../etc/a.png"), null);
  assert.equal(linkedMediaType("/etc/a.png"), null);
  assert.equal(linkedMediaType("/sdcard/Download/a.png"), "image");
  assert.equal(linkedMediaType("file:///sdcard/Download/a.mp4"), "video");
  assert.equal(linkedMediaType("/sdcard/a.pdf"), null);
});

test("local media admission folds file: URLs over the readable roots only", () => {
  assert.equal(localMediaPath("file:///home/noir/a.png"), "/home/noir/a.png");
  assert.equal(localMediaPath("file://localhost/sdcard/a%20b.png"), "/sdcard/a b.png");
  assert.equal(localMediaPath("file:/mnt/shared/a.png"), "/mnt/shared/a.png");
  assert.equal(localMediaPath("file:///etc/a.png"), null);
  assert.equal(localMediaPath("/home/noir/"), null);
  assert.equal(localMediaPath("file:///home/noir/../etc/a.png"), null);
});

test("bare media paths become tappable spans with trailing prose punctuation left out", () => {
  const out = linkBarePaths("见 /home/noir/a.png。还有 /home/noir/b.txt");
  assert.match(out, /data-media-link="\/home\/noir\/a\.png">\/home\/noir\/a\.png<\/span>。/);
  assert.doesNotMatch(out, /b\.txt<\/span>/);
  assert.equal(linkBarePaths("x/home/noir/a.png"), "x/home/noir/a.png");
  assert.equal(linkBarePaths("a < b"), "a &lt; b");
});

test("standalone video lines and <video> tags become card nodes outside code", () => {
  const source = [
    "看这里",
    "/home/noir/clip(1).mp4",
    "/home/noir/two words.mp4",
    "[demo](shell://Quantum/F:/v.webm)",
    '<video src="/home/noir/b.mov" controls></video>',
    "```",
    "/home/noir/code.mp4",
    "```",
    "行内 /home/noir/inline.mp4 不变",
  ].join("\n");
  const { text, origin } = embedVideos(source);
  assert.deepEqual(text.split("\n"), [
    "看这里",
    "![](/home/noir/clip%281%29.mp4)",
    "/home/noir/two words.mp4",
    "![](shell://Quantum/F:/v.webm)",
    "![](/home/noir/b.mov)",
    "```",
    "/home/noir/code.mp4",
    "```",
    "行内 /home/noir/inline.mp4 不变",
  ]);
  assert.equal(origin.length, text.length);
  assert.equal(origin[text.indexOf("![](/home/noir/clip")], source.indexOf("/home/noir/clip"));
  assert.equal(origin[text.indexOf("行内")], source.indexOf("行内"));
  assert.equal(embedVideos("plain text"), null);
});
