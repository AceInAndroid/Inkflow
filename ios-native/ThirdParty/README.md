ZIPFoundation 0.9.21 — MIT

Upstream: https://github.com/weichsel/ZIPFoundation
Pinned revision: e7048f0569f0ba37df26f8357f560b9d25e9a284
The complete upstream copyright and license are retained in ZIPFoundation-LICENSE.txt.
The Xcode project pins an exact version and commits Package.resolved. The package
includes its upstream Apple-platform privacy manifest resource through SwiftPM.

The upstream MIT encrypted-archive test fixture
`Tests/ZIPFoundationTests/Resources/testExtractEncryptedArchiveErrorConditions.zip`
is embedded as base64 in EpubTests.swift to exercise actual encryption rejection.
It is upstream test data, not user book content. The complete notice is bundled
with the app as ZIPFoundation-LICENSE.txt.
