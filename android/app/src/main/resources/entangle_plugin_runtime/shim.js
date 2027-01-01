(function (global) {
  "use strict";

  function jsonParseSafe(raw, fallback) {
    if (typeof raw !== "string" || !raw) return fallback;
    try { return JSON.parse(raw); } catch (_) { return fallback; }
  }

  function decodeHtmlEntities(str) {
    if (typeof str !== "string" || !str) return "";
    const named = {
      amp: "&", lt: "<", gt: ">", quot: '"', apos: "'", nbsp: " ",
      mdash: "\u2014", ndash: "\u2013", hellip: "\u2026", lsquo: "\u2018",
      rsquo: "\u2019", ldquo: "\u201c", rdquo: "\u201d", copy: "\u00a9"
    };
    return str.replace(/&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);/g, function (m, entity) {
      if (entity[0] === "#") {
        const code = entity[1] === "x" || entity[1] === "X"
          ? parseInt(entity.slice(2), 16)
          : parseInt(entity.slice(1), 10);
        return isNaN(code) ? m : String.fromCodePoint(code);
      }
      return Object.prototype.hasOwnProperty.call(named, entity) ? named[entity] : m;
    });
  }

  function makeNodeProxy(docId, elemId) {
    let cachedMeta = null;
    function getMeta() {
      if (!cachedMeta) {
        cachedMeta = jsonParseSafe(__bridge.domMeta(elemId), {
          id: elemId, tagName: "div", attrs: {}, children: []
        });
      }
      return cachedMeta;
    }
    const node = {
      _docId: docId,
      _id: elemId,
      type: "tag",
      get name() { return getMeta().tagName || ""; },
      get tagName() { return getMeta().tagName || ""; },
      get attribs() { return getMeta().attrs || {}; },
      get children() {
        return (getMeta().children || []).map(function (c) {
          if (c.kind === "t") return { type: "text", data: c.data || "" };
          return makeNodeProxy(docId, c.id);
        });
      }
    };
    return node;
  }

  function wrapIds(docId, ids) {
    const cleanIds = Array.isArray(ids) ? ids : [];
    const col = Object.create(CheerioProto);
    col._docId = docId;
    col._ids = cleanIds;
    col.length = cleanIds.length;
    for (let i = 0; i < cleanIds.length; i++) {
      col[i] = makeNodeProxy(docId, cleanIds[i]);
    }
    return col;
  }

  const CheerioProto = {
    find: function (selector) {
      if (!selector) return wrapIds(this._docId, []);
      if (typeof selector === "string") {
        const ids = jsonParseSafe(__bridge.domFind(JSON.stringify(this._ids), selector), []);
        return wrapIds(this._docId, ids);
      }
      if (selector && Array.isArray(selector._ids)) return selector;
      return wrapIds(this._docId, []);
    },
    filter: function (selectorOrFn) {
      if (typeof selectorOrFn === "function") {
        const out = [];
        for (let i = 0; i < this._ids.length; i++) {
          const node = this[i];
          if (selectorOrFn.call(node, i, node)) out.push(this._ids[i]);
        }
        return wrapIds(this._docId, out);
      }
      if (typeof selectorOrFn === "string") {
        const ids = jsonParseSafe(__bridge.domFilter(JSON.stringify(this._ids), selectorOrFn), []);
        return wrapIds(this._docId, ids);
      }
      return this;
    },
    not: function (selectorOrFn) {
      if (typeof selectorOrFn === "function") {
        const out = [];
        for (let i = 0; i < this._ids.length; i++) {
          const node = this[i];
          if (!selectorOrFn.call(node, i, node)) out.push(this._ids[i]);
        }
        return wrapIds(this._docId, out);
      }
      if (typeof selectorOrFn === "string") {
        const ids = jsonParseSafe(__bridge.domNot(JSON.stringify(this._ids), selectorOrFn), []);
        return wrapIds(this._docId, ids);
      }
      return this;
    },
    is: function (selector) {
      if (typeof selector !== "string") return false;
      return __bridge.domIs(JSON.stringify(this._ids), selector) === "1";
    },
    eq: function (idx) {
      const i = idx < 0 ? this._ids.length + idx : idx;
      if (i < 0 || i >= this._ids.length) return wrapIds(this._docId, []);
      return wrapIds(this._docId, [this._ids[i]]);
    },
    first: function () { return this.eq(0); },
    last: function () { return this.eq(this._ids.length - 1); },
    slice: function (start, end) {
      return wrapIds(this._docId, this._ids.slice(start, end));
    },
    parent: function (sel) {
      const ids = jsonParseSafe(__bridge.domParent(JSON.stringify(this._ids), sel || ""), []);
      return wrapIds(this._docId, ids);
    },
    parents: function (sel) {
      const ids = jsonParseSafe(__bridge.domParents(JSON.stringify(this._ids), sel || ""), []);
      return wrapIds(this._docId, ids);
    },
    closest: function (sel) {
      if (!sel) return wrapIds(this._docId, []);
      const ids = jsonParseSafe(__bridge.domClosest(JSON.stringify(this._ids), sel), []);
      return wrapIds(this._docId, ids);
    },
    children: function (sel) {
      const ids = jsonParseSafe(__bridge.domChildren(JSON.stringify(this._ids), sel || ""), []);
      return wrapIds(this._docId, ids);
    },
    next: function (sel) {
      const ids = jsonParseSafe(__bridge.domNext(JSON.stringify(this._ids), sel || ""), []);
      return wrapIds(this._docId, ids);
    },
    prev: function (sel) {
      const ids = jsonParseSafe(__bridge.domPrev(JSON.stringify(this._ids), sel || ""), []);
      return wrapIds(this._docId, ids);
    },
    siblings: function (sel) {
      const ids = jsonParseSafe(__bridge.domSiblings(JSON.stringify(this._ids), sel || ""), []);
      return wrapIds(this._docId, ids);
    },
    text: function () {
      return __bridge.domText(JSON.stringify(this._ids)) || "";
    },
    html: function () {
      if (this._ids.length === 0) return null;
      return __bridge.domHtml(JSON.stringify(this._ids));
    },
    attr: function (name, value) {
      if (value !== undefined) {
        __bridge.domSetAttr(JSON.stringify(this._ids), String(name), String(value));
        return this;
      }
      if (this._ids.length === 0 || !name) return undefined;
      const res = jsonParseSafe(__bridge.domAttr(JSON.stringify(this._ids), String(name)), { has: false });
      return res.has ? res.val : undefined;
    },
    prop: function (name) {
      if (name === "tagName" || name === "nodeName") return (this[0] && this[0].tagName || "").toUpperCase();
      if (name === "outerHTML") return __bridge.domOuterHtml(JSON.stringify(this._ids));
      if (name === "innerHTML") return this.html();
      return this.attr(name);
    },
    val: function () { return this.attr("value"); },
    data: function (name) {
      if (!name) return {};
      return this.attr("data-" + name);
    },
    hasClass: function (cls) {
      return __bridge.domHasClass(JSON.stringify(this._ids), String(cls || "")) === "1";
    },
    remove: function (sel) {
      const targets = sel ? this.filter(sel)._ids : this._ids;
      __bridge.domRemove(JSON.stringify(targets));
      return this;
    },
    empty: function () {
      __bridge.domEmpty(JSON.stringify(this._ids));
      return this;
    },
    append: function (html) {
      __bridge.domAppend(JSON.stringify(this._ids), typeof html === "string" ? html : "");
      return this;
    },
    prepend: function (html) {
      __bridge.domPrepend(JSON.stringify(this._ids), typeof html === "string" ? html : "");
      return this;
    },
    each: function (fn) {
      for (let i = 0; i < this._ids.length; i++) {
        const node = this[i];
        const ret = fn.call(node, i, node);
        if (ret === false) break;
      }
      return this;
    },
    map: function (fn) {
      const mapped = [];
      for (let i = 0; i < this._ids.length; i++) {
        const node = this[i];
        const val = fn.call(node, i, node);
        if (val !== null && val !== undefined) {
          if (Array.isArray(val)) {
            for (let j = 0; j < val.length; j++) mapped.push(val[j]);
          } else {
            mapped.push(val);
          }
        }
      }
      return {
        length: mapped.length,
        get: function (idx) { return idx === undefined ? mapped : mapped[idx]; },
        toArray: function () { return mapped; }
      };
    },
    get: function (idx) {
      if (idx === undefined) {
        const arr = [];
        for (let i = 0; i < this._ids.length; i++) arr.push(this[i]);
        return arr;
      }
      const i = idx < 0 ? this._ids.length + idx : idx;
      return this[i];
    },
    toArray: function () { return this.get(); },
    add: function (selOrObj) {
      if (selOrObj && Array.isArray(selOrObj._ids)) {
        const merged = Array.from(new Set(this._ids.concat(selOrObj._ids)));
        return wrapIds(this._docId, merged);
      }
      return this;
    },
    clone: function () { return wrapIds(this._docId, this._ids.slice()); },
    contents: function () { return this.children(); },
    removeAttr: function (name) {
      if (name) {
        for (let i = 0; i < this._ids.length; i++) {
          const el = this[i];
          if (el && el.attribs) delete el.attribs[String(name)];
        }
      }
      return this;
    }
  };

  CheerioProto[Symbol.iterator] = function () {
    let idx = 0;
    const self = this;
    return {
      next: function () {
        if (idx < self._ids.length) return { value: self[idx++], done: false };
        return { done: true };
      }
    };
  };

  function cheerioLoad(html, _opts) {
    const parsed = jsonParseSafe(__bridge.domParse(String(html || "")), { docId: 0, rootId: 0 });
    const docId = parsed.docId;
    const rootId = parsed.rootId;
    const selectorFn = function (selector, context) {
      if (!selector) return wrapIds(docId, []);
      if (typeof selector === "object") {
        if (Array.isArray(selector._ids)) return selector;
        if (typeof selector._id === "number") return wrapIds(docId, [selector._id]);
        return wrapIds(docId, []);
      }
      const raw = String(selector).trim();
      if (raw.startsWith("<") && raw.endsWith(">")) {
        const sub = jsonParseSafe(__bridge.domParse(raw), { docId: docId, rootId: 0 });
        const children = jsonParseSafe(__bridge.domFind(JSON.stringify([sub.rootId]), "body > *"), []);
        return wrapIds(sub.docId, children);
      }
      let ctxIds = [];
      if (context) {
        if (Array.isArray(context._ids)) ctxIds = context._ids;
        else if (typeof context._id === "number") ctxIds = [context._id];
        else if (typeof context === "string") ctxIds = jsonParseSafe(__bridge.domSelect(docId, "[]", context), []);
      }
      const ids = jsonParseSafe(__bridge.domSelect(docId, JSON.stringify(ctxIds), raw), []);
      return wrapIds(docId, ids);
    };
    selectorFn.html = function (target) {
      if (target) return selectorFn(target).prop("outerHTML") || "";
      return __bridge.domHtml(JSON.stringify([rootId])) || "";
    };
    selectorFn.text = function (target) {
      if (target) return selectorFn(target).text();
      return __bridge.domText(JSON.stringify([rootId])) || "";
    };
    selectorFn.root = function () { return wrapIds(docId, [rootId]); };
    selectorFn.load = cheerioLoad;
    return selectorFn;
  }

  // Web helpers: atob / btoa / Headers / URL / URLSearchParams / FormData
  global.atob = function (b64) { return __bridge.base64Decode(String(b64 || "")); };
  global.btoa = function (str) { return __bridge.base64Encode(String(str || "")); };

  class EntangleHeaders {
    constructor(init) {
      this._map = {};
      if (init && typeof init === "object") {
        const entries = typeof init.entries === "function" ? Array.from(init.entries()) : Object.entries(init);
        for (const [k, v] of entries) this.set(k, v);
      }
    }
    set(k, v) { this._map[String(k).toLowerCase()] = String(v); }
    append(k, v) {
      const key = String(k).toLowerCase();
      this._map[key] = this._map[key] ? this._map[key] + ", " + String(v) : String(v);
    }
    get(k) {
      const v = this._map[String(k).toLowerCase()];
      return v === undefined ? null : v;
    }
    has(k) { return Object.prototype.hasOwnProperty.call(this._map, String(k).toLowerCase()); }
    delete(k) { delete this._map[String(k).toLowerCase()]; }
    entries() { return Object.entries(this._map)[Symbol.iterator](); }
    forEach(cb) { Object.entries(this._map).forEach(([k, v]) => cb(v, k, this)); }
    toJSON() { return Object.assign({}, this._map); }
  }
  global.Headers = EntangleHeaders;

  class EntangleURLSearchParams {
    constructor(init) {
      this._pairs = [];
      if (typeof init === "string") {
        const clean = init.startsWith("?") ? init.slice(1) : init;
        if (clean) {
          for (const part of clean.split("&")) {
            const idx = part.indexOf("=");
            const k = idx >= 0 ? part.slice(0, idx) : part;
            const v = idx >= 0 ? part.slice(idx + 1) : "";
            this._pairs.push([
              decodeURIComponent(k.replace(/\+/g, " ")),
              decodeURIComponent(v.replace(/\+/g, " "))
            ]);
          }
        }
      } else if (Array.isArray(init)) {
        for (const [k, v] of init) this.append(k, v);
      } else if (init && typeof init === "object") {
        for (const [k, v] of Object.entries(init)) this.append(k, v);
      }
    }
    append(k, v) { this._pairs.push([String(k), String(v)]); }
    set(k, v) {
      const key = String(k);
      this._pairs = this._pairs.filter(([ek]) => ek !== key);
      this._pairs.push([key, String(v)]);
    }
    get(k) {
      const found = this._pairs.find(([ek]) => ek === String(k));
      return found ? found[1] : null;
    }
    getAll(k) { return this._pairs.filter(([ek]) => ek === String(k)).map(([, v]) => v); }
    has(k) { return this._pairs.some(([ek]) => ek === String(k)); }
    delete(k) { this._pairs = this._pairs.filter(([ek]) => ek !== String(k)); }
    entries() { return this._pairs[Symbol.iterator](); }
    toString() {
      return this._pairs
        .map(([k, v]) => encodeURIComponent(k).replace(/%20/g, "+") + "=" + encodeURIComponent(v).replace(/%20/g, "+"))
        .join("&");
    }
  }
  global.URLSearchParams = EntangleURLSearchParams;

  class EntangleFormData {
    constructor() { this._entries = []; }
    append(k, v) { this._entries.push([String(k), String(v)]); }
    set(k, v) {
      const key = String(k);
      this._entries = this._entries.filter(([ek]) => ek !== key);
      this._entries.push([key, String(v)]);
    }
    get(k) {
      const f = this._entries.find(([ek]) => ek === String(k));
      return f ? f[1] : null;
    }
    entries() { return this._entries[Symbol.iterator](); }
    toUrlEncoded() {
      return this._entries
        .map(([k, v]) => encodeURIComponent(k).replace(/%20/g, "+") + "=" + encodeURIComponent(v).replace(/%20/g, "+"))
        .join("&");
    }
  }
  global.FormData = EntangleFormData;

  class EntangleURL {
    constructor(url, base) {
      const resolved = __bridge.resolveUrl(String(url || ""), base ? String(base) : "");
      const m = /^([a-zA-Z][a-zA-Z0-9+.-]*):\/\/([^/?#]*)([^?#]*)(\?[^#]*)?(#.*)?$/.exec(resolved);
      if (!m) throw new TypeError("Invalid URL: " + url);
      this.protocol = m[1].toLowerCase() + ":";
      this.host = m[2] || "";
      const colonIdx = this.host.indexOf(":");
      this.hostname = colonIdx >= 0 ? this.host.slice(0, colonIdx) : this.host;
      this.port = colonIdx >= 0 ? this.host.slice(colonIdx + 1) : "";
      this.origin = this.protocol + "//" + this.host;
      this.pathname = m[3] || "/";
      this.search = m[4] || "";
      this.hash = m[5] || "";
      this.searchParams = new EntangleURLSearchParams(this.search);
    }
    toString() {
      const s = this.searchParams.toString();
      const q = s ? "?" + s : "";
      return this.origin + this.pathname + q + this.hash;
    }
    get href() { return this.toString(); }
  }
  global.URL = EntangleURL;

  async function fetchApi(url, init) {
    const opts = init || {};
    const headersObj = {};
    if (opts.headers instanceof EntangleHeaders) {
      opts.headers.forEach((v, k) => { headersObj[k] = v; });
    } else if (opts.headers && typeof opts.headers === "object") {
      Object.entries(opts.headers).forEach(([k, v]) => { headersObj[k] = String(v); });
    }
    let bodyStr = null;
    if (opts.body instanceof EntangleFormData) {
      bodyStr = opts.body.toUrlEncoded();
      if (!headersObj["content-type"] && !headersObj["Content-Type"]) {
        headersObj["Content-Type"] = "application/x-www-form-urlencoded";
      }
    } else if (opts.body instanceof EntangleURLSearchParams) {
      bodyStr = opts.body.toString();
      if (!headersObj["content-type"] && !headersObj["Content-Type"]) {
        headersObj["Content-Type"] = "application/x-www-form-urlencoded";
      }
    } else if (opts.body !== undefined && opts.body !== null) {
      bodyStr = typeof opts.body === "string" ? opts.body : JSON.stringify(opts.body);
    }
    const payload = JSON.stringify({
      method: (opts.method || "GET").toUpperCase(),
      headers: headersObj,
      body: bodyStr
    });
    const rawResp = await __bridge.httpFetch(String(url), payload);
    const resp = jsonParseSafe(rawResp, { ok: false, status: 500, url: String(url), headers: {}, body: "" });
    const respHeaders = new EntangleHeaders(resp.headers || {});
    return {
      ok: !!resp.ok,
      status: resp.status || 200,
      statusText: String(resp.status || 200),
      url: resp.url || String(url),
      headers: respHeaders,
      text: async function () { return resp.body || ""; },
      json: async function () { return JSON.parse(resp.body || "{}"); }
    };
  }

  async function fetchText(url, init) {
    const res = await fetchApi(url, init);
    return await res.text();
  }

  async function fetchFile(url, init) {
    const res = await fetchApi(url, init);
    return await res.text();
  }

  global.fetch = fetchApi;
  global.console = {
    log: function () {},
    info: function () {},
    warn: function () {},
    error: function () {},
    debug: function () {}
  };
  global.setTimeout = function (fn) {
    try { if (typeof fn === "function") fn(); } catch (_) {}
    return 0;
  };
  global.clearTimeout = function () {};

  // Minimal dayjs shim handling ISO dates, relative times ("2 hours ago"), and .format()
  function parseDayjsDate(input) {
    if (!input) return new Date();
    if (input instanceof Date) return new Date(input.getTime());
    const str = String(input).trim();
    const rel = /^(\d+|an?|one)\s+(second|minute|hour|day|week|month|year)s?\s+ago$/i.exec(str);
    if (rel) {
      const n = /^\d+$/.test(rel[1]) ? parseInt(rel[1], 10) : 1;
      const d = new Date();
      const unit = rel[2].toLowerCase();
      if (unit === "second") d.setSeconds(d.getSeconds() - n);
      else if (unit === "minute") d.setMinutes(d.getMinutes() - n);
      else if (unit === "hour") d.setHours(d.getHours() - n);
      else if (unit === "day") d.setDate(d.getDate() - n);
      else if (unit === "week") d.setDate(d.getDate() - n * 7);
      else if (unit === "month") d.setMonth(d.getMonth() - n);
      else if (unit === "year") d.setFullYear(d.getFullYear() - n);
      return d;
    }
    if (/^yesterday$/i.test(str)) {
      const d = new Date();
      d.setDate(d.getDate() - 1);
      return d;
    }
    const parsed = new Date(str);
    return isNaN(parsed.getTime()) ? new Date() : parsed;
  }

  function dayjsFactory(input) {
    const d = parseDayjsDate(input);
    const pad = (v) => String(v).padStart(2, "0");
    return {
      _d: d,
      valueOf: function () { return d.getTime(); },
      unix: function () { return Math.floor(d.getTime() / 1000); },
      toISOString: function () { return d.toISOString(); },
      toDate: function () { return new Date(d.getTime()); },
      subtract: function (n, unit) {
        const copy = new Date(d.getTime());
        const u = String(unit || "day").toLowerCase();
        if (u.startsWith("day")) copy.setDate(copy.getDate() - n);
        else if (u.startsWith("week")) copy.setDate(copy.getDate() - n * 7);
        else if (u.startsWith("hour")) copy.setHours(copy.getHours() - n);
        else if (u.startsWith("minute")) copy.setMinutes(copy.getMinutes() - n);
        else if (u.startsWith("second")) copy.setSeconds(copy.getSeconds() - n);
        else if (u.startsWith("month")) copy.setMonth(copy.getMonth() - n);
        else if (u.startsWith("year")) copy.setFullYear(copy.getFullYear() - n);
        return dayjsFactory(copy);
      },
      add: function (n, unit) { return this.subtract(-n, unit); },
      isBefore: function (other) { return d.getTime() < parseDayjsDate(other).getTime(); },
      isAfter: function (other) { return d.getTime() > parseDayjsDate(other).getTime(); },
      format: function (fmt) {
        if (!fmt) return d.toISOString();
        const months = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
        const mName = months[d.getMonth()] || "January";
        const lStr = pad(d.getMonth() + 1) + "/" + pad(d.getDate()) + "/" + d.getFullYear();
        const llStr = mName + " " + d.getDate() + ", " + d.getFullYear();
        const lllStr = llStr + " " + pad(d.getHours()) + ":" + pad(d.getMinutes());
        return String(fmt)
          .replace(/\bLLL\b/g, lllStr)
          .replace(/\bLL\b/g, llStr)
          .replace(/\bL\b/g, lStr)
          .replace("YYYY", String(d.getFullYear()))
          .replace("MM", pad(d.getMonth() + 1))
          .replace("DD", pad(d.getDate()))
          .replace("HH", pad(d.getHours()))
          .replace("mm", pad(d.getMinutes()))
          .replace("ss", pad(d.getSeconds()));
      },
      isValid: function () { return !isNaN(d.getTime()); }
    };
  }
  dayjsFactory.extend = function () {};
  dayjsFactory.utc = dayjsFactory;

  function urlencodeFn(str) { return encodeURIComponent(String(str || "")); }
  urlencodeFn.encode = urlencodeFn;
  urlencodeFn.decode = function (str) { return decodeURIComponent(String(str || "")); };

  const NovelStatus = {
    Unknown: "Unknown",
    Ongoing: "Ongoing",
    Completed: "Completed",
    Licensed: "Licensed",
    PublishingFinished: "Publishing Finished",
    Cancelled: "Cancelled",
    OnHiatus: "On Hiatus"
  };

  const FilterTypes = {
    TextInput: "Text",
    Picker: "Picker",
    CheckboxGroup: "Checkbox",
    Switch: "Switch",
    ExcludableCheckboxGroup: "XCheckbox"
  };

  const storageShim = {
    get: function (k) {
      const raw = __bridge.storageGet(String(k));
      if (!raw) return undefined;
      return jsonParseSafe(raw, raw);
    },
    set: function (k, v) {
      const enc = typeof v === "string" ? v : JSON.stringify(v);
      __bridge.storageSet(String(k), enc);
    },
    delete: function (k) { __bridge.storageDelete(String(k)); },
    getAllKeys: function () { return jsonParseSafe(__bridge.storageKeys(), []); }
  };

  const PluginErrorCodes = {
    Captcha: "Captcha error, please open in webview",
    Cloudflare: "Cloudflare is blocking requests. Try again later.",
    RateLimited: "Too many requests (429). Please try again later.",
    NotFound: "Content not found (404), it may have been removed from this source.",
    NovelNotFound: "Novel not found (404), it may have been removed from this source.",
    ChapterNotFound: "Chapter not found (404), it may have been removed from this source.",
    AuthRequired: "Authentication required. Please log in via WebView.",
    EmptyContent: "No readable content was found.",
    InvalidResponse: "Invalid response from source.",
    NetworkError: "Could not reach site, please try to open in webview."
  };
  const PluginErrorCodeList = Object.keys(PluginErrorCodes).map(function (k) { return PluginErrorCodes[k]; });
  const PluginErrorStatusMap = {
    401: PluginErrorCodes.AuthRequired,
    403: PluginErrorCodes.Cloudflare,
    404: PluginErrorCodes.NotFound,
    429: PluginErrorCodes.RateLimited,
    503: PluginErrorCodes.Cloudflare
  };

  function createPluginError(code, opts) {
    const msg = (opts && opts.message) || code || "Plugin error";
    const err = new Error(msg);
    err.name = "PluginError";
    err.code = code;
    if (opts && opts.status !== undefined) err.status = opts.status;
    if (opts && opts.url) err.url = opts.url;
    return err;
  }

  function httpError(status, message, url) {
    const code = PluginErrorStatusMap[status] || PluginErrorCodes.NetworkError;
    const msg = message || (code === PluginErrorCodes.NetworkError && status ? "HTTP " + status : code);
    return createPluginError(code, { status: status, message: msg, url: url });
  }

  function checkResponse(res, opts) {
    if (res.ok || (opts && opts.search && res.status === 404)) return res;
    if (res.status === 404 && opts && opts.notFoundCode) {
      throw createPluginError(opts.notFoundCode, { status: res.status, message: res.message, url: res.url });
    }
    throw httpError(res.status, res.message, res.url);
  }

  function isChallengeHtml(html, requestUrl, finalUrl) {
    const titleMatch = typeof html === "string" && html.match(/<title[^>]*>([^<]*)<\/title>/i);
    const title = titleMatch ? titleMatch[1].trim().toLowerCase() : "";
    const markers = ["bot verification", "you are being redirected...", "un instant...", "one moment...", "just a moment...", "redirecting...", "attention required! | cloudflare"];
    return !!title && (markers.indexOf(title) !== -1 || /\bcloudflare\b/i.test(title));
  }

  function assertNoChallenge(html, requestUrl, finalUrl, message) {
    if (isChallengeHtml(html, requestUrl, finalUrl)) {
      throw createPluginError(PluginErrorCodes.Captcha, { status: 403, message: message, url: finalUrl || requestUrl });
    }
  }

  function isPluginError(err) {
    return err instanceof Error && typeof err.code === "string" && PluginErrorCodeList.indexOf(err.code) !== -1;
  }

  const modules = {
    cheerio: { load: cheerioLoad, default: { load: cheerioLoad } },
    "@libs/cheerio": { load: cheerioLoad, default: { load: cheerioLoad } },
    "@libs/fetch": {
      fetchApi: fetchApi,
      fetchText: fetchText,
      fetchFile: fetchFile,
      fetchProto: function () { throw createPluginError(PluginErrorCodes.InvalidResponse, { message: "Binary Protobuf sources are not supported." }); }
    },
    "node-fetch": fetchApi,
    "@libs/novelStatus": { NovelStatus: NovelStatus, default: NovelStatus },
    "@libs/filterInputs": { FilterTypes: FilterTypes, default: FilterTypes },
    "@libs/defaultCover": { defaultCover: "" },
    "@libs/isAbsoluteUrl": {
      isUrlAbsolute: function (url) {
        return typeof url === "string" && /^https?:\/\//i.test(url.trim());
      }
    },
    "@libs/storage": {
      storage: storageShim,
      localStorage: storageShim,
      sessionStorage: storageShim
    },
    "@libs/pluginError": {
      PluginError: PluginErrorCodes,
      createPluginError: createPluginError,
      httpError: httpError,
      checkResponse: checkResponse,
      isChallengeHtml: isChallengeHtml,
      assertNoChallenge: assertNoChallenge,
      isPluginError: isPluginError
    },
    dayjs: Object.assign(dayjsFactory, { default: dayjsFactory }),
    "dayjs/plugin/relativeTime": function () {},
    "dayjs/plugin/utc": function () {},
    "dayjs/plugin/customParseFormat": function () {},
    urlencode: Object.assign(urlencodeFn, { default: urlencodeFn }),
    entities: {
      decodeHTML: decodeHtmlEntities,
      decode: decodeHtmlEntities,
      encodeHTML: function (s) { return String(s || ""); },
      encode: function (s) { return String(s || ""); }
    },
    he: { decode: decodeHtmlEntities },
    htmlparser2: {
      parseDocument: function () { return {}; },
      Parser: function (handler, _opts) {
        const voidTags = new Set(["area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr"]);
        this._buf = "";
        this._paused = false;
        this._handler = handler || {};
        this.isVoidElement = function (tag) {
          return voidTags.has(String(tag || "").toLowerCase());
        };
        this.pause = function () { this._paused = true; };
        this.resume = function () { this._paused = false; };
        this.reset = function () {
          this._buf = "";
          this._paused = false;
        };
        this.write = function (chunk) {
          this._buf += String(chunk || "");
        };
        this.end = function () {
          const events = jsonParseSafe(__bridge.domSax(this._buf), []);
          const h = this._handler;
          for (let i = 0; i < events.length; i++) {
            if (this._paused) break;
            const ev = events[i];
            if (ev[0] === "o" && typeof h.onopentag === "function") {
              h.onopentag(ev[1], ev[2] || {});
            } else if (ev[0] === "t" && typeof h.ontext === "function") {
              h.ontext(ev[1]);
            } else if (ev[0] === "c" && typeof h.onclosetag === "function") {
              h.onclosetag(ev[1]);
            }
          }
          if (!this._paused && typeof h.onend === "function") h.onend();
          this._buf = "";
        };
      }
    },
    querystring: {
      stringify: function (obj) { return new EntangleURLSearchParams(obj || {}).toString(); },
      parse: function (str) {
        const res = {};
        const p = new EntangleURLSearchParams(str || "");
        for (const [k, v] of p.entries()) res[k] = v;
        return res;
      }
    },
    qs: {
      stringify: function (obj) { return new EntangleURLSearchParams(obj || {}).toString(); }
    }
  };

  global.__entangleRequire = function (mod) {
    if (Object.prototype.hasOwnProperty.call(modules, mod)) return modules[mod];
    throw new Error("Module '" + mod + "' is unavailable in sandbox.");
  };

  global.__entangleLoadPlugin = function (sourceCode) {
    const mod = { exports: {} };
    const fn = new Function("exports", "require", "module", sourceCode);
    fn(mod.exports, global.__entangleRequire, mod);
    let instance = (mod.exports && mod.exports.default) ? mod.exports.default : mod.exports;
    if (typeof instance === "function") instance = new instance();
    if (!instance || (typeof instance.popularNovels !== "function" && typeof instance.popularManga !== "function")) {
      throw new Error("Invalid plugin bundle: missing popularNovels/popularManga export.");
    }
    global.__plugin = instance;
    const rawFilters = instance.filters || {};
    const filtersList = Object.entries(rawFilters).map(function ([key, def]) {
      return {
        key: key,
        label: def.label || key,
        type: def.type || "Text",
        value: def.value !== undefined ? def.value : null,
        options: Array.isArray(def.options) ? def.options : []
      };
    });
    const declaredKind = instance.kind || instance.type || (typeof instance.popularManga === "function" ? "manga" : "novel");
    return JSON.stringify({
      id: String(instance.id || ""),
      name: String(instance.name || ""),
      version: String(instance.version || "1.0.0"),
      site: String(instance.site || ""),
      lang: String(instance.lang || ""),
      icon: instance.icon ? String(instance.icon) : "",
      kind: String(declaredKind).toLowerCase(),
      filters: filtersList
    });
  };

  function resolvePluginUrl(plugin, rawPath, isNovel) {
    if (!rawPath) return "";
    if (/^https?:\/\//i.test(rawPath)) return rawPath;
    if (typeof plugin.resolveUrl === "function") {
      try {
        const resolved = plugin.resolveUrl(rawPath, !!isNovel);
        if (resolved) return String(resolved);
      } catch (_) {}
    }
    const base = String(plugin.site || "").replace(/\/+$/, "");
    if (!base) return rawPath;
    return rawPath.startsWith("/") ? base + rawPath : base + "/" + rawPath;
  }

  global.__entanglePopular = async function (pageNo, optionsJson) {
    const p = global.__plugin;
    const opts = jsonParseSafe(optionsJson, { showLatestNovels: false, filters: {} });
    const fn = p.popularNovels || p.popularManga;
    const items = await fn.call(p, pageNo, opts);
    return JSON.stringify((items || []).map(function (it) {
      return {
        name: String(it.name || it.title || ""),
        path: String(it.path || it.url || ""),
        cover: it.cover ? resolvePluginUrl(p, String(it.cover), false) : ""
      };
    }));
  };

  global.__entangleSearch = async function (term, pageNo) {
    const p = global.__plugin;
    const fn = p.searchNovels || p.searchManga;
    if (typeof fn !== "function") return "[]";
    const items = await fn.call(p, String(term || ""), pageNo);
    return JSON.stringify((items || []).map(function (it) {
      return {
        name: String(it.name || it.title || ""),
        path: String(it.path || it.url || ""),
        cover: it.cover ? resolvePluginUrl(p, String(it.cover), false) : ""
      };
    }));
  };

  global.__entangleParseDetails = async function (itemPath) {
    const p = global.__plugin;
    const fn = p.parseNovel || p.parseManga;
    const d = await fn.call(p, String(itemPath));
    const chapters = Array.isArray(d && d.chapters) ? d.chapters : [];
    const genres = Array.isArray(d && d.genres)
      ? d.genres.map(String)
      : (typeof (d && d.genres) === "string" ? d.genres.split(",").map(function (s) { return s.trim(); }).filter(Boolean) : []);
    return JSON.stringify({
      path: String((d && d.path) || itemPath),
      name: String((d && (d.name || d.title)) || ""),
      cover: (d && d.cover) ? resolvePluginUrl(p, String(d.cover), false) : "",
      author: String((d && d.author) || ""),
      genres: genres,
      summary: String((d && (d.summary || d.description)) || ""),
      status: String((d && d.status) || ""),
      chapters: chapters.map(function (c, idx) {
        return {
          name: String(c.name || c.title || ("Chapter " + (idx + 1))),
          path: String(c.path || c.url || ""),
          releaseTime: String(c.releaseTime || ""),
          chapterNumber: c.chapterNumber !== undefined && c.chapterNumber !== null ? String(c.chapterNumber) : String(idx + 1)
        };
      })
    });
  };

  global.__entangleParseChapter = async function (chapterPath, kindHint) {
    const p = global.__plugin;
    const fn = p.parseChapter || p.parsePage || p.parsePages;
    const res = await fn.call(p, String(chapterPath));
    const kind = String(kindHint || p.kind || p.type || "novel").toLowerCase();
    if (kind === "manga") {
      let pages = [];
      if (Array.isArray(res)) {
        pages = res;
      } else if (res && Array.isArray(res.pages)) {
        pages = res.pages;
      } else if (typeof res === "string") {
        const $ = cheerioLoad(res);
        $("img").each(function (_, img) {
          const $img = $(img);
          const rawUrl = $img.attr("data-src") || $img.attr("data-original") || $img.attr("src") || "";
          if (rawUrl) pages.push({ url: rawUrl });
        });
      }
      const baseReferer = String(p.site || "");
      return JSON.stringify(pages.map(function (pg) {
        if (typeof pg === "string") {
          return { url: resolvePluginUrl(p, pg, false), headers: baseReferer ? { Referer: baseReferer } : {} };
        }
        const u = resolvePluginUrl(p, String(pg.url || pg.imageUrl || pg.src || ""), false);
        const hdrs = Object.assign({}, baseReferer ? { Referer: baseReferer } : {}, pg.headers || {});
        return { url: u, headers: hdrs };
      }).filter(function (pg) { return !!pg.url; }));
    }
    if (typeof res === "string") return res;
    if (res && typeof res.html === "string") return res.html;
    if (res && typeof res.content === "string") return res.content;
    return res ? String(res) : "";
  };
})(globalThis);
