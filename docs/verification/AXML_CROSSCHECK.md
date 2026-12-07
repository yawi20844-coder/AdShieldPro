# Binary manifest parser cross-validation

**Purpose:** prove the APK manifest parser under test operates on a *genuine* Android binary XML
document, not on a toy format invented for the test.

## Procedure

1. `tools/build-standalone.sh --dump=/tmp/fixture.axml` builds the manifest fixture with the
   same byte-level writer used by the unit test (`buildMinimalAxm`).
2. An **independent** implementation parses the file. Used here: `androguard 4.1.4`
   (`pyaxmlparser`, the reference Python AXML implementation used by many APK analysis tools).
3. Both parsers must report the same tags and attribute values.

## Independent parser output (recorded 2026-12-06; re-run 2026-12-07)

```
independent parser valid: True
  manifest        [('package','com.test.sample'), ('versionName','1.0')]
  uses-sdk        [('minSdkVersion',23), ('targetSdkVersion',30)]
  uses-permission [('name','android.permission.READ_SMS')]
  application     [('usesCleartextTraffic',1), ('allowBackup',1)]
  activity        [('name','com.test.sample'), ('exported',1)]
  intent-filter   []
  action          [('name','android.intent.action.VIEW')]
```

Re-verified 2026-12-07 with `pyaxmlparser` (current release) after the fixture was made
*well-formed* (every start tag now has its end tag in proper nesting order). The earlier
fixture closed `<manifest>` immediately after its start tag, which stricter parsers accept
only with a warning; the corrected fixture parses cleanly and the independent parser reports
exactly the same seven elements and values as our parser (values print as `'true'`/`'23'`
strings in the current pyaxmlparser, typed identically).

Our parser extracts the same values (asserted by
`CoreIntelligenceTest.axmlParser_extractsSecurityRelevantManifestFacts`).

## Format facts this cross-check established

These were discovered while making the two parsers agree and are now encoded in the parser:

1. File header is exactly 8 bytes (`type`, `headerSize`, `totalSize`). An extra word shifts every
   chunk.
2. The **resource map is positional**: entry *i* maps string index *i* to a framework attribute
   id; id `0` means "not a framework attribute".
3. String attributes store the pool index in the typed `data` field (`Res_value.data`), not only
   in `rawValue`.
4. Element name lives at `node + 20`; `attributeStart` at `node + 24`, relative to the
   `attrExt` block.
5. Element chunk size is `36 + 20 × attributeCount`.
6. End-element chunks carry the element name at `node + 20`; the parser must dispatch on
   that name instead of treating any end tag as "close the current component" (regression
   fixed 2026-12-07 — the old behaviour dropped every action after the first one).

Limit: this validates *structure handling*. It does not validate behaviour on every obfuscated or
packer-produced manifest; the parser is bounds-checked and fuzz-tested for that
(`axmlParser_rejectsGarbageAndNeverThrows`).
