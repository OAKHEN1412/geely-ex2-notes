import Foundation
import SwiftUI
import UIKit
import WebKit

/// WKWebView ที่โหลด dash.html จาก bundle แล้วต่อ fetch('/api/...') เข้ากับ native (BLE/HTTP)
struct DashWebView: UIViewRepresentable {
    let model: AppModel

    func makeCoordinator() -> WebCoordinator {
        WebCoordinator(model: model)
    }

    func makeUIView(context: Context) -> WKWebView {
        context.coordinator.makeWebView()
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

/// ตัวกลางกัน retain cycle (WKUserContentController ถือ handler แบบ strong)
final class WeakScriptHandler: NSObject, WKScriptMessageHandler {
    weak var target: WKScriptMessageHandler?

    init(_ target: WKScriptMessageHandler) {
        self.target = target
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        target?.userContentController(userContentController, didReceive: message)
    }
}

final class WebCoordinator: NSObject, WKScriptMessageHandler, WKNavigationDelegate, WKUIDelegate {
    private let model: AppModel
    private weak var webView: WKWebView?

    init(model: AppModel) {
        self.model = model
        super.init()
    }

    func makeWebView() -> WKWebView {
        let ucc = WKUserContentController()
        let proxy = WeakScriptHandler(self)
        ucc.add(proxy, name: "ex2")
        ucc.add(proxy, name: "ex2store")
        ucc.add(proxy, name: "ex2nav")
        ucc.addUserScript(WKUserScript(source: BridgeScript.source(savedToken: model.savedToken),
                                       injectionTime: .atDocumentStart,
                                       forMainFrameOnly: true))

        let config = WKWebViewConfiguration()
        config.userContentController = ucc
        config.websiteDataStore = WKWebsiteDataStore.default()
        config.allowsInlineMediaPlayback = true

        let wv = WKWebView(frame: .zero, configuration: config)
        wv.navigationDelegate = self
        wv.uiDelegate = self
        wv.isOpaque = false
        wv.backgroundColor = Theme.background
        wv.scrollView.backgroundColor = Theme.background
        wv.allowsBackForwardNavigationGestures = false
        webView = wv
        model.webView = wv
        loadDash(into: wv)
        return wv
    }

    private func loadDash(into wv: WKWebView) {
        let url = DashCache.cached   // หน้าล่าสุดที่โหลดจากจอรถ (ถ้ามี)
            ?? Bundle.main.url(forResource: "dash", withExtension: "html")
            ?? Bundle.main.url(forResource: "dash", withExtension: "html", subdirectory: "Web")
        if let url = url {
            wv.loadFileURL(url, allowingReadAccessTo: url.deletingLastPathComponent())
        } else {
            wv.loadHTMLString(BridgeScript.missingDashHTML, baseURL: nil)
        }
    }

    // MARK: - ข้อความจาก JS

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        switch message.name {
        case "ex2":
            guard let d = message.body as? [String: Any],
                  let id = (d["id"] as? NSNumber)?.intValue else { return }
            let req = BridgeRequest(message: d)
            model.perform(req) { [weak self] status, body in
                self?.resolve(id: id, status: status, body: body)
            }
        case "ex2store":
            guard let d = message.body as? [String: Any] else { return }
            model.savedToken = d["token"] as? String
        case "ex2nav":
            guard let d = message.body as? [String: Any],
                  let kind = d["kind"] as? String,
                  let href = d["href"] as? String else { return }
            if kind == "csv" {
                downloadCSV(href: href)
            } else if let url = URL(string: href) {
                openExternally(url)
            }
        default:
            break
        }
    }

    private func resolve(id: Int, status: Int, body: String) {
        guard let wv = webView else { return }
        let args: [Any] = [id, status, body]
        guard let data = try? JSONSerialization.data(withJSONObject: args, options: []),
              let json = String(data: data, encoding: .utf8) else { return }
        wv.evaluateJavaScript("window.__ex2resolve && window.__ex2resolve.apply(null, \(json)); void 0;",
                              completionHandler: nil)
    }

    // MARK: - ลิงก์

    private func openExternally(_ url: URL) {
        UIApplication.shared.open(url, options: [:], completionHandler: nil)
    }

    /// ลิงก์ "ดาวน์โหลด CSV" ในหน้า (/trips.csv?t=TOKEN) → ดึงผ่าน transport (token ไปทาง header ไม่ใส่ใน query) แล้วเปิดเมนูแชร์
    private func downloadCSV(href: String) {
        let comps = URLComponents(string: href)
        let token = comps?.queryItems?.first(where: { $0.name == "t" })?.value
        var headers: [String: String] = [:]
        if let t = token, !t.isEmpty, t != "null" { headers["x-token"] = t }
        let req = BridgeRequest(method: "GET", path: "/trips.csv", query: "", headers: headers, body: "")
        model.perform(req) { [weak self] status, body in
            guard let strongSelf = self else { return }
            guard status == 200 else {
                strongSelf.showAlert(status == 0 ? "ต่อจอรถไม่ได้" : "ดาวน์โหลดไม่สำเร็จ (HTTP \(status))")
                return
            }
            let file = FileManager.default.temporaryDirectory.appendingPathComponent("ex2-trips.csv")
            do {
                try Data(body.utf8).write(to: file, options: .atomic)
            } catch {
                strongSelf.showAlert("บันทึกไฟล์ไม่สำเร็จ")
                return
            }
            strongSelf.share(file)
        }
    }

    private func share(_ file: URL) {
        guard let vc = topViewController() else { return }
        let avc = UIActivityViewController(activityItems: [file], applicationActivities: nil)
        if let pop = avc.popoverPresentationController, let wv = webView {
            pop.sourceView = wv
            pop.sourceRect = CGRect(x: wv.bounds.midX, y: wv.bounds.midY, width: 1, height: 1)
        }
        vc.present(avc, animated: true, completion: nil)
    }

    private func showAlert(_ text: String) {
        guard let vc = topViewController() else { return }
        let a = UIAlertController(title: nil, message: text, preferredStyle: .alert)
        a.addAction(UIAlertAction(title: "ตกลง", style: .default, handler: nil))
        vc.present(a, animated: true, completion: nil)
    }

    private func topViewController() -> UIViewController? {
        var vc = webView?.window?.rootViewController
        while let presented = vc?.presentedViewController {
            vc = presented
        }
        return vc
    }

    // MARK: - WKNavigationDelegate

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard let url = navigationAction.request.url else {
            decisionHandler(.allow)
            return
        }
        let scheme = (url.scheme ?? "").lowercased()
        switch scheme {
        case "file":
            if url.path == "/trips.csv" {
                decisionHandler(.cancel)
                let q = url.query.map { "?" + $0 } ?? ""
                downloadCSV(href: "/trips.csv" + q)
                return
            }
            decisionHandler(.allow)
        case "about", "data", "blob":
            decisionHandler(.allow)
        default:
            // http(s), tel:, mailto:, tg: ... → เปิดนอกแอป (Safari/แอปที่เกี่ยวข้อง)
            decisionHandler(.cancel)
            openExternally(url)
        }
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        webView.reload()
    }

