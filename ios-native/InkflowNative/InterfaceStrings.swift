import Foundation

/// Only interface copy is localized. Book titles, body text, questions and custom mottos are verbatim.
enum InterfaceText: CaseIterable {
    case home, library, me, importBook, delete, cancel, done, ok, close
    case emptyTitle, emptyDetail, continueReading, recentReading, unread, history, books, started, completed
    case homeSettings, style, classic, wallpaper, minimal, eink, appearance, theme, system, light, dark
    case language, automatic, motto, defaultMotto, resetMotto, resetHome, components, clock, showMotto, showRecent, showHistory
    case chooseWallpaper, removeWallpaper, invalidWallpaper, wallpaperHelp, search, localOnly, about, foundation, noHistory
    case openError, opening, previous, next, textPage, smallerType, largerType, stop, listen, context
    case capturedPosition, visibleOffset, localPreparation, readingMethod, skill, question, prepare, sourceOnly, bridgeUnavailable, prepared, readingContext
    case unsupported, tooLarge, invalidText, invalidPDF, loadLibraryError
    case saveLibraryError, damagedIndex, missingBook, importResults, imported, alreadyImported, restoredFile, importFailed, dismissResults
    case invalidEPUB, unsupportedEPUB, epubLimit, epubIntegrity, epubChanged, simplifiedEPUB, chapters
    case searchThisBook, bookSearchPrompt, bookSearchHelp, searchingBook, noBookMatches, bookSearchLimit, bookSearchScanLimit
    case invalidBookQuery, bookSearchResults, stopSearch, bookSearchFailed
    case jumpToPage, pageNumber, page, retry, defaultQuestion

    case skillChooseFile, skillReadingFile, skillFileError
    case customSkills, importSkill, skillPasteHelp, skillPreview, skillConfirmImport, skillPreviewNotice, skillConflictCopy, skillInstructions, skillSaved, skillStorageError, skillImportError, skillExportJson, skillExportMarkdown, skillExported, skillUnavailable, skillGeneral, skillSocratic, skillArgument, skillCharacters, skillHistory, skillLanguage, skillRecap, skillConcepts, skillCritical, skillReflect

