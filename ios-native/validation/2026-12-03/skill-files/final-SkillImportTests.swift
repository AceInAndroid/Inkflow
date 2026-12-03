import XCTest
import UIKit

/// Exercises the production preparation panel in a disposable synthetic app.
/// No @testable import, store injection, seed files, parser substitutes or model calls.
final class SkillImportTests: XCTestCase {
    private enum Language: String {
        case en, zhHans, ja, ko
        var done: String { pick("Done", "完成", "完了", "완료") }
        var cancel: String { pick("Cancel", "取消", "キャンセル", "취소") }
        var skill: String { pick("Skill", "技能", "スキル", "스킬") }
        var prepare: String { pick("Prepare request locally", "在本机准备请求", "端末内でリクエストを準備", "기기에서 요청 준비") }
        var exportJSON: String { pick("Export JSON", "导出 JSON", "JSON を書き出す", "JSON 내보내기") }
        var exportMarkdown: String { pick("Export Markdown", "导出 Markdown", "Markdown を書き出す", "Markdown 내보내기") }
        var locale: String { pick("en_US", "zh_CN", "ja_JP", "ko_KR") }
        var appleLanguage: String { self == .zhHans ? "zh-Hans" : rawValue }
        private func pick(_ en: String, _ zh: String, _ ja: String, _ ko: String) -> String {
            switch self { case .en: return en; case .zhHans: return zh; case .ja: return ja; case .ko: return ko }
        }
    }
    private enum Layout { case smallPhone, regularIPad }
    private var app: XCUIApplication!
    private var phase = "starting"

    override func setUpWithError() throws {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        app = XCUIApplication()
    }

    override func tearDownWithError() throws {
        if let app, app.state == .runningForeground {
            attach("Final state - \(phase)")
            app.terminate()
        }
    }

    func testSmallPhoneEnglish() throws { try acceptance(.en, on: .smallPhone) }
    func testSmallPhoneChinese() throws { try acceptance(.zhHans, on: .smallPhone) }
    func testSmallPhoneJapanese() throws { try acceptance(.ja, on: .smallPhone) }
    func testSmallPhoneKorean() throws { try acceptance(.ko, on: .smallPhone) }
    func testRegularIPadEnglish() throws { try acceptance(.en, on: .regularIPad) }
    func testRegularIPadChinese() throws { try acceptance(.zhHans, on: .regularIPad) }
    func testRegularIPadJapanese() throws { try acceptance(.ja, on: .regularIPad) }
    func testRegularIPadKorean() throws { try acceptance(.ko, on: .regularIPad) }

    func testSmallPhoneFileImport() throws { try fileAcceptance(on: .smallPhone) }
    func testRegularIPadFileImport() throws { try fileAcceptance(on: .regularIPad) }

