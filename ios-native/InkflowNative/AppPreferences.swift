import Foundation
import Combine

enum NativeTab: String, CaseIterable, Identifiable {
    case home, library, me
    var id: Self { self }
    var title: InterfaceText { switch self { case .home: return .home; case .library: return .library; case .me: return .me } }
    var icon: String { switch self { case .home: return "house"; case .library: return "books.vertical"; case .me: return "person.crop.circle" } }
}
enum NativeDestination: String, Hashable { case homeSettings }

enum HomeStyle: String, CaseIterable { case classic, wallpaper, minimal, eink }
enum AppTheme: String, CaseIterable { case system, light, dark }
enum InterfaceLanguage: String, CaseIterable { case en, zhHans = "zh-Hans", ja, ko }
enum LanguageChoice: String, CaseIterable {
    case automatic, en, zhHans = "zh-Hans", ja, ko
    var explicitLanguage: InterfaceLanguage? { InterfaceLanguage(rawValue: rawValue) }
}

/// Uses raw OS preferences, never Bundle's already-negotiated application language.
enum InterfaceLanguageResolver {
    static func resolve(choice: LanguageChoice, region: String?, timeZone: String,
                        preferredLanguages: [String]) -> InterfaceLanguage {
        if let explicit = choice.explicitLanguage { return explicit }
        switch region?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
        case "CN", "TW", "HK", "MO": return .zhHans
        case "JP": return .ja
        case "KR": return .ko
        case "US", "GB", "IE", "AU", "NZ", "CA": return .en
        default: break
        }
        // Keep the explicit table in parity with Android's AppLanguageResolver.
        // Offsets and broad zone prefixes carry no geographic evidence.
        switch timeZone.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case "asia/shanghai", "asia/urumqi", "asia/taipei", "asia/hong_kong", "asia/macau",
             "asia/chongqing", "asia/chungking", "asia/harbin", "asia/kashgar", "asia/macao",
             "prc", "roc", "hongkong": return .zhHans
        case "asia/tokyo", "japan": return .ja
        case "asia/seoul", "rok": return .ko
        // United States, including historical identifiers.
        case "america/new_york", "america/detroit", "america/kentucky/louisville",
             "america/kentucky/monticello", "america/indiana/indianapolis",
             "america/indiana/vincennes", "america/indiana/winamac", "america/indiana/marengo",
             "america/indiana/petersburg", "america/indiana/vevay", "america/chicago",
             "america/indiana/tell_city", "america/indiana/knox", "america/menominee",
             "america/north_dakota/center", "america/north_dakota/new_salem",
             "america/north_dakota/beulah", "america/denver", "america/boise", "america/phoenix",
             "america/los_angeles", "america/anchorage", "america/juneau", "america/sitka",
             "america/metlakatla", "america/yakutat", "america/nome", "america/adak",
             "pacific/honolulu", "america/atka", "america/fort_wayne", "america/indianapolis",
             "america/knox_in", "america/louisville", "america/shiprock", "navajo",
             "us/alaska", "us/aleutian", "us/arizona", "us/central", "us/east-indiana",
             "us/eastern", "us/hawaii", "us/indiana-starke", "us/michigan", "us/mountain",
             "us/pacific", "us/pacific-new",
             // United Kingdom and Ireland. GMT/UTC alone carry no geographic evidence.
             "europe/london", "europe/belfast", "europe/dublin", "gb", "gb-eire", "eire",
             // Australia.
             "antarctica/macquarie", "australia/lord_howe", "australia/hobart",
             "australia/melbourne", "australia/sydney", "australia/broken_hill",
             "australia/brisbane", "australia/lindeman", "australia/adelaide", "australia/darwin",
             "australia/perth", "australia/eucla", "australia/act", "australia/canberra",
             "australia/lhi", "australia/nsw", "australia/north", "australia/queensland",
             "australia/south", "australia/tasmania", "australia/victoria", "australia/west",
             "australia/yancowinna", "australia/currie",
             // New Zealand.
             "pacific/auckland", "pacific/chatham", "nz", "nz-chat",
             // Canada, including historical identifiers.
             "america/st_johns", "america/halifax", "america/glace_bay", "america/moncton",
             "america/goose_bay", "america/blanc-sablon", "america/toronto", "america/iqaluit",
             "america/atikokan", "america/winnipeg", "america/resolute", "america/rankin_inlet",
             "america/regina", "america/swift_current", "america/edmonton", "america/cambridge_bay",
             "america/inuvik", "america/vancouver", "america/creston", "america/dawson_creek",
             "america/fort_nelson", "america/whitehorse", "america/dawson", "america/montreal",
             "america/nipigon", "america/thunder_bay", "america/pangnirtung", "america/rainy_river",
             "america/yellowknife", "america/coral_harbour", "canada/atlantic", "canada/central",
             "canada/eastern", "canada/mountain", "canada/newfoundland", "canada/pacific",
             "canada/saskatchewan", "canada/east-saskatchewan", "canada/yukon": return .en
        default: break
        }
        for raw in preferredLanguages {
            let base = raw.trimmingCharacters(in: .whitespacesAndNewlines)
                .replacingOccurrences(of: "_", with: "-").components(separatedBy: "-")[0].lowercased()
            switch base {
            case "zh": return .zhHans
            case "ja": return .ja
            case "ko": return .ko
            case "en": return .en
            default: continue
            }
        }
        return .en
    }
}

