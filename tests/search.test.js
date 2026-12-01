"use strict";

const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const test = require("node:test");
const vm = require("node:vm");

const source = fs.readFileSync(
  path.join(__dirname, "..", "chrome-extension", "scripts", "search.js"),
  "utf8",
);
const context = {};
vm.runInNewContext(source, context);
const search = context.Watch6RSearch;

// Objects built inside the vm belong to another realm, so these tests compare strings, not objects.
const keys = (list) => list.map((item) => item.key).join(",");

test("searches Google by default and encodes the query", () => {
  const target = search.resolve("c++ & rust");
  assert.equal(target.kind, "default");
  assert.equal(target.label, "Google");
  assert.equal(target.url, "https://www.google.com/search?q=c%2B%2B%20%26%20rust");
});

test("a query containing replacement patterns is passed through safely", () => {
  assert.equal(search.resolve("a$&b").url, "https://www.google.com/search?q=a%24%26b");
});

test("an empty or blank box goes nowhere", () => {
  assert.equal(search.resolve(""), null);
  assert.equal(search.resolve("   "), null);
});

test("a leading bang goes straight to that site", () => {
  const target = search.resolve("!yt lofi beats");
  assert.equal(target.kind, "bang");
  assert.equal(target.label, "YouTube");
  assert.equal(target.url, "https://www.youtube.com/results?search_query=lofi%20beats");
});

test("a trailing bang works the same way", () => {
  assert.equal(
    search.resolve("lofi beats !yt").url,
    "https://www.youtube.com/results?search_query=lofi%20beats",
  );
});

test("bangs are case-insensitive and have aliases", () => {
  assert.equal(search.resolve("!YT cats").url, search.resolve("!youtube cats").url);
  assert.equal(
    search.resolve("!wiki ada lovelace").url,
    "https://en.wikipedia.org/wiki/Special:Search?search=ada%20lovelace",
  );
});

test("a bare bang opens the site itself", () => {
  assert.equal(search.resolve("!gh").url, "https://github.com");
  assert.equal(search.resolve("!maps").url, "https://www.google.com/maps");
  assert.equal(search.resolve("!claude").url, "https://claude.ai/new");
});

test("an unknown bang is handed to DuckDuckGo untouched", () => {
  const target = search.resolve("!zzz hello world");
  assert.equal(target.kind, "ddg-bang");
  assert.equal(target.label, "DuckDuckGo !zzz");
  assert.equal(target.url, "https://duckduckgo.com/?q=!zzz%20hello%20world");
});

test("a bang-like word inside a sentence is not a bang", () => {
  assert.equal(search.resolve("wow! that works").kind, "default");
  assert.equal(search.resolve("hello !").kind, "default");
});

test("a full link is opened as typed, but a sentence with a URL in it is searched", () => {
  assert.equal(search.resolve("https://example.com/a?b=1").kind, "link");
  assert.equal(search.resolve("https://example.com/a?b=1").url, "https://example.com/a?b=1");
  assert.equal(search.resolve("see https://example.com now").kind, "default");
});

test("typing ! lists every bang, popular ones first", () => {
  const all = search.suggest("!", 1);
  assert.equal(all.length > 20, true);
  assert.equal(all[0].key, "g");
});

test("suggestions rank an exact key first, then prefixes, then name words", () => {
  assert.equal(search.suggest("!y", 2)[0].key, "yt");
  assert.equal(keys(search.suggest("!w", 2)).split(",").slice(0, 3).join(","), "w,wa,arw");
  assert.equal(search.suggest("!wiki", 5)[0].key, "wiki");
  assert.equal(keys(search.suggest("!nothing", 8)), "");
});

test("suggestions stop once the caret has left the first word", () => {
  assert.equal(search.suggest("!yt cats", 8).length, 0);
  assert.equal(search.suggest("!yt cats", 2)[0].key, "yt");
  assert.equal(search.suggest("hello", 5).length, 0);
});

test("accepting a suggestion swaps the first word and keeps the rest", () => {
  assert.equal(search.complete("!y", "yt"), "!yt ");
  assert.equal(search.complete("!y cats", "yt"), "!yt cats");
});
