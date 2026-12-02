#!/usr/bin/env node
// Builds libfastime.so for aarch64-linux-android, verifies 16 KB ELF LOAD
// segment alignment (required by Android 15+ 16 KB page devices), and stages
// it into android-app/app/src/main/jniLibs/arm64-v8a/libfastime.so.

import { spawnSync } from 'node:child_process'
import { copyFileSync, existsSync, mkdirSync, readdirSync } from 'node:fs'
import { homedir } from 'node:os'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const TARGET = 'aarch64-linux-android'
const ABI = 'arm64-v8a'
const API = 34
const LIB = 'libfastime.so'
export const MIN_ALIGN = 0x4000

export function newestVersion(names) {
  const parts = (n) => n.split('.').map((p) => Number.parseInt(p, 10))
  return (
    names
      .filter((n) => /^\d+(\.\d+)*$/.test(n))
      .sort((a, b) => {
        const [x, y] = [parts(a), parts(b)]
        for (let i = 0; i < Math.max(x.length, y.length); i++) {
          const d = (x[i] ?? 0) - (y[i] ?? 0)
          if (d !== 0) return d
        }
        return 0
      })
      .at(-1) ?? null
  )
}

export function loadAlignments(readelf) {
  return readelf
    .split('\n')
    .filter((line) => line.trim().startsWith('LOAD'))
    .map((line) => Number.parseInt(line.trim().split(/\s+/).at(-1), 16))
}

export function misaligned(alignments) {
  if (alignments.length === 0) return ['no LOAD segments']
  return alignments.filter((a) => !(a >= MIN_ALIGN)).map((a) => `0x${a.toString(16)}`)
}

function hostTag() {
  if (process.platform === 'win32') return 'windows-x86_64'
  if (process.platform === 'darwin') return 'darwin-x86_64'
  return 'linux-x86_64'
}

function findNdk() {
  for (const v of ['NDK_HOME', 'ANDROID_NDK_HOME', 'ANDROID_NDK_LATEST_HOME']) {
    if (process.env[v] && existsSync(process.env[v])) return process.env[v]
  }
  const sdks = [
    process.env.ANDROID_HOME,
    process.env.ANDROID_SDK_ROOT,
    process.env.LOCALAPPDATA && join(process.env.LOCALAPPDATA, 'Android', 'Sdk'),
    join(homedir(), 'Library', 'Android', 'sdk'),
    join(homedir(), 'Android', 'Sdk'),
  ].filter(Boolean)
  for (const sdk of sdks) {
    const dir = join(sdk, 'ndk')
    if (!existsSync(dir)) continue
    const newest = newestVersion(readdirSync(dir))
    if (newest) return join(dir, newest)
  }
  return null
}

function fail(message) {
  console.error(`build-android: ${message}`)
  process.exit(1)
}

function main() {
  const release = process.argv.includes('--release')
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
  const manifest = join(root, 'Cargo.toml')
  const env = { ...process.env }

  const linkerVar = 'CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER'
  let toolchain
  if (env[linkerVar]) {
    toolchain = dirname(env[linkerVar])
  } else {
    const ndk = findNdk()
    if (!ndk) fail('no Android NDK found; set NDK_HOME or install Android NDK')
    toolchain = join(ndk, 'toolchains', 'llvm', 'prebuilt', hostTag(), 'bin')
    const clang = join(toolchain, `${TARGET}${API}-clang${process.platform === 'win32' ? '.cmd' : ''}`)
    if (!existsSync(clang)) fail(`${clang} does not exist`)
    env.CC_aarch64_linux_android = clang
    env.AR_aarch64_linux_android = join(toolchain, `llvm-ar${process.platform === 'win32' ? '.exe' : ''}`)
    env[linkerVar] = clang
  }

  // Ensure 16 KB max-page-size alignment for Android 15+ devices
  const rustflags = env.CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS ?? ''
  if (!rustflags.includes('max-page-size')) {
    env.CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS = `${rustflags} -C link-arg=-Wl,-z,max-page-size=16384`.trim()
  }

  const args = ['build', '--manifest-path', manifest, '--target', TARGET, '-p', 'fastime-android']
  if (release) args.push('--release')
  const built = spawnSync('cargo', args, { stdio: 'inherit', env })
  if (built.status !== 0) fail(`cargo exited with ${built.status}`)

  const lib = join(root, 'target', TARGET, release ? 'release' : 'debug', LIB)
  const readelf = join(toolchain, `llvm-readelf${process.platform === 'win32' ? '.exe' : ''}`)
  const read = spawnSync(readelf, ['-lW', lib], { encoding: 'utf8' })
  if (read.status !== 0) fail(`llvm-readelf failed on ${lib}: ${read.stderr}`)
  const bad = misaligned(loadAlignments(read.stdout))
  if (bad.length > 0) fail(`${LIB} has LOAD segments below 16 KB alignment: ${bad.join(', ')}`)

  const dest = join(root, 'android-app', 'app', 'src', 'main', 'jniLibs', ABI)
  mkdirSync(dest, { recursive: true })
  copyFileSync(lib, join(dest, LIB))
  console.log(`build-android: ${LIB} (${release ? 'release' : 'debug'}) -> ${dest}`)
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) main()
