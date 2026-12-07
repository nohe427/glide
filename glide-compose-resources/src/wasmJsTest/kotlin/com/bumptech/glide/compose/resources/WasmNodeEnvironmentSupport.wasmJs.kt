@file:OptIn(ExperimentalWasmJsInterop::class)

package com.bumptech.glide.compose.resources

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlinx.coroutines.suspendCancellableCoroutine

internal suspend fun awaitJsSetupPromise(promise: JsAny) {
    suspendCancellableCoroutine { continuation ->
        jsSetupPromiseThen(
            promise = promise,
            onFulfilled = { continuation.resume(Unit) },
            onRejected = { msg -> continuation.resumeWithException(IllegalStateException(msg)) },
        )
    }
}

private fun jsSetupPromiseThen(
    promise: JsAny,
    onFulfilled: () -> Unit,
    onRejected: (String) -> Unit,
): Unit =
    js(
        "promise.then(function() { onFulfilled(); }, function(e) { " +
            "onRejected(e && e.message ? String(e.message) : String(e)); })"
    )

internal fun jsEnsureTestWindowAndDocument(): Unit =
    js(
        """{
            if (typeof globalThis.Response !== 'function') {
                globalThis.Response = class MockResponse {
                    constructor(body, init) {
                        this._bytes = body instanceof Uint8Array
                            ? new Uint8Array(body) : new Uint8Array(0);
                        this.status = (init && init.status) || 200;
                        this.ok = this.status >= 200 && this.status < 300;
                    }
                    arrayBuffer() {
                        return Promise.resolve(this._bytes.buffer.slice(
                            this._bytes.byteOffset,
                            this._bytes.byteOffset + this._bytes.byteLength
                        ));
                    }
                };
            }
            if (!globalThis.__glideTestWindow) {
                const listeners = new Map();
                const addL = (t, fn) => {
                    if (!listeners.has(t)) listeners.set(t, new Set());
                    listeners.get(t).add(fn);
                };
                const remL = (t, fn) => listeners.get(t)?.delete(fn);
                const w = Object.assign({
                    isSecureContext: true,
                    location: { origin: 'http://localhost', pathname: '/' },
                    navigator: { language: 'en-US', languages: ['en-US', 'en'] },
                    devicePixelRatio: 1.0,
                    matchMedia: (q) => ({
                        matches: false, media: q,
                        addListener: () => {}, removeListener: () => {},
                        addEventListener: () => {}, removeEventListener: () => {},
                    }),
                    addEventListener: addL,
                    removeEventListener: remL,
                    setTimeout: (h, ms) => globalThis.setTimeout(h, ms),
                    postMessage: (data) => globalThis.queueMicrotask(() => {
                        const ev = { source: w, data, stopPropagation: () => {} };
                        listeners.get('message')?.forEach((fn) => fn(ev));
                    }),
                    requestAnimationFrame: (cb) => setTimeout(() => cb(Date.now()), 16),
                    cancelAnimationFrame: (id) => clearTimeout(id),
                    performance: globalThis.performance || { now: () => Date.now() },
                }, globalThis.window || {});
                globalThis.__glideTestWindow = w;
            }
            globalThis.window = globalThis.__glideTestWindow;
            if (!globalThis.document) {
                globalThis.document = {
                    visibilityState: 'visible', activeElement: null,
                    documentURI: 'http://localhost/', documentElement: {},
                    addEventListener: () => {}, removeEventListener: () => {},
                };
            }
        }"""
    )

internal fun jsEnsureTestCacheAndBitmapMocks(): Unit =
    js(
        """{
            if (!globalThis.__glideTestCacheInstalled) {
                globalThis.__glideTestCacheInstalled = true;
                const buckets = new Map();
                globalThis.caches = {
                    open: (name) => {
                        let entries = buckets.get(name);
                        if (!entries) { entries = new Map(); buckets.set(name, entries); }
                        return Promise.resolve({
                            match: (u) => {
                                const s = entries.get(String(u));
                                return Promise.resolve(s
                                    ? new globalThis.Response(new Uint8Array(s), { status: 200 })
                                    : undefined);
                            },
                            put: (u, r) => r.arrayBuffer().then((b) => {
                                entries.set(String(u), new Uint8Array(b));
                            }),
                            delete: (u) => Promise.resolve(entries.delete(String(u))),
                        });
                    },
                    delete: (name) => Promise.resolve(buckets.delete(name)),
                };
            }
            globalThis.createImageBitmap = async (source, options) => {
                let w = 2;
                let h = 2;
                if (source && typeof source.arrayBuffer === 'function') {
                    const bytes = new Uint8Array(await source.arrayBuffer());
                    const isPng = bytes.length >= 24 && bytes[0] === 0x89 && bytes[1] === 0x50;
                    if (!isPng) {
                        throw new Error('DOMException: The source image could not be decoded.');
                    }
                    w = (bytes[16] << 24) | (bytes[17] << 16) | (bytes[18] << 8) | bytes[19];
                    h = (bytes[20] << 24) | (bytes[21] << 16) | (bytes[22] << 8) | bytes[23];
                } else if (source && typeof source.width === 'number') {
                    w = source.width | 0;
                    h = source.height | 0;
                }
                if (options && typeof options.resizeWidth === 'number') { w = options.resizeWidth | 0; }
                if (options && typeof options.resizeHeight === 'number') { h = options.resizeHeight | 0; }
                return { width: w, height: h, close: () => {} };
            };
        }"""
    )

