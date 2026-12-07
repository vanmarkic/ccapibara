import AppKit
import RPSyncCore
import SwiftUI

/// Plein écran dans la fenêtre : aperçu `display` (vignette en attendant ; vignette seule pour
/// les vidéos), photo voisine par ← → ou les touches fléchées, Échap pour revenir à la galerie.
struct ViewerView: View {
    @Environment(AppModel.self) private var model
    let photos: [PhotoRecord]
    @Binding var current: Int?
    @FocusState private var focused: Bool
    @State private var version = 0
    @State private var wand = false

    var body: some View {
        if let i = current, photos.indices.contains(i) {
            let photo = photos[i], edits = model.edits(for: photo)
            ZStack {
                Color.black.ignoresSafeArea()
                if version > 0, edits.indices.contains(version - 1) {
                    RemoteFullImage(photo: edits[version - 1])
                } else {
                    PreviewImage(photo: photo).id(photo.uid)
                }
                HStack {
                    arrow("chevron.left", "Photo précédente", by: -1, from: i)
                    Spacer()
                    arrow("chevron.right", "Photo suivante", by: 1, from: i)
                }
                .padding(.horizontal, 16)
            }
            .overlay(alignment: .topLeading) {
                Button { current = nil } label: { Label("Galerie", systemImage: "xmark") }
                    .buttonStyle(.borderedProminent).tint(.black.opacity(0.6)).padding(12)
                    .help("Revenir à la galerie (Échap)")
            }
            .overlay(alignment: .top) { VersionPicker(versions: edits, selection: $version) }
            .overlay(alignment: .topTrailing) {
                HStack(spacing: 0) {
                    if !Words.isVideo(photo) {
                        LightCraftButton { Task { await model.openInLightCraft([model.lightcraftItem(photo)]) } }
                    }
                    if model.wandAvailable && MediaTypes.kind(photo.ext) == .jpeg && version == 0 { WandButton { wand = true } }
                }
            }
            .overlay {
                if wand {
                    WandPanel(setup: model.wandSetup(key: photo.uid), preview: { await wandPreview(photo) },
                              save: { c, d in try await model.saveEdit(name: photo.name, day: photo.dayKey ?? RemoteEdits.dayAndName(remotePath: photo.remotePath)?.split(separator: "/").first.map(String.init) ?? "",
                                                                    cardPath: photo.onCard ? photo.cardPath : nil, remotePath: photo.remotePath, curve: c, description: d) },
                              close: { wand = false })
                }
            }
            .onChange(of: photo.uid) { version = 0; wand = false }
            .overlay(alignment: .bottom) { InfoBar(photo: photo, position: "\(i + 1) sur \(photos.count)") }
            .focusable()
            .focusEffectDisabled()
            .focused($focused)
            .onKeyPress(.leftArrow) { move(-1, from: i) }
            .onKeyPress(.rightArrow) { move(1, from: i) }
            .onKeyPress(.escape) { current = nil; return .handled }
            .onAppear { focused = true }
            .task(id: photo.uid) { await prefetchNeighbours(of: i) }
            .task {
                await model.scheduler.holdBackup()
                await withTaskCancellationHandler { await waitForever() } onCancel: {
                    Task { await model.scheduler.releaseBackupHold() }
                }
            }
        }
    }

    @ViewBuilder
    private func arrow(_ icon: String, _ label: String, by delta: Int, from i: Int) -> some View {
        if ViewerNavigation.step(i, count: photos.count, by: delta) != nil {
            Button { _ = move(delta, from: i) } label: {
                Image(systemName: icon).font(.system(size: 28, weight: .semibold)).frame(width: 48, height: 72)
            }
            .buttonStyle(.plain).foregroundStyle(.white)
            .background(.black.opacity(0.35), in: RoundedRectangle(cornerRadius: 10))
            .accessibilityLabel(label)
        } else {
            Color.clear.frame(width: 48, height: 72)
        }
    }

