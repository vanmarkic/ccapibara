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
    private(set) var settings = SettingsStore().load()
    var mode: BackupMode { settings.mode }
    let secrets: SecretStore = KeychainStore()

    let index: PhotoIndex
    let loader: PreviewLoader
    let scheduler: CameraRequestScheduler
    let downloader: PhotoDownloader
    private let conn: CameraConnection
    private let indexer: CardIndexer
    private let states: AsyncStream<ConnectionState>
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
        let cache = MediaCache()
        loader = PreviewLoader(cache: cache, index: index, source: client)
        indexer = CardIndexer(index: index, source: client, onRekey: { cache.rename($0, $1) })

        let (stream, cont) = AsyncStream.makeStream(of: ConnectionState.self)
        states = stream
        conn = CameraConnection(
            scheduler: scheduler, link: client, endpoint: box,
            target: { CameraTarget(address: SettingsStore().load().cameraAddress) },
            loadProfile: { id in
                UserDefaults.standard.data(forKey: "profile.\(id)").flatMap { try? JSONDecoder().decode(CameraProfile.self, from: $0) }
            },
            saveProfile: { id, p in UserDefaults.standard.set(try? JSONEncoder().encode(p), forKey: "profile.\(id)") },
            onState: { cont.yield($0) })
        let (c, i) = (conn, indexer)
        downloader = PhotoDownloader(index: index, source: client,
                                     isConnected: { if case .connected = await c.state { true } else { false } },
                                     enrich: { await i.enrich($0, priority: .fullscreen) })
        reload()
    }

    /// Fenêtre ouverte : connexion demandée, galerie rafraîchie à chaque (re)connexion.
    func run() async {
        release = await conn.acquire()
        for await s in states {
            connection = s
            if case .connected = s { await refreshCard() }
        }
    }

    func stop() { release?(); release = nil }

    func refreshCard() async {
        guard case .connected = connection, !refreshing, let caps = await conn.capabilities else { return }
        refreshing = true
        defer { refreshing = false }
        do {
            try await indexer.refresh(roots: caps.contentsRoots, priority: .visible)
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
    }

    /// Enregistre les réglages ; mot de passe seulement s'il a été saisi (jamais relu dans l'interface).
    func save(_ new: AppSettings, password: String?) throws {
        if let password, !password.isEmpty { try secrets.set(password, for: .kdrivePassword) }
        let addressChanged = new.cameraAddress != settings.cameraAddress
        SettingsStore().save(new)
        settings = SettingsStore().load()
        if addressChanged { Task { await conn.reconnect() } }
    }

    func forgetPassword() throws { try secrets.set(nil, for: .kdrivePassword) }

    func reload() {
        sections = GallerySection.build((try? index.all()) ?? [])
    }
}
