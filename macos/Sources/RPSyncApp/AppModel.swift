import AppKit
import Foundation
import Observation
import RPSyncCore

/// État de l'app et assemblage des services (une instance pour la fenêtre principale).
@MainActor @Observable
final class AppModel {
    private(set) var connection = ConnectionState.idle
    private(set) var sections: [GallerySection] = []
    private(set) var refreshing = false
    private(set) var problem: String?
    /// Copies en cours : chemin sur la carte → fraction (nil si taille inconnue).
    private(set) var copying: [String: Double?] = [:]
    private(set) var backupStatus = BackupStatus.idle
    private(set) var counts: [PhotoState: Int] = [:]
    private(set) var failed: [PhotoRecord] = []
    private(set) var settings = SettingsStore().load()
    var mode: BackupMode { settings.mode }
    let secrets: SecretStore = KeychainStore()

    let index: PhotoIndex
    let loader: PreviewLoader
    let scheduler: CameraRequestScheduler
    let downloader: PhotoDownloader
    let router: TransportRouter
    private let wifi: CcapiTransport
    private let online: OnlineFlag
    private var wifiState = ConnectionState.idle
    private var usbCamera: ImageCaptureCamera?
    private var usbWatcher: UsbWatcher?
    private let conn: CameraConnection
    private let indexer: CardIndexer
    private let states: AsyncStream<ConnectionState>
    let backup: BackupQueue
    private let backupStates: AsyncStream<BackupStatus>
    private var lastReload = Date.distantPast
    let remote: RemoteLibrary
    private(set) var remoteListing: RemoteListing?
    private(set) var remoteSections: [RemoteSection] = [] { didSet { remoteEdits = RemoteEdits.byDayAndName(remoteListing?.photos ?? []) } }
    /// Retouches `_auto` sur kDrive, par « jour/nom » de l'original (Feature 5).
    private(set) var remoteEdits: [String: [RemotePhoto]] = [:]

    func edits(for p: PhotoRecord) -> [RemotePhoto] {
        RemoteEdits.dayAndName(remotePath: p.remotePath).flatMap { remoteEdits[$0] } ?? []
    }
    private let davSession = URLSession(configuration: .default)

    /// Baguette : original (appareil s'il est connecté, sinon kDrive), retouche envoyée sur kDrive, puis liste relue.
    func saveEdit(name: String, day: String, cardPath: String?, remotePath: String?, curve: AutoTone.Curve,
                  description: String? = nil) async throws -> String {
        guard let target = Self.kdriveTarget(session: davSession, secrets: secrets) else {
            throw Wand.Unavailable(description: "kDrive n'est pas configuré")
        }
        let router = router, temp = MediaCache.defaultBase.appendingPathComponent("wand")
        var camera: (@Sendable () async throws -> Data)?
        if let cardPath, connection.isConnected {
            camera = {
                try FileManager.default.createDirectory(at: temp, withIntermediateDirectories: true)
                let part = temp.appendingPathComponent(UUID().uuidString + ".part")
                defer { try? FileManager.default.removeItem(at: part) }
                _ = try await router.download(cardPath, to: part, priority: .fullscreen) { _, _ in }
                return try Data(contentsOf: part)
            }
        }
        let original = try await Wand.original(camera: camera, remotePath: remotePath, dav: target.dav)
        let path = try await Wand.save(original: original, name: name, day: day, curve: curve, target: target, tempDir: temp,
                                       description: description)
        await refreshRemote()
        return path
    }

    var wandAvailable: Bool { kdriveConfigured }

    // MARK: Signature et apprentissage (Feature 5)

    private(set) var signature = Signature()
    private let learner = Learner()
    @ObservationIgnored private let signatures: SignatureStore

    func loadSignature() async { signature = await signatures.load() }

    /// Ce qu'il faut au panneau de la baguette pour la photo `key` (clé de photo, ou « r: » + chemin kDrive).
    func wandSetup(key: String) -> WandSetup {
        let stored = try? index.tone(key)
        let examples = (try? index.examples()) ?? []
        let sig = signature, learner = learner
        return WandSetup(
            start: WandStart.params(signature: sig, stored: stored?.offset),
            signatureBase: WandStart.params(signature: sig, stored: nil),
            suggest: { f in learner.suggest(f, examples).map { WandStart.params(signature: sig, stored: $0) } },
            suggestion: { f in learner.suggest(f, examples) },
            trend: sig.enabled ? learner.globalTrend(examples) : nil,
            remember: { [weak self, index] p, f in
                let o = WandStart.offset(of: p, signature: self?.signature ?? sig)   // signature à jour (tendance adoptée)
                try? index.setTone(key, o, manual: !o.isZero, features: f)
            },
            adopt: { [weak self] t in await self?.adoptTrend(t) ?? "Signature non enregistrée" })
    }