    private func move(_ delta: Int, from i: Int) -> KeyPress.Result {
        guard let n = ViewerNavigation.step(i, count: photos.count, by: delta) else { return .ignored }
        current = n
        Task { await model.scheduler.notifyUserActivity() }
        return .handled
    }

    private func wandPreview(_ p: PhotoRecord) async -> Data? {
        if let d = model.loader.cachedDisplay(p) { return d }
        return try? await model.loader.display(p)
    }

    private func prefetchNeighbours(of i: Int) async {
        for d in [1, -1] {
            guard let n = ViewerNavigation.step(i, count: photos.count, by: d), !Task.isCancelled else { continue }
            _ = try? await model.loader.display(photos[n], priority: .prefetch)
        }
    }

    private func waitForever() async {
        while !Task.isCancelled { try? await Task.sleep(nanoseconds: 3_600_000_000_000) }
    }
}

private struct PreviewImage: View {
    @Environment(AppModel.self) private var model
    let photo: PhotoRecord
    @State private var image: NSImage?
    @State private var sharp = false
    @State private var unavailable = false

    var body: some View {
        ZStack {
            if let image {
                Image(nsImage: image).resizable().scaledToFit()
            } else if unavailable {
                ContentUnavailableView("Aperçu indisponible", systemImage: "photo",
                                       description: Text("Reconnectez l'appareil photo pour afficher cette image."))
                    .foregroundStyle(.white)
            }
            if !sharp && !unavailable { ProgressView().controlSize(.large).tint(.white) }
            if Words.isVideo(photo) && sharp {
                Label("Vidéo — aperçu seulement", systemImage: "play.rectangle")
                    .padding(8).background(.black.opacity(0.6), in: Capsule()).foregroundStyle(.white)
            }
        }
        .task { await load() }
    }

    private func load() async {
        if let d = model.loader.cachedDisplay(photo), let img = NSImage(data: d) { image = img; sharp = true; return }
        if let d = model.loader.cachedThumbnail(photo) { image = NSImage(data: d) }
        do {
            let d = try await model.loader.display(photo)
            if let img = NSImage(data: d) { image = img }
            sharp = true
        } catch {
            if !Task.isCancelled { unavailable = image == nil; sharp = true }
        }
    }
}

private struct InfoBar: View {
    @Environment(AppModel.self) private var model
    let photo: PhotoRecord
    let position: String

    var body: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 10) {
                    Text(photo.name).font(.headline)
                    if let when = Words.captured(photo.captureDate) { Text(when) }
                    if let size = Words.size(photo.size) { Text(size).foregroundStyle(.secondary) }
                }
                Text(Words.where(photo, mode: model.mode, onMac: model.downloader.isLocal(photo))).foregroundStyle(.secondary)
            }
            Spacer()
            action
            Text(position).foregroundStyle(.secondary)
        }
        .font(.callout)
        .foregroundStyle(.white)
        .padding(.horizontal, 16).padding(.vertical, 10)
        .background(.black.opacity(0.55))
    }

    @ViewBuilder
    private var action: some View {
        if let progress = model.copying[photo.cardPath] {
            if let f = progress { ProgressView(value: f).frame(width: 120) } else { ProgressView().controlSize(.small) }
            Text("Copie…")
        } else if model.downloader.isLocal(photo), let path = photo.localPath {
            Button("Afficher dans le Finder") {
                NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: path)])
            }
        } else if photo.state == .failed {
            Button("Réessayer") { Task { await model.retry(photo) } }
                .disabled(!model.connection.isConnected)
        } else {
            Button("Copier sur ce Mac") { Task { await model.download(photo) } }
                .disabled(!model.connection.isConnected || !photo.onCard)
                .help(photo.onCard ? "Enregistrer l'original dans Images › EOS RP" : "Ce fichier n'est plus sur la carte")
        }
    }
}
