import Foundation
@preconcurrency import ImageCaptureCore

/// Boîtier branché en USB-C, vu par ImageCaptureCore. Lecture seule : catalogue, vignettes, lectures
/// de plages ; aucune suppression ni écriture. Les appels ImageCaptureCore se font sur le fil principal.
public final class ImageCaptureCamera: PtpCamera, @unchecked Sendable {
    let device: ICCameraDevice
    public let model: String

    init(_ d: ICCameraDevice) { device = d; model = d.name ?? "Appareil photo" }

    private static let date: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX"); f.timeZone = .current; f.dateFormat = "yyyyMMdd'T'HHmmss"
        return f
    }()

    /// `DCIM/100CANON/IMG_4739.JPG` → `sd/100CANON/IMG_4739.JPG` ; date = ModificationDate (contrat v3),
    /// remise à l'heure écrite par le boîtier (ImageCaptureCore l'interprète dans le fuseau du Mac).
    public func catalog() async throws -> [PtpFile] {
        await MainActor.run {
            (device.mediaFiles ?? []).compactMap { $0 as? ICCameraFile }.compactMap { f in
                guard let name = f.name else { return nil }
                var chain: [String] = []
                var p = f.parentFolder
                while let q = p { chain.insert(q.name ?? "", at: 0); p = q.parentFolder }
                let path = PhotoKey.normalizedPath((["sd"] + chain + [name]).joined(separator: "/"))
                let when = f.modificationDate ?? f.creationDate
                return PtpFile(path: path, size: Int(f.fileSize), modified: when.map(Self.date.string) ?? "")
            }
        }
    }

    private func file(_ path: String) async throws -> ICCameraFile {
        let all = await MainActor.run { (device.mediaFiles ?? []).compactMap { $0 as? ICCameraFile } }
        for f in all {
            var chain: [String] = []
            var p = f.parentFolder
            while let q = p { chain.insert(q.name ?? "", at: 0); p = q.parentFolder }
            if PhotoKey.normalizedPath((["sd"] + chain + [f.name ?? ""]).joined(separator: "/")) == path { return f }
        }
        throw CameraError.http(404)
    }

    public func thumbnail(_ path: String) async throws -> Data {
        let f = try await file(path)
        return try await withCheckedThrowingContinuation { c in
            DispatchQueue.main.async {
                f.requestThumbnailData(options: nil) { d, e in
                    if let d { c.resume(returning: d) } else { c.resume(throwing: e ?? CameraError.unsupported("thumbnail")) }
                }
            }
        }
    }

    public func read(_ path: String, offset: Int64, length: Int64) async throws -> Data {
        let f = try await file(path)
        return try await withCheckedThrowingContinuation { c in
            DispatchQueue.main.async {
                f.requestReadData(atOffset: off_t(offset), length: off_t(length)) { d, e in
                    if let d { c.resume(returning: d) } else { c.resume(throwing: e ?? CameraError.http(500)) }
                }
            }
        }
    }
}

/// Surveille l'USB : un boîtier Canon branché → session ouverte → `onAttach` quand le catalogue est complet ;
/// débranché → `onDetach`. Photos/Transfert d'images ne sont pas lancés (autolaunch vide, vérifié sur le RP).
public final class UsbWatcher: NSObject, ICDeviceBrowserDelegate, ICCameraDeviceDelegate, @unchecked Sendable {
    private let browser = ICDeviceBrowser()
    private let onAttach: @Sendable (ImageCaptureCamera) -> Void
    private let onDetach: @Sendable () -> Void
    private var camera: ICCameraDevice?

    public init(onAttach: @escaping @Sendable (ImageCaptureCamera) -> Void, onDetach: @escaping @Sendable () -> Void) {
        self.onAttach = onAttach; self.onDetach = onDetach
        super.init()
    }

    /// À appeler sur le fil principal.
    public func start() {
        browser.delegate = self
        browser.browsedDeviceTypeMask = ICDeviceTypeMask(rawValue: ICDeviceTypeMask.camera.rawValue | ICDeviceLocationTypeMask.local.rawValue)!
        browser.start()
    }

    public func stop() {
        browser.stop()
        camera?.requestCloseSession(options: nil) { _ in }
        camera = nil
    }

    public func deviceBrowser(_ b: ICDeviceBrowser, didAdd d: ICDevice, moreComing: Bool) {
        guard camera == nil, let c = d as? ICCameraDevice, d.transportType == ICDeviceTransport.transportTypeUSB.rawValue,
              (c.name ?? "").localizedCaseInsensitiveContains("canon") else { return }
        camera = c
        c.delegate = self
        c.requestOpenSession(options: nil) { _ in }
    }

    public func deviceBrowser(_ b: ICDeviceBrowser, didRemove d: ICDevice, moreGoing: Bool) {
        guard d === camera else { return }
        camera = nil
        onDetach()
    }

    public func deviceDidBecomeReady(withCompleteContentCatalog c: ICCameraDevice) { onAttach(ImageCaptureCamera(c)) }

    public func didRemove(_ device: ICDevice) {}
    public func device(_ device: ICDevice, didOpenSessionWithError error: Error?) {}
    public func device(_ device: ICDevice, didCloseSessionWithError error: Error?) {}
    public func cameraDevice(_ c: ICCameraDevice, didAdd items: [ICCameraItem]) {}
    public func cameraDevice(_ c: ICCameraDevice, didRemove items: [ICCameraItem]) {}
    public func cameraDevice(_ c: ICCameraDevice, didReceiveThumbnail t: CGImage?, for item: ICCameraItem, error: Error?) {}
    public func cameraDevice(_ c: ICCameraDevice, didReceiveMetadata m: [AnyHashable: Any]?, for item: ICCameraItem, error: Error?) {}
    public func cameraDevice(_ c: ICCameraDevice, didRenameItems items: [ICCameraItem]) {}
    public func cameraDeviceDidChangeCapability(_ c: ICCameraDevice) {}
    public func cameraDevice(_ c: ICCameraDevice, didReceivePTPEvent e: Data) {}
    public func cameraDeviceDidRemoveAccessRestriction(_ device: ICDevice) {}
    public func cameraDeviceDidEnableAccessRestriction(_ device: ICDevice) {}
}