    // MARK: - WKUIDelegate

    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        // target=_blank / window.open → Safari
        if let url = navigationAction.request.url {
            openExternally(url)
        }
        return nil
    }

    func webView(_ webView: WKWebView, runJavaScriptAlertPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping () -> Void) {
        guard let vc = topViewController() else {
            completionHandler()
            return
        }
        let a = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        a.addAction(UIAlertAction(title: "ตกลง", style: .default) { _ in completionHandler() })
        vc.present(a, animated: true, completion: nil)
    }

    func webView(_ webView: WKWebView, runJavaScriptConfirmPanelWithMessage message: String,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping (Bool) -> Void) {
        guard let vc = topViewController() else {
            completionHandler(false)
            return
        }
        let a = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        a.addAction(UIAlertAction(title: "ยกเลิก", style: .cancel) { _ in completionHandler(false) })
        a.addAction(UIAlertAction(title: "ตกลง", style: .default) { _ in completionHandler(true) })
        vc.present(a, animated: true, completion: nil)
    }
}

/// สคริปต์ที่ฉีดก่อนหน้าเว็บโหลด (documentStart)
enum BridgeScript {
    static func source(savedToken: String?) -> String {
        var prefix = "window.__ex2savedToken = null;\n"
        if let t = savedToken, !t.isEmpty,
           let d = try? JSONSerialization.data(withJSONObject: [t], options: []),
           let arr = String(data: d, encoding: .utf8) {
            prefix = "window.__ex2savedToken = (\(arr))[0];\n"
        }
        return prefix + body
    }

