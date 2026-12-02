import XCTest
@testable import InkflowNative

final class InterfaceLanguageTests: XCTestCase {
    private func resolve(_ region: String?, _ zone: String, _ languages: [String],
                         choice: LanguageChoice = .automatic) -> InterfaceLanguage {
        InterfaceLanguageResolver.resolve(choice: choice, region: region, timeZone: zone, preferredLanguages: languages)
    }

    func testManualChoicesOverrideEverySystemSignal() {
        for choice in LanguageChoice.allCases where choice != .automatic {
            for region in ["CN", "JP", "KR", "US", "SG", nil] {
                for zone in ["Asia/Shanghai", "Asia/Tokyo", "Asia/Seoul", "US/Pacific", "UTC"] {
                    for language in ["zh-Hant", "ja-JP", "ko-KR", "en-US", "fr-FR"] {
                        XCTAssertEqual(resolve(region, zone, [language], choice: choice), choice.explicitLanguage,
                                       "\(choice) / \(region ?? "nil") / \(zone) / \(language)")
                    }
                }
            }
        }
    }

    func testRegionPrecedesConflictingTimeZoneAndRawLanguage() {
        let regions: [(InterfaceLanguage, [String])] = [
            (.zhHans, ["CN", "TW", "HK", "MO"]),
            (.ja, ["JP"]), (.ko, ["KR"]),
            (.en, ["US", "GB", "IE", "AU", "NZ", "CA"])
        ]
        let environments: [(String, [String])] = [
            ("Asia/Shanghai", ["ja-JP"]), ("Asia/Tokyo", ["ko-KR"]),
            ("Asia/Seoul", ["en-US"]), ("Europe/London", ["zh-Hant"])
        ]
        for (expected, codes) in regions {
            for code in codes {
                for variant in [code, " \t" + code.lowercased() + "\r\n"] {
                    for (zone, languages) in environments {
                        XCTAssertEqual(resolve(variant, zone, languages), expected, "\(variant) / \(zone)")
                    }
                }
            }
        }
    }

    func testUnsupportedSingaporeRegionDefersToKnownZoneOrRawLanguages() {
        for region in ["SG", " \tsg\n"] {
            let knownZones: [(String, InterfaceLanguage)] = [
                ("Asia/Shanghai", .zhHans), ("Asia/Tokyo", .ja),
                ("Asia/Seoul", .ko), ("US/Pacific", .en)
            ]
            for (zone, expected) in knownZones {
                XCTAssertEqual(resolve(region, zone, ["fr-FR"]), expected, zone)
            }
            for unknownZone in ["Asia/Singapore", "Singapore", "UTC", "Mars/Olympus"] {
                XCTAssertEqual(resolve(region, unknownZone, ["fr-FR", "ja-JP"]), .ja, unknownZone)
                XCTAssertEqual(resolve(region, unknownZone, ["ko-KR", "zh-Hant"]), .ko, unknownZone)
                XCTAssertEqual(resolve(region, unknownZone, ["fr-FR"]), .en, unknownZone)
                XCTAssertEqual(resolve(region, unknownZone, []), .en, unknownZone)
            }
        }
    }

    func testEveryApprovedExplicitZoneAndAliasPrecedesRawLanguagesAfterNormalization() {
        // Approved Android table, kept explicit so fallback cannot hide a missing alias.
        let chineseZones = [
            "asia/shanghai", "asia/urumqi", "asia/taipei", "asia/hong_kong", "asia/macau",
            "asia/chongqing", "asia/chungking", "asia/harbin", "asia/kashgar", "asia/macao",
            "prc", "roc", "hongkong",
        ]
        let englishZones = [
            // United States, including historical identifiers.
            "america/new_york", "america/detroit", "america/kentucky/louisville",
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
            "canada/saskatchewan", "canada/east-saskatchewan", "canada/yukon",
        ]
        let groups: [(InterfaceLanguage, [String])] = [
            (.zhHans, chineseZones), (.ja, ["asia/tokyo", "japan"]),
            (.ko, ["asia/seoul", "rok"]), (.en, englishZones)
        ]
        for (expected, zones) in groups {
            let conflictingLanguage = expected == .ja ? "ko-KR" : "ja-JP"
            for zone in zones {
                let mixedCase = zone.enumerated().map { index, character in
                    index.isMultiple(of: 2) ? String(character).uppercased() : String(character).lowercased()
                }.joined()
                for variant in [zone, zone.uppercased(), " \t\n" + mixedCase + "\r\n "] {
                    for region in [nil, "DE", "SG"] {
                        XCTAssertEqual(resolve(region, variant, [conflictingLanguage]), expected, variant)
                    }
                }
            }
        }
    }

