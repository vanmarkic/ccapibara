import RPSyncCore
import SwiftUI

@main
struct RPSyncApp: App {
    @State private var model: AppModel?
    @State private var startupError: String?

    var body: some Scene {
        WindowGroup("RP Sync") {
            Group {
                if let model {
                    MainView().environment(model)
                } else if let startupError {
                    ContentUnavailableView("Impossible de démarrer", systemImage: "exclamationmark.triangle",
                                           description: Text(startupError))
                } else {
                    ProgressView()
                }
            }
            .frame(minWidth: 800, minHeight: 500)
            .task {
                guard model == nil else { return }
                do { model = try AppModel() } catch { startupError = "La base locale des photos est illisible : \(error)" }
            }
        }
        Settings {
            if let model { SettingsView().environment(model) } else { ProgressView().padding() }
        }
    }
}

struct MainView: View {
    @Environment(AppModel.self) private var model
    /// Chemin sur la carte : stable quand la clé provisoire devient définitive et que la galerie se recharge.
    @State private var viewing: String?
    @State private var showBackup = false
    @State private var source = Source.camera
    enum Source: Hashable { case camera, kdrive }

    private var photos: [PhotoRecord] { model.sections.flatMap(\.photos) }

    private var current: Binding<Int?> {
        Binding(get: { viewing.flatMap { p in photos.firstIndex { $0.cardPath == p } } },
                set: { viewing = $0.map { photos[$0].cardPath } })
    }

    var body: some View {
        Group {
            if source == .kdrive {
                KDriveView()
            } else {
                GalleryView { photo in viewing = photo.cardPath }
                    .overlay {
                        if viewing != nil { ViewerView(photos: photos, current: current) }
                    }
            }
        }
            .safeAreaInset(edge: .top, spacing: 0) {
                if let problem = model.problem {
                    Text(problem).font(.callout).frame(maxWidth: .infinity).padding(8).background(.yellow.opacity(0.25))
                }
            }
            .sheet(isPresented: Bindable(model).showLightCraftNotice) { LightCraftNotice().environment(model) }
            .onExitCommand { model.selection.clear() }
            .toolbar {
                ToolbarItem(placement: .navigation) { ConnectionBadge(state: model.connection) }
                ToolbarItem {
                    if let busy = model.lightcraftBusy {
                        HStack(spacing: 6) { ProgressView().controlSize(.small); Text(busy).font(.callout) }
                    } else if !model.selection.ids.isEmpty {
                        HStack {
                            Button { Task { await openSelectionInLightCraft(model) } } label: {
                                Label("Ouvrir dans LightCraft (\(model.selection.ids.count))", systemImage: "camera.aperture")
                            }
                            .help("Copier les originaux sélectionnés dans le dossier de LightCraft et ouvrir LightCraft")
                            Button("Désélectionner") { model.selection.clear() }
                        }
                    } else if let p = model.lightcraftProblem {
                        Label("LightCraft", systemImage: "exclamationmark.triangle").foregroundStyle(.orange).help(p)
                    }
                }
                ToolbarItem(placement: .principal) {
                    Picker("Source", selection: $source) {
                        Text("Appareil photo").tag(Source.camera)
                        Text("kDrive").tag(Source.kdrive)
                    }
                    .pickerStyle(.segmented)
                    .help(model.kdriveConfigured || model.remoteListing != nil ? "Photos sauvegardées sur kDrive" : "kDrive n'est pas configuré")
                }
                ToolbarItem {
                    Button { showBackup.toggle() } label: {
                        Label(backupLabel, systemImage: backupIcon)
                    }
                    .help(backupLabel)
                    .popover(isPresented: $showBackup, arrowEdge: .bottom) { BackupView().environment(model) }
                }
                ToolbarItem {
                    Button {
                        Task { await model.refreshCard() }
                    } label: {
                        Label("Relire la carte", systemImage: "arrow.clockwise")
                    }
                    .disabled(model.refreshing || !model.connection.isConnected)
                    .help("Relire la carte de l'appareil photo")
                }
            }
            .task { await model.run() }
            .onDisappear { model.stop() }
    }
}

extension MainView {
    /// Jamais « à jour » en mode manuel ni quand des problèmes attendent.
    var backupLabel: String {
        if model.mode == .manual { return "Sauvegarde manuelle" }
        if model.backupStatus.phase == .idle && !model.failed.isEmpty { return "Sauvegarde : " + Words.count(model.failed.count, "problème") }
        return Words.status(model.backupStatus)
    }

    var backupIcon: String {
        switch model.backupStatus.phase {
        case .idle: model.failed.isEmpty ? "externaldrive.badge.checkmark" : "externaldrive.badge.exclamationmark"
        case .downloading, .uploading: "arrow.triangle.2.circlepath"
        case .blocked: "externaldrive.badge.xmark"
        }
    }
}

struct ConnectionBadge: View {
    let state: ConnectionState

    var body: some View {
        HStack(spacing: 6) {
            Circle().fill(color).frame(width: 8, height: 8)
            Text(Words.connection(state)).font(.callout).lineLimit(1)
        }
        .accessibilityElement(children: .combine)
    }

    private var color: Color {
        switch state {
        case .connected, .usb: .green
        case .connecting, .reconnecting: .orange
        case .idle: .secondary
        }
    }
}

/// Sélection (grille appareil « c:uid » ou kDrive « r:chemin ») → photos passées à LightCraft, dans l'ordre des grilles.
@MainActor func openSelectionInLightCraft(_ model: AppModel) async {
    let camera = model.sections.flatMap(\.photos), remote = model.remoteSections.flatMap(\.photos)
    let ids = model.selection.ids
    let items = camera.filter { ids.contains("c:" + $0.uid) && !Words.isVideo($0) }.map(model.lightcraftItem)
        + remote.filter { ids.contains("r:" + $0.path) && MediaTypes.kind($0.ext) != .video }.map(model.lightcraftItem)
    model.selection.clear()
    await model.openInLightCraft(items)
}
