import RPSyncCore
import SwiftUI

/// Réglages (⌘,) : appareil photo, mode de sauvegarde, kDrive. Le mot de passe va au Trousseau.
struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var draft = AppSettings()
    @State private var password = ""
    @State private var saved = false
    @State private var error: String?
    @State private var check: KDriveCheck.Result?
    @State private var checking = false

    private var hasPassword: Bool { !password.isEmpty || model.secrets.has(.kdrivePassword) }
    private var problems: [String] { draft.problems(hasPassword: hasPassword) }

    var body: some View {
        Form {
            Section("Appareil photo") {
                TextField("Adresse", text: $draft.cameraAddress, prompt: Text("Automatique"))
                Text("Vide : RP Sync cherche l'appareil sur le réseau du Mac. Sinon, l'adresse affichée sur le boîtier (Menu › Réglages communication › Wi-Fi › Infos de connexion) ; si elle ne répond plus, la recherche prend le relais.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Section("Sauvegarde") {
                Picker("Mode", selection: $draft.mode) {
                    Text("Manuel — copie sur ce Mac seulement").tag(BackupMode.manual)
                    Text("Directement vers kDrive").tag(BackupMode.webdav)
                }
                .pickerStyle(.radioGroup)
            }
            if draft.mode == .webdav {
                Section("kDrive") {
                    TextField("Identifiant du kDrive", text: $draft.kdriveId, prompt: Text("123456"))
                    TextField("E-mail Infomaniak", text: $draft.kdriveEmail)
                    SecureField("Mot de passe d'application", text: $password,
                                prompt: Text(model.secrets.has(.kdrivePassword) ? "Enregistré dans le Trousseau" : "Requis"))
                    TextField("Dossier sur kDrive", text: $draft.remoteRoot, prompt: Text("/Photos"))
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Les photos d'aujourd'hui iront dans \(draft.remotePreview(day: PhotoDownloader.localDay(Date())))")
                            .font(.caption).foregroundStyle(.secondary).textSelection(.enabled)
                        ForEach(draft.hints, id: \.self) { Label($0, systemImage: "exclamationmark.triangle").font(.caption).foregroundStyle(.orange) }
                    }
                    HStack {
                        Button("Tester la connexion") {
                            checking = true; check = nil
                            Task { check = await model.testKDrive(draft, password: password); checking = false }
                        }
                        .disabled(checking || draft.webDavURL == nil || !hasPassword)
                        if checking { ProgressView().controlSize(.small) }
                        switch check {
                        case .ok(let m): Label(m, systemImage: "checkmark.circle").foregroundStyle(.green)
                        case .failed(let m): Label(m, systemImage: "xmark.circle").foregroundStyle(.red)
                        case nil: EmptyView()
                        }
                    }
                    if model.secrets.has(.kdrivePassword) {
                        Button("Oublier le mot de passe", role: .destructive) { try? model.forgetPassword(); password = "" }
                    }
                }
            }
            if !problems.isEmpty {
                Section {
                    ForEach(problems, id: \.self) { Label($0, systemImage: "exclamationmark.circle").foregroundStyle(.orange) }
                }
            }
            if let error { Text(error).foregroundStyle(.red) }
            HStack {
                Spacer()
                if saved { Label("Enregistré", systemImage: "checkmark").foregroundStyle(.green) }
                Button("Enregistrer") { save() }
                    .keyboardShortcut(.defaultAction)
                    .disabled(!problems.isEmpty)
            }
        }
        .formStyle(.grouped)
        .frame(width: 520)
        .onAppear { draft = model.settings }
        .onChange(of: draft) { saved = false }
    }

    private func save() {
        do {
            try model.save(draft, password: password)
            password = ""; error = nil; saved = true
        } catch {
            self.error = "Le mot de passe n'a pas pu être enregistré dans le Trousseau. \(error)"
        }
    }
}
