#!/usr/bin/env node
// Generates packaging/windows/fastime.ico from the same mark as the Android
// launcher icon (108x108 viewport: ink keycap + speed bar). No dependencies.

import { writeFileSync, mkdirSync } from 'node:fs'
import { deflateSync } from 'node:zlib'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const SIZES = [16, 24, 32, 48, 64, 128, 256]
const BG = [0x0a, 0x0a, 0x0a]
const INK = [0xfa, 0xfa, 0xfa]
const ACCENT = [0x51, 0xa2, 0xff]

function sdRoundRect(px, py, cx, cy, hw, hh, r) {
  const qx = Math.abs(px - cx) - (hw - r)
  const qy = Math.abs(py - cy) - (hh - r)
  return Math.hypot(Math.max(qx, 0), Math.max(qy, 0)) + Math.min(Math.max(qx, qy), 0) - r
}

function sdSegment(px, py, ax, ay, bx, by) {
  const vx = bx - ax
  const vy = by - ay
  const wx = px - ax
  const wy = py - ay
  const t = Math.max(0, Math.min(1, (wx * vx + wy * vy) / (vx * vx + vy * vy)))
  return Math.hypot(wx - vx * t, wy - vy * t)
}

/** Returns [r, g, b, a] at a point in the 108x108 viewport. */
function sample(x, y) {
  if (sdRoundRect(x, y, 54, 54, 50, 50, 22) > 0) return [0, 0, 0, 0]
  let rgb = BG
  // Keycap: rounded rect x26..74, y32..76, r8, stroke 4.5.
  const keycap = Math.abs(sdRoundRect(x, y, 50, 54, 24, 22, 8)) - 2.25
  const lines = Math.min(
    sdSegment(x, y, 44, 46, 64, 46),
    sdSegment(x, y, 44, 56, 56, 56),
    sdSegment(x, y, 44, 46, 44, 64),
  ) - 2.25
  if (Math.min(keycap, lines) <= 0) rgb = INK
  // Speed bar: pill x62..70, y53..59, r3.
  if (sdRoundRect(x, y, 66, 56, 4, 3, 3) <= 0) rgb = ACCENT
  return [rgb[0], rgb[1], rgb[2], 255]
}

/** Supersampled RGBA bitmap, top-down rows. */
function rasterize(size) {
  const ss = 4
  const scale = 108 / size
  const out = Buffer.alloc(size * size * 4)
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      let r = 0
      let g = 0
      let b = 0
      let a = 0
      for (let sy = 0; sy < ss; sy++) {
        for (let sx = 0; sx < ss; sx++) {
          const px = (x + (sx + 0.5) / ss) * scale
          const py = (y + (sy + 0.5) / ss) * scale
          const [cr, cg, cb, ca] = sample(px, py)
          r += cr * ca
          g += cg * ca
          b += cb * ca
          a += ca
        }
      }
      const n = ss * ss
      const i = (y * size + x) * 4
      if (a > 0) {
        out[i] = Math.round(r / a)
        out[i + 1] = Math.round(g / a)
        out[i + 2] = Math.round(b / a)
      }
      out[i + 3] = Math.round(a / n)
    }
  }
  return out
}

const CRC_TABLE = (() => {
  const t = new Uint32Array(256)
  for (let n = 0; n < 256; n++) {
    let c = n
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
    t[n] = c >>> 0
  }
  return t
})()

function crc32(buf) {
  let c = 0xffffffff
  for (const byte of buf) c = CRC_TABLE[(c ^ byte) & 0xff] ^ (c >>> 8)
  return (c ^ 0xffffffff) >>> 0
}

function chunk(type, data) {
  const len = Buffer.alloc(4)
  len.writeUInt32BE(data.length)
  const body = Buffer.concat([Buffer.from(type, 'ascii'), data])
  const crc = Buffer.alloc(4)
  crc.writeUInt32BE(crc32(body))
  return Buffer.concat([len, body, crc])
}

function encodePng(size, rgba) {
  const raw = Buffer.alloc(size * (size * 4 + 1))
  for (let y = 0; y < size; y++) {
    const row = y * (size * 4 + 1)
    raw[row] = 0
    rgba.copy(raw, row + 1, y * size * 4, (y + 1) * size * 4)
  }
  const ihdr = Buffer.alloc(13)
  ihdr.writeUInt32BE(size, 0)
  ihdr.writeUInt32BE(size, 4)
  ihdr[8] = 8
  ihdr[9] = 6
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', ihdr),
    chunk('IDAT', deflateSync(raw, { level: 9 })),
    chunk('IEND', Buffer.alloc(0)),
  ])
}

/** 32-bit BGRA DIB with all-zero AND mask, bottom-up. */
function encodeDib(size, rgba) {
  const header = Buffer.alloc(40)
  header.writeUInt32LE(40, 0)
  header.writeInt32LE(size, 4)
  header.writeInt32LE(size * 2, 8)
  header.writeUInt16LE(1, 12)
  header.writeUInt16LE(32, 14)
  header.writeUInt32LE(0, 16)
  const maskRow = Math.ceil(size / 32) * 4
  const pixels = Buffer.alloc(size * size * 4)
  for (let y = 0; y < size; y++) {
    const src = (size - 1 - y) * size * 4
    const dst = y * size * 4
    for (let x = 0; x < size; x++) {
      const s = src + x * 4
      const d = dst + x * 4
      pixels[d] = rgba[s + 2]
      pixels[d + 1] = rgba[s + 1]
      pixels[d + 2] = rgba[s]
      pixels[d + 3] = rgba[s + 3]
    }
  }
  header.writeUInt32LE(pixels.length + maskRow * size, 20)
  return Buffer.concat([header, pixels, Buffer.alloc(maskRow * size)])
}

function buildIco() {
  const images = SIZES.map((size) => {
    const rgba = rasterize(size)
    // PNG is only universally supported in ICO for 256x256.
    const data = size >= 256 ? encodePng(size, rgba) : encodeDib(size, rgba)
    return { size, data }
  })
  const header = Buffer.alloc(6)
  header.writeUInt16LE(0, 0)
  header.writeUInt16LE(1, 2)
  header.writeUInt16LE(images.length, 4)
  const entries = []
  let offset = 6 + 16 * images.length
  for (const { size, data } of images) {
    const e = Buffer.alloc(16)
    e[0] = size >= 256 ? 0 : size
    e[1] = size >= 256 ? 0 : size
    e[2] = 0
    e[3] = 0
    e.writeUInt16LE(1, 4)
    e.writeUInt16LE(32, 6)
    e.writeUInt32LE(data.length, 8)
    e.writeUInt32LE(offset, 12)
    entries.push(e)
    offset += data.length
  }
  return Buffer.concat([header, ...entries, ...images.map((i) => i.data)])
}

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const out = join(root, 'packaging', 'windows', 'fastime.ico')
mkdirSync(dirname(out), { recursive: true })
writeFileSync(out, buildIco())
console.log(`gen-ico: wrote ${out}`)
