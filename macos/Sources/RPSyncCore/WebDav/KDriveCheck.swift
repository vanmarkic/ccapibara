import Foundation

/// « Tester la connexion » des réglages : PROPFIND sur le dossier racine, réponse en clair.
public enum KDriveCheck {
    public enum Result: Equatable, Sendable { case ok(String), failed(String) }

    public static func run(_ dav: WebDavClient, root: String) async -> Result {
        let segments = root.split(separator: "/").map(String.init)
        let shown = RemotePathPlanner.join(segments)
        do {
            if try await dav.propfind(segments) == nil {
                return .ok("Connexion réussie. Le dossier \(shown) sera créé au premier envoi.")
            }
            return .ok("Connexion réussie. Dossier \(shown) trouvé.")
        } catch let e as WebDavError {
            return .failed(Words.error(e.description))
        } catch {
            return .failed("kDrive injoignable : vérifiez la connexion Internet de ce Mac.")
        }
    }
}
