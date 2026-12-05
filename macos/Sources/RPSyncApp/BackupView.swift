import RPSyncCore
import SwiftUI

/// État de la sauvegarde : où sont les photos, progression, problèmes et « Réessayer ».
struct BackupView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openSettings) private var openSettings

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("Sauvegarde").font(.title2.weight(.semibold))
            VStack(alignment: .leading, spacing: 4) {
                ForEach(Words.summary(model.counts), id: \.self) { Text($0) }
            }
            Divider()
            if model.mode == .manual {
                Text("Mode manuel : rien n'est envoyé automatiquement. Les photos se copient une à une depuis le plein écran.")
                    .foregroundStyle(.secondary)
                Button("Activer la sauvegarde vers kDrive…") { openSettings() }
            } else {
                status
            }
            if !model.failed.isEmpty {
                Divider()
                HStack {
                    Text(Words.count(model.failed.count, "problème")).font(.headline)
                    Spacer()
                    Button("Tout réessayer") { Task { await model.retryAllFailed() } }
                }
                List(model.failed, id: \.uid) { p in
                    HStack {
                        VStack(alignment: .leading) {
                            Text(p.name)
                            Text(Words.error(p.lastError)).font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button("Réessayer") { Task { await model.retry(p) } }
                    }
                }
                .frame(minHeight: 120, maxHeight: 240)
            }
        }
        .padding(20)
        .frame(width: 440)
        .onAppear { model.reload() }
    }

    @ViewBuilder
    private var status: some View {
        let s = model.backupStatus
        Text(Words.status(s))
        switch s.phase {
        case .downloading, .uploading:
            ProgressView(value: Double(s.done), total: Double(max(s.total, 1)))
        case .blocked:
            HStack {
                Button("Ouvrir les réglages") { openSettings() }
                Button("Réessayer maintenant") { model.startBackup() }
            }
        case .idle:
            Button("Sauvegarder maintenant") { model.startBackup() }
        }
    }
}
