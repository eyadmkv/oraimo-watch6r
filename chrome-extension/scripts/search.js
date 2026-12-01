"use strict";

/* Search with bangs for the new tab. Pure functions only; the page wiring lives in dashboard.js.
 *  - The default engine is Google.
 *  - "!yt lofi" or "lofi !yt" goes straight to that site. A bare "!gh" opens the site itself.
 *  - A bang this table does not know is handed to DuckDuckGo, which knows thousands of them.
 *  - A full http(s) link is opened as typed.
 * Nothing here touches the network: the page navigates only when the person presses Enter. */

(function exposeSearch(global) {
  const DEFAULT_ENGINE = { name: "Google", url: "https://www.google.com/search?q=%s" };
  const DDG = "https://duckduckgo.com/?q=%s";

  // [keys (the first is the primary one), name, search URL with %s, home URL when the site's origin is not it]
  const TABLE = [
    [["g", "google"], "Google", "https://www.google.com/search?q=%s"],
    [["yt", "youtube"], "YouTube", "https://www.youtube.com/results?search_query=%s"],
    [["w", "wiki", "wikipedia"], "Wikipedia", "https://en.wikipedia.org/wiki/Special:Search?search=%s"],
    [["gh", "github"], "GitHub", "https://github.com/search?q=%s"],
    [["so", "stackoverflow"], "Stack Overflow", "https://stackoverflow.com/search?q=%s"],
    [["r", "reddit"], "Reddit", "https://www.reddit.com/search/?q=%s"],
    [["maps", "m"], "Google Maps", "https://www.google.com/maps/search/%s", "https://www.google.com/maps"],
    [["i", "img", "images"], "Google Images", "https://www.google.com/search?tbm=isch&q=%s", "https://images.google.com"],
    [["a", "amazon"], "Amazon", "https://www.amazon.com/s?k=%s"],
    [["x", "tw", "twitter"], "X", "https://x.com/search?q=%s"],
    [["news"], "Google News", "https://news.google.com/search?q=%s"],
    [["scholar"], "Google Scholar", "https://scholar.google.com/scholar?q=%s"],
    [["tr", "translate"], "Google Translate", "https://translate.google.com/?sl=auto&tl=en&op=translate&text=%s", "https://translate.google.com"],
    [["arw"], "Arabic Wikipedia", "https://ar.wikipedia.org/wiki/Special:Search?search=%s"],
    [["hn"], "Hacker News", "https://hn.algolia.com/?q=%s"],
    [["mdn"], "MDN", "https://developer.mozilla.org/en-US/search?q=%s"],
    [["npm"], "npm", "https://www.npmjs.com/search?q=%s"],
    [["pypi"], "PyPI", "https://pypi.org/search/?q=%s"],
    [["imdb"], "IMDb", "https://www.imdb.com/find/?q=%s"],
    [["sp", "spotify"], "Spotify", "https://open.spotify.com/search/%s"],
    [["wa", "wolfram"], "Wolfram Alpha", "https://www.wolframalpha.com/input?i=%s"],
    [["ebay"], "eBay", "https://www.ebay.com/sch/i.html?_nkw=%s"],
    [["ddg", "d"], "DuckDuckGo", DDG],
    [["b", "bing"], "Bing", "https://www.bing.com/search?q=%s"],
    [["br", "brave"], "Brave Search", "https://search.brave.com/search?q=%s"],
    [["claude"], "Claude", "https://claude.ai/new?q=%s", "https://claude.ai/new"],
  ];

  function originOf(url) {
    const match = /^(https?:\/\/[^/]+)/i.exec(url);
    return match ? match[1] : url;
  }
  function hostOf(url) {
    return originOf(url).replace(/^https?:\/\/(www\.)?/i, "");
  }
  // A function replacer, so "$&" and friends in a query are never read as replacement patterns.
  function fill(template, query) {
    return template.replace("%s", () => encodeURIComponent(query));
  }

  const ENGINES = TABLE.map(([keys, name, url, home]) => ({ keys, name, url, home: home || originOf(url) }));
  const BY_KEY = new Map();
  for (const engine of ENGINES) for (const key of engine.keys) BY_KEY.set(key, engine);

  /* "!yt cats" or "cats !yt" -> { key, query }; anything else -> null. */
  function parse(raw) {
    const q = String(raw).trim();
    let match = /^!(\S+)(?:\s+([\s\S]*))?$/.exec(q);
    if (match) return { key: match[1].toLowerCase(), query: (match[2] || "").trim() };
    match = /^([\s\S]*\S)\s+!(\S+)$/.exec(q);
    if (match) return { key: match[2].toLowerCase(), query: match[1].trim() };
    return null;
  }

  /* Where Enter will go: { kind, label, url }, or null for an empty box.
   * kind is "default", "bang", "ddg-bang" (a bang handed to DuckDuckGo) or "link". */
  function resolve(raw) {
    const q = String(raw).trim();
    if (!q) return null;
    if (/^https?:\/\/\S+$/i.test(q)) return { kind: "link", label: "Open link", url: q };

    const bang = parse(q);
    if (bang) {
      const engine = BY_KEY.get(bang.key);
      if (engine) {
        return { kind: "bang", label: engine.name, url: bang.query ? fill(engine.url, bang.query) : engine.home };
      }
      return { kind: "ddg-bang", label: `DuckDuckGo !${bang.key}`, url: fill(DDG, q) };
    }
    return { kind: "default", label: DEFAULT_ENGINE.name, url: fill(DEFAULT_ENGINE.url, q) };
  }

  /* Bangs matching the first word while it is still being typed: [{ key, name, host }].
   * A lone "!" lists them all. Empty once the caret has moved past the first word. */
  function suggest(value, caret) {
    const v = String(value);
    if (!v.startsWith("!")) return [];
    const space = v.search(/\s/);
    const tokenEnd = space === -1 ? v.length : space;
    if (typeof caret === "number" && caret > tokenEnd) return [];
    const prefix = v.slice(1, tokenEnd).toLowerCase();

    const found = [];
    ENGINES.forEach((engine, order) => {
      const exact = prefix !== "" && engine.keys.includes(prefix);
      const keyHit = engine.keys.find((k) => k.startsWith(prefix));
      const nameHit = engine.name.toLowerCase().split(/\s+/).some((word) => word.startsWith(prefix));
      if (!keyHit && !nameHit) return;
      found.push({
        rank: exact ? 0 : keyHit ? 1 : 2,
        order,
        key: exact ? prefix : keyHit || engine.keys[0],
        name: engine.name,
        host: hostOf(engine.home),
      });
    });
    found.sort((a, b) => a.rank - b.rank || a.order - b.order);
    return found.map(({ key, name, host }) => ({ key, name, host }));
  }

  /* Swap the first word for the chosen bang and leave a space after it. */
  function complete(value, key) {
    const v = String(value);
    const space = v.search(/\s/);
    const rest = space === -1 ? "" : v.slice(space).trimStart();
    return `!${key} ${rest}`;
  }

  global.Watch6RSearch = { DEFAULT_ENGINE, parse, resolve, suggest, complete };
})(globalThis);