    private func fileAcceptance(on layout: Layout) throws {
        let title = "File reading method"
        let marker = "FILE_METHOD_BOUNDARY"
        let id = "custom.file.fixture"
        launch(.en, size: "standard", layout: layout)
        openManager()
        chooseFile("InkflowSkillInvalid")
        XCTAssertTrue(app.staticTexts["skill.fileError"].waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertFalse(app.buttons["skill.confirm"].exists)
        XCTAssertFalse(app.staticTexts["skill.saved"].exists)
        attach("Invalid UTF8 file rejected without saving")

        chooseFile("InkflowSkillJSON")
        let input = app.textViews["skill.importText"].firstMatch
        XCTAssertTrue((input.value as? String)?.contains(marker) == true, app.debugDescription)
        XCTAssertFalse(app.buttons["skill.confirm"].exists, "Reading a file must not confirm or save")
        tap(app.buttons["skill.preview"].firstMatch)
        let instructions = app.staticTexts[marker].firstMatch
        reveal(instructions)
        XCTAssertEqual(instructions.label, marker)
        tap(app.buttons[Language.en.cancel].firstMatch)
        done(.en)
        assertAbsentFromPicker(title, language: .en)

        openManager()
        chooseFile("InkflowSkillMarkdown")
        tap(app.buttons["skill.preview"].firstMatch)
        reveal(instructions)
        XCTAssertEqual(instructions.label, marker, "BOM Markdown must reach the real shared codec unchanged")
        attach("System Files Markdown preview before explicit confirmation")
        tap(app.buttons["skill.confirm"].firstMatch)
        let saved = app.staticTexts["skill.saved"].firstMatch
        reveal(saved)
        XCTAssertTrue(saved.waitForExistence(timeout: 5), app.debugDescription)
        verifyExports(title: title, id: id, marker: marker, language: .en)
        done(.en)
        selectAndPrepare(title: title, id: id, marker: marker, language: .en)
        launch(.en, size: "standard", layout: layout)
        selectAndPrepare(title: title, id: id, marker: marker, language: .en)
        attach("Files method survives real process relaunch and prepares within read boundary")
    }

    private func chooseFile(_ prefix: String) {
        tap(app.buttons["skill.chooseFile"].firstMatch)
        let localName = UIDevice.current.userInterfaceIdiom == .pad ? "On My iPad" : "On My iPhone"
        let local = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", localName)).firstMatch
        if !local.waitForExistence(timeout: 3) {
            let browse = app.buttons["Browse"].firstMatch
            XCTAssertTrue(browse.waitForExistence(timeout: 10), app.debugDescription)
            browse.tap()
        }
        if local.exists && local.isHittable { local.tap() }
        let file = app.cells.containing(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
        XCTAssertTrue(file.waitForExistence(timeout: 10), app.debugDescription)
        attach("Real system Files selection \(prefix)")
        file.tap()
        let open = app.buttons["Open"].firstMatch
        if open.exists && open.isHittable { open.tap() }
        XCTAssertTrue(file.waitForNonExistence(timeout: 10), "System picker must dismiss after selection")
        XCTAssertTrue(app.textViews["skill.importText"].waitForExistence(timeout: 10), app.debugDescription)
        // Wait for the actual asynchronous file read without seeding the editor/store.
        let editor = app.textViews["skill.importText"].firstMatch
        let error = app.staticTexts["skill.fileError"].firstMatch
        let ready = NSPredicate { _, _ in
            if prefix == "InkflowSkillInvalid" { return error.exists }
            let input = editor.value as? String ?? ""
            let start = prefix == "InkflowSkillMarkdown" ? "---" : "{"
            return error.exists || (editor.isEnabled && input.hasPrefix(start) && input.contains("FILE_METHOD_BOUNDARY"))
        }
        expectation(for: ready, evaluatedWith: nil)
        waitForExpectations(timeout: 10)
    }

    private func acceptance(_ language: Language, on layout: Layout) throws {
        let title = "UI Method \(language.rawValue)"
        let marker = "UI_CUSTOM_\(language.rawValue)"
        let id = "custom.uitest.\(language.rawValue)"
        // The complete instructions are intentionally just this marker: the preview must
        // expose that entire value, and the prepared request must carry it verbatim.
        let data = try JSONSerialization.data(withJSONObject: [
            "id": id, "title": title, "summary": "Local only", "instructions": marker
        ], options: [.sortedKeys])
        let json = try XCTUnwrap(String(data: data, encoding: .utf8))

        launch(language, size: "standard", layout: layout)
        openManager()
        XCTAssertFalse(app.staticTexts[title].exists, "Unique bundle must start without this language's custom method")
        try preview(json, title: title, marker: marker)
        let standardInstructionHeight = app.staticTexts[marker].firstMatch.frame.height
        XCTAssertGreaterThan(standardInstructionHeight, 0)
        attach("\(language.rawValue) standard full instructions before cancellation")
        tap(app.buttons[language.cancel].firstMatch)
        XCTAssertTrue(app.buttons["skill.confirm"].waitForNonExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["skill.saved"].exists, "Preview cancellation must not save")
        XCTAssertFalse(app.staticTexts[title].exists, "Cancelled preview must not become a stored row")
        done(language)
        assertAbsentFromPicker(title, language: language)

        // Kill the process as well: cancellation must not have silently written storage.
        launch(language, size: "accessibility", layout: layout)
        openManager()
        XCTAssertFalse(app.staticTexts[title].exists, "Cancelled preview must remain absent after process relaunch")
        try preview(json, title: title, marker: marker)
        XCTAssertGreaterThan(app.staticTexts[marker].firstMatch.frame.height, standardInstructionHeight * 1.3,
                             "Actual sheet text must grow, not just receive a root environment request")
        attach("\(language.rawValue) accessibility full instructions before confirmation")
        tap(app.buttons["skill.confirm"].firstMatch)
        let saved = app.staticTexts["skill.saved"].firstMatch
        reveal(saved)
        XCTAssertTrue(saved.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertTrue(saved.isHittable, "Saved status must be reachable at accessibility text size")
        attach("\(language.rawValue) confirmed saved status")
        verifyExports(title: title, id: id, marker: marker, language: language)
        done(language)
        selectAndPrepare(title: title, id: id, marker: marker, language: language)
        attach("\(language.rawValue) accessibility prepared request before relaunch")

        // Same disposable bundle, no uninstall/reset/reseeding between these launches.
        launch(language, size: "accessibility", layout: layout)
        selectAndPrepare(title: title, id: id, marker: marker, language: language)
        attach("\(language.rawValue) accessibility persisted method prepared after relaunch")
        launch(language, size: "standard", layout: layout)
        openManager()
        let restored = app.staticTexts[title].firstMatch
        reveal(restored)
        XCTAssertTrue(restored.exists, "Production app-local skill storage must restore the method")
        verifyExports(title: title, id: id, marker: marker, language: language)
        done(language)
        selectAndPrepare(title: title, id: id, marker: marker, language: language)
        attach("\(language.rawValue) standard persisted method prepared after relaunch")
    }

    private func launch(_ language: Language, size: String, layout: Layout) {
        phase = "\(language.rawValue) \(size)"
        app.terminate()
        // Avoid hundreds of MiB of system AX attribute trace output in the
        // synthetic target. XCTest assertions, activity trees and screenshots
        // remain recorded; production app logging is unchanged.
        app.launchEnvironment["OS_ACTIVITY_MODE"] = "disable"
        app.launchArguments = ["--skill-ui-language", language.rawValue, "--skill-ui-type", size,
            "-AppleLanguages", "(\(language.appleLanguage))", "-AppleLocale", language.locale,
            "-UIPreferredContentSizeCategoryName",
            (size == "accessibility" ? UIContentSizeCategory.accessibilityExtraLarge : .large).rawValue]
        app.launch()
        XCTAssertTrue(app.collectionViews["reading.context.form"].waitForExistence(timeout: 10),
                      "Real SharedCore preparation Form must open; \(app.debugDescription)")
        // Form creates offscreen rows lazily at accessibility sizes. Scroll the real
        // visible panel before asserting that its manager row has been materialized.
        let manager = app.buttons["reading.customSkills"].firstMatch
        reveal(manager)
        XCTAssertTrue(manager.waitForExistence(timeout: 10),
                      "Real SharedCore preparation panel must expose its manager; \(app.debugDescription)")
        let frame = app.frame
        XCTAssertLessThan(frame.width, frame.height, "Use a portrait simulator")
        switch layout {
        case .smallPhone:
            XCTAssertEqual(UIDevice.current.userInterfaceIdiom, .phone)
            XCTAssertLessThanOrEqual(frame.width, 400, "Pass an explicit compact phone simulator (<= 400pt)")
        case .regularIPad:
            XCTAssertEqual(UIDevice.current.userInterfaceIdiom, .pad)
            XCTAssertGreaterThanOrEqual(frame.width, 744, "Pass an explicit regular iPad simulator (>= 744pt)")
        }
        let metadata = XCTAttachment(string: "\(phase); app frame=\(frame); synthetic source=Read. SECRET; offset=6; selection=[0,5); boundary=production ContextPreparationView; provider transport not configured")
        metadata.name = "Launch boundary and layout"
        metadata.lifetime = .keepAlways
        add(metadata)
        attach("\(phase) production preparation panel")
    }

    private func openManager() {
        tap(app.buttons["reading.customSkills"].firstMatch)
        XCTAssertTrue(app.textViews["skill.importText"].waitForExistence(timeout: 5), app.debugDescription)
    }

    private func preview(_ json: String, title: String, marker: String) throws {
        let editor = app.textViews["skill.importText"].firstMatch
        tap(editor)
        editor.typeText(json)
        tap(app.buttons["skill.dismissKeyboard"].firstMatch)
        XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 5), "The explicit keyboard control must free the preview actions")
        XCTAssertEqual(editor.value as? String, json, "The editor must contain the complete JSON before preview")
        let previewButton = app.buttons["skill.preview"].firstMatch
        reveal(previewButton)
        attach("\(phase) editor and preview button before activation")
        let geometry = XCTAttachment(string: "preview=\(previewButton.frame); form=\(app.collectionViews["skill.form"].firstMatch.frame); editor=\(editor.value ?? "missing")")
        geometry.name = "\(phase) preview activation geometry and input"
        geometry.lifetime = .keepAlways
        add(geometry)
        tap(previewButton)
        let confirm = app.buttons["skill.confirm"].firstMatch
        reveal(confirm)
        XCTAssertTrue(confirm.waitForExistence(timeout: 5), app.debugDescription)
        let instructions = app.staticTexts[marker].firstMatch
        reveal(instructions)
        XCTAssertEqual(instructions.label, marker, "Preview must expose full instructions before confirmation")
        XCTAssertTrue(instructions.isHittable, "Preview instructions must be reachable without clipping")
        XCTAssertTrue(app.staticTexts[title].exists)
        XCTAssertFalse(app.staticTexts["skill.saved"].exists, "Preview alone must not save")
    }

    private func done(_ language: Language) {
        tap(app.buttons["skill.done"].firstMatch)
        XCTAssertTrue(app.textViews["skill.importText"].waitForNonExistence(timeout: 5), "Dismiss the manager only")
    }

    private func picker(_ language: Language) -> XCUIElement {
        // Stable identity avoids locale-specific punctuation in combined Picker labels.
        app.buttons["reading.skill"].firstMatch
    }

    private func assertAbsentFromPicker(_ title: String, language: Language) {
        tap(picker(language))
        XCTAssertFalse(app.buttons[title].exists)
        XCTAssertFalse(app.staticTexts[title].exists)
        // Choose the current built-in row to close either a menu or a navigation picker.
        let general: String
        switch language {
        case .en: general = "General reading"
        case .zhHans: general = "通用阅读"
        case .ja: general = "一般読書"
        case .ko: general = "일반 읽기"
        }
        tap(choice(general))
    }

    private func choice(_ title: String) -> XCUIElement {
        // Native menu rows are buttons, including lazy offscreen rows. Do not
        // freeze a StaticText fallback before the desired row is materialized.
        app.buttons[title].firstMatch
    }

    private func selectAndPrepare(title: String, id: String, marker: String, language: Language) {
        tap(picker(language))
        attach("\(phase) method picker before selection")
        tap(choice(title))
        let selected = picker(language)
        XCTAssertTrue(selected.label.contains(title) || (selected.value as? String)?.contains(title) == true,
                      "Picker must visibly select the custom method; \(app.debugDescription)")
        tap(app.buttons[language.prepare].firstMatch)
        let result = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Shared core prepared")).firstMatch
        reveal(result)
        XCTAssertTrue(result.waitForExistence(timeout: 5), app.debugDescription)
        let text = result.label
        XCTAssertTrue(text.contains("Skill: \(id)"), text)
        XCTAssertTrue(text.contains(marker), "Selected custom instructions must reach the real shared assembler: \(text)")
        XCTAssertTrue(text.contains("Read."), text)
        XCTAssertTrue(text.contains("Explain"), text)
        XCTAssertFalse(text.contains("SECRET"), "Unread suffix must never enter the prepared request")
        XCTAssertTrue(text.contains("Not sent"), text)
        let attachment = XCTAttachment(string: text)
        attachment.name = "\(phase) prepared request with spoiler boundary"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func verifyExports(title: String, id: String, marker: String, language: Language) {
        // Other language tests use the same disposable install. Scope plain-label export
        // buttons to this method's actual production Form row, not the first export button.
        let row = app.cells.containing(.staticText, identifier: title).firstMatch
        reveal(row)
        XCTAssertTrue(row.exists, "Custom method's production Form row must exist; \(app.debugDescription)")
        for (label, signature) in [(language.exportJSON, "\"instructions\""), (language.exportMarkdown, "---")] {
            tap(row.buttons[label].firstMatch)
            let exported = app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", marker, signature)).firstMatch
            reveal(exported)
            XCTAssertTrue(exported.waitForExistence(timeout: 5), "Export must display marker-bearing text in the user UI")
            XCTAssertTrue(exported.label.contains(id))
            XCTAssertTrue(exported.label.contains(title))
            XCTAssertTrue(exported.label.contains(marker))
            XCTAssertFalse(exported.label.contains("SECRET"))
            let evidence = XCTAttachment(string: exported.label)
            evidence.name = "\(phase) \(label) user-visible text"
            evidence.lifetime = .keepAlways
            add(evidence)
            attach("\(phase) \(label)")
        }
    }

    private func tap(_ element: XCUIElement) {
        reveal(element)
        XCTAssertTrue(reachable(element), "Control is unreachable in \(phase); \(app.debugDescription)")
        element.tap()
    }

    private func reveal(_ element: XCUIElement) {
        if reachable(element) { return }
        // Form is a collection view on iOS 17+. Menu pickers can instead expose a
        // scroll view. Never swipe within the TextEditor or the system keyboard.
        // The preparation Form remains in the hierarchy behind its modal sheet.
        // Address the visible production Form explicitly rather than scrolling that background.
        let done = app.buttons["skill.done"].firstMatch
        let inManager = done.exists && done.isHittable
        let formID = inManager ? "skill.form" : "reading.context.form"
        let collection = app.collectionViews[formID].firstMatch
        let form = collection.exists ? collection : app.tables[formID].firstMatch
        var scroller = form
        var inMenu = false
        // Bind by collection index rather than "containing target". Lazy menu
        // rows can leave the accessibility tree during a scroll; the scroll
        // surface must remain addressable independently of that row.
        if !inManager {
            let collections = app.collectionViews.allElementsBoundByIndex
            if let menu = collections.last(where: {
                $0.identifier != "reading.context.form" && $0.identifier != "skill.form" &&
                $0.buttons.count > 0 && $0.frame.intersects(app.frame)
            }) {
                scroller = menu
                inMenu = true
            }
        }
        XCTAssertTrue(scroller.exists, "Expected a real Form/menu scroll surface; \(app.debugDescription)")
        for upward in [true, false] {
            // At actual accessibility sizes the editor and preview notice span
            // several screens. Give the lazy Form enough forward scrolls before
            // reversing; the native menu remains a smaller bounded surface.
            for _ in 0..<(inMenu ? 12 : 24) {
                if reachable(element) { return }
                if inMenu {
                    // Native menus treat a held drag as item selection. Use a
                    // swipe so scrolling cannot accidentally choose a built-in.
                    if upward { scroller.swipeUp(velocity: .slow) }
                    else { scroller.swipeDown(velocity: .slow) }
                    continue
                }
                var frame = scroller.frame.intersection(app.frame)
                let keyboard = app.keyboards.firstMatch
                if keyboard.exists { frame.size.height = max(0, min(frame.maxY, keyboard.frame.minY) - frame.minY) }
                guard frame.height > 60, frame.width > 20 else { return }
                // Gesture on the trailing margin avoids editing/scrolling the TextEditor.
                let x = frame.maxX - 12
                let high = frame.minY + frame.height * 0.25
                let low = frame.minY + frame.height * 0.75
                let start = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: x, dy: upward ? low : high))
                let end = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: x, dy: upward ? high : low))
                start.press(forDuration: 0.05, thenDragTo: end)
            }
        }
    }

    private func reachable(_ element: XCUIElement) -> Bool {
        guard element.exists, element.isHittable else { return false }
        // Native menu collections can report a taller frame than their actual
        // clipping container (667pt vs 520pt on SE). Intersect the real ancestor
        // frames as well, otherwise a hittable row's tap point can be invisible.
        if element.elementType == .button {
            let key = element.identifier.isEmpty ? element.label : element.identifier
            var visible = element.frame.intersection(app.frame)
            let inNativeMenu = app.collectionViews.containing(.button, identifier: key)
                .allElementsBoundByIndex.contains { $0.identifier.isEmpty }
            if inNativeMenu {
                // Menu labels identify their own option; Form actions such as
                // Export JSON occur in multiple rows and must stay row-scoped.
                for container in app.otherElements.containing(.button, identifier: key).allElementsBoundByIndex {
                    let bounds = container.frame
                    if !bounds.isEmpty { visible = visible.intersection(bounds) }
                }
            }
            if visible.height < element.frame.height - 1 { return false }
        }
        let keyboard = app.keyboards.firstMatch
        return !keyboard.exists || !element.frame.intersects(keyboard.frame)
    }

    private func attach(_ name: String) {
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = name
        screenshot.lifetime = .keepAlways
        add(screenshot)
        let tree = XCTAttachment(string: app.debugDescription)
        tree.name = name + " accessibility tree"
        tree.lifetime = .keepAlways
        add(tree)
    }
}
