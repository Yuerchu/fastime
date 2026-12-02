import assert from 'node:assert/strict'
import { mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { describe, it } from 'node:test'

import {
  expandSandhiAndBaseReadings,
  loadSyllableSet,
  normalizeSyllable,
  openDb,
  parseRimeDictYaml,
  tryDeterministicCoded,
  tryDeterministicUncoded,
  validateCharTones,
  validateCodedWordReadings,
  validateUncodedWordReadings,
} from './ime-tone-annotate.mjs'

describe('ime-tone-annotate', () => {
  const syllableSet = loadSyllableSet()

  const charToneMap = new Map([
    ['测\tce', [4]],
    ['试\tshi', [4]],
    ['你\tni', [3]],
    ['好\thao', [3, 4]],
    ['爱\tai', [4]],
    ['不\tbu', [4]],
    ['是\tshi', [4]],
    ['一\tyi', [1]],
    ['个\tge', [4, 5]],
    ['天\ttian', [1]],
    ['知\tzhi', [1]],
    ['道\tdao', [4]],
    ['银\tyin', [2]],
    ['行\thang', [2, 4]],
    ['行\txing', [2]],
    ['展\tzhan', [3]],
    ['览\tlan', [3]],
    ['馆\tguan', [3]],
    ['绿\tlv', [4]],
    ['茶\tcha', [2]],
    ['蹲\tdun', [1]],
  ])

  const charAllReadingsMap = new Map([
    ['测', [{ syllable: 'ce', tone: 4 }]],
    ['试', [{ syllable: 'shi', tone: 4 }]],
    [
      '行',
      [
        { syllable: 'xing', tone: 2 },
        { syllable: 'hang', tone: 2 },
      ],
    ],
    ['银', [{ syllable: 'yin', tone: 2 }]],
  ])

  it('normalizes syllables consistently with Rust', () => {
    assert.equal(normalizeSyllable('lü'), 'lv')
    assert.equal(normalizeSyllable('u:'), 'v')
    assert.equal(normalizeSyllable('lue'), 'lve')
    assert.equal(normalizeSyllable('nue'), 'nve')
    assert.ok(syllableSet.has('dun'))
    assert.ok(syllableSet.has('lve'))
  })

  it('parses coded and uncoded Rime .dict.yaml files', () => {
    const coded = parseRimeDictYaml(`---
name: sample
columns:
  - text
  - code
  - weight
...
# comment
你好\tni hao\t50000
Hello\thello\t1000
绿茶\tlü cha\t200
`)
    assert.equal(coded.hasCode, true)
    assert.equal(coded.rows.length, 2)
    assert.deepEqual(coded.rows[0], { text: '你好', code: 'ni hao', weight: 50000 })
    assert.deepEqual(coded.rows[1], { text: '绿茶', code: 'lv cha', weight: 200 })

    const uncoded = parseRimeDictYaml(`---
name: tencent
columns: [text, weight]
...
银行\t88888
测试\t12345
`)
    assert.equal(uncoded.hasCode, false)
    assert.equal(uncoded.rows.length, 2)
    assert.deepEqual(uncoded.rows[0], { text: '银行', code: null, weight: 88888 })
  })

  it('routes unambiguous words and 2-char sandhi to deterministic path, polyphones/3-char sandhi to LLM', () => {
    assert.equal(tryDeterministicCoded('测试', 'ce shi', charToneMap), '44')
    assert.equal(tryDeterministicCoded('绿茶', 'lv cha', charToneMap), '42')
    // 2-char deterministic sandhi (no polyphone, no neutral tail)
    assert.equal(tryDeterministicCoded('不是', 'bu shi', charToneMap), '24')
    assert.equal(tryDeterministicCoded('一天', 'yi tian', charToneMap), '41')
    // Polyphone on same syllable -> must go to LLM
    assert.equal(tryDeterministicCoded('爱好', 'ai hao', charToneMap), null)
    // 3rd-tone sandhi on 3-char word depends on prosodic grouping -> must go to LLM
    assert.equal(tryDeterministicCoded('展览馆', 'zhan lan guan', charToneMap), null)
    // Neutral-prone char at tail (道 in 知道) -> must go to LLM
    assert.equal(tryDeterministicCoded('知道', 'zhi dao', charToneMap), null)

    // Uncoded deterministic vs polyphone
    assert.equal(tryDeterministicUncoded('测试', charAllReadingsMap), 'ce4 shi4')
    assert.equal(tryDeterministicUncoded('银行', charAllReadingsMap), null)
  })

  it('keeps spoken sandhi primary and adds base-tone dual entry', () => {
    assert.deepEqual(expandSandhiAndBaseReadings('不是', 'bu shi', ['24'], charToneMap, true), ['24', '44'])
    assert.deepEqual(expandSandhiAndBaseReadings('一个', 'yi ge', ['24'], charToneMap, true), ['24', '14'])
    assert.deepEqual(expandSandhiAndBaseReadings('你好', 'ni hao', ['23'], charToneMap, true), ['23', '33'])
    assert.deepEqual(expandSandhiAndBaseReadings('知道', 'zhi dao', ['15'], charToneMap, true), ['15', '14'])
    // If model emitted base tone 44 for 不是, spoken sandhi 24 is promoted first
    assert.deepEqual(expandSandhiAndBaseReadings('不是', 'bu shi', ['44'], charToneMap, true), ['24', '44'])
    // Dual disabled keeps only primary
    assert.deepEqual(expandSandhiAndBaseReadings('不是', 'bu shi', ['24'], charToneMap, false), ['24'])
  })

  it('validates char tones, coded words (including sandhi chains), and uncoded words', () => {
    assert.deepEqual(validateCharTones([3, 4, 3]), [3, 4])
    assert.equal(validateCharTones([0]), null)
    assert.equal(validateCharTones([]), null)

    assert.deepEqual(validateCodedWordReadings('不是', 'bu shi', '24', charToneMap), ['24'])
    assert.deepEqual(validateCodedWordReadings('爱好', 'ai hao', '44', charToneMap), ['44'])
    assert.deepEqual(validateCodedWordReadings('展览馆', 'zhan lan guan', '223', charToneMap), ['223'])
    assert.deepEqual(validateCodedWordReadings('东西', 'dong xi', ['15', '11'], new Map()), ['15', '11'])
    // Reject tone not in charToneMap (好/hao cannot be tone 1)
    assert.equal(validateCodedWordReadings('爱好', 'ai hao', '41', charToneMap), null)
    // Reject wrong length
    assert.equal(validateCodedWordReadings('爱好', 'ai hao', '4', charToneMap), null)

    assert.deepEqual(validateUncodedWordReadings('银行', 'yin2 hang2', syllableSet), ['yin2 hang2'])
    assert.deepEqual(validateUncodedWordReadings('绿茶', 'lü4 cha2', syllableSet), ['lv4 cha2'])
    assert.equal(validateUncodedWordReadings('银行', 'yin2 zzz2', syllableSet), null)
  })

  it('initializes SQLite checkpoint cleanly', () => {
    const dir = mkdtempSync(join(tmpdir(), 'meridian-tone-test-'))
    try {
      const db = openDb(join(dir, 'tones.sqlite'))
      db.prepare(`INSERT INTO char_tones (ch, syllable, weight, tones_json, status) VALUES ('蹲', 'dun', 1000, '[1]', 'done')`).run()
      const row = db.prepare(`SELECT tones_json FROM char_tones WHERE ch = '蹲'`).get()
      assert.equal(row.tones_json, '[1]')
      db.close()
    } finally {
      rmSync(dir, { recursive: true, force: true })
    }
  })
})