internal fun jsEnsureNodeFetchMock(): JsAny =
    js(
        """(async () => {
            if (globalThis.__glideTestFetch) {
                globalThis.fetch = globalThis.__glideTestFetch;
                if (globalThis.window) globalThis.window.fetch = globalThis.__glideTestFetch;
                return;
            }
            const fs = await import('node:fs');
            const path = await import('node:path');
            const urlMod = await import('node:url');
            const selfDir = path.dirname(urlMod.fileURLToPath(import.meta.url));
            const roots = [
                selfDir,
                process.cwd(),
                path.join(process.cwd(), 'kotlin'),
                path.resolve(selfDir, '..', 'kotlin'),
            ];
            const mockFetch = async (input) => {
                const rawUrl = String(input);
                const idx = rawUrl.indexOf('composeResources/');
                if (idx >= 0) {
                    const rel = rawUrl.slice(idx).replace(/^\/+/, '');
                    for (const root of roots) {
                        const file = path.join(root, rel);
                        if (fs.existsSync(file) && fs.statSync(file).isFile()) {
                            const buf = fs.readFileSync(file);
                            const bytes = new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength);
                            return new globalThis.Response(bytes, { status: 200 });
                        }
                    }
                }
                return new globalThis.Response(new Uint8Array(0), { status: 404 });
            };
            globalThis.__glideTestFetch = mockFetch;
            globalThis.fetch = mockFetch;
            if (globalThis.window) {
                globalThis.window.fetch = mockFetch;
            }
        })()"""
    )

internal fun jsEnsureNodeDomParser(): Unit =
    js(
        """{
            if (typeof globalThis.DOMParser === 'function') return;
            class MockNodeList {
                constructor(a) { this._a = a; this.length = a.length; }
                item(i) { return this._a[i] || null; }
            }
            class MockNode {
                constructor(t) { this.nodeType = t; this.childNodes = new MockNodeList([]); }
                lookupPrefix(ns) { return ns === 'http://schemas.android.com/apk/res/android' ? 'android' : null; }
                lookupNamespaceURI(p) { return p === 'android' ? 'http://schemas.android.com/apk/res/android' : null; }
            }
            class MockAttr extends MockNode {
                constructor(n, v, ns, l) { super(2); this.name = n; this.nodeName = n; this.value = v; this.namespaceURI = ns; this.localName = l; }
            }
            class MockNamedNodeMap {
                constructor(a) { this._a = a; this.length = a.length; }
                item(i) { return this._a[i] || null; }
                namedItem(n) { return this._a.find((x) => x.name === n) || null; }
            }
            class MockElement extends MockNode {
                constructor(tag, attrs) {
                    super(1); this.tagName = tag; this.nodeName = tag; this.localName = tag.split(':').pop();
                    this.namespaceURI = null; this.attributes = new MockNamedNodeMap(attrs);
                }
                getAttributeNames() { return this.attributes._a.map((x) => x.name); }
                getAttribute(n) { return this.attributes.namedItem(n)?.value ?? null; }
                getAttributeNS(ns, l) {
                    return this.attributes._a.find((x) => x.localName === l && (!ns || x.namespaceURI === ns))?.value ?? null;
                }
            }
            class MockDocument extends MockNode { constructor(r) { super(9); this.documentElement = r; } }
            const parseXml = (src) => {
                const ns = { android: 'http://schemas.android.com/apk/res/android' };
                const stack = [{ children: [] }];
                const re = /<\s*(\/?)\s*([A-Za-z0-9_:-]+)([^>]*?)(\/?)\s*>/g;
                for (let m; (m = re.exec(src));) {
                    const [, closing, tag, attrStr, selfClose] = m;
                    if (closing) { if (stack.length > 1) stack.pop(); continue; }
                    const attrs = [];
                    for (let a, are = /([A-Za-z0-9_:-]+)\s*=\s*"([^"]*)"/g; (a = are.exec(attrStr));) {
                        if (a[1].startsWith('xmlns:')) ns[a[1].slice(6)] = a[2];
                        const p = a[1].includes(':') ? a[1].split(':')[0] : null;
                        attrs.push(new MockAttr(a[1], a[2], p ? (ns[p] || null) : null, a[1].split(':').pop()));
                    }
                    const el = new MockElement(tag, attrs);
                    stack[stack.length - 1].children.push(el);
                    if (!selfClose) stack.push({ children: el.childNodes._a });
                }
                const root = stack[0].children[0] || null;
                const fix = (e) => { if (e) { e.childNodes = new MockNodeList(e.childNodes._a); e.childNodes._a.forEach(fix); } };
                fix(root);
                return new MockDocument(root);
            };
            Object.assign(globalThis, { Node: MockNode, Element: MockElement, Attr: MockAttr,
                NodeList: MockNodeList, NamedNodeMap: MockNamedNodeMap, Document: MockDocument,
                DOMParser: class { parseFromString(s) { return parseXml(s); } } });
        }"""
    )