    func testUnknownZonesOffsetsAndPrefixesUseRawLanguagesOrEnglishFallback() {
        let unknownZones = [
            "Asia/Singapore", "Singapore", "Asia/Bangkok", "Asia/Kolkata", "Asia/Tokyo_Fake",
            "Asia/Kashgar_Fake", "America/Unknown", "America/Toronto_Fake", "Europe/Paris",
            "Australia/Unknown", "US/Unknown", "Canada/Unknown", "Pacific/Unknown",
            "GMT", "UTC", "Etc/UTC", "Etc/GMT", "GMT+08:00", "GMT+09:00", "UTC-05:00",
            "Etc/GMT-8", "Etc/GMT+5", "+08:00", "-05:00", "", " \t\n"
        ]
        for zone in unknownZones {
            for variant in [zone, " \t" + zone.uppercased() + "\n"] {
                for region in [nil, "DE", "SG", "", " \t\n"] {
                    XCTAssertEqual(resolve(region, variant, ["fr-FR", "ko-KR", "en-US"]), .ko, variant)
                    XCTAssertEqual(resolve(region, variant, ["fr-FR", "de-DE"]), .en, variant)
                    XCTAssertEqual(resolve(region, variant, []), .en, variant)
                }
            }
        }
    }

    func testRawPreferredLanguagesUseFirstSupportedBaseAfterNormalization() {
        let supported: [(String, InterfaceLanguage)] = [
            (" \tEN_us\r\n", .en), (" \nzh_Hant_TW\t", .zhHans),
            (" JA_jp ", .ja), ("\tKO-kr\n", .ko)
        ]
        let unsupported = ["", " \t\n", "fr-FR", "de", "english", "-ja", "_zh", "japanese"]
        for (first, expected) in supported {
            for (second, _) in supported where first != second {
                XCTAssertEqual(resolve(nil, "UTC", unsupported + [first, second]), expected, "\(first) / \(second)")
                XCTAssertEqual(resolve(nil, "UTC", [first] + unsupported + [second]), expected, first)
            }
        }
        for chineseTag in ["zh", "zh-Hant", "zh_Hans_CN", " ZH-hant-HK "] {
            XCTAssertEqual(resolve(nil, "UTC", [chineseTag, "en-US"]), .zhHans, chineseTag)
        }
        XCTAssertEqual(resolve(nil, "UTC", unsupported), .en)
        XCTAssertEqual(resolve(nil, "UTC", []), .en)
    }

    func testEveryInterfaceKeyHasFourNonemptyTranslations() {
        for key in InterfaceText.allCases {
            for language in InterfaceLanguage.allCases {
                XCTAssertFalse(key.text(language).trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, "\(key) / \(language)")
            }
        }
        XCTAssertEqual(InterfaceText.home.text(.zhHans), "首页")
        XCTAssertEqual(InterfaceText.library.text(.ja), "ライブラリ")
        XCTAssertEqual(InterfaceText.me.text(.ko), "내 정보")
    }
}

@MainActor
final class AppPreferencesTests: XCTestCase {
    private var suite: String!
    private var defaults: UserDefaults!
    override func setUp() {
        super.setUp()
        suite = "InkflowPreferencesTests.\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suite)!
    }
    override func tearDown() {
        defaults.removePersistentDomain(forName: suite)
        super.tearDown()
    }