    func text(_ language: InterfaceLanguage) -> String {
        let values: (String, String, String, String)
        switch self {
        case .skillChooseFile: values = ("Choose a Skill file", "选择 Skill 文件", "Skill ファイルを選ぶ", "Skill 파일 선택")
        case .skillReadingFile: values = ("Reading file…", "正在读取文件…", "ファイルを読み込み中…", "파일 읽는 중…")
        case .skillFileError: values = ("This file could not be read. Choose a UTF-8 JSON, Markdown or text file up to 64 KiB and check access.", "无法读取此文件。请选择不超过 64 KiB 的 UTF-8 JSON、Markdown 或文本文件，并检查访问权限。", "ファイルを読み込めません。64 KiB 以下の UTF-8 の JSON・Markdown・テキストを選び、アクセス権を確認してください。", "파일을 읽을 수 없습니다. 64 KiB 이하의 UTF-8 JSON, Markdown 또는 텍스트 파일을 선택하고 접근 권한을 확인하세요.")
        case .customSkills: values = ("Custom reading methods", "自定义阅读方法", "カスタム読書メソッド", "사용자 독서 방법")
        case .importSkill: values = ("Import a reading method", "导入阅读方法", "読書メソッドを読み込む", "독서 방법 가져오기")
        case .skillPasteHelp: values = ("Paste Skill JSON or Markdown, up to 64 KiB.", "粘贴 Skill JSON 或 Markdown，上限 64 KiB。", "Skill の JSON または Markdown を貼り付けてください（最大64 KiB）。", "Skill JSON 또는 Markdown을 붙여 넣으세요. 최대 64 KiB입니다.")
        case .skillPreview: values = ("Preview import", "预览导入", "読み込みをプレビュー", "가져오기 미리보기")
        case .skillConfirmImport: values = ("Confirm import", "确认导入", "読み込みを確認", "가져오기 확인")
        case .skillPreviewNotice: values = ("Review the method before saving. Importing does not send a question or grant access to unread text, the network, code execution or writing notes.", "保存前请检查阅读方法。导入不会发送问题，也不会授予读取未读正文、联网、执行代码或写入笔记的权限。", "保存前に内容を確認してください。読み込みで質問は送信されず、未読本文・ネットワークへのアクセス、コード実行、ノート書き込みの権限も付与されません。", "저장하기 전에 내용을 확인하세요. 가져와도 질문을 전송하거나 읽지 않은 본문, 네트워크, 코드 실행, 노트 쓰기 권한을 부여하지 않습니다.")
        case .skillConflictCopy: values = ("Existing IDs will be saved as separate copies.", "已有相同 ID 的方法会另存为副本。", "同じ ID がある場合は別のコピーとして保存します。", "같은 ID가 있으면 별도 사본으로 저장합니다.")
        case .skillInstructions: values = ("Instructions", "方法说明", "メソッドの指示", "방법 설명")
        case .skillSaved: values = ("Reading methods saved", "阅读方法已保存", "読書メソッドを保存しました", "독서 방법을 저장했습니다")
        case .skillStorageError: values = ("Reading methods could not be loaded or saved. Existing data has been preserved.", "无法读取或保存阅读方法，已有数据已保留。", "読書メソッドを読み込み・保存できません。既存データは保持されています。", "독서 방법을 읽거나 저장할 수 없습니다. 기존 데이터는 보존되었습니다.")
        case .skillImportError: values = ("This reading method could not be imported. Check its format and size.", "无法导入此阅读方法，请检查格式和大小。", "読書メソッドを読み込めません。形式とサイズを確認してください。", "독서 방법을 가져올 수 없습니다. 형식과 크기를 확인하세요.")
        case .skillExportJson: values = ("Export JSON", "导出 JSON", "JSON を書き出す", "JSON 내보내기")
        case .skillExportMarkdown: values = ("Export Markdown", "导出 Markdown", "Markdown を書き出す", "Markdown 내보내기")
        case .skillExported: values = ("Exported reading method", "导出的阅读方法", "書き出した読書メソッド", "내보낸 독서 방법")
        case .skillUnavailable: values = ("Reading method import requires the linked shared core.", "导入阅读方法需要接入共享核心。", "読書メソッドの読み込みには共有コアが必要です。", "독서 방법을 가져오려면 공유 코어가 연결되어 있어야 합니다.")
        case .skillGeneral: values = ("General reading", "通用阅读", "一般読書", "일반 읽기")
        case .skillSocratic: values = ("Socratic reading", "苏格拉底教学", "対話で学ぶ", "문답식 읽기")
        case .skillArgument: values = ("Argument analysis", "论证拆解", "論証分析", "논증 분석")
        case .skillCharacters: values = ("Character tracking", "人物追踪", "登場人物を追う", "등장인물 추적")
        case .skillHistory: values = ("Historical context", "史料核查", "史料の確認", "사료 확인")
        case .skillLanguage: values = ("Close language reading", "外语精读", "外国語の精読", "외국어 정독")
        case .skillRecap: values = ("Chapter recap", "章节回顾", "章の振り返り", "장 복습")
        case .skillConcepts: values = ("Concept connections", "概念梳理", "概念の整理", "개념 정리")
        case .skillCritical: values = ("Critical reading", "批判阅读", "批判的読書", "비판적 읽기")
        case .skillReflect: values = ("Reading reflection", "阅读反思", "読書の省察", "독서 성찰")
        case .searchThisBook: values = ("Search this book", "搜索本书", "この本を検索", "이 책 검색")
        case .bookSearchPrompt: values = ("Exact text in this book", "输入本书原文", "この本の原文を入力", "이 책의 원문 입력")
        case .bookSearchHelp: values = ("Local text only. Case-sensitive exact match, 1–256 UTF-16 units; up to 200 results. Searching does not move your reading position.", "仅搜索本书本地文本，区分大小写、按原文精确匹配，限 1–256 个 UTF-16 单位；最多显示 200 项。搜索不会移动阅读位置。", "本のローカル本文のみ。大文字・小文字を区別する原文の完全一致（1〜256 UTF-16 単位）、最大200件。検索で読書位置は移動しません。", "책의 로컬 본문만 검색합니다. 대소문자를 구분하는 원문 일치(1–256 UTF-16 단위), 최대 200건. 검색은 읽기 위치를 옮기지 않습니다.")
        case .searchingBook: values = ("Searching local chapters…", "正在搜索本地章节…", "ローカルの章を検索中…", "로컬 장 검색 중…")
        case .noBookMatches: values = ("No matching text", "未找到匹配原文", "一致する本文がありません", "일치하는 본문 없음")
        case .bookSearchLimit: values = ("Showing the first 200 matches. Refine your search to find other passages.", "已显示前 200 项匹配。请缩小搜索范围以查找其他段落。", "最初の200件を表示しています。他の箇所を探すには検索語を絞ってください。", "처음 200건을 표시합니다. 다른 구절을 찾으려면 검색어를 구체화하세요.")
        case .bookSearchScanLimit: values = ("Local search reached its scan limit. Results cover only the scanned text.", "本地搜索已达到扫描上限，结果仅覆盖已扫描文本。", "ローカル検索の走査上限に達しました。結果は走査済みの本文のみです。", "로컬 검색 스캔 한도에 도달했습니다. 결과는 스캔한 본문만 포함합니다.")
        case .invalidBookQuery: values = ("Enter 1–256 UTF-16 units of text, not only whitespace or an image marker.", "请输入 1–256 个 UTF-16 单位的文本，不能仅为空白或包含图片占位符。", "空白のみや画像マーカーではなく、1〜256 UTF-16 単位の本文を入力してください。", "공백만 입력하거나 이미지 표시를 포함하지 않고 1–256 UTF-16 단위의 본문을 입력하세요.")
        case .bookSearchResults: values = ("Matches", "匹配结果", "検索結果", "검색 결과")
        case .stopSearch: values = ("Stop search", "停止搜索", "検索を停止", "검색 중지")
        case .bookSearchFailed: values = ("Local search could not finish. Try again.", "本地搜索未能完成，请重试。", "ローカル検索を完了できませんでした。再試行してください。", "로컬 검색을 완료하지 못했습니다. 다시 시도하세요.")
        case .invalidEPUB: values = ("Invalid EPUB package or missing required resource.", "EPUB 包无效或缺少必需资源。", "EPUB パッケージが無効か、必要なリソースがありません。", "EPUB 패키지가 잘못되었거나 필수 리소스가 없습니다.")
        case .unsupportedEPUB: values = ("This EPUB requires unsupported content, encryption, layout or styles. Nothing was silently omitted.", "此 EPUB 包含尚不支持的正文、加密、版式或样式，未静默省略内容。", "この EPUB の本文、暗号化、レイアウト、スタイルは未対応です。内容は黙って省略されません。", "이 EPUB의 본문, 암호화, 레이아웃 또는 스타일은 지원되지 않습니다. 내용을 임의로 생략하지 않습니다.")
        case .epubLimit: values = ("EPUB exceeds a resource or expansion limit.", "EPUB 超出资源或解压限制。", "EPUB がリソースまたは展開上限を超えています。", "EPUB가 리소스 또는 압축 해제 한도를 초과합니다.")
        case .epubIntegrity: values = ("EPUB resource checksum or length verification failed.", "EPUB 资源校验和或长度验证失败。", "EPUB リソースのチェックサムまたは長さの検証に失敗しました。", "EPUB 리소스 체크섬 또는 길이 검증에 실패했습니다.")
        case .epubChanged: values = ("The EPUB or text projection changed. The saved position cannot be restored safely.", "EPUB 或文本投影已变更，无法安全恢复原位置。", "EPUB またはテキスト変換が変わったため、保存位置を安全に復元できません。", "EPUB 또는 텍스트 변환이 변경되어 저장 위치를 안전하게 복원할 수 없습니다.")
        case .simplifiedEPUB: values = ("Simplified reading · native text and images; publisher layout/colors are replaced. Images are not interpreted for speech/context.", "简化阅读 · 原生文字与图片；替换出版排版及配色。图片不转写为朗读或上下文。", "簡易表示 · 端末の文字・画像表示に置換します。組版・配色は簡略化し、画像は読み上げ・文脈に変換しません。", "간소화 읽기 · 기기 텍스트·이미지를 사용하며 출판 레이아웃·색상을 대체합니다. 이미지는 음성·문맥으로 변환하지 않습니다.")
        case .chapters: values = ("Chapters", "目录", "目次", "목차")
        case .home: values = ("Home", "首页", "ホーム", "홈")
        case .library: values = ("Library", "书架", "ライブラリ", "서재")
        case .me: values = ("Me", "我的", "マイページ", "내 정보")
        case .importBook: values = ("Import", "导入", "読み込む", "가져오기")
        case .delete: values = ("Delete", "删除", "削除", "삭제")
        case .cancel: values = ("Cancel", "取消", "キャンセル", "취소")
        case .done: values = ("Done", "完成", "完了", "완료")
        case .ok: values = ("OK", "好", "OK", "확인")
        case .close: values = ("Close reader", "关闭阅读器", "リーダーを閉じる", "리더 닫기")
        case .emptyTitle: values = ("Your reading starts here", "从这里开始阅读", "ここから読書を始めよう", "여기서 독서를 시작하세요")
        case .emptyDetail: values = ("Import a TXT or PDF from Files.", "从文件导入 TXT 或 PDF。", "ファイルから TXT または PDF を読み込めます。", "파일에서 TXT 또는 PDF를 가져오세요.")
        case .continueReading: values = ("Continue reading", "继续阅读", "読書を続ける", "이어 읽기")
        case .recentReading: values = ("Recently read", "最近阅读", "最近読んだ本", "최근 읽은 책")
        case .unread: values = ("Start reading", "开始阅读", "読み始める", "읽기 시작")
        case .history: values = ("Reading journey", "阅读历程", "読書の記録", "독서 기록")
        case .books: values = ("Books", "藏书", "蔵書", "보유 도서")
        case .started: values = ("Opened", "已打开", "開いた本", "열어 본 책")
        case .completed: values = ("Completed", "已读完", "読了", "완독")
        case .homeSettings: values = ("Home settings", "桌面设置", "ホーム設定", "홈 설정")
        case .style: values = ("Home style", "首页风格", "ホームスタイル", "홈 스타일")
        case .classic: values = ("Classic", "经典", "クラシック", "클래식")
        case .wallpaper: values = ("Wallpaper", "壁纸沉浸", "壁紙", "배경화면")
        case .minimal: values = ("Minimal", "极简", "ミニマル", "미니멀")
        case .eink: values = ("E-INK", "E-INK", "E-INK", "E-INK")
        case .appearance: values = ("Appearance & Home", "外观与桌面", "外観とホーム", "화면 및 홈")
        case .theme: values = ("App theme", "应用主题", "アプリの外観", "앱 테마")
        case .system: values = ("System", "跟随系统", "システム", "시스템 설정")
        case .light: values = ("Light", "浅色", "ライト", "라이트")
        case .dark: values = ("Dark", "深色", "ダーク", "다크")
        case .language: values = ("Interface language", "界面语言", "表示言語", "화면 언어")
        case .automatic: values = ("Automatic", "自动", "自動", "자동")
        case .motto: values = ("Motto", "座右铭", "モットー", "좌우명")
        case .defaultMotto: values = ("Read locally, at your own pace.", "按自己的节奏，静心阅读。", "自分のペースで、読書を。", "나만의 속도로 읽으세요.")
        case .resetMotto: values = ("Use default motto", "恢复默认座右铭", "標準のモットーに戻す", "기본 좌우명 사용")
        case .resetHome: values = ("Reset Home", "重置桌面", "ホームをリセット", "홈 초기화")
        case .components: values = ("Home components", "桌面组件", "ホームの表示項目", "홈 표시 항목")
        case .clock: values = ("Time & date", "时间与日期", "時刻と日付", "시간 및 날짜")
        case .showMotto: values = ("Show motto", "显示座右铭", "モットーを表示", "좌우명 표시")
        case .showRecent: values = ("Show recent books", "显示最近阅读", "最近読んだ本を表示", "최근 도서 표시")
        case .showHistory: values = ("Show reading journey", "显示阅读历程", "読書の記録を表示", "독서 기록 표시")
        case .chooseWallpaper: values = ("Choose local image", "选择本地图片", "端末の画像を選ぶ", "기기 이미지 선택")
        case .removeWallpaper: values = ("Remove wallpaper", "移除壁纸", "壁紙を削除", "배경화면 삭제")
        case .invalidWallpaper: values = ("Choose an image smaller than 20 MB.", "请选择小于 20 MB 的图片。", "20 MB 未満の画像を選んでください。", "20 MB 미만의 이미지를 선택하세요.")
        case .wallpaperHelp: values = ("Saved on this device. Missing images use a solid background.", "仅存于本机。图片失效时使用纯色背景。", "この端末に保存します。画像がない場合は単色で表示します。", "이 기기에 저장됩니다. 이미지가 없으면 단색 배경을 사용합니다.")
        case .search: values = ("Search books", "搜索书籍", "本を検索", "도서 검색")
        case .localOnly: values = ("Stored on this device", "仅存于此设备", "この端末に保存", "이 기기에 저장됨")
        case .about: values = ("About", "关于", "このアプリについて", "앱 정보")
        case .foundation: values = ("iOS foundation · TXT, PDF, limited text EPUB and on-device speech. Sync, notes and AI sending are not available yet.", "iOS 基础版 · TXT、PDF、受限文本 EPUB 和本机朗读。同步、笔记和 AI 发送尚未提供。", "iOS 基盤版 · TXT、PDF、限定的なテキスト EPUB、端末での読み上げに対応。同期、ノート、AI 送信は未対応です。", "iOS 기반 버전 · TXT, PDF, 제한된 텍스트 EPUB, 기기 내 읽어주기를 지원합니다. 동기화, 노트, AI 전송은 아직 지원하지 않습니다.")
        case .noHistory: values = ("Open a book to begin your reading journey.", "打开一本书，开始阅读历程。", "本を開いて読書の記録を始めましょう。", "책을 열어 독서 기록을 시작하세요.")
        case .openError: values = ("Could not open book", "无法打开书籍", "本を開けませんでした", "책을 열 수 없습니다")
        case .opening: values = ("Opening…", "正在打开…", "開いています…", "여는 중…")
        case .previous: values = ("Previous page", "上一页", "前のページ", "이전 페이지")
        case .next: values = ("Next page", "下一页", "次のページ", "다음 페이지")
        case .textPage: values = ("Text page", "文本页码", "テキストのページ", "텍스트 페이지")
        case .smallerType: values = ("Smaller type", "缩小字号", "文字を小さく", "글자 작게")
        case .largerType: values = ("Larger type", "放大字号", "文字を大きく", "글자 크게")
        case .stop: values = ("Stop", "停止", "停止", "중지")
        case .listen: values = ("Listen", "朗读", "読み上げ", "듣기")
        case .context: values = ("Context", "阅读上下文", "読書コンテキスト", "읽기 문맥")
        case .capturedPosition: values = ("Captured reading position", "已捕获的阅读位置", "取得した読書位置", "저장된 읽기 위치")
        case .visibleOffset: values = ("Visible UTF-16 offset", "可见 UTF-16 偏移", "表示範囲の UTF-16 位置", "표시 범위 UTF-16 위치")
        case .localPreparation: values = ("Opening this panel does not contact a model. Preparation stays on this device.", "打开此面板不会调用模型。请求仅在本机准备。", "このパネルを開いてもモデルには接続しません。準備は端末内で行います。", "이 패널을 열어도 모델에 연결하지 않습니다. 요청은 기기에서만 준비됩니다.")
        case .readingMethod: values = ("Shared reading method", "共享阅读方法", "共有の読書メソッド", "공유 읽기 방식")
        case .skill: values = ("Skill", "技能", "スキル", "스킬")
        case .question: values = ("Question", "问题", "質問", "질문")
        case .prepare: values = ("Prepare request locally", "在本机准备请求", "端末内でリクエストを準備", "기기에서 요청 준비")
        case .sourceOnly: values = ("Source-only build", "仅源码构建", "ソースのみのビルド", "소스 전용 빌드")
        case .bridgeUnavailable: values = ("Shared reading skills require InkflowNativeSharedCore and InkflowCore.xcframework. See ios-native/README.md.", "共享阅读技能需要 InkflowNativeSharedCore 和 InkflowCore.xcframework。详见 ios-native/README.md。", "共有スキルには InkflowNativeSharedCore と InkflowCore.xcframework が必要です。ios-native/README.md を参照してください。", "공유 스킬에는 InkflowNativeSharedCore와 InkflowCore.xcframework가 필요합니다. ios-native/README.md를 참고하세요.")
        case .prepared: values = ("Prepared request · not sent", "已准备请求 · 未发送", "準備済みリクエスト・未送信", "준비된 요청 · 전송 안 됨")
        case .readingContext: values = ("Reading context", "阅读上下文", "読書コンテキスト", "읽기 문맥")
        case .unsupported: values = ("This app supports TXT and PDF files.", "此应用支持 TXT 和 PDF 文件。", "TXT と PDF ファイルに対応しています。", "TXT 및 PDF 파일을 지원합니다.")
        case .tooLarge: values = ("Choose a file smaller than 64 MB.", "请选择小于 64 MB 的文件。", "64 MB 未満のファイルを選んでください。", "64 MB 미만의 파일을 선택하세요.")
        case .invalidText: values = ("TXT files must use UTF-8 or BOM-marked UTF-16 encoding.", "TXT 文件须使用 UTF-8 或带 BOM 的 UTF-16 编码。", "TXT は UTF-8 または BOM 付き UTF-16 が必要です。", "TXT는 UTF-8 또는 BOM이 있는 UTF-16 인코딩이어야 합니다.")
        case .invalidPDF: values = ("The PDF is empty, damaged, or password protected.", "PDF 为空、已损坏或受密码保护。", "PDF が空、破損、またはパスワードで保護されています。", "PDF가 비어 있거나 손상되었거나 암호로 보호되어 있습니다.")
        case .saveLibraryError: values = ("Could not save the library", "无法保存书架", "ライブラリを保存できませんでした", "서재를 저장할 수 없습니다")
        case .damagedIndex: values = ("The library index is damaged or unreadable. Its files have been preserved.", "书库索引损坏或无法读取，原有文件已保留。", "ライブラリの索引が破損しているか読み込めません。元のファイルは保持されています。", "서재 색인이 손상되었거나 읽을 수 없습니다. 기존 파일은 보존되었습니다.")
        case .missingBook: values = ("This book is unavailable. Import the original file again to restore a missing copy.", "此书不可用。可重新导入原文件以恢复缺失的副本。", "この本は利用できません。元のファイルを再度読み込むと、失われたコピーを復元できます。", "이 책을 사용할 수 없습니다. 원본 파일을 다시 가져오면 누락된 사본을 복원할 수 있습니다.")
        case .importResults: values = ("Import results", "导入结果", "読み込み結果", "가져오기 결과")
        case .imported: values = ("Imported", "已导入", "読み込み済み", "가져옴")
        case .alreadyImported: values = ("Already in Library", "已在书架中", "ライブラリに登録済み", "서재에 이미 있음")
        case .restoredFile: values = ("Local file restored", "本地文件已恢复", "端末のファイルを復元しました", "기기 파일 복원됨")
        case .importFailed: values = ("Import failed", "导入失败", "読み込みに失敗しました", "가져오기 실패")
        case .dismissResults: values = ("Dismiss results", "收起结果", "結果を閉じる", "결과 닫기")
        case .jumpToPage: values = ("Go to page", "跳转到页", "ページへ移動", "페이지로 이동")
        case .pageNumber: values = ("Page number", "页码", "ページ番号", "페이지 번호")
        case .page: values = ("Page", "页", "ページ", "페이지")
        case .retry: values = ("Try again", "重试", "再試行", "다시 시도")
        case .defaultQuestion: values = ("Explain the passage I have read.", "请解释我已读的这段内容。", "読んだ箇所を説明してください。", "읽은 구절을 설명해 주세요.")
        case .loadLibraryError: values = ("Could not load the library", "无法加载书架", "ライブラリを読み込めませんでした", "서재를 불러올 수 없습니다")
        }
        switch language { case .en: return values.0; case .zhHans: return values.1; case .ja: return values.2; case .ko: return values.3 }
    }
}

extension HomeStyle {
    var title: InterfaceText { switch self { case .classic: return .classic; case .wallpaper: return .wallpaper; case .minimal: return .minimal; case .eink: return .eink } }
}
extension AppTheme {
    var title: InterfaceText { switch self { case .system: return .system; case .light: return .light; case .dark: return .dark } }
}
extension LanguageChoice {
    func title(_ language: InterfaceLanguage) -> String {
        switch self { case .automatic: return InterfaceText.automatic.text(language); case .en: return "English"; case .zhHans: return "简体中文"; case .ja: return "日本語"; case .ko: return "한국어" }
    }
}
