#!/usr/bin/env node
/**
 * DeepSeek batch tone-annotation pipeline for Meridian IME (.mdict v3).
 *
 * Zero external dependencies (requires Node >= 22.5 / 24+ with built-in fetch + node:sqlite).
 *
 * Pipeline:
 *   1. fetch-rime-ice : download rime-ice archive from GitHub (optional if already local)
 *   2. chars          : annotate 8105.dict.yaml -> per-(char, syllable) legal tones list
 *   3. verify-chars   : re-audit ONLY multi-tone char entries (eliminates cross-syllable tone leakage)
 *   4. words          : annotate base/ext/others (coded) or tencent (uncoded) with:
 *                       - deterministic fast-path for unambiguous single-tone & 2-char sandhi words (0 API cost)
 *                       - 1-batch prefix-cache warm-up + high-concurrency JSON Mode pool
 *                       - spoken sandhi as primary reading + optional dual base-tone entries
 *                       - optional --max-cny budget guard
 *   5. export         : emit Meridian .mdict v3 compatible .dict.yaml root + sub-tables
 *   6. stats          : inspect SQLite checkpoint progress, token usage, and estimated cost
 */

import { execFileSync } from 'node:child_process'
import { createWriteStream, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { basename, dirname, join, resolve } from 'node:path'
import { DatabaseSync } from 'node:sqlite'
import { Readable } from 'node:stream'
import { pipeline } from 'node:stream/promises'
import { fileURLToPath } from 'node:url'

const __dirname = dirname(fileURLToPath(import.meta.url))
const REPO_ROOT = resolve(__dirname, '..', '..')
const PINYIN_TABLE_PATH = join(REPO_ROOT, 'dict', 'src', 'syllable', 'pinyin_table.txt')

// DeepSeek official pricing (CNY per 1M tokens, off-peak / peak)
export const MODEL_PRICES = {
  'deepseek-flash': {
    offPeak: { hit: 0.02, miss: 1.0, out: 4.0 },
    peak: { hit: 0.04, miss: 2.0, out: 8.0 },
  },
  'deepseek-v4-pro': {
    offPeak: { hit: 0.15, miss: 4.5, out: 13.5 },
    peak: { hit: 0.3, miss: 9.0, out: 27.0 },
  },
}

// Grammatical particles that frequently take neutral tone (5) anywhere in a multi-char word.
export const ANYWHERE_NEUTRAL_CHARS = new Set([
  '的', '了', '吗', '呢', '吧', '啊', '着', '过', '们', '么', '嘛', '呀', '哇', '啦', '哪', '呐', '得',
  '哟', '喔', '哦', '哈', '呗', '咯', '哩', '咧', '喽', '啰',
])

// Suffix / second-syllable characters that frequently take neutral tone ONLY at the tail of a word.
export const TAIL_NEUTRAL_CHARS = new Set([
  '子', '头', '儿', '道', '友', '候', '思', '西', '方', '亮', '夫', '气', '生', '手', '面', '边',
  '里', '上', '下', '来', '去', '出', '起', '住', '掉', '见', '到', '实', '烦', '矩', '涂', '楚',
  '白', '活', '和', '暖', '净', '意', '息', '系', '神', '识', '宜', '客', '服', '户', '睛', '朵',
  '巴', '妈', '爸', '爷', '奶', '哥', '姐', '弟', '妹', '叔', '姨', '舅', '姑', '嫂', '婆', '媳',
  '妇', '娘', '娃', '孩', '伴', '居', '傅', '太', '个', '些', '样', '情', '事', '家', '人',
])

// Mirror of src-tauri/ime/dict/src/syllable/mod.rs::normalize_syllable
export function normalizeSyllable(raw) {
  let s = raw.trim().toLowerCase().replaceAll('u:', 'v').replaceAll('ü', 'v')
  if (s === 'lue') s = 'lve'
  if (s === 'nue') s = 'nve'
  return s
}

export function loadSyllableSet(tablePath = PINYIN_TABLE_PATH) {
  const text = readFileSync(tablePath, 'utf8')
  const set = new Set()
  for (const line of text.split(/\r?\n/)) {
    const t = line.trim()
    if (t) set.add(t)
  }
  return set
}

/**
 * Resolves DeepSeek API key from --api-key-file, --api-key, or DEEPSEEK_API_KEY env var.
 * Never logs or echoes the key.
 */
export function resolveApiKey(opts) {
  if (opts['api-key-file']) {
    const raw = readFileSync(opts['api-key-file'], 'utf8').trim()
    if (!raw) throw new Error(`API key file is empty: ${opts['api-key-file']}`)
    return raw.split(/\r?\n/)[0].trim()
  }
  const key = opts['api-key'] ?? process.env.DEEPSEEK_API_KEY
  if (!key) throw new Error('Provide --api-key-file <path>, --api-key, or DEEPSEEK_API_KEY env var')
  return key.trim()
}

/**
 * Parses a Rime .dict.yaml file into header metadata + data rows.
 * Supports both coded (`text\tcode[\tweight]`) and uncoded (`text\tweight`) tables like tencent.
 */
export function parseRimeDictYaml(content) {
  const clean = content.startsWith('\uFEFF') ? content.slice(1) : content
  const lines = clean.split(/\r?\n/)
  let i = 0
  const headerLines = []
  let hasHeader = false
  while (i < lines.length) {
    const t = lines[i].trim()
    if (!t || t.startsWith('#')) {
      i++
      continue
    }
    if (t === '---') {
      hasHeader = true
      i++
      while (i < lines.length && lines[i].trim() !== '...') {
        headerLines.push(lines[i])
        i++
      }
      if (i < lines.length && lines[i].trim() === '...') i++
    }
    break
  }

  let columns = ['text', 'code', 'weight']
  let name = ''
  if (hasHeader) {
    let inColumns = false
    const parsedCols = []
    for (const raw of headerLines) {
      const stripped = raw.replace(/#.*$/, '')
      const t = stripped.trim()
      if (!t) continue
      if (inColumns && t.startsWith('-')) {
        parsedCols.push(t.slice(1).trim().replace(/^["']|["']$/g, ''))
        continue
      }
      if (!raw.startsWith(' ') && !raw.startsWith('\t')) {
        inColumns = false
        const idx = t.indexOf(':')
        if (idx === -1) continue
        const key = t.slice(0, idx).trim()
        const val = t.slice(idx + 1).trim()
        if (key === 'name') name = val.replace(/^["']|["']$/g, '')
        if (key === 'columns') {
          if (val.startsWith('[') && val.endsWith(']')) {
            for (const item of val.slice(1, -1).split(',')) {
              const c = item.trim().replace(/^["']|["']$/g, '')
              if (c) parsedCols.push(c)
            }
          } else if (!val) {
            inColumns = true
          }
        }
      }
    }
    if (parsedCols.length > 0) columns = parsedCols
  }

  const textIdx = columns.indexOf('text')
  const codeIdx = columns.indexOf('code')
  const weightIdx = columns.indexOf('weight')
  const rows = []

  for (; i < lines.length; i++) {
    const line = lines[i]
    const trimmed = line.trim()
    if (!trimmed || trimmed.startsWith('#')) continue
    const parts = line.split('\t')
    const text = textIdx >= 0 ? (parts[textIdx] ?? '').trim() : ''
    if (!text) continue
    // Skip pure ASCII (Latin words belong in melt_eng, not Chinese toned tables)
    if (/^[\x00-\x7F]+$/.test(text)) continue
    let code = null
    if (codeIdx >= 0 && parts[codeIdx] !== undefined) {
      const rawCode = parts[codeIdx].trim()
      if (rawCode) {
        const toks = rawCode
          .split(/\s+/)
          .map((tok) => normalizeSyllable(tok.replace(/[1-5]$/, '')))
          .filter(Boolean)
        code = toks.join(' ')
      }
    }
    let weight = 1
    if (weightIdx >= 0 && parts[weightIdx] !== undefined && parts[weightIdx].trim() !== '') {
      const parsed = Number.parseFloat(parts[weightIdx].trim())
      if (Number.isFinite(parsed) && parsed >= 0) {
        weight = Math.min(0xffffffff, Math.round(parsed))
      }
    }
    rows.push({ text, code, weight })
  }

  return { name, columns, hasCode: codeIdx >= 0, rows }
}

/**
 * Opens or initializes the SQLite checkpoint database.
 */
export function openDb(dbPath) {
  mkdirSync(dirname(dbPath), { recursive: true })
  const db = new DatabaseSync(dbPath)
  db.exec(`
    PRAGMA journal_mode = WAL;
    PRAGMA synchronous = NORMAL;

    CREATE TABLE IF NOT EXISTS char_tones (
      ch TEXT NOT NULL,
      syllable TEXT NOT NULL,
      weight INTEGER NOT NULL DEFAULT 1,
      tones_json TEXT,              -- e.g. "[3,4]" ordered by frequency
      status TEXT NOT NULL DEFAULT 'pending', -- pending | done | failed
      retries INTEGER NOT NULL DEFAULT 0,
      error TEXT,
      PRIMARY KEY (ch, syllable)
    );

    CREATE TABLE IF NOT EXISTS word_tones (
      text TEXT NOT NULL,
      code TEXT NOT NULL,           -- toneless spaced pinyin, or "" for uncoded tables
      source TEXT NOT NULL,         -- e.g. "base", "ext", "tencent"
      weight INTEGER NOT NULL DEFAULT 1,
      readings_json TEXT,           -- coded: ["24","44"]; uncoded: ["yin2 hang2"]
      method TEXT,                  -- deterministic | llm | fallback
      status TEXT NOT NULL DEFAULT 'pending', -- pending | done | failed
      retries INTEGER NOT NULL DEFAULT 0,
      error TEXT,
      PRIMARY KEY (text, code)
    );

    CREATE TABLE IF NOT EXISTS usage_log (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      ts INTEGER NOT NULL,
      stage TEXT NOT NULL,
      model TEXT NOT NULL,
      batch_size INTEGER NOT NULL,
      prompt_tokens INTEGER NOT NULL,
      cache_hit_tokens INTEGER NOT NULL,
      cache_miss_tokens INTEGER NOT NULL,
      completion_tokens INTEGER NOT NULL
    );
  `)
  return db
}

/**
 * Checks whether a coded word can be annotated deterministically from the Stage 1 char table:
 * - Every character has a unique legal tone for its syllable in char_tones
 * - No grammatical neutral-prone particle anywhere, no tail neutral-prone suffix, no AA reduplication
 * - Deterministic 2-char sandhi IS supported (e.g. 不是->24, 一定->24, 一天->41, 管理->23), while
 *   3+ char words with 一/不 or 3-3 sandhi still go to LLM because prosodic grouping matters (e.g. 展览馆 223 vs 纸老虎 323).
 */
export function tryDeterministicCoded(text, code, charToneMap) {
  const chars = [...text]
  const syllables = code.split(' ')
  if (chars.length !== syllables.length || chars.length === 0) return null

  const tones = []
  for (let i = 0; i < chars.length; i++) {
    const ch = chars[i]
    const syl = syllables[i]
    if (chars.length > 1 && ANYWHERE_NEUTRAL_CHARS.has(ch)) return null
    if (chars.length >= 2 && i === chars.length - 1 && TAIL_NEUTRAL_CHARS.has(ch)) return null
    if (i > 0 && chars[i] === chars[i - 1]) return null // AA reduplication often has neutral 2nd char
    if (chars.length > 2 && (ch === '一' || ch === '不')) return null
    const candidates = charToneMap.get(`${ch}\t${syl}`)
    if (!candidates || candidates.length !== 1) return null
    tones.push(candidates[0])
  }

  // Handle 2-char deterministic sandhi directly (export will emit spoken sandhi + base tone dual)
  if (chars.length === 2) {
    if (chars[0] === '一' && syllables[0] === 'yi') {
      tones[0] = tones[1] === 4 ? 2 : tones[1] >= 1 && tones[1] <= 3 ? 4 : 1
      return tones.join('')
    }
    if (chars[0] === '不' && syllables[0] === 'bu') {
      tones[0] = tones[1] === 4 ? 2 : 4
      return tones.join('')
    }
    if (chars[1] === '一' || chars[1] === '不') {
      // e.g. 第一 (41), 统一 (31) — final 一/不 keeps citation tone
      return tones.join('')
    }
    if (tones[0] === 3 && tones[1] === 3) {
      tones[0] = 2
      return tones.join('')
    }
    return tones.join('')
  }

  // For 3+ chars, any adjacent 3-3 chain depends on prosodic phrase structure -> send to LLM
  for (let i = 0; i + 1 < tones.length; i++) {
    if (tones[i] === 3 && tones[i + 1] === 3) return null
  }
  return tones.join('')
}

/**
 * Checks whether an uncoded word (like tencent.dict.yaml) can be annotated deterministically.
 */
export function tryDeterministicUncoded(text, charAllReadingsMap) {
  const chars = [...text]
  if (chars.length === 0) return null
  const syls = []
  const tones = []
  for (let i = 0; i < chars.length; i++) {
    const ch = chars[i]
    if (chars.length > 1 && ANYWHERE_NEUTRAL_CHARS.has(ch)) return null
    if (chars.length >= 2 && i === chars.length - 1 && TAIL_NEUTRAL_CHARS.has(ch)) return null
    if (i > 0 && chars[i] === chars[i - 1]) return null
    if (chars.length > 2 && (ch === '一' || ch === '不')) return null
    const list = charAllReadingsMap.get(ch)
    if (!list || list.length !== 1) return null
    syls.push(list[0].syllable)
    tones.push(list[0].tone)
  }
  if (chars.length === 2) {
    if (chars[0] === '一' && syls[0] === 'yi') {
      tones[0] = tones[1] === 4 ? 2 : tones[1] >= 1 && tones[1] <= 3 ? 4 : 1
    } else if (chars[0] === '不' && syls[0] === 'bu') {
      tones[0] = tones[1] === 4 ? 2 : 4
    } else if (tones[0] === 3 && tones[1] === 3) {
      tones[0] = 2
    }
    return syls.map((s, idx) => `${s}${tones[idx]}`).join(' ')
  }
  for (let i = 0; i + 1 < tones.length; i++) {
    if (tones[i] === 3 && tones[i + 1] === 3) return null
  }
  return syls.map((s, idx) => `${s}${tones[idx]}`).join(' ')
}

/**
 * Given a coded word's spoken reading(s) (e.g. ["24"] for 不是), optionally adds the
 * citation/base-tone dual reading (e.g. "44") when sandhi or neutral tone occurred,
 * so BOTH spoken-sandhi typists and citation-tone typists match.
 */
export function expandSandhiAndBaseReadings(text, code, readings, charToneMap, enableDual = true) {
  const result = []
  const seen = new Set()
  const push = (r) => {
    if (!seen.has(r)) {
      seen.add(r)
      result.push(r)
    }
  }
  for (const r of readings) push(r)
  if (!enableDual || readings.length === 0) return result

  const chars = [...text]
  const syllables = code.split(' ')
  if (chars.length !== syllables.length) return result

  const primary = readings[0]
  if (primary.length !== chars.length) return result

  const baseDigits = [...primary]
  let changed = false
  for (let i = 0; i < chars.length; i++) {
    const ch = chars[i]
    const syl = syllables[i]
    const d = Number(primary[i])
    const nextD = i + 1 < chars.length ? Number(primary[i + 1]) : 0

    if (ch === '一' && syl === 'yi' && (d === 2 || d === 4)) {
      baseDigits[i] = '1'
      changed = true
    } else if (ch === '不' && syl === 'bu' && d === 2 && nextD === 4) {
      baseDigits[i] = '4'
      changed = true
    } else if (d === 2 && (nextD === 3 || (i + 1 < chars.length && charToneMap.get(`${chars[i + 1]}\t${syllables[i + 1]}`)?.includes(3)))) {
      const legal = charToneMap.get(`${ch}\t${syl}`)
      if (legal && legal.includes(3) && !legal.includes(2)) {
        baseDigits[i] = '3'
        changed = true
      }
    } else if (d === 5 && i > 0) {
      const legal = charToneMap.get(`${ch}\t${syl}`)
      if (legal && legal.length > 0 && legal[0] >= 1 && legal[0] <= 4) {
        baseDigits[i] = String(legal[0])
        changed = true
      }
    }
  }
  if (changed) push(baseDigits.join(''))

  // Conversely, if model emitted citation tone (e.g. 44 for 不是 or 33 for 你好), promote spoken sandhi first!
  const sandhiDigits = [...primary]
  let sandhiChanged = false
  for (let i = 0; i < chars.length; i++) {
    const ch = chars[i]
    const syl = syllables[i]
    const d = Number(primary[i])
    const nextD = i + 1 < chars.length ? Number(primary[i + 1]) : 0
    if (ch === '一' && syl === 'yi' && d === 1 && i + 1 < chars.length) {
      if (nextD === 4) {
        sandhiDigits[i] = '2'
        sandhiChanged = true
      } else if (nextD >= 1 && nextD <= 3) {
        sandhiDigits[i] = '4'
        sandhiChanged = true
      }
    } else if (ch === '不' && syl === 'bu' && d === 4 && nextD === 4) {
      sandhiDigits[i] = '2'
      sandhiChanged = true
    } else if (d === 3 && nextD === 3) {
      sandhiDigits[i] = '2'
      sandhiChanged = true
    }
  }
  if (sandhiChanged) {
    const s = sandhiDigits.join('')
    if (!seen.has(s)) {
      return [s, ...result]
    }
  }

  return result
}

export function validateCharTones(val) {
  const arr = Array.isArray(val) ? val : typeof val === 'string' ? [...val].map(Number) : typeof val === 'number' ? [val] : null
  if (!arr || arr.length === 0 || arr.length > 5) return null
  const out = []
  for (const x of arr) {
    const n = Number(x)
    if (!Number.isInteger(n) || n < 1 || n > 5) return null
    if (!out.includes(n)) out.push(n)
  }
  return out
}

/**
 * Returns whether tone 5 (neutral tone) is plausible at position `i` of `chars`.
 */
const EXTRA_VALID_NEUTRAL_TAILS = new Set([
  '分', '同', '量', '响', '落', '较', '当', '腾', '嗦', '叨', '蹭', '糊',
  '欢', '务', '少', '难', '度', '是', '字', '发', '处', '诉', '尚', '腐',
  '在', '进', '叭', '置', '乎', '卜', '快', '闹', '便', '究', '拾', '算',
  '溜', '荡', '嗒', '哒', '巴', '忙', '俐', '明', '气', '轻', '趣', '然',
  '声', '时', '数', '套', '头', '外', '味', '屋', '物', '性', '眼', '应',
])

function isNeutralToneAllowed(chars, i, legal) {
  const ch = chars[i]
  if (legal && legal.includes(5)) return true
  if (ANYWHERE_NEUTRAL_CHARS.has(ch)) return true
  // Middle/trailing 不/一 in potential complements & A-一-A / A-不-A (对不起, 差不多, 看一看)
  if (i > 0 && (ch === '不' || ch === '一')) return true
  if (i > 0 && (TAIL_NEUTRAL_CHARS.has(ch) || EXTRA_VALID_NEUTRAL_TAILS.has(ch))) return true
  if (i > 0 && chars[i] === chars[i - 1]) return true
  return false
}

/**
 * Validates coded word reading(s) returned by DeepSeek.
 * Accepts full space-separated toned pinyin (e.g. "ai4 hao4", preferred — prevents BPE digit drift)
 * OR legacy pure tone-digit strings ("44"). Returns normalized pure tone-digit strings (e.g. ["44"]).
 */
export function validateCodedWordReadings(text, code, val, charToneMap) {
  const chars = [...text]
  const syllables = code.split(' ')
  const rawList = Array.isArray(val) ? val : typeof val === 'string' || typeof val === 'number' ? [String(val)] : null
  if (!rawList || rawList.length === 0 || rawList.length > 3) return null

  const valid = []
  for (const item of rawList) {
    const raw = String(item).trim()
    let s = ''
    if (/^[1-5]+$/.test(raw)) {
      if (raw.length !== syllables.length) return null
      s = raw
    } else {
      const toks = raw.split(/\s+/).filter(Boolean)
      if (toks.length !== syllables.length) return null
      const digits = []
      for (let i = 0; i < toks.length; i++) {
        const m = /^([a-zü:]+)([1-5])$/i.exec(toks[i])
        if (!m) return null
        if (normalizeSyllable(m[1]) !== syllables[i]) return null
        digits.push(m[2])
      }
      s = digits.join('')
    }

    if (chars.length === syllables.length) {
      for (let i = 0; i < chars.length; i++) {
        const ch = chars[i]
        const syl = syllables[i]
        const d = Number(s[i])
        const nextD = i + 1 < chars.length ? Number(s[i + 1]) : 0
        const legal = charToneMap.get(`${ch}\t${syl}`)
        if (d === 5) {
          if (!isNeutralToneAllowed(chars, i, legal)) return null
          continue
        }
        if (ch === '一' && syl === 'yi' && (d === 1 || d === 2 || d === 4)) continue
        if (ch === '不' && syl === 'bu' && (d === 4 || d === 2)) continue
        if (legal && legal.length > 0) {
          if (legal.includes(d)) continue
          const nextCh = i + 1 < chars.length ? chars[i + 1] : null
          const nextSyl = i + 1 < syllables.length ? syllables[i + 1] : null
          const nextLegal = nextCh && nextSyl ? charToneMap.get(`${nextCh}\t${nextSyl}`) : null
          const nextIsThird = nextD === 3 || Boolean(nextLegal && nextLegal.includes(3))
          if (d === 2 && nextIsThird && legal.includes(3)) continue
          return null
        }
      }
    }
    if (!valid.includes(s)) valid.push(s)
  }
  return valid
}

export function validateUncodedWordReadings(text, val, syllableSet) {
  const chars = [...text]
  const rawList = Array.isArray(val) ? val : typeof val === 'string' ? [val] : null
  if (!rawList || rawList.length === 0 || rawList.length > 3) return null

  const valid = []
  for (const item of rawList) {
    const toks = String(item).trim().split(/\s+/).filter(Boolean)
    if (toks.length !== chars.length) return null
    const normalized = []
    for (const tok of toks) {
      const m = /^([a-zü:]+)([1-5])$/i.exec(tok)
      if (!m) return null
      const base = normalizeSyllable(m[1])
      if (!syllableSet.has(base)) return null
      normalized.push(`${base}${m[2]}`)
    }
    const joined = normalized.join(' ')
    if (!valid.includes(joined)) valid.push(joined)
  }
  return valid
}

// ── Prompts (stable prefix for DeepSeek Prefix Cache) ────────────────────────

const SYSTEM_PROMPT_CHARS = `你是现代汉语普通话正音与辞书专家。
任务：给定若干行 "编号|汉字|无调拼音"，请返回每个汉字在【指定这一个无调拼音】下，在现代汉语普通话中的所有合法常用声调（按常用度从高到低排列）。

核心规则（必须严格遵守）：
1. 声调数字：1=阴平，2=阳平，3=上声，4=去声，5=轻声。
2. 严禁把该汉字在【其他拼音】下的声调串入当前拼音！
   - 例如：度|du 只有 [4]（不要混入 duo2 的 2）；重|zhong 只有 [4]（不要混入 chong2 的 2）；着|zhe 只有 [5]（不要混入 zhao1/zhao2/zhuo2）；都|dou 只有 [1]（不要混入 du1）；校|xiao 只有 [4]（不要混入 jiao4）；省|sheng 只有 [3]（不要混入 xing3）；乐|le 只有 [4]；么|me 只有 [5]。
3. 只有在该汉字在【同一个无调拼音】下确实存在多个现代汉语常用声调时才返回多个，例如：好|hao -> [3,4]，为|wei -> [4,2]，发|fa -> [1,4]，看|kan -> [4,1]，中|zhong -> [1,4]，分|fen -> [1,4]，数|shu -> [4,3]，处|chu -> [4,3]，只|zhi -> [3,1]，少|shao -> [3,4]，应|ying -> [1,4]，当|dang -> [1,4]。
4. 仅列出现代汉语常用读音，极罕见单义古音/生僻地名音（如 南|nan 不含1，上|shang 不含3，化|hua 不含1，可|ke 不含4，合|he 不含3）不要列入。
5. 必须严格输出合法 JSON 对象，键为输入编号字符串，值为声调数字数组。

EXAMPLE INPUT:
1|好|hao
2|度|du
3|重|zhong
4|着|zhe
5|蹲|dun

EXAMPLE JSON OUTPUT:
{"1":[3,4],"2":[4],"3":[4],"4":[5],"5":[1]}`

const SYSTEM_PROMPT_VERIFY_CHARS = `你是《现代汉语词典》（第7版）审音专家，正在严格审核一批被初筛标为“同音多调”的汉字记录。
输入格式为 "编号|汉字|指定无调拼音|初筛声调"。
初筛数据中存在大量错误，主要是把该字在【别的拼音】下的声调误混进来了，或者列入了极罕见古音/极个别专名读音。

请逐条严格核查：该汉字在【指定这一个无调拼音】下，现代汉语普通话中真正有哪些常用声调（1=阴平, 2=阳平, 3=上声, 4=去声, 5=轻声），按常用度从高到低输出数组。

重点纠错范例：
- 度|du|[4,2] -> [4]（2声属于 duo2，du 只有4声）
- 重|zhong|[4,2] -> [4]（2声属于 chong2，zhong 只有4声）
- 都|dou|[1,2] -> [1]（dou 只有1声）
- 校|xiao|[4,2] -> [4]（xiao 只有4声）
- 省|sheng|[3,1] -> [3]（sheng 只有3声）
- 着|zhe|[5,2,1,4] -> [5]（zhe 只有轻声5，其他属于 zhao/zhuo）
- 乐|le|[4,3] -> [4]
- 么|me|[5,1] -> [5]
- 南|nan|[2,1] -> [2]（南无是 na，nan 只有2声）
- 合|he|[2,3] -> [2]（he 只有2声）
- 上|shang|[4,3] -> [4]（shang3 仅用于“上声”一词，常规按 [4]）
- 可|ke|[3,4] -> [3]（ke4 仅用于“可汗”，常规按 [3]）
- 化|hua|[4,1] -> [4]（hua1 仅用于“叫化子”，常规按 [4]）
- 真正的同音异调常用字必须保留全部常用调：好|hao -> [3,4]，为|wei -> [4,2]，发|fa -> [1,4]，看|kan -> [4,1]，中|zhong -> [1,4]，分|fen -> [1,4]，数|shu -> [4,3]，处|chu -> [4,3]，少|shao -> [3,4]，种|zhong -> [3,4]，应|ying -> [1,4]，当|dang -> [1,4]，只|zhi -> [3,1]，相|xiang -> [1,4]，量|liang -> [4,2]，难|nan -> [2,4]，背|bei -> [4,1]，空|kong -> [1,4]，间|jian -> [1,4]，切|qie -> [1,4]，正|zheng -> [4,1]，更|geng -> [4,1]，兴|xing -> [1,4]，教|jiao -> [4,1]，倒|dao -> [3,4]，假|jia -> [3,4]，干|gan -> [1,4]，散|san -> [4,3]，曲|qu -> [1,3]，传|chuan -> [2,4]，行|hang -> [2]。
- 若单字本身常见轻声且也有实词本调（如 子|zi -> [3,5]、头|tou -> [2,5]、个|ge -> [4,5]、里|li -> [3,5]、得|de -> [5,2]），保留两者。

必须严格输出合法 JSON 对象，键为输入编号字符串，值为纠偏后的声调数字数组。不要输出任何解释文字。

EXAMPLE INPUT:
1|度|du|[4,2]
2|好|hao|[3,4]
3|着|zhe|[5,2,1,4]

EXAMPLE JSON OUTPUT:
{"1":[4],"2":[3,4],"3":[5]}`

const SYSTEM_PROMPT_WORDS_CODED = `你是现代汉语普通话正音与中文输入法词库专家。
任务：给定若干行 "词语|无调拼音"（部分行末尾附带多调字的合法声调提示），为每个词语的每个音节末尾标上声调数字（1-5）。

规则：
1. 声调数字：1=阴平，2=阳平，3=上声，4=去声，5=轻声。必须保持原无调拼音的每一个音节完全不变，只在每个音节末尾加 1-5。
2. 优先按**真实日常普通话口语读音**标注（含自然语流变调与常用轻声）：
   - "一" 在 4 声前读 2 声（一个 -> yi2 ge4、一定 -> yi2 ding4），在 1/2/3 声前读 4 声（一天 -> yi4 tian1、一起 -> yi4 qi3），序数/词尾读 1 声（第一 -> di4 yi1）。
   - "不" 在 4 声前读 2 声（不是 -> bu2 shi4、不对 -> bu2 dui4），其余读 4 声（不好 -> bu4 hao3）。
   - 双三声连读按口语变调（你好 -> ni2 hao3、可以 -> ke2 yi3）；三字三声按词组节奏（展览馆 -> zhan2 lan2 guan3）。
   - 只有真正读轻声的词才标 5（如 知道 -> zhi1 dao5、东西 -> dong1 xi5、朋友 -> peng2 you5、我们 -> wo3 men5、什么 -> shen2 me5、桌子 -> zhuo1 zi5）；普通实词和音译人名地名绝不乱标 5（如 阿姨 -> a1 yi2、阿曼 -> a1 man4、阿森纳 -> a1 sen1 na4、阿呆 -> a1 dai1）。
3. **同词同拼音的多音词** 返回字符串数组（最多 2 个，常用在前），如：东西 -> ["dong1 xi5","dong1 xi1"]、地道 -> ["di4 dao5","di4 dao4"]、大意 -> ["da4 yi5","da4 yi4"]、孙子 -> ["sun1 zi5","sun1 zi3"]。其余返回单个字符串。
4. 必须严格输出合法 JSON 对象，**键为原词语本身**，值为带调拼音字符串（或数组），不可遗漏任何词语，不要输出任何解释文字。

EXAMPLE INPUT:
不是|bu shi
爱好|ai hao|好:3,4
你好|ni hao|好:3,4
东西|dong xi
阿姨|a yi

EXAMPLE JSON OUTPUT:
{"不是":"bu2 shi4","爱好":"ai4 hao4","你好":"ni2 hao3","东西":["dong1 xi5","dong1 xi1"],"阿姨":"a1 yi2"}`

const SYSTEM_PROMPT_WORDS_UNCODED = `你是现代汉语普通话正音与中文输入法词库专家。
任务：给定若干行中文词语，为每个词语标注空格分隔的带调拼音（韵母 ü 统一写作 v，如 lv、nv、lve、nve）。

规则：
1. 声调数字 1-5 紧跟每个音节末尾（1=阴平，2=阳平，3=上声，4=去声，5=轻声），音节数必须严格等于字数。
2. 严格结合词义正确消歧多音字（如 银行 -> yin2 hang2、行走 -> xing2 zou3、重庆 -> chong2 qing4、音乐 -> yin1 yue4、会计 -> kuai4 ji4）。
3. 优先按日常普通话实际口语读音（含 一/不/双三声自然变调与常用轻声）；普通实词和音译名不乱标 5；若词语本身有两个常见不同读音（如 长大、东西、地道），返回字符串数组（最多 2 个，常用在前）。
4. 必须严格输出合法 JSON 对象，**键为原词语本身**，不可漏掉任何词语，不要输出任何解释文字。

EXAMPLE INPUT:
银行
不是
长大
绿茶

EXAMPLE JSON OUTPUT:
{"银行":"yin2 hang2","不是":"bu2 shi4","长大":["zhang3 da4","chang2 da4"],"绿茶":"lv4 cha2"}`

// ── DeepSeek API client ──────────────────────────────────────────────────────

async function callDeepSeek({ apiKey, baseUrl, model, thinking, systemPrompt, userPrompt, timeoutMs = 90_000 }) {
  const url = `${baseUrl.replace(/\/$/, '')}/chat/completions`
  const body = {
    model,
    temperature: 0,
    response_format: { type: 'json_object' },
    messages: [
      { role: 'system', content: systemPrompt },
      { role: 'user', content: userPrompt },
    ],
  }
  if (thinking === 'disabled') {
    body.thinking = { type: 'disabled' }
  } else if (thinking === 'enabled') {
    body.thinking = { type: 'enabled' }
  }

  let lastErr = null
  for (let attempt = 0; attempt < 5; attempt++) {
    const controller = new AbortController()
    const timer = setTimeout(() => controller.abort(), timeoutMs)
    try {
      const res = await fetch(url, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${apiKey}`,
        },
        body: JSON.stringify(body),
        signal: controller.signal,
      })
      clearTimeout(timer)
      if (res.status === 429 || res.status >= 500) {
        const text = await res.text().catch(() => '')
        lastErr = new Error(`HTTP ${res.status}: ${text.slice(0, 200)}`)
        const delay = Math.min(20_000, 1000 * 2 ** attempt + Math.random() * 500)
        await new Promise((r) => setTimeout(r, delay))
        continue
      }
      if (!res.ok) {
        const text = await res.text().catch(() => '')
        throw new Error(`HTTP ${res.status}: ${text.slice(0, 400)}`)
      }
      const data = await res.json()
      const content = data?.choices?.[0]?.message?.content
      if (typeof content !== 'string' || !content.trim()) {
        throw new Error('empty content in API response')
      }
      const parsed = JSON.parse(content)
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        throw new Error('API JSON response is not an object')
      }
      const usage = data.usage ?? {}
      return {
        json: parsed,
        usage: {
          prompt: usage.prompt_tokens ?? 0,
          hit: usage.prompt_cache_hit_tokens ?? 0,
          miss: usage.prompt_cache_miss_tokens ?? usage.prompt_tokens ?? 0,
          completion: usage.completion_tokens ?? 0,
        },
      }
    } catch (err) {
      clearTimeout(timer)
      lastErr = err
      if (attempt < 4) {
        const delay = Math.min(15_000, 800 * 2 ** attempt + Math.random() * 400)
        await new Promise((r) => setTimeout(r, delay))
      }
    }
  }
  throw lastErr ?? new Error('DeepSeek call failed')
}

/**
 * Runs batch 0 first to warm up DeepSeek's prefix cache, then fans out remaining batches.
 */
async function runPoolWarm(items, concurrency, worker, shouldStop = () => false) {
  if (items.length === 0) return
  await worker(items[0], 0)
  if (items.length === 1 || shouldStop()) return
  let idx = 1
  const workers = Array.from({ length: Math.min(concurrency, items.length - 1) }, async () => {
    while (idx < items.length && !shouldStop()) {
      const current = idx++
      await worker(items[current], current)
    }
  })
  await Promise.all(workers)
}

/**
 * Chunks word items so no two items in the same batch share the same `text`
 * (allowing plain word text to be the exact JSON key with zero row-shift risk).
 */
function chunk(arr, size) {
  const out = []
  for (let i = 0; i < arr.length; i += size) out.push(arr.slice(i, i + size))
  return out
}

function chunkUniqueText(items, size) {
  const batches = []
  let cur = []
  let seen = new Set()
  const overflow = []
  for (const item of items) {
    if (seen.has(item.text)) {
      overflow.push(item)
      continue
    }
    cur.push(item)
    seen.add(item.text)
    if (cur.length >= size) {
      batches.push(cur)
      cur = []
      seen = new Set()
    }
  }
  if (cur.length > 0) batches.push(cur)
  if (overflow.length > 0) batches.push(...chunkUniqueText(overflow, size))
  return batches
}

export function estimateCost(hit, miss, out, model = 'deepseek-flash') {
  const p = MODEL_PRICES[model] ?? MODEL_PRICES['deepseek-flash']
  const off = (hit * p.offPeak.hit + miss * p.offPeak.miss + out * p.offPeak.out) / 1e6
  const peak = (hit * p.peak.hit + miss * p.peak.miss + out * p.peak.out) / 1e6
  return { off, peak }
}

function loadCharMaps(db) {
  const charToneMap = new Map()
  const charAllReadingsMap = new Map()
  const rows = db.prepare(`SELECT ch, syllable, tones_json FROM char_tones WHERE status = 'done'`).all()
  for (const r of rows) {
    const tones = JSON.parse(r.tones_json)
    charToneMap.set(`${r.ch}\t${r.syllable}`, tones)
    const list = charAllReadingsMap.get(r.ch) ?? []
    for (const t of tones) list.push({ syllable: r.syllable, tone: t })
    charAllReadingsMap.set(r.ch, list)
  }
  return { charToneMap, charAllReadingsMap }
}

// ── CLI Commands ─────────────────────────────────────────────────────────────

async function cmdFetchRimeIce(opts) {
  const outDir = resolve(opts.out ?? '.cache/rime-ice')
  if (existsSync(join(outDir, 'cn_dicts', '8105.dict.yaml')) && !opts.force) {
    console.log(`rime-ice already exists at ${outDir} (pass --force to re-download)`)
    return
  }
  mkdirSync(dirname(outDir), { recursive: true })
  const zipPath = `${outDir}.zip`
  const url = opts.url ?? 'https://github.com/iDvel/rime-ice/archive/refs/heads/main.zip'
  console.log(`Downloading ${url} ...`)
  const res = await fetch(url)
  if (!res.ok || !res.body) throw new Error(`download failed: HTTP ${res.status}`)
  await pipeline(Readable.fromWeb(res.body), createWriteStream(zipPath))
  console.log(`Extracting to ${outDir} ...`)
  const tmpExtract = `${outDir}-extract`
  mkdirSync(tmpExtract, { recursive: true })
  if (process.platform === 'win32') {
    execFileSync('powershell', [
      '-NoProfile',
      '-Command',
      `Expand-Archive -Force -LiteralPath '${zipPath.replaceAll("'", "''")}' -DestinationPath '${tmpExtract.replaceAll("'", "''")}'`,
    ], { stdio: 'inherit' })
    execFileSync('powershell', [
      '-NoProfile',
      '-Command',
      `if (Test-Path '${outDir.replaceAll("'", "''")}') { Remove-Item -Recurse -Force '${outDir.replaceAll("'", "''")}' }; Move-Item '${join(tmpExtract, 'rime-ice-main').replaceAll("'", "''")}' '${outDir.replaceAll("'", "''")}'; Remove-Item -Recurse -Force '${tmpExtract.replaceAll("'", "''")}'`,
    ], { stdio: 'inherit' })
  } else {
    execFileSync('unzip', ['-qo', zipPath, '-d', tmpExtract], { stdio: 'inherit' })
    execFileSync('rm', ['-rf', outDir], { stdio: 'inherit' })
    execFileSync('mv', [join(tmpExtract, 'rime-ice-main'), outDir], { stdio: 'inherit' })
    execFileSync('rm', ['-rf', tmpExtract], { stdio: 'inherit' })
  }
  console.log(`Ready: ${outDir}`)
}

async function cmdChars(opts) {
  const input = opts.input
  const dbPath = opts.db ?? '.cache/tone-work/tones.sqlite'
  if (!input) throw new Error('--input <8105.dict.yaml> is required')
  const apiKey = resolveApiKey(opts)

  const model = opts.model ?? 'deepseek-flash'
  const baseUrl = opts['base-url'] ?? process.env.DEEPSEEK_BASE_URL ?? 'https://api.deepseek.com'
  const thinking = opts.thinking ?? 'disabled'
  const batchSize = Number(opts.batch ?? 60)
  const concurrency = Number(opts.concurrency ?? 30)
  const limit = opts.limit ? Number(opts.limit) : Infinity
  const maxRetries = Number(opts.retries ?? 2)

  const syllableSet = loadSyllableSet()
  const parsed = parseRimeDictYaml(readFileSync(input, 'utf8'))
  const db = openDb(dbPath)

  const insertStmt = db.prepare(`
    INSERT INTO char_tones (ch, syllable, weight) VALUES (?, ?, ?)
    ON CONFLICT(ch, syllable) DO UPDATE SET weight = MAX(char_tones.weight, excluded.weight)
  `)
  db.exec('BEGIN')
  let ingested = 0
  for (const row of parsed.rows) {
    if ([...row.text].length !== 1 || !row.code || row.code.includes(' ')) continue
    if (!syllableSet.has(row.code)) continue
    insertStmt.run(row.text, row.code, row.weight)
    ingested++
  }
  db.exec('COMMIT')
  console.log(`Ingested ${ingested} single-char rows from ${input}`)

  let pending = db
    .prepare(`SELECT ch, syllable FROM char_tones WHERE status = 'pending' OR (status = 'failed' AND retries < ?) ORDER BY weight DESC`)
    .all(maxRetries)
  if (Number.isFinite(limit)) pending = pending.slice(0, limit)
  if (pending.length === 0) {
    console.log('No pending characters to annotate.')
    return
  }

  console.log(`Annotating ${pending.length} single-char entries with ${model} (thinking=${thinking}, batch=${batchSize}, concurrency=${concurrency})...`)
  const updateDone = db.prepare(`UPDATE char_tones SET tones_json = ?, status = 'done', error = NULL WHERE ch = ? AND syllable = ?`)
  const updateFail = db.prepare(`UPDATE char_tones SET status = 'failed', retries = retries + 1, error = ? WHERE ch = ? AND syllable = ?`)
  const logUsage = db.prepare(`
    INSERT INTO usage_log (ts, stage, model, batch_size, prompt_tokens, cache_hit_tokens, cache_miss_tokens, completion_tokens)
    VALUES (?, 'chars', ?, ?, ?, ?, ?, ?)
  `)

  const batches = chunk(pending, batchSize)
  let doneCount = 0
  let failCount = 0
  let totalHit = 0
  let totalMiss = 0
  let totalOut = 0
  const started = Date.now()

  await runPoolWarm(batches, concurrency, async (batch) => {
    const userPrompt = batch.map((r, i) => `${i + 1}|${r.ch}|${r.syllable}`).join('\n')
    try {
      const { json, usage } = await callDeepSeek({
        apiKey,
        baseUrl,
        model,
        thinking,
        systemPrompt: SYSTEM_PROMPT_CHARS,
        userPrompt,
      })
      totalHit += usage.hit
      totalMiss += usage.miss
      totalOut += usage.completion
      logUsage.run(Date.now(), model, batch.length, usage.prompt, usage.hit, usage.miss, usage.completion)

      db.exec('BEGIN')
      for (let i = 0; i < batch.length; i++) {
        const item = batch[i]
        const tones = validateCharTones(json[String(i + 1)])
        if (tones) {
          updateDone.run(JSON.stringify(tones), item.ch, item.syllable)
          doneCount++
        } else {
          updateFail.run(`invalid tones: ${JSON.stringify(json[String(i + 1)])}`, item.ch, item.syllable)
          failCount++
        }
      }
      db.exec('COMMIT')
    } catch (err) {
      db.exec('BEGIN')
      for (const item of batch) {
        updateFail.run(String(err).slice(0, 200), item.ch, item.syllable)
        failCount++
      }
      db.exec('COMMIT')
    }
    const processed = doneCount + failCount
    if (processed % (batchSize * 5) < batchSize || processed === pending.length) {
      const sec = ((Date.now() - started) / 1000).toFixed(1)
      const cost = estimateCost(totalHit, totalMiss, totalOut, model)
      console.log(`  [chars] ${processed}/${pending.length} (ok=${doneCount}, fail=${failCount}) | ${sec}s | ¥${cost.off.toFixed(3)}~¥${cost.peak.toFixed(3)}`)
    }
  })

  console.log(`Chars stage finished: ok=${doneCount}, fail=${failCount}`)
}

async function cmdVerifyChars(opts) {
  const dbPath = opts.db ?? '.cache/tone-work/tones.sqlite'
  const apiKey = resolveApiKey(opts)
  const model = opts.model ?? 'deepseek-v4-pro'
  const baseUrl = opts['base-url'] ?? process.env.DEEPSEEK_BASE_URL ?? 'https://api.deepseek.com'
  const thinking = opts.thinking ?? 'disabled'
  const batchSize = Number(opts.batch ?? 40)
  const concurrency = Number(opts.concurrency ?? 12)

  const db = openDb(dbPath)
  const targets = db
    .prepare(`SELECT ch, syllable, tones_json, weight FROM char_tones WHERE status = 'done' AND json_array_length(tones_json) > 1 ORDER BY weight DESC`)
    .all()
  if (targets.length === 0) {
    console.log('No multi-tone entries to verify.')
    return
  }

  console.log(`Verifying ${targets.length} multi-tone char entries with ${model} (thinking=${thinking}, batch=${batchSize}, concurrency=${concurrency})...`)
  const updateDone = db.prepare(`UPDATE char_tones SET tones_json = ? WHERE ch = ? AND syllable = ?`)
  const logUsage = db.prepare(`
    INSERT INTO usage_log (ts, stage, model, batch_size, prompt_tokens, cache_hit_tokens, cache_miss_tokens, completion_tokens)
    VALUES (?, 'verify-chars', ?, ?, ?, ?, ?, ?)
  `)

  const batches = chunk(targets, batchSize)
  let checked = 0
  let narrowed = 0
  let changed = 0
  let totalHit = 0
  let totalMiss = 0
  let totalOut = 0
  const started = Date.now()
  const samples = []

  await runPoolWarm(batches, concurrency, async (batch) => {
    const userPrompt = batch.map((r, i) => `${i + 1}|${r.ch}|${r.syllable}|${r.tones_json}`).join('\n')
    const { json, usage } = await callDeepSeek({
      apiKey,
      baseUrl,
      model,
      thinking,
      systemPrompt: SYSTEM_PROMPT_VERIFY_CHARS,
      userPrompt,
    })
    totalHit += usage.hit
    totalMiss += usage.miss
    totalOut += usage.completion
    logUsage.run(Date.now(), model, batch.length, usage.prompt, usage.hit, usage.miss, usage.completion)

    db.exec('BEGIN')
    for (let i = 0; i < batch.length; i++) {
      const item = batch[i]
      const tones = validateCharTones(json[String(i + 1)])
      if (tones) {
        const nextJson = JSON.stringify(tones)
        if (nextJson !== item.tones_json) {
          updateDone.run(nextJson, item.ch, item.syllable)
          changed++
          if (tones.length === 1) narrowed++
          if (samples.length < 25) samples.push(`${item.ch}/${item.syllable}: ${item.tones_json} -> ${nextJson}`)
        }
        checked++
      }
    }
    db.exec('COMMIT')
  })

  const sec = ((Date.now() - started) / 1000).toFixed(1)
  const cost = estimateCost(totalHit, totalMiss, totalOut, model)
  console.log(`Verified ${checked}/${targets.length} in ${sec}s | changed=${changed} (narrowed_to_single=${narrowed}) | ¥${cost.off.toFixed(4)}~¥${cost.peak.toFixed(4)}`)
  if (samples.length > 0) {
    console.log('Sample corrections:')
    for (const s of samples) console.log(`  ${s}`)
  }
}

async function cmdWords(opts) {
  const input = opts.input
  const dbPath = opts.db ?? '.cache/tone-work/tones.sqlite'
  if (!input) throw new Error('--input <file.dict.yaml> is required')
  const model = opts.model ?? 'deepseek-flash'
  const baseUrl = opts['base-url'] ?? process.env.DEEPSEEK_BASE_URL ?? 'https://api.deepseek.com'
  const thinking = opts.thinking ?? 'disabled'
  const batchSize = Number(opts.batch ?? 35)
  const concurrency = Number(opts.concurrency ?? 60)
  const limit = opts.limit ? Number(opts.limit) : Infinity
  const maxRetries = Number(opts.retries ?? 2)
  const minWeight = Number(opts['min-weight'] ?? 0)
  const maxCny = opts['max-cny'] ? Number(opts['max-cny']) : Infinity
  const sourceName = opts.source ?? basename(input, '.dict.yaml')
  const dryRun = Boolean(opts['dry-run'])

  const syllableSet = loadSyllableSet()
  const parsed = parseRimeDictYaml(readFileSync(input, 'utf8'))
  const db = openDb(dbPath)
  const { charToneMap, charAllReadingsMap } = loadCharMaps(db)
  if (charToneMap.size === 0) {
    throw new Error('char_tones table is empty — run the `chars` subcommand on 8105.dict.yaml first!')
  }

  // Upgrade still-pending rows if they now qualify as deterministic (e.g. after verify-chars)
  const insertWord = db.prepare(`
    INSERT INTO word_tones (text, code, source, weight, readings_json, method, status)
    VALUES (?, ?, ?, ?, ?, ?, ?)
    ON CONFLICT(text, code) DO UPDATE SET
      weight = MAX(word_tones.weight, excluded.weight),
      readings_json = CASE WHEN word_tones.status = 'pending' AND excluded.status = 'done' THEN excluded.readings_json ELSE word_tones.readings_json END,
      method = CASE WHEN word_tones.status = 'pending' AND excluded.status = 'done' THEN excluded.method ELSE word_tones.method END,
      status = CASE WHEN word_tones.status = 'pending' AND excluded.status = 'done' THEN 'done' ELSE word_tones.status END
  `)

  let detCount = 0
  let llmNeedCount = 0
  let skippedInvalid = 0
  db.exec('BEGIN')
  for (const row of parsed.rows) {
    if (row.weight < minWeight) continue
    if (parsed.hasCode) {
      if (!row.code) {
        skippedInvalid++
        continue
      }
      const syls = row.code.split(' ')
      if (!syls.every((s) => syllableSet.has(s))) {
        skippedInvalid++
        continue
      }
      const det = tryDeterministicCoded(row.text, row.code, charToneMap)
      if (det) {
        insertWord.run(row.text, row.code, sourceName, row.weight, JSON.stringify([det]), 'deterministic', 'done')
        detCount++
      } else {
        insertWord.run(row.text, row.code, sourceName, row.weight, null, null, 'pending')
        llmNeedCount++
      }
    } else {
      const det = tryDeterministicUncoded(row.text, charAllReadingsMap)
      if (det) {
        insertWord.run(row.text, '', sourceName, row.weight, JSON.stringify([det]), 'deterministic', 'done')
        detCount++
      } else {
        insertWord.run(row.text, '', sourceName, row.weight, null, null, 'pending')
        llmNeedCount++
      }
    }
  }
  db.exec('COMMIT')

  const totalIngested = detCount + llmNeedCount
  const detPct = totalIngested > 0 ? ((detCount / totalIngested) * 100).toFixed(1) : '0.0'
  console.log(
    `[${sourceName}] ingested=${totalIngested} (deterministic=${detCount} [${detPct}%], needs_llm=${llmNeedCount}, skipped=${skippedInvalid})`
  )
  if (dryRun) return

  const apiKey = resolveApiKey(opts)

  const codedFilter = parsed.hasCode ? `code != ''` : `code = ''`
  let pending = db
    .prepare(
      `SELECT text, code FROM word_tones WHERE source = ? AND ${codedFilter} AND (status = 'pending' OR (status = 'failed' AND retries < ?)) ORDER BY weight DESC`
    )
    .all(sourceName, maxRetries)
  if (Number.isFinite(limit)) pending = pending.slice(0, limit)
  if (pending.length === 0) {
    console.log(`[${sourceName}] No pending words for LLM.`)
    return
  }

  console.log(
    `[${sourceName}] Sending ${pending.length} words to ${model} (coded=${parsed.hasCode}, thinking=${thinking}, batch=${batchSize}, concurrency=${concurrency}, maxCny=${Number.isFinite(maxCny) ? maxCny : 'none'})...`
  )
  const updateDone = db.prepare(
    `UPDATE word_tones SET readings_json = ?, method = 'llm', status = 'done', error = NULL WHERE text = ? AND code = ?`
  )
  const updateFail = db.prepare(
    `UPDATE word_tones SET status = 'failed', retries = retries + 1, error = ? WHERE text = ? AND code = ?`
  )
  const logUsage = db.prepare(`
    INSERT INTO usage_log (ts, stage, model, batch_size, prompt_tokens, cache_hit_tokens, cache_miss_tokens, completion_tokens)
    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
  `)

  const batches = chunkUniqueText(pending, batchSize)
  let doneCount = 0
  let failCount = 0
  let totalHit = 0
  let totalMiss = 0
  let totalOut = 0
  let budgetHit = false
  const started = Date.now()
  let lastLogAt = 0

  await runPoolWarm(
    batches,
    concurrency,
    async (batch) => {
      const userPrompt = batch
        .map((item) => {
          if (parsed.hasCode) {
            const chars = [...item.text]
            const syls = item.code.split(' ')
            const hints = []
            if (chars.length === syls.length) {
              for (let k = 0; k < chars.length; k++) {
                const legal = charToneMap.get(`${chars[k]}\t${syls[k]}`)
                if (legal && legal.length > 1) hints.push(`${chars[k]}:${legal.join(',')}`)
              }
            }
            return hints.length > 0 ? `${item.text}|${item.code}|${hints.join(' ')}` : `${item.text}|${item.code}`
          }
          return item.text
        })
        .join('\n')

      try {
        const { json, usage } = await callDeepSeek({
          apiKey,
          baseUrl,
          model,
          thinking,
          systemPrompt: parsed.hasCode ? SYSTEM_PROMPT_WORDS_CODED : SYSTEM_PROMPT_WORDS_UNCODED,
          userPrompt,
        })
        totalHit += usage.hit
        totalMiss += usage.miss
        totalOut += usage.completion
        logUsage.run(Date.now(), `words:${sourceName}`, model, batch.length, usage.prompt, usage.hit, usage.miss, usage.completion)

        db.exec('BEGIN')
        for (const item of batch) {
          const rawVal = json[item.text]
          const validated = parsed.hasCode
            ? validateCodedWordReadings(item.text, item.code, rawVal, charToneMap)
            : validateUncodedWordReadings(item.text, rawVal, syllableSet)
          if (validated) {
            updateDone.run(JSON.stringify(validated), item.text, item.code)
            doneCount++
          } else {
            updateFail.run(`invalid: ${JSON.stringify(rawVal)}`, item.text, item.code)
            failCount++
          }
        }
        db.exec('COMMIT')
      } catch (err) {
        db.exec('BEGIN')
        for (const item of batch) {
          updateFail.run(String(err).slice(0, 200), item.text, item.code)
          failCount++
        }
        db.exec('COMMIT')
      }

      const processed = doneCount + failCount
      const cost = estimateCost(totalHit, totalMiss, totalOut, model)
      if (cost.off >= maxCny && !budgetHit) {
        budgetHit = true
        console.warn(`  [${sourceName}] Reached --max-cny ${maxCny} (est off-peak ¥${cost.off.toFixed(3)}); stopping new batches cleanly.`)
      }
      const now = Date.now()
      if (now - lastLogAt >= 2000 || processed === pending.length) {
        lastLogAt = now
        const sec = ((now - started) / 1000).toFixed(1)
        const hitPct = totalHit + totalMiss > 0 ? ((totalHit / (totalHit + totalMiss)) * 100).toFixed(0) : '0'
        console.log(
          `  [${sourceName}] ${processed}/${pending.length} (ok=${doneCount}, fail=${failCount}) | ${sec}s | cache=${hitPct}% | ¥${cost.off.toFixed(3)}~¥${cost.peak.toFixed(3)}`
        )
      }
    },
    () => budgetHit
  )

  console.log(`[${sourceName}] Words stage finished: ok=${doneCount}, fail=${failCount}, budgetStopped=${budgetHit}`)
}

function formatCodedEntry(code, toneStr) {
  const syls = code.split(' ')
  return syls.map((s, i) => `${s}${toneStr[i]}`).join(' ')
}

function cmdExport(opts) {
  const dbPath = opts.db ?? '.cache/tone-work/tones.sqlite'
  const outDir = resolve(opts.out ?? '.cache/meridian-zh-toned')
  const version = opts.version ?? new Date().toISOString().slice(0, 10).replaceAll('-', '.')
  const dual = opts['sandhi-dual'] !== 'false' && !opts['no-sandhi-dual']
  const id = opts.id ?? 'meridian-zh-hans-toned'
  const name = opts.name ?? 'meridian_zh_hans_toned'
  const license = opts.license ?? 'GPL-3.0-only'
  const upstream = opts.upstream ?? 'https://github.com/iDvel/rime-ice'
  const author = opts.author ?? 'Yuerchu'

  const db = openDb(dbPath)
  const { charToneMap } = loadCharMaps(db)
  const subDir = join(outDir, 'cn_dicts')
  mkdirSync(subDir, { recursive: true })

  const importedTables = []

  // 1. Export 8105_toned.dict.yaml
  const charRows = db.prepare(`SELECT ch, syllable, weight, tones_json, status FROM char_tones ORDER BY weight DESC, ch ASC`).all()
  if (charRows.length > 0) {
    const lines = [
      '---',
      'name: 8105_toned',
      `version: "${version}"`,
      'sort: by_weight',
      'columns: [text, code, weight]',
      '...',
    ]
    let emitted = 0
    for (const r of charRows) {
      if (r.status === 'done' && r.tones_json) {
        const tones = JSON.parse(r.tones_json)
        tones.forEach((t, idx) => {
          const w = idx === 0 ? r.weight : Math.max(1, Math.round(r.weight * Math.pow(0.25, idx)))
          lines.push(`${r.ch}\t${r.syllable}${t}\t${w}`)
          emitted++
        })
      } else {
        lines.push(`${r.ch}\t${r.syllable}\t${r.weight}`)
        emitted++
      }
    }
    writeFileSync(join(subDir, '8105_toned.dict.yaml'), `${lines.join('\n')}\n`, 'utf8')
    importedTables.push('cn_dicts/8105_toned')
    console.log(`Exported cn_dicts/8105_toned.dict.yaml (${emitted} rows)`)
  }

  // 2. Export each word source table
  const sources = db.prepare(`SELECT DISTINCT source FROM word_tones ORDER BY source ASC`).all().map((r) => r.source)
  const failedAudit = []
  for (const src of sources) {
    const rows = db
      .prepare(`SELECT text, code, weight, readings_json, status, error FROM word_tones WHERE source = ? ORDER BY weight DESC, text ASC`)
      .all(src)
    const tableName = `${src}_toned`
    const lines = [
      '---',
      `name: ${tableName}`,
      `version: "${version}"`,
      'sort: by_weight',
      'columns: [text, code, weight]',
      '...',
    ]
    let emitted = 0
    let fallbackToneless = 0
    for (const r of rows) {
      if (r.status === 'done' && r.readings_json) {
        const rawReadings = JSON.parse(r.readings_json)
        if (r.code) {
          const expanded = expandSandhiAndBaseReadings(r.text, r.code, rawReadings, charToneMap, dual)
          expanded.forEach((toneStr, idx) => {
            const w = idx === 0 ? r.weight : Math.max(1, r.weight - 1)
            lines.push(`${r.text}\t${formatCodedEntry(r.code, toneStr)}\t${w}`)
            emitted++
          })
        } else {
          const seenFull = new Set()
          const expandedFull = []
          for (const fullCode of rawReadings) {
            const toks = fullCode.split(' ')
            const toneless = toks.map((t) => t.slice(0, -1)).join(' ')
            const toneStr = toks.map((t) => t.slice(-1)).join('')
            for (const expandedTone of expandSandhiAndBaseReadings(r.text, toneless, [toneStr], charToneMap, dual)) {
              const formatted = formatCodedEntry(toneless, expandedTone)
              if (!seenFull.has(formatted)) {
                seenFull.add(formatted)
                expandedFull.push(formatted)
              }
            }
          }
          expandedFull.forEach((fullCode, idx) => {
            const w = idx === 0 ? r.weight : Math.max(1, r.weight - 1)
            lines.push(`${r.text}\t${fullCode}\t${w}`)
            emitted++
          })
        }
      } else {
        if (r.code) {
          lines.push(`${r.text}\t${r.code}\t${r.weight}`)
          emitted++
          fallbackToneless++
        }
        failedAudit.push(`${src}\t${r.text}\t${r.code}\t${r.status}\t${r.error ?? ''}`)
      }
    }
    writeFileSync(join(subDir, `${tableName}.dict.yaml`), `${lines.join('\n')}\n`, 'utf8')
    importedTables.push(`cn_dicts/${tableName}`)
    console.log(`Exported cn_dicts/${tableName}.dict.yaml (${emitted} rows, toneless_fallback=${fallbackToneless})`)
  }

  // 3. Root .dict.yaml carrying full Meridian .mdict v3 metadata header
  const rootLines = [
    '---',
    `id: ${id}`,
    `name: ${name}`,
    `description: 简体中文带调词库（支持拼音、注音、注拼；含口语变调与多音词消歧）`,
    `version: "${version}"`,
    'authors:',
    `  - ${author}`,
    '  - iDvel (rime-ice)',
    `license: ${license}`,
    `attribution: Derived from rime-ice (GPL-3.0-only) with word-level tone annotations`,
    `upstream: ${upstream}`,
    'kind: chinese',
    'languages:',
    '  - zh-Hans',
    'schemes:',
    '  - pinyin',
    '  - zhuyin',
    '  - grid',
    'columns:',
    '  - text',
    '  - code',
    '  - weight',
    'import_tables:',
    ...importedTables.map((t) => `  - ${t}`),
    '...',
  ]
  const rootPath = join(outDir, `${name}.dict.yaml`)
  writeFileSync(rootPath, `${rootLines.join('\n')}\n`, 'utf8')
  console.log(`\nWrote root dictionary: ${rootPath}`)

  if (failedAudit.length > 0) {
    const auditPath = join(outDir, 'failed_audit.tsv')
    writeFileSync(auditPath, `source\ttext\tcode\tstatus\terror\n${failedAudit.join('\n')}\n`, 'utf8')
    console.log(`Audit report (${failedAudit.length} unresolved entries): ${auditPath}`)
  }

  console.log(`\nNext step (compile into .mdict v3):`)
  console.log(`  cargo run --release -p fastime-cli -- import "${rootPath}" --data-dir .cache/ime-test`)
}

function cmdStats(opts) {
  const dbPath = opts.db ?? '.cache/tone-work/tones.sqlite'
  const db = openDb(dbPath)
  const charStats = db.prepare(`SELECT status, COUNT(*) as n FROM char_tones GROUP BY status`).all()
  const multiChars = db.prepare(`SELECT COUNT(*) as n FROM char_tones WHERE status = 'done' AND json_array_length(tones_json) > 1`).get().n
  const wordStats = db.prepare(`SELECT source, status, method, COUNT(*) as n FROM word_tones GROUP BY source, status, method`).all()
  const usageRows = db
    .prepare(
      `SELECT model, COALESCE(SUM(cache_hit_tokens),0) as hit, COALESCE(SUM(cache_miss_tokens),0) as miss, COALESCE(SUM(completion_tokens),0) as out, COUNT(*) as calls FROM usage_log GROUP BY model`
    )
    .all()
  console.log('=== char_tones ===')
  for (const r of charStats) console.log(`  ${r.status}: ${r.n}`)
  console.log(`  multi_tone: ${multiChars}`)
  console.log('=== word_tones ===')
  for (const r of wordStats) console.log(`  ${r.source} [${r.status}/${r.method ?? '-'}]: ${r.n}`)
  console.log('=== API usage ===')
  let sumOff = 0
  let sumPeak = 0
  for (const u of usageRows) {
    const cost = estimateCost(u.hit, u.miss, u.out, u.model)
    sumOff += cost.off
    sumPeak += cost.peak
    const hitPct = u.hit + u.miss > 0 ? ((u.hit / (u.hit + u.miss)) * 100).toFixed(1) : '0.0'
    console.log(`  ${u.model}: calls=${u.calls}, hit=${u.hit} (${hitPct}%), miss=${u.miss}, out=${u.out} | ¥${cost.off.toFixed(4)}~¥${cost.peak.toFixed(4)}`)
  }
  console.log(`  TOTAL estimated cost: ¥${sumOff.toFixed(4)} (off-peak) / ¥${sumPeak.toFixed(4)} (peak)`)
}

function parseCli(argv) {
  const cmd = argv[0]
  const opts = {}
  for (let i = 1; i < argv.length; i++) {
    const a = argv[i]
    if (a.startsWith('--')) {
      const key = a.slice(2)
      const next = argv[i + 1]
      if (next === undefined || next.startsWith('--')) {
        opts[key] = true
      } else {
        opts[key] = next
        i++
      }
    }
  }
  return { cmd, opts }
}

const USAGE = `Usage: node scripts/ime-tone-annotate.mjs <command> [options]

Commands:
  fetch-rime-ice  [--out .cache/rime-ice] [--force]
  chars           --input <8105.dict.yaml> [--db PATH] [--api-key-file PATH] [--limit N] [--batch 60] [--concurrency 30] [--model deepseek-flash]
  verify-chars    [--db PATH] [--api-key-file PATH] [--model deepseek-v4-pro] [--thinking disabled] [--batch 40] [--concurrency 12]
  words           --input <base|ext|tencent.dict.yaml> [--db PATH] [--api-key-file PATH] [--limit N] [--min-weight 0] [--max-cny N] [--dry-run] [--batch 80] [--concurrency 50]
  export          [--db PATH] [--out .cache/meridian-zh-toned] [--no-sandhi-dual] [--version YYYY.MM.DD]
  stats           [--db PATH]

Auth (first match wins, never printed):
  --api-key-file PATH   Path to a file containing the DeepSeek API key
  --api-key KEY         Inline key
  DEEPSEEK_API_KEY      Environment variable
`

async function main() {
  const { cmd, opts } = parseCli(process.argv.slice(2))
  if (!cmd || cmd === '-h' || cmd === '--help' || cmd === 'help') {
    process.stdout.write(USAGE)
    return
  }
  if (cmd === 'fetch-rime-ice') await cmdFetchRimeIce(opts)
  else if (cmd === 'chars') await cmdChars(opts)
  else if (cmd === 'verify-chars') await cmdVerifyChars(opts)
  else if (cmd === 'words') await cmdWords(opts)
  else if (cmd === 'export') cmdExport(opts)
  else if (cmd === 'stats') cmdStats(opts)
  else throw new Error(`unknown command: ${cmd}\n\n${USAGE}`)
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch((err) => {
    console.error(`error: ${err.message ?? err}`)
    process.exit(1)
  })
}