    private static let body = #"""
(function () {
  if (window.__ex2bridge) return;
  window.__ex2bridge = true;
  var H = window.webkit && window.webkit.messageHandlers;
  if (!H || !H.ex2) return;
  var origFetch = window.fetch ? window.fetch.bind(window) : null;
  var pending = {};
  var seq = 0;

  // ---- สำรอง token (localStorage 'ex2token') ไว้ฝั่ง native ด้วย ----
  try {
    var ls = window.localStorage;
    var saved = window.__ex2savedToken;
    if (saved && !ls.getItem('ex2token')) ls.setItem('ex2token', saved);
    var SP = Storage.prototype, oSet = SP.setItem, oRem = SP.removeItem, oClr = SP.clear;
    var note = function (store, v) {
      try { if (store === window.localStorage && H.ex2store) H.ex2store.postMessage({token: v}); } catch (e) {}
    };
    SP.setItem = function (k, v) {
      var r = oSet.apply(this, arguments);
      if (String(k) === 'ex2token') note(this, String(v));
      return r;
    };
    SP.removeItem = function (k) {
      var r = oRem.apply(this, arguments);
      if (String(k) === 'ex2token') note(this, null);
      return r;
    };
    SP.clear = function () {
      var r = oClr.apply(this, arguments);
      note(this, null);
      return r;
    };
  } catch (e) {}

  // ---- native → JS ----
  window.__ex2resolve = function (id, status, body) {
    var p = pending[id];
    if (!p) return;
    delete pending[id];
    status = Number(status) || 0;
    if (status < 200 || status > 599) {
      p.reject(new TypeError(body ? String(body) : 'Load failed'));
      return;
    }
    var nullBody = status === 204 || status === 205 || status === 304;
    try {
      p.resolve(new Response(nullBody ? null : (body == null ? '' : String(body)), {status: status}));
    } catch (e) {
      p.reject(e);
    }
  };

  function normHeaders(h) {
    var o = {};
    if (!h) return o;
    try {
      if (typeof Headers !== 'undefined' && h instanceof Headers) {
        h.forEach(function (v, k) { o[String(k).toLowerCase()] = String(v); });
      } else if (Array.isArray(h)) {
        h.forEach(function (p) { if (p && p.length >= 2) o[String(p[0]).toLowerCase()] = String(p[1]); });
      } else {
        Object.keys(h).forEach(function (k) { if (h[k] != null) o[k.toLowerCase()] = String(h[k]); });
      }
    } catch (e) {}
    return o;
  }

  function bodyString(b) {
    if (b == null) return '';
    if (typeof b === 'string') return b;
    if (typeof URLSearchParams !== 'undefined' && b instanceof URLSearchParams) return b.toString();
    if (typeof FormData !== 'undefined' && b instanceof FormData) {
      var u = new URLSearchParams();
      b.forEach(function (v, k) { u.append(k, typeof v === 'string' ? v : ''); });
      return u.toString();
    }
    return String(b);
  }

  // relative path หรือ file: = คุยกับจอรถ · http(s)/อื่น ๆ = ของจริง
  function isCarPath(u) {
    if (u.indexOf('//') === 0) return false;
    var m = /^([a-zA-Z][a-zA-Z0-9+.\-]*):/.exec(u);
    if (!m) return true;
    return m[1].toLowerCase() === 'file';
  }

  window.fetch = function (input, init) {
    var url = null;
    if (typeof input === 'string') url = input;
    else if (typeof URL !== 'undefined' && input instanceof URL) url = input.href;
    if (url === null || !isCarPath(url)) {
      if (origFetch) return origFetch(input, init);
      return Promise.reject(new TypeError('fetch unavailable'));
    }
    init = init || {};
    var parsed;
    try { parsed = new URL(url, 'http://ex2.local/'); }
    catch (e) { return Promise.reject(new TypeError('bad url')); }
    var msg = {
      id: ++seq,
      method: String(init.method || 'GET').toUpperCase(),
      path: parsed.pathname,
      query: parsed.search ? parsed.search.substring(1) : '',
      headers: normHeaders(init.headers),
      body: bodyString(init.body)
    };
    return new Promise(function (resolve, reject) {
      pending[msg.id] = {resolve: resolve, reject: reject};
      try { H.ex2.postMessage(msg); }
      catch (e) { delete pending[msg.id]; reject(e); }
    });
  };

  // ---- ลิงก์: เว็บนอก → Safari · /trips.csv → ดาวน์โหลดผ่าน native ----
  document.addEventListener('click', function (ev) {
    var t = ev.target, a = null;
    while (t && t !== document) {
      if (t.tagName === 'A') { a = t; break; }
      t = t.parentNode;
    }
    if (!a || !H.ex2nav) return;
    var href = a.getAttribute('href') || '';
    if (!href || href.charAt(0) === '#' || /^javascript:/i.test(href)) return;
    if (/^\/?trips\.csv/i.test(href)) {
      ev.preventDefault();
      H.ex2nav.postMessage({kind: 'csv', href: href.charAt(0) === '/' ? href : '/' + href});
      return;
    }
    if (/^[a-zA-Z][a-zA-Z0-9+.\-]*:/.test(href) && !/^file:/i.test(href)) {
      ev.preventDefault();
      H.ex2nav.postMessage({kind: 'open', href: a.href});
    }
  }, true);
})();
"""#

    static let missingDashHTML = """
<!doctype html><html lang="th"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>body{font:16px/1.5 -apple-system,sans-serif;padding:24px;color:#1f1d1a;background:#f6f3ee}
@media (prefers-color-scheme:dark){body{color:#f1ece4;background:#1a1917}}</style></head>
<body><h2>ไม่พบหน้า dash.html ในแอป</h2>
<p>ไฟล์ <code>devkit/web/dash.html</code> ต้องถูกคัดลอกเข้า <code>ios/OAKHEN/Web/</code> ตอน build
(GitHub Actions ทำให้อัตโนมัติ) — ลอง build ใหม่</p></body></html>
"""
}
