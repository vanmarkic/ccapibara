import AppKit
import RPSyncCore
import SwiftUI

/// Baguette en plein écran (Feature 5) : préréglages, ◀ ▶ (±0,15 IL), Avant/Après, « Enregistrer sur kDrive ».
/// La courbe est calculée sur l'aperçu affiché (comme Android), puis appliquée à l'original par `Wand.save`.
struct WandPanel: View {
    let preview: () async -> Data?
    let save: (AutoTone.Curve) async throws -> String
    let close: () -> Void

    @State private var base: ToneRenderer.Pixels?
    @State private var before: NSImage?
    @State private var after: NSImage?
    @State private var curve: AutoTone.Curve?
    @State private var preset = "Auto"
    @State private var params = AutoTone.Params()
    @State private var showBefore = false
    @State private var saving = false
    @State private var message: String?
    @State private var failed = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let img = showBefore ? before : (after ?? before) {
                Image(nsImage: img).resizable().scaledToFit()
            } else if failed {
                ContentUnavailableView("Aperçu indisponible", systemImage: "wand.and.stars",
                                       description: Text("Impossible de lire l'image à retoucher.")).foregroundStyle(.white)
            } else {
                ProgressView().controlSize(.large).tint(.white)
            }
        }
        .overlay(alignment: .bottom) { controls }
        .task { await loadBase() }
        .task(id: params) { await render() }
    }

    private var controls: some View {
        VStack(spacing: 10) {
            HStack(spacing: 12) {
                Picker("Réglage", selection: $preset) {
                    ForEach(AutoTone.presets.map(\.0), id: \.self) { Text($0).tag($0) }
                }
                .pickerStyle(.segmented).labelsHidden().fixedSize()
                .onChange(of: preset) { params = AutoTone.preset(preset) ?? AutoTone.Params() }
                Divider().frame(height: 20)
                Button { params = params.darker() } label: { Image(systemName: "chevron.left") }
                    .help("Plus sombre (−0,15 IL)").disabled(params.ev <= -1)
                Text(String(format: "%+.2f IL", params.ev)).monospacedDigit().frame(width: 72)
                Button { params = params.brighter() } label: { Image(systemName: "chevron.right") }
                    .help("Plus clair (+0,15 IL)").disabled(params.ev >= 1)
                Divider().frame(height: 20)
                Toggle("Avant", isOn: $showBefore).toggleStyle(.button).help("Comparer avec l'image d'origine")
            }
            HStack(spacing: 12) {
                if let message { Text(message).foregroundStyle(.secondary).lineLimit(2) }
                Spacer()
                Button("Fermer", action: close).keyboardShortcut(.cancelAction)
                Button {
                    Task { await store() }
                } label: {
                    if saving { ProgressView().controlSize(.small) } else { Label("Enregistrer sur kDrive", systemImage: "icloud.and.arrow.up") }
                }
                .buttonStyle(.borderedProminent).disabled(saving || curve == nil)
                .help("Envoie une copie retouchée à côté de l'original (…_auto.jpg) ; l'original n'est jamais modifié")
            }
        }
        .font(.callout).foregroundStyle(.white)
        .padding(14).background(.black.opacity(0.7), in: RoundedRectangle(cornerRadius: 12)).padding(16)
        .frame(maxWidth: 760)
    }

    private func loadBase() async {
        guard let d = await preview() else { failed = true; return }
        let px = await Task.detached { ToneRenderer.pixels(d, maxSide: 1600) }.value
        guard let px else { failed = true; return }
        base = px; before = Self.image(px.argb, px.width, px.height)
        await render()
    }

    private func render() async {
        guard let b = base else { return }
        let p = params
        let (c, img) = await Task.detached { () -> (AutoTone.Curve, NSImage?) in
            let c = AutoTone.analyze(b.argb, p, sampleStep: 4)
            var px = b.argb; AutoTone.apply(&px, c)
            return (c, Self.image(px, b.width, b.height))
        }.value
        guard !Task.isCancelled else { return }
        curve = c; after = img
    }

    private func store() async {
        guard let c = curve else { return }
        saving = true; message = "Original en pleine résolution, puis envoi…"
        defer { saving = false }
        do {
            let path = try await save(c)
            message = "Enregistrée : " + (path.split(separator: "/").last.map(String.init) ?? path)
        } catch {
            message = "Échec : " + Words.error(String(describing: error))
        }
    }

    nonisolated static func image(_ argb: [UInt32], _ w: Int, _ h: Int) -> NSImage? {
        ToneRenderer.cgImage(argb: argb, width: w, height: h).map { NSImage(cgImage: $0, size: NSSize(width: w, height: h)) }
    }
}

/// Bouton « Baguette » du plein écran (JPEG seulement, kDrive configuré).
struct WandButton: View {
    let action: () -> Void
    var body: some View {
        Button(action: action) { Label("Baguette", systemImage: "wand.and.stars") }
            .buttonStyle(.borderedProminent).tint(.black.opacity(0.6)).padding(12)
            .help("Corriger légèrement l'exposition et enregistrer une copie retouchée sur kDrive")
    }
}