/// UserDefaults.standard is device-local; these keys never enter a library/export payload.
@MainActor
final class AppPreferences: ObservableObject {
    private let defaults: UserDefaults
    private static let prefix = "inkflow.native."
    @Published var homeStyle: HomeStyle { didSet { save("homeStyle", homeStyle.rawValue); if oldValue != homeStyle { homeAnchor = nil } } }
    @Published var theme: AppTheme { didSet { save("theme", theme.rawValue) } }
    @Published var languageChoice: LanguageChoice { didSet { save("language", languageChoice.rawValue) } }
    @Published var motto: String { didSet { save("motto", motto) } }
    @Published var showClock: Bool { didSet { save("showClock", showClock) } }
    @Published var showMotto: Bool { didSet { save("showMotto", showMotto) } }
    @Published var showRecent: Bool { didSet {
        save("showRecent", showRecent)
        if !showRecent && homeAnchor == "recent" { homeAnchor = nil }
    } }
    @Published var showHistory: Bool { didSet {
        save("showHistory", showHistory)
        if !showHistory && homeAnchor == "history" { homeAnchor = nil }
    } }
    @Published var wallpaperFile: String { didSet { save("wallpaperFile", wallpaperFile) } }

    @Published var selectedTab: NativeTab { didSet { save("selectedTab", selectedTab.rawValue) } }
    @Published var librarySearch: String { didSet { save("librarySearch", librarySearch) } }
    @Published var libraryAnchor: UUID? { didSet { save("libraryAnchor", libraryAnchor?.uuidString) } }
    @Published var homeAnchor: String? { didSet { save("homeAnchor", homeAnchor) } }
    @Published var homePath: [NativeDestination] { didSet { save("homePath", homePath.map(\.rawValue)) } }
    @Published var mePath: [NativeDestination] { didSet { save("mePath", mePath.map(\.rawValue)) } }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        func value(_ key: String) -> String { defaults.string(forKey: Self.prefix + key) ?? "" }
        func flag(_ key: String) -> Bool { defaults.object(forKey: Self.prefix + key) as? Bool ?? true }
        homeStyle = HomeStyle(rawValue: value("homeStyle")) ?? .classic
        theme = AppTheme(rawValue: value("theme")) ?? .system
        languageChoice = LanguageChoice(rawValue: value("language")) ?? .automatic
        motto = value("motto")
        showClock = flag("showClock"); showMotto = flag("showMotto")
        showRecent = flag("showRecent"); showHistory = flag("showHistory")
        wallpaperFile = value("wallpaperFile")
        selectedTab = NativeTab(rawValue: value("selectedTab")) ?? .home
        librarySearch = value("librarySearch")
        libraryAnchor = UUID(uuidString: value("libraryAnchor"))
        let anchor = value("homeAnchor")
        let minimal = HomeStyle(rawValue: value("homeStyle")) == .minimal
        let validAnchors = ["heading", "featured"] + (flag("showRecent") && !minimal ? ["recent"] : []) + (flag("showHistory") && !minimal ? ["history"] : [])
        homeAnchor = validAnchors.contains(anchor) ? anchor : nil
        func path(_ key: String) -> [NativeDestination] {
            let values = defaults.stringArray(forKey: Self.prefix + key) ?? []
            return values == [NativeDestination.homeSettings.rawValue] ? [.homeSettings] : []
        }
        homePath = path("homePath"); mePath = path("mePath")
    }

    func resolvedLanguage(region: String? = Locale.current.region?.identifier,
                          timeZone: String = TimeZone.current.identifier,
                          preferredLanguages: [String] = Locale.preferredLanguages) -> InterfaceLanguage {
        InterfaceLanguageResolver.resolve(choice: languageChoice, region: region,
            timeZone: timeZone, preferredLanguages: preferredLanguages)
    }

    func refreshSystemEnvironment() { objectWillChange.send() }

    func resetHome() {
        homeStyle = .classic; motto = ""; wallpaperFile = ""; homeAnchor = nil
        showClock = true; showMotto = true; showRecent = true; showHistory = true
    }

    func reconcileLibrary(_ bookIDs: Set<UUID>) {
        if let libraryAnchor, !bookIDs.contains(libraryAnchor) { self.libraryAnchor = nil }
    }

    private func save(_ key: String, _ value: Any?) { defaults.set(value, forKey: Self.prefix + key) }
}
