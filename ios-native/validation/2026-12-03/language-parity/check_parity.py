"""Check the explicit region/zone contract across Kotlin and Swift without dependencies."""
from pathlib import Path
import hashlib
import json
import re

root = Path(__file__).resolve().parents[4]
kotlin_path = root / 'android/core/src/commonMain/kotlin/com/aceinandroid/inkflow/core/localization/AppLanguageResolver.kt'
swift_path = root / 'ios-native/InkflowNative/AppPreferences.swift'
kotlin, swift = kotlin_path.read_text(), swift_path.read_text()

def strings(text):
    return re.findall(r'"([^"\n]*)"', text)

def kotlin_set(name):
    match = re.search(r'private val ' + name + r' = setOf\((.*?)\n    \)', kotlin, re.S)
    assert match, name
    return strings(match[1])

def swift_cases(text):
    result = {}
    for match in re.finditer(r'case\s+(.*?): return \.(\w+)', text, re.S):
        for key in strings(match[1]):
            assert key not in result, key
            result[key] = match[2]
    return result

swift_zone_section = swift.split('switch timeZone.trimmingCharacters', 1)[1].split('default: break', 1)[0]
swift_zones = swift_cases(swift_zone_section)
kotlin_zones = {zone: language for name, language in [('chineseZones', 'zhHans'), ('englishZones', 'en')]
                for zone in kotlin_set(name)}
for language, zones in [('ja', ['asia/tokyo', 'japan']), ('ko', ['asia/seoul', 'rok'])]:
    for zone in zones:
        assert f'"{zone}"' in kotlin.split('private fun zoneLanguage', 1)[1].split('else -> null', 1)[0]
        kotlin_zones[zone] = language
assert len(kotlin_zones) == 138, len(kotlin_zones)
assert swift_zones == kotlin_zones, {'missing': sorted(set(kotlin_zones) - set(swift_zones)),
                                   'extra': sorted(set(swift_zones) - set(kotlin_zones)),
                                   'different': sorted(k for k in swift_zones.keys() & kotlin_zones.keys()
                                                       if swift_zones[k] != kotlin_zones[k])}

kotlin_regions = {}
names = {'SIMPLIFIED_CHINESE': 'zhHans', 'ENGLISH': 'en', 'JAPANESE': 'ja', 'KOREAN': 'ko'}
region_section = kotlin.split('private fun regionLanguage', 1)[1].split('else -> null', 1)[0]
for match in re.finditer(r'((?:"[^"\n]+"\s*,?\s*)+) -> AppLanguage\.(\w+)', region_section):
    for region in strings(match[1]):
        assert region not in kotlin_regions
        kotlin_regions[region] = names[match[2]]
swift_regions = swift_cases(swift.split('switch region?', 1)[1].split('default: break', 1)[0])
assert len(kotlin_regions) == 12, len(kotlin_regions)
assert swift_regions == kotlin_regions
print(json.dumps({'regionMappings': len(kotlin_regions), 'zoneMappings': len(kotlin_zones),
                  'zoneCounts': {lang: list(kotlin_zones.values()).count(lang) for lang in ['zhHans', 'ja', 'ko', 'en']},
                  'mappingDifference': 0,
                  'sourceSha256': {str(path.relative_to(root)): hashlib.sha256(path.read_bytes()).hexdigest()
                                   for path in [kotlin_path, swift_path]}}, indent=2))