    /// nil si la signature est enregistrée, sinon la raison en clair.
    private func adoptTrend(_ t: Offset) async -> String? {
        do {
            signature = try await signatures.update { Learner.adopt($0, trend: t, photo: Offset()).0 }
            try index.shiftTones(by: t)
            return nil
        } catch {
            return "Signature non enregistrée : " + Words.error(String(describing: error))
        }
    }

    private(set) var remoteLoading = false
    private(set) var remoteProblem: String?
    private var release: (@Sendable () -> Void)?

    init() throws {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("RP Sync")
        try FileManager.default.createDirectory(at: support, withIntermediateDirectories: true)
        index = try PhotoIndex(path: support.appendingPathComponent("index.sqlite").path)
        try index.resetTransient()

        let box = EndpointBox()
        scheduler = CameraRequestScheduler(classify: classifyCameraError)
        let client = CcapiClient(scheduler: scheduler) { box.value }
        let router = TransportRouter()
        let wifi = CcapiTransport(client)
        router.current = wifi
        self.router = router; self.wifi = wifi
        let online = OnlineFlag(); self.online = online
        let cache = MediaCache()
        for k in index.migratedKeys { cache.rename(k.old, k.new) }   // clé commune Wi-Fi / USB (Feature 3)
        loader = PreviewLoader(cache: cache, index: index, source: router)
        indexer = CardIndexer(index: index, source: router, onRekey: { cache.rename($0, $1) })

        let finder = CameraFinder(store: UserDefaults.standard)
        let (stream, cont) = AsyncStream.makeStream(of: ConnectionState.self)
        states = stream
        conn = CameraConnection(
            scheduler: scheduler, link: wifi, endpoint: box,
            target: { CameraTarget(address: SettingsStore().load().cameraAddress) },
            loadProfile: { id in
                UserDefaults.standard.data(forKey: "profile.\(id)").flatMap { try? JSONDecoder().decode(CameraProfile.self, from: $0) }
            },
            saveProfile: { id, p in UserDefaults.standard.set(try? JSONEncoder().encode(p), forKey: "profile.\(id)") },
            onState: { cont.yield($0) },
            locate: { [finder] in await finder.find(manual: $0) })
        let i = indexer
        downloader = PhotoDownloader(index: index, source: router,
                                     isConnected: { online.value },
                                     enrich: { await i.enrich($0, priority: .fullscreen) })
        let (bStream, bCont) = AsyncStream.makeStream(of: BackupStatus.self)
        backupStates = bStream
        let davSession = URLSession(configuration: .default)
        let secrets = secrets
        // option A : la sauvegarde copie dans un dossier temporaire, supprimé après vérification
        let staging = PhotoDownloader(index: index, source: router, root: MediaCache.defaultBase.appendingPathComponent("staging"),
                                      isConnected: { online.value }, enrich: { await i.enrich($0, priority: .backup) })
        backup = BackupQueue(
            index: index, downloader: staging,
            isConnected: { online.value },
            target: { Self.kdriveTarget(session: davSession, secrets: secrets) },
            onStatus: { bCont.yield($0) })
        remote = RemoteLibrary(target: { Self.kdriveTarget(session: davSession, secrets: secrets) })
        signatures = SignatureStore(target: { Self.kdriveTarget(session: davSession, secrets: secrets) }, cache: UserDefaults.standard)
        remoteListing = remote.cachedListing()
        remoteSections = RemoteSection.build(remoteListing?.photos ?? [])
        reload()
    }

    /// Fenêtre ouverte : connexion demandée, galerie rafraîchie à chaque (re)connexion.
    func run() async {
        release = await conn.acquire()
        startUsb()
        startBackup()   // envois en attente : possibles même sans le boîtier
        Task { await loadSignature() }
        await withTaskGroup(of: Void.self) { g in
            g.addTask { @MainActor in
                for await s in self.states {
                    self.wifiState = s
                    self.updateConnection()
                    if case .connected = s, self.usbCamera == nil { await self.refreshCard(); self.startBackup() }
                }
            }
            g.addTask { @MainActor in await self.watchLightCraftReturn() }
            g.addTask { @MainActor in
                for await b in self.backupStates {
                    self.backupStatus = b
                    if b.phase == .idle || Date().timeIntervalSince(self.lastReload) > 1 { self.reload() }
                }
            }
        }
    }

    // MARK: LightCraft (Feature 8)

    /// Photo à passer à LightCraft : appareil (`cardPath`) et/ou kDrive (`remotePath`).
    struct LightCraftItem { let day: String, name: String, size: Int?, cardPath: String?, remotePath: String? }