    func testDefaultsAndAllHomeStylesRoundTrip() {
        let preferences = AppPreferences(defaults: defaults)
        XCTAssertEqual(preferences.homeStyle, .classic)
        XCTAssertEqual(preferences.theme, .system)
        XCTAssertEqual(preferences.languageChoice, .automatic)
        XCTAssertEqual(preferences.motto, "")
        XCTAssertTrue(preferences.showClock && preferences.showMotto && preferences.showRecent && preferences.showHistory)
        for style in HomeStyle.allCases {
            preferences.homeStyle = style
            XCTAssertEqual(AppPreferences(defaults: defaults).homeStyle, style)
        }
    }

    func testSettingsPersistWithoutTranslatingUserMotto() {
        let preferences = AppPreferences(defaults: defaults)
        let custom = "原文 🦉 日本語 한국어\nKeep my words."
        preferences.motto = custom
        preferences.theme = .dark
        preferences.wallpaperFile = "local-image.jpg"
        preferences.showClock = false; preferences.showMotto = false
        preferences.showRecent = false; preferences.showHistory = false
        for choice in LanguageChoice.allCases {
            preferences.languageChoice = choice
            let restored = AppPreferences(defaults: defaults)
            XCTAssertEqual(restored.languageChoice, choice)
            XCTAssertEqual(restored.motto, custom)
            XCTAssertEqual(restored.theme, .dark)
            XCTAssertEqual(restored.wallpaperFile, "local-image.jpg")
            XCTAssertFalse(restored.showClock || restored.showMotto || restored.showRecent || restored.showHistory)
        }
    }

    func testAutomaticReevaluatesSystemInputsAndEveryManualChoiceRemainsFixed() {
        let preferences = AppPreferences(defaults: defaults)
        let environments: [(String?, String, [String], InterfaceLanguage)] = [
            ("JP", "Asia/Shanghai", ["ko-KR"], .ja),
            ("KR", "Asia/Tokyo", ["en-US"], .ko),
            ("CN", "Europe/London", ["ja-JP"], .zhHans),
            ("US", "Asia/Seoul", ["zh-Hant"], .en),
            ("SG", "Asia/Shanghai", ["en-US"], .zhHans),
            ("SG", "Asia/Singapore", ["ko-KR"], .ko),
            (nil, "UTC", ["fr-FR", "ja-JP"], .ja),
            (nil, "UTC", [], .en)
        ]
        for choice in LanguageChoice.allCases {
            preferences.languageChoice = choice
            for (region, zone, languages, automatic) in environments {
                preferences.refreshSystemEnvironment()
                let expected = choice.explicitLanguage ?? automatic
                XCTAssertEqual(preferences.resolvedLanguage(region: region, timeZone: zone, preferredLanguages: languages), expected)
                let restored = AppPreferences(defaults: defaults)
                XCTAssertEqual(restored.languageChoice, choice)
                XCTAssertEqual(restored.resolvedLanguage(region: region, timeZone: zone, preferredLanguages: languages), expected)
            }
        }
        preferences.languageChoice = .automatic
        XCTAssertEqual(AppPreferences(defaults: defaults).resolvedLanguage(region: "JP", timeZone: "UTC", preferredLanguages: []), .ja)
    }

    func testUnknownPreferencesFallBackAndHomeResetKeepsLanguageAndTheme() {
        defaults.set("future-style", forKey: "inkflow.native.homeStyle")
        defaults.set("future-theme", forKey: "inkflow.native.theme")
        defaults.set("future-language", forKey: "inkflow.native.language")
        defaults.set("bad-boolean", forKey: "inkflow.native.showClock")
        let preferences = AppPreferences(defaults: defaults)
        XCTAssertEqual(preferences.homeStyle, .classic)
        XCTAssertEqual(preferences.theme, .system)
        XCTAssertEqual(preferences.languageChoice, .automatic)
        XCTAssertTrue(preferences.showClock)
        preferences.languageChoice = .ko; preferences.theme = .light
        preferences.motto = "Mine"; preferences.homeStyle = .minimal
        preferences.showRecent = false; preferences.wallpaperFile = "image.jpg"
        preferences.resetHome()
        let restored = AppPreferences(defaults: defaults)
        XCTAssertEqual(restored.homeStyle, .classic)
        XCTAssertTrue(restored.showRecent)
        XCTAssertEqual(restored.motto, "")
        XCTAssertEqual(restored.wallpaperFile, "")
        XCTAssertEqual(restored.languageChoice, .ko)
        XCTAssertEqual(restored.theme, .light)
    }

