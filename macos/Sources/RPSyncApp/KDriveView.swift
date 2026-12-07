import AppKit
import RPSyncCore
import SwiftUI

/// Onglet « kDrive » : photos sauvegardées, groupées par jour (Feature 4). Lecture seule.
struct KDriveView: View {
    @Environment(AppModel.self) private var model
    @State private var viewing: String?
    private let columns = [GridItem(.adaptive(minimum: 150, maximum: 220), spacing: 6)]

    private var photos: [RemotePhoto] { model.remoteSections.flatMap(\.photos) }
    private var editsByPath: [String: [RemotePhoto]] { model.remoteSections.reduce(into: [:]) { $0.merge($1.edits) { a, _ in a } } }

    var body: some View {
        Group {
            if !model.kdriveConfigured && model.remoteListing == nil {
                ContentUnavailableView("kDrive n'est pas configuré", systemImage: "externaldrive.badge.questionmark",
                                       description: Text("Choisissez « Directement vers kDrive » dans les Réglages (⌘,)."))
            } else if model.remoteSections.isEmpty {
                ContentUnavailableView {
                    Label(model.remoteLoading ? "Lecture de kDrive…" : "Aucune photo sur kDrive", systemImage: "icloud")
                } description: {
                    Text(model.remoteProblem ?? "Les photos sauvegardées apparaîtront ici.")
                }
            } else {
                ScrollView {
                    LazyVGrid(columns: columns, spacing: 6, pinnedViews: .sectionHeaders) {
                        ForEach(model.remoteSections) { section in
                            Section {
                                ForEach(section.photos) { p in
                                    RemoteThumbnail(photo: p, edited: !section.edits(for: p).isEmpty)
                                        .overlay { SelectedMark(on: model.selection.ids.contains("r:" + p.path)) }
                                        .onTapGesture {
                                            let f = NSEvent.modifierFlags
                                            if !model.selection.click("r:" + p.path, command: f.contains(.command), shift: f.contains(.shift),
                                                                      order: photos.map { "r:" + $0.path }) { viewing = p.path }
                                        }
                                }
                            } header: {
                                HStack(alignment: .firstTextBaseline) {
                                    Text(section.title).font(.title3.weight(.semibold))
                                    Text(section.subtitle).font(.callout).foregroundStyle(.secondary)
                                    Spacer()
                                }
                                .padding(.vertical, 8).background(.bar)
                            }
                        }
                    }
                    .padding(.horizontal, 12).padding(.bottom, 12)
                }
            }
        }
        .safeAreaInset(edge: .top, spacing: 0) { statusBar }
        .overlay {
            if let path = viewing, let i = photos.firstIndex(where: { $0.path == path }) {
                RemoteViewer(photos: photos, index: i, edits: editsByPath) { viewing = $0.map { photos[$0].path } }
            }
        }
        .task { if model.kdriveConfigured { await model.refreshRemote() } }
    }

    @ViewBuilder private var statusBar: some View {
        HStack(spacing: 8) {
            if let l = model.remoteListing {
                Text("\(Words.count(l.photos.count, "fichier")) sur kDrive · liste du \(l.listedAt.formatted(date: .abbreviated, time: .shortened))")
            }
            if let p = model.remoteProblem { Text(p).foregroundStyle(.orange) }
            Spacer()
            if model.remoteLoading { ProgressView().controlSize(.small) }
            Button("Actualiser") { Task { await model.refreshRemote() } }
                .disabled(model.remoteLoading || !model.kdriveConfigured)
        }
        .font(.callout).padding(.horizontal, 12).padding(.vertical, 6).background(.bar)
    }
}

private struct RemoteThumbnail: View {
    @Environment(AppModel.self) private var model
    let photo: RemotePhoto
    var edited = false
    @State private var image: NSImage?

    private var isVideo: Bool { MediaTypes.kind(photo.ext) == .video }

    var body: some View {
        ZStack {
            Rectangle().fill(.quaternary)
            if let image {
                Image(nsImage: image).resizable().scaledToFill()
            } else {
                VStack(spacing: 4) {
                    Image(systemName: isVideo ? "film" : "photo").font(.title2)
                    Text(photo.name).font(.caption2).lineLimit(1)
                }
                .foregroundStyle(.secondary)
            }
        }
        .aspectRatio(3 / 2, contentMode: .fit)
        .clipShape(RoundedRectangle(cornerRadius: 4))
        .overlay(alignment: .bottomLeading) {
            if isVideo {
                Image(systemName: "play.fill").font(.caption).padding(5)
                    .background(.black.opacity(0.55), in: Circle()).foregroundStyle(.white).padding(5)
            }
        }
        .overlay(alignment: .topTrailing) { if edited { EditBadge() } }
        .contentShape(Rectangle())
        .accessibilityElement().accessibilityLabel((isVideo ? "Vidéo " : "Photo ") + photo.name + (edited ? ", retouchée" : "")).accessibilityAddTraits(.isButton)
        .task(id: photo.path) {
            if let d = model.remote.cachedThumbnail(photo) { image = NSImage(data: d); return }
            if let d = try? await model.remote.thumbnail(photo) { image = NSImage(data: d) }
        }
    }
}