    var selection = GridSelection()
    private(set) var lightcraftBusy: String?
    private(set) var lightcraftProblem: String?
    var showLightCraftNotice = false
    let handoff = LightCraftHandoff()
    @ObservationIgnored private lazy var lightcraftReturn = LightCraftReturn(folder: handoff.folder, store: UserDefaults.standard)

    func lightcraftItem(_ p: PhotoRecord) -> LightCraftItem {
        LightCraftItem(day: p.dayKey ?? RemoteEdits.dayAndName(remotePath: p.remotePath)?.split(separator: "/").first.map(String.init) ?? "sans-date",
                       name: p.name, size: p.size, cardPath: p.onCard ? p.cardPath : nil, remotePath: p.remotePath)
    }
    func lightcraftItem(_ r: RemotePhoto) -> LightCraftItem {
        LightCraftItem(day: r.day, name: r.name, size: r.size, cardPath: nil, remotePath: r.path)
    }

    /// Copie les originaux dans le dossier de passage puis met LightCraft au premier plan.
    func openInLightCraft(_ items: [LightCraftItem]) async {
        guard !items.isEmpty, lightcraftBusy == nil else { return }
        lightcraftProblem = nil
        defer { lightcraftBusy = nil }
        let target = Self.kdriveTarget(session: davSession, secrets: secrets), router = router
        var failed: [String] = []
        for (i, it) in items.enumerated() {
            lightcraftBusy = "Copie pour LightCraft \(i + 1)/\(items.count)…"
            let camera = it.cardPath != nil && connection.isConnected
            do {
                _ = try await handoff.copy(day: it.day, name: it.name, size: it.size) { part in
                    if camera, let cp = it.cardPath, (try? await router.download(cp, to: part, priority: .fullscreen) { _, _ in }) != nil { return }
                    guard let r = it.remotePath, let t = target else {
                        throw Wand.Unavailable(description: "appareil injoignable et photo pas encore sur kDrive")
                    }
                    try? FileManager.default.removeItem(at: part)
                    try await t.dav.get(r.split(separator: "/").map(String.init)).write(to: part)
                }
            } catch {
                failed.append(it.name + " (" + Words.error(String(describing: error)) + ")")
            }
        }
        if !failed.isEmpty { lightcraftProblem = "Non copiées pour LightCraft : " + failed.joined(separator: ", ") }
        if failed.count < items.count {
            if !handoff.isAutoImported() { showLightCraftNotice = true }
            let cfg = NSWorkspace.OpenConfiguration(); cfg.activates = true
            if let app = NSWorkspace.shared.urlForApplication(withBundleIdentifier: "ai.storyteller.lightcraft") {
                _ = try? await NSWorkspace.shared.openApplication(at: app, configuration: cfg)
            } else {
                lightcraftProblem = "LightCraft n'est pas installé. Les photos sont dans « \(handoff.folder.lastPathComponent) » (Images)."
            }
        }
    }

    /// Retour : toutes les 10 s, les exports `_lc` stables partent sur kDrive ; la liste est relue après un envoi.
    private func watchLightCraftReturn() async {
        while !Task.isCancelled {
            let r = await lightcraftReturn.scan(target: Self.kdriveTarget(session: davSession, secrets: secrets))
            if !r.sent.isEmpty { await refreshRemote() }
            if r.problem != nil || !r.sent.isEmpty { lightcraftProblem = r.problem }
            try? await Task.sleep(nanoseconds: 10_000_000_000)
        }
    }

    nonisolated static func kdriveTarget(session: URLSession, secrets: SecretStore) -> BackupTarget? {
        let s = SettingsStore().load()
        guard s.mode == .webdav, let url = s.webDavURL, let pw = try? secrets.get(.kdrivePassword), !pw.isEmpty else { return nil }
        return BackupTarget(dav: WebDavClient(session: session, base: url, user: s.kdriveEmail, password: pw), root: s.remoteRoot)
    }

    var kdriveConfigured: Bool { settings.mode == .webdav && settings.webDavURL != nil && secrets.has(.kdrivePassword) }

    /// Vue kDrive : liste relue sur kDrive ; en cas d'échec, la dernière liste reste affichée.
    func refreshRemote() async {
        guard !remoteLoading else { return }
        await loadSignature()
        remoteLoading = true
        defer { remoteLoading = false; remoteSections = RemoteSection.build(remoteListing?.photos ?? []) }
        do {
            remoteListing = try await remote.refresh()
            remoteProblem = nil
        } catch is RemoteLibrary.NotConfigured {
            remoteProblem = "kDrive n'est pas configuré : ouvrez les Réglages (⌘,)."
        } catch let e as WebDavError {
            remoteProblem = "Liste kDrive non mise à jour : " + Words.error(e.description) + "."
        } catch {
            remoteProblem = "kDrive injoignable : vérifiez la connexion Internet de ce Mac."
        }
    }