    func testPreferencesAreIsolatedBetweenDeviceStores() {
        let secondSuite = "InkflowPreferencesTests.\(UUID().uuidString)"
        let second = UserDefaults(suiteName: secondSuite)!
        defer { second.removePersistentDomain(forName: secondSuite) }
        AppPreferences(defaults: defaults).languageChoice = .ja
        AppPreferences(defaults: defaults).motto = "Private device motto"
        XCTAssertEqual(AppPreferences(defaults: second).languageChoice, .automatic)
        XCTAssertEqual(AppPreferences(defaults: second).motto, "")
    }
    func testNavigationSearchAndScrollTargetsSurvivePreferenceReload() {
        let preferences = AppPreferences(defaults: defaults)
        let bookID = UUID()
        preferences.selectedTab = .me
        preferences.librarySearch = "原文 한국어"
        preferences.libraryAnchor = bookID
        preferences.homeAnchor = "recent"
        preferences.homePath = [.homeSettings]
        preferences.mePath = [.homeSettings]
        preferences.languageChoice = .ja
        let restored = AppPreferences(defaults: defaults)
        XCTAssertEqual(restored.selectedTab, .me)
        XCTAssertEqual(restored.librarySearch, "原文 한국어")
        XCTAssertEqual(restored.libraryAnchor, bookID)
        XCTAssertEqual(restored.homeAnchor, "recent")
        XCTAssertEqual(restored.homePath, [.homeSettings])
        XCTAssertEqual(restored.mePath, [.homeSettings])
        restored.reconcileLibrary([bookID])
        XCTAssertEqual(restored.libraryAnchor, bookID)
        restored.reconcileLibrary([])
        XCTAssertNil(AppPreferences(defaults: defaults).libraryAnchor)
        restored.homeStyle = .minimal
        XCTAssertNil(AppPreferences(defaults: defaults).homeAnchor)
        XCTAssertEqual(restored.homePath, [.homeSettings])
    }

    func testUnknownNavigationStateCannotRestoreAnInvalidDestination() {
        defaults.set("future-tab", forKey: "inkflow.native.selectedTab")
        defaults.set(["homeSettings", "future-route"], forKey: "inkflow.native.homePath")
        defaults.set(["future-route"], forKey: "inkflow.native.mePath")
        defaults.set("not-a-uuid", forKey: "inkflow.native.libraryAnchor")
        defaults.set("future-section", forKey: "inkflow.native.homeAnchor")
        let restored = AppPreferences(defaults: defaults)
        XCTAssertEqual(restored.selectedTab, .home)
        XCTAssertTrue(restored.homePath.isEmpty && restored.mePath.isEmpty)
        XCTAssertNil(restored.libraryAnchor)
        XCTAssertNil(restored.homeAnchor)
    }

    func testHiddenHomeSectionsCannotLeaveDanglingScrollTargets() {
        let preferences = AppPreferences(defaults: defaults)
        preferences.homeAnchor = "recent"
        preferences.showRecent = false
        XCTAssertNil(AppPreferences(defaults: defaults).homeAnchor)
        preferences.homeAnchor = "history"
        preferences.showHistory = false
        XCTAssertNil(AppPreferences(defaults: defaults).homeAnchor)
        defaults.set("recent", forKey: "inkflow.native.homeAnchor")
        defaults.set(HomeStyle.minimal.rawValue, forKey: "inkflow.native.homeStyle")
        XCTAssertNil(AppPreferences(defaults: defaults).homeAnchor)
    }

}