/// Plein écran kDrive : fichier complet (mis en cache), ← → et Échap ; vidéos non téléchargées.
private struct RemoteViewer: View {
    @Environment(AppModel.self) private var model
    let photos: [RemotePhoto]
    let index: Int
    let edits: [String: [RemotePhoto]]
    let go: (Int?) -> Void
    @State private var version = 0
    @State private var wand = false
    @State private var image: NSImage?
    @State private var failed = false
    @FocusState private var focused: Bool

    private var original: RemotePhoto { photos[index] }
    private var versions: [RemotePhoto] { edits[original.path] ?? [] }
    /// Fichier affiché : l'original ou la retouche choisie.
    private var photo: RemotePhoto { version > 0 && versions.indices.contains(version - 1) ? versions[version - 1] : original }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let image { Image(nsImage: image).resizable().scaledToFit() }
            if MediaTypes.kind(photo.ext) == .video {
                ContentUnavailableView("Vidéo", systemImage: "film", description: Text("Ouvrez-la depuis kDrive pour la lire."))
                    .foregroundStyle(.white)
            } else if failed && image == nil {
                ContentUnavailableView("Image indisponible", systemImage: "icloud.slash",
                                       description: Text("kDrive injoignable et image pas encore en cache.")).foregroundStyle(.white)
            } else if image == nil || !loadedFull {
                ProgressView().controlSize(.large).tint(.white)
            }
            HStack {
                arrow("chevron.left", -1); Spacer(); arrow("chevron.right", 1)
            }.padding(.horizontal, 16)
        }
        .overlay(alignment: .topLeading) {
            Button { go(nil) } label: { Label("kDrive", systemImage: "xmark") }
                .buttonStyle(.borderedProminent).tint(.black.opacity(0.6)).padding(12)
        }
        .overlay(alignment: .top) { VersionPicker(versions: versions, selection: $version) }
        .onChange(of: original.path) { version = 0; wand = false }
        .overlay(alignment: .topTrailing) {
            HStack(spacing: 0) {
                if MediaTypes.kind(original.ext) != .video {
                    LightCraftButton { Task { await model.openInLightCraft([model.lightcraftItem(original)]) } }
                }
                if model.wandAvailable && MediaTypes.kind(original.ext) == .jpeg && version == 0 { WandButton { wand = true } }
            }
        }
        .overlay {
            if wand {
                let o = original
                WandPanel(setup: model.wandSetup(key: "r:" + o.path), preview: {
                              if let d = model.remote.cachedFull(o) { return d }
                              return try? await model.remote.full(o) },
                          save: { c, d in try await model.saveEdit(name: o.name, day: o.day, cardPath: nil, remotePath: o.path, curve: c, description: d) },
                          close: { wand = false })
            }
        }
        .overlay(alignment: .bottom) {
            HStack(spacing: 12) {
                Text(photo.name).font(.headline)
                Text(Words.day(photo.day))
                if let s = Words.size(photo.size) { Text(s).foregroundStyle(.secondary) }
                Spacer()
                Text("Sur kDrive").foregroundStyle(.secondary)
                Text("\(index + 1) sur \(photos.count)").foregroundStyle(.secondary)
            }
            .font(.callout).foregroundStyle(.white).padding(.horizontal, 16).padding(.vertical, 10).background(.black.opacity(0.55))
        }
        .focusable().focusEffectDisabled().focused($focused)
        .onAppear { focused = true }
        .onKeyPress(.leftArrow) { move(-1) }
        .onKeyPress(.rightArrow) { move(1) }
        .onKeyPress(.escape) { go(nil); return .handled }
        .task(id: photo.path) { await load() }
    }

    @State private var loadedFull = false

    @ViewBuilder private func arrow(_ icon: String, _ d: Int) -> some View {
        if ViewerNavigation.step(index, count: photos.count, by: d) != nil {
            Button { _ = move(d) } label: {
                Image(systemName: icon).font(.system(size: 28, weight: .semibold)).frame(width: 48, height: 72)
            }
            .buttonStyle(.plain).foregroundStyle(.white).background(.black.opacity(0.35), in: RoundedRectangle(cornerRadius: 10))
        } else { Color.clear.frame(width: 48, height: 72) }
    }

    private func move(_ d: Int) -> KeyPress.Result {
        guard let n = ViewerNavigation.step(index, count: photos.count, by: d) else { return .ignored }
        go(n); return .handled
    }

    private func load() async {
        image = nil; failed = false; loadedFull = false
        if let d = model.remote.cachedThumbnail(photo) { image = NSImage(data: d) }
        guard MediaTypes.kind(photo.ext) != .video else { return }
        var data = model.remote.cachedFull(photo)
        if data == nil { data = try? await model.remote.full(photo) }
        if let d = data, let img = NSImage(data: d) {
            image = img; loadedFull = true
        } else if !Task.isCancelled { failed = true }
    }
}
