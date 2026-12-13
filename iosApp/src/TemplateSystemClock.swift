import Foundation
import KotlinModules

final class TemplateSystemClock: NSObject, KotlinClock {
    func now() -> KotlinInstant {
        KotlinInstant.companion.fromEpochMilliseconds(
            epochMilliseconds: Int64(Date().timeIntervalSince1970 * 1_000))
    }
}