// Reference Share Extension controller for iOS (@capgo/capacitor-share-target v8).
//
// Xcode setup:
// 1. File -> New -> Target -> Share Extension (name: "ShareExtension")
// 2. Enable the SAME App Group on BOTH App and ShareExtension targets:
//      group.org.decentralized.activityfeed
// 3. Register a URL scheme on the main App target (Info -> URL Types):
//      activityfeed
// 4. In ShareExtension/Info.plist under NSExtensionAttributes -> NSExtensionActivationRule,
//    allow file attachments (e.g., NSExtensionActivationSupportsFileWithMaxCount = 1).

import UIKit
import UniformTypeIdentifiers

final class ShareViewController: UIViewController {
    private let appGroupId = "group.org.decentralized.activityfeed"
    private let appUrlScheme = "activityfeed"

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        handleSharedAttachments()
    }

    private func handleSharedAttachments() {
        guard
            let extensionItem = extensionContext?.inputItems.first as? NSExtensionItem,
            let attachments = extensionItem.attachments,
            let containerUrl = FileManager.default.containerURL(
                forSecurityApplicationGroupIdentifier: appGroupId
            )
        else {
            finishExtension()
            return
        }

        let sharedDir = containerUrl.appendingPathComponent("shared_files", isDirectory: true)
        try? FileManager.default.createDirectory(at: sharedDir, withIntermediateDirectories: true)

        let group = DispatchGroup()
        var sharedFiles: [[String: String]] = []

        for provider in attachments {
            guard provider.hasItemConformingToTypeIdentifier(UTType.data.identifier) else {
                continue
            }
            group.enter()
            provider.loadFileRepresentation(forTypeIdentifier: UTType.data.identifier) { url, _ in
                defer { group.leave() }
                guard let sourceUrl = url else { return }

                let fileName = sourceUrl.lastPathComponent.isEmpty
                    ? "shared-activity.fit"
                    : sourceUrl.lastPathComponent
                let destUrl = sharedDir.appendingPathComponent("\(UUID().uuidString)-\(fileName)")

                do {
                    try FileManager.default.copyItem(at: sourceUrl, to: destUrl)
                    sharedFiles.append([
                        "uri": destUrl.absoluteString,
                        "name": fileName,
                        "mimeType": "application/octet-stream"
                    ])
                } catch {
                    // Ignore unreadable attachment
                }
            }
        }

        group.notify(queue: .main) { [weak self] in
            guard let self else { return }
            let payload: [String: Any] = [
                "title": extensionItem.attributedTitle?.string ?? "",
                "texts": [],
                "files": sharedFiles
            ]

            let defaults = UserDefaults(suiteName: self.appGroupId)
            defaults?.set(payload, forKey: "share-target-data")
            defaults?.synchronize()

            if let url = URL(string: "\(self.appUrlScheme)://share") {
                self.openMainApp(url: url)
            }
            self.finishExtension()
        }
    }

    private func openMainApp(url: URL) {
        var responder: UIResponder? = self
        while let current = responder {
            if let application = current as? UIApplication {
                application.open(url, options: [:], completionHandler: nil)
                return
            }
            responder = current.next
        }
    }

    private func finishExtension() {
        extensionContext?.completeRequest(returningItems: nil, completionHandler: nil)
    }
}
