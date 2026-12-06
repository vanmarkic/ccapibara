import AppKit
import RPSyncCore
import SwiftUI

struct GalleryView: View {
    @Environment(AppModel.self) private var model
    var onOpen: (PhotoRecord) -> Void = { _ in }

    private let columns = [GridItem(.adaptive(minimum: 150, maximum: 220), spacing: 6)]

    var body: some View {
        Group {
            if model.sections.isEmpty {
                ContentUnavailableView {
                    Label("Aucune photo pour l'instant", systemImage: "photo.on.rectangle")
                } description: {
                    Text("Allumez l'appareil photo et activez la connexion Wi-Fi au même réseau que ce Mac.")
                }
            } else {
                ScrollView {
                    LazyVGrid(columns: columns, spacing: 6, pinnedViews: .sectionHeaders) {
                        ForEach(model.sections) { section in
                            Section {
                                ForEach(section.photos, id: \.uid) { photo in
                                    ThumbnailCell(photo: photo)
                                        .onTapGesture { onOpen(photo) }
                                }
                            } header: {
                                DayHeader(section: section)
                            }
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.bottom, 12)
                }
            }
        }
    }
}

private struct DayHeader: View {
    let section: GallerySection

    var body: some View {
        HStack(alignment: .firstTextBaseline) {
            Text(section.title).font(.title3.weight(.semibold))
            Text(section.subtitle).font(.callout).foregroundStyle(.secondary)
            Spacer()
        }
        .padding(.vertical, 8)
        .background(.bar)
    }
}

struct ThumbnailCell: View {
    @Environment(AppModel.self) private var model
    let photo: PhotoRecord
    @State private var image: NSImage?
    @State private var failed = false

    var body: some View {
        ZStack {
            Rectangle().fill(.quaternary)
            if let image {
                Image(nsImage: image).resizable().scaledToFill()
            } else if failed {
                Image(systemName: "photo").font(.title).foregroundStyle(.tertiary)
            } else {
                ProgressView().controlSize(.small)
            }
        }
        .aspectRatio(3 / 2, contentMode: .fit)
        .clipShape(RoundedRectangle(cornerRadius: 4))
        .overlay(alignment: .bottomLeading) {
            if Words.isVideo(photo) {
                Label("Vidéo", systemImage: "play.fill")
                    .labelStyle(.iconOnly).font(.caption).padding(5)
                    .background(.black.opacity(0.55), in: Circle()).foregroundStyle(.white).padding(5)
            }
        }
        .overlay(alignment: .topTrailing) { if !model.edits(for: photo).isEmpty { EditBadge() } }
        .contentShape(Rectangle())
        .accessibilityElement()
        .accessibilityLabel((Words.isVideo(photo) ? "Vidéo \(photo.name)" : "Photo \(photo.name)") + (model.edits(for: photo).isEmpty ? "" : ", retouchée"))
        .accessibilityAddTraits(.isButton)
        .task(id: photo.uid) { await load() }
    }

    private func load() async {
        if let d = model.loader.cachedThumbnail(photo), let img = NSImage(data: d) { image = img; return }
        await model.scheduler.notifyUserActivity()   // défilement : le backup laisse passer la galerie
        do {
            let d = try await model.loader.thumbnail(photo)
            image = NSImage(data: d)
            failed = image == nil
        } catch {
            if !Task.isCancelled { failed = true }
        }
    }
}

/// Badge « retouchée » (baguette) sur une vignette.
struct EditBadge: View {
    var body: some View {
        Image(systemName: "wand.and.stars").font(.caption).padding(5)
            .background(.black.opacity(0.55), in: Circle()).foregroundStyle(.yellow).padding(5)
            .help("Une version retouchée existe sur kDrive")
    }
}

/// Sélecteur « Original | Retouchée… » en haut du plein écran ; absent s'il n'y a pas de retouche.
struct VersionPicker: View {
    @Environment(AppModel.self) private var model
    let versions: [RemotePhoto]
    @Binding var selection: Int
    @State private var labels: [String?] = []

    var body: some View {
        if !versions.isEmpty {
            Picker("Version", selection: $selection) {
                ForEach(Array(Words.versions(labels: labels).enumerated()), id: \.offset) { i, label in Text(label).tag(i) }
            }
            .pickerStyle(.segmented).labelsHidden().fixedSize()
            .padding(6).background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 8)).padding(12)
            .task(id: versions.map(\.path)) {
                labels = versions.map { _ in nil }
                for (i, v) in versions.enumerated() { if let l = await model.remote.label(v) { labels[i] = l } }
            }
        }
    }
}

/// Image complète d'un fichier kDrive (retouche), mise en cache par `RemoteLibrary`.
struct RemoteFullImage: View {
    @Environment(AppModel.self) private var model
    let photo: RemotePhoto
    @State private var image: NSImage?
    @State private var failed = false

    var body: some View {
        ZStack {
            if let image { Image(nsImage: image).resizable().scaledToFit() }
            else if failed {
                ContentUnavailableView("Retouche indisponible", systemImage: "icloud.slash",
                                       description: Text("kDrive injoignable et image pas encore en cache.")).foregroundStyle(.white)
            } else { ProgressView().controlSize(.large).tint(.white) }
        }
        .task(id: photo.path) {
            image = nil; failed = false
            var d = model.remote.cachedFull(photo)
            if d == nil { d = try? await model.remote.full(photo) }
            if let d, let img = NSImage(data: d) { image = img } else if !Task.isCancelled { failed = true }
        }
    }
}
