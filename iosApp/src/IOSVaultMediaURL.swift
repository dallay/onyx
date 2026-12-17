import Foundation

enum IOSVaultMediaURL {
    static func resolve(vaultRoot: URL, relativePath: String) -> URL? {
        guard !relativePath.isEmpty,
              !relativePath.hasPrefix("/"),
              !relativePath.split(separator: "/").contains(where: { $0 == "." || $0 == ".." })
        else { return nil }

        let fileManager = FileManager.default
        let root = vaultRoot.resolvingSymlinksInPath().standardizedFileURL
        guard let rootAttributes = try? fileManager.attributesOfItem(atPath: root.path),
              rootAttributes[.type] as? FileAttributeType == .typeDirectory
        else { return nil }

        let candidate = URL(fileURLWithPath: relativePath, relativeTo: root).standardizedFileURL
        guard isDescendant(candidate, of: root) else { return nil }

        let resolved = candidate.resolvingSymlinksInPath().standardizedFileURL
        guard isDescendant(resolved, of: root),
              let attributes = try? fileManager.attributesOfItem(atPath: resolved.path),
              attributes[.type] as? FileAttributeType == .typeRegular
        else { return nil }

        return resolved
    }

    private static func isDescendant(_ url: URL, of root: URL) -> Bool {
        let rootComponents = root.standardizedFileURL.pathComponents
        let urlComponents = url.standardizedFileURL.pathComponents
        return urlComponents.count > rootComponents.count
            && urlComponents.starts(with: rootComponents)
    }
}