    func startBackup() { Task { await backup.runOnce() } }

    func retryAllFailed() async {
        await backup.retryAllFailed()
        reload()
        startBackup()
    }

    func stop() { release?(); release = nil; usbWatcher?.stop(); usbWatcher = nil }

    /// USB-C prioritaire : le RP coupe son Wi-Fi quand il est branché (vérifié 2026-12-06).
    private func startUsb() {
        guard usbWatcher == nil else { return }
        let w = UsbWatcher(
            onAttach: { cam in Task { @MainActor [weak self] in
                guard let self else { return }
                self.usbCamera = cam; self.updateConnection()
                await self.refreshCard(); self.startBackup()
            } },
            onDetach: { Task { @MainActor [weak self] in self?.usbCamera = nil; self?.updateConnection() } })
        w.start()
        usbWatcher = w
    }

    private func updateConnection() {
        if let cam = usbCamera {
            router.current = PtpTransport(camera: cam, scheduler: usbScheduler)
            connection = .usb(model: cam.model)
        } else {
            router.current = wifi
            connection = wifiState
        }
        online.value = connection.isConnected
    }

    /// File USB séparée : le disjoncteur du Wi-Fi (boîtier muet) ne doit pas bloquer l'USB.
    private let usbScheduler = CameraRequestScheduler(classify: classifyCameraError)

    func refreshCard() async {
        guard connection.isConnected, !refreshing else { return }
        let roots = (try? await router.discover().contentsRoots) ?? [""]
        refreshing = true
        defer { refreshing = false }
        do {
            try await indexer.refresh(roots: roots, priority: .visible)
            problem = nil
        } catch {
            problem = "La carte n'a pas pu être lue entièrement. Nouvel essai à la prochaine connexion."
        }
        reload()
        await indexer.enrichAll()
        reload()
    }

    /// Copie l'original sur ce Mac (bouton du plein écran) ; l'erreur reste visible sur la photo.
    func download(_ photo: PhotoRecord) async {
        guard copying[photo.cardPath] == nil else { return }
        copying[photo.cardPath] = .some(nil)
        let path = photo.cardPath
        defer { copying[path] = nil; reload() }
        _ = try? await downloader.ensureLocal(photo, priority: .fullscreen) { done, total in
            let f = total.map { $0 > 0 ? Double(done) / Double($0) : 0 }
            Task { @MainActor [weak self] in if self?.copying[path] != nil { self?.copying[path] = .some(f) } }
        }
    }

    func retry(_ photo: PhotoRecord) async {
        _ = try? await downloader.retry(photo.uid)
        reload()
        await download(photo)
        startBackup()
    }

    /// Enregistre les réglages ; mot de passe seulement s'il a été saisi (jamais relu dans l'interface).
    func save(_ new: AppSettings, password: String?) throws {
        if let password, !password.isEmpty { try secrets.set(password, for: .kdrivePassword) }
        let addressChanged = new.cameraAddress != settings.cameraAddress
        SettingsStore().save(new)
        settings = SettingsStore().load()
        if addressChanged { Task { await conn.reconnect() } }
        startBackup()
    }

    /// Réglages pas encore enregistrés : mot de passe saisi, sinon celui du Trousseau.
    func testKDrive(_ draft: AppSettings, password: String) async -> KDriveCheck.Result {
        let pw = password.isEmpty ? ((try? secrets.get(.kdrivePassword)) ?? nil) ?? "" : password
        guard let url = draft.webDavURL, !pw.isEmpty else { return .failed("Identifiant ou mot de passe manquant.") }
        let dav = WebDavClient(session: URLSession(configuration: .ephemeral), base: url,
                               user: draft.kdriveEmail.trimmingCharacters(in: .whitespaces), password: pw)
        return await KDriveCheck.run(dav, root: draft.remoteRoot)
    }

    func forgetPassword() throws { try secrets.set(nil, for: .kdrivePassword) }

    func reload() {
        sections = GallerySection.build((try? index.all()) ?? [])
        counts = (try? index.counts()) ?? [:]
        failed = (try? index.failed()) ?? []
        lastReload = Date()
    }
}

/// Boîtier joignable (USB ou Wi-Fi), lu hors du fil principal par le téléchargement et la sauvegarde.
final class OnlineFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var v = false
    var value: Bool {
        get { lock.withLock { v } }
        set { lock.withLock { v = newValue } }
    }
}
