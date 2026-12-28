import SwiftUI
import WebKit
import CryptoKit
import LocalAuthentication
import Security

@main
struct SignOwn: App {
    @Environment(\.scenePhase) var phase
    var body: some Scene {
        WindowGroup {
            Studio().overlay { if phase != .active { Color.indigo.ignoresSafeArea() } }
        }
    }
}

struct Studio: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> StudioController { StudioController() }
    func updateUIViewController(_ controller: StudioController, context: Context) {}
}

enum Failure: Error { case unavailable, invalid }

final class StudioController: UIViewController, WKScriptMessageHandler, WKNavigationDelegate, UIDocumentPickerDelegate {
    private var web: WKWebView!
    private var dictation: PlacementSpeech?
    private func listen(_ id: Int) {
        guard dictation == nil else { reply(id,error:"Already listening"); return }
        let speech = PlacementSpeech()
        dictation = speech
        speech.start { [weak self] text in
            self?.dictation = nil
            self?.reply(id,text,error:text.isEmpty ? "Offline speech unavailable. Type your placement instead." : "")
        }
    }
    private var unlocked = false
    private var pending: (Int, URL)?
    private let storage = DispatchQueue(label: "app.signown.private")
    override func viewDidLoad() {
        super.viewDidLoad()
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        config.userContentController.add(self, name: "phone")
        config.allowsInlineMediaPlayback = true
        web = WKWebView(frame: view.bounds, configuration: config)
        web.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        web.navigationDelegate = self
        view.addSubview(web)
        let root = Bundle.main.resourceURL!.appendingPathComponent("dist")
        web.loadFileURL(root.appendingPathComponent("index.html"), allowingReadAccessTo: root)
    }

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        decisionHandler(action.request.url?.isFileURL == true && action.request.url?.lastPathComponent == "index.html" ? .allow : .cancel)
    }

    private func reply(_ id: Int, _ value: String = "", error: String = "") {
        DispatchQueue.main.async {
            self.web.callAsyncJavaScript("window.receive(id,value,error)", arguments: ["id":id,"value":value,"error":error], in:nil, in:.page, completionHandler:nil)
        }
    }

    // Device-only Keychain items contain the AES key and a sealed Secure Enclave key representation.
    private func secret(_ name: String, create: () throws -> Data) throws -> Data {
        var q: [String:Any] = [kSecClass as String:kSecClassGenericPassword, kSecAttrService as String:"app.signown.v2", kSecAttrAccount as String:name, kSecReturnData as String:true]
        var result: CFTypeRef?
        let status = SecItemCopyMatching(q as CFDictionary, &result)
        if status == errSecSuccess, let bytes = result as? Data { return bytes }
        guard status == errSecItemNotFound else { throw Failure.unavailable }
        let bytes = try create()
        q.removeValue(forKey:kSecReturnData as String)
        q[kSecValueData as String] = bytes
        q[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        guard SecItemAdd(q as CFDictionary,nil) == errSecSuccess else { throw Failure.unavailable }
        return bytes
    }

    private func operation(_ op: String, _ name: String, _ value: String) throws -> String {
        if op == "legacy" { return "" }
        if op == "public" || op == "approve" {
            let representation = try secret("signing") {
                guard let access = SecAccessControlCreateWithFlags(nil,kSecAttrAccessibleWhenUnlockedThisDeviceOnly,[.privateKeyUsage,.userPresence],nil) else { throw Failure.unavailable }
                return try SecureEnclave.P256.Signing.PrivateKey(accessControl:access).dataRepresentation
            }
            let context = LAContext()
            context.localizedReason = name
            let key = try SecureEnclave.P256.Signing.PrivateKey(dataRepresentation:representation,authenticationContext:context)
            if op == "public" { return key.publicKey.derRepresentation.base64EncodedString() }
            guard let bytes = Data(base64Encoded:value) else { throw Failure.invalid }
            return try key.signature(for:bytes).derRepresentation.base64EncodedString()
        }
        guard name.range(of:"^[a-zA-Z0-9_-]{1,64}$",options:.regularExpression) != nil else { throw Failure.invalid }
        let fm = FileManager.default
        var dir = fm.urls(for:.applicationSupportDirectory,in:.userDomainMask)[0].appendingPathComponent("vault")
        try fm.createDirectory(at:dir,withIntermediateDirectories:true)
        var settings = URLResourceValues()
        settings.isExcludedFromBackup = true
        try dir.setResourceValues(settings)
        let file = dir.appendingPathComponent(name)
        let key = SymmetricKey(data:try secret("vault") { SymmetricKey(size:.bits256).withUnsafeBytes { Data($0) } })
        let aad = Data(name.utf8)
        switch op {
        case "read":
            if !fm.fileExists(atPath:file.path) { return "" }
            let box = try AES.GCM.SealedBox(combined:Data(contentsOf:file))
            return String(decoding:try AES.GCM.open(box,using:key,authenticating:aad),as:UTF8.self)
        case "write":
            guard let bytes = try AES.GCM.seal(Data(value.utf8),using:key,authenticating:aad).combined else { throw Failure.invalid }
            try bytes.write(to:file,options:[.atomic,.completeFileProtection])
        case "delete":
            if fm.fileExists(atPath:file.path) { try fm.removeItem(at:file) }
        default: throw Failure.invalid
        }
        return ""
    }

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, message.frameInfo.request.url?.isFileURL == true,
              let data = message.body as? [String:Any], let id = data["id"] as? Int,
              let op = data["op"] as? String, let name = data["name"] as? String, let value = data["value"] as? String else { return }
        if op == "lock" { unlocked = false; dictation?.finish(); reply(id); return }
        if !unlocked && !["exists","unlock"].contains(op) { reply(id,error:"Unlock your vault first"); return }
        if op == "exists" {
            let index = FileManager.default.urls(for:.applicationSupportDirectory,in:.userDomainMask)[0].appendingPathComponent("vault/index")
            reply(id,FileManager.default.fileExists(atPath:index.path) ? "yes" : "")
            return
        }
        if op == "unlock" {
            LAContext().evaluatePolicy(.deviceOwnerAuthentication,localizedReason:"Unlock your SignOwn vault") { ok, error in
                DispatchQueue.main.async {
                    self.unlocked = ok
                    self.reply(id,error:ok ? "" : (error?.localizedDescription ?? "Unlock cancelled"))
                }
            }
            return
        }
        if op == "listen" { listen(id); return }
        if op == "stopSpeech" { dictation?.finish(); reply(id); return }
        if op == "browser" {
            guard let url = URL(string:value), url.scheme == "https", url.path == "/oauth/authorize" else { reply(id,error:"Invalid authentication URL"); return }
            UIApplication.shared.open(url) { ok in self.reply(id,error:ok ? "" : "Browser unavailable") }
            return
        }
        if op == "export" {
            guard pending == nil, let bytes = Data(base64Encoded:value) else { reply(id,error:"Cannot export"); return }
            do {
                let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
                try FileManager.default.createDirectory(at:dir,withIntermediateDirectories:true)
                let file = dir.appendingPathComponent((name as NSString).lastPathComponent)
                try bytes.write(to:file,options:.completeFileProtection)
                pending = (id,dir)
                let picker = UIDocumentPickerViewController(forExporting:[file],asCopy:true)
                picker.delegate = self
                present(picker, animated:true)
            } catch { reply(id,error:error.localizedDescription) }
            return
        }
        storage.async {
            do { self.reply(id,try self.operation(op,name,value)) }
            catch { self.reply(id,error:error.localizedDescription) }
        }
    }
    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { finish(false) }
    func documentPicker(_ controller: UIDocumentPickerViewController,didPickDocumentsAt urls: [URL]) { finish(!urls.isEmpty) }
    private func finish(_ saved: Bool) {
        guard let (id,dir) = pending else { return }
        try? FileManager.default.removeItem(at:dir)
        pending = nil
        reply(id,"",error:saved ? "" : "Save cancelled")
    }
}
