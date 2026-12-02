# FastIME

> Fast, native, zero-copy Chinese & English input method engine in Rust — successor to the SunIME prototype and Meridian IME.

- **License**: GNU General Public License v3.0 (`GPL-3.0-only`)
- **Performance**: ~10 ms cold start (zero-copy `mmap` `.mdict` v3), sub-millisecond median keystroke latency (~0.44 ms p50 on 990k entries), ~6.7 MB engine private RAM.
- **Schemes**: Full Pinyin (`pinyin`), Zhuyin (`zhuyin`), and 9-column Zhupin (`grid` / 注拼) with native word-level tone filtering (`.mdict` v3 `TONE` section), English word assist, and optional dynamic ONNX Runtime language model reranking.

## Workspace Layout

| Crate | Purpose |
| --- | --- |
| `dict` (`fastime-dict`) | `.mdict` v3 binary format (`META` / `FST` / `POST` / `TEXT` / `TONE`) and Rime `.dict.yaml` importer |
| `engine` (`fastime-engine`) | Scheme parsers, syllable DAG lattice, beam sentence composer, English assist, learner |
| `proto` (`fastime-proto`) | Wire protocol and shared IDs between Windows TSF DLL and host |
| `session` (`fastime-session`) | Key state machine, punctuation, prediction, multi-session router |
| `config` (`fastime-config`) | `host.json`, data directories, forget/merge requests, open `memory-hints.json` contract |
| `cli` (`fastime`) | Offline CLI workbench (`import`, `lookup`, `keys`, `type`, `repl`, `bench`, `learn`) |
| `lm` (`fastime-lm`) | Optional ONNX Runtime dynamic scorer (`load-dynamic`, API 17) |
| `tsf` (`fastime_tsf.dll`) | Windows TSF COM text service (pure IPC forwarder, zero engine inside) |
| `host` (`fastime-host.exe`) | Windows background pipe server and Direct2D candidate window |
| `android` (`libfastime.so`) | Android `:ime` process Rust engine and JNI bridge |
| `tools/dict-pipeline` | Zero-dependency Node 24 DeepSeek batch tone-annotation pipeline for Rime dictionaries |

## Quick Start

```bash
# Run all Rust tests
cargo test --workspace

# Build CLI & compile a Rime .dict.yaml into .mdict v3
cargo run --release -p fastime-cli -- import path/to/dict.dict.yaml --license GPL-3.0-only

# Benchmark 30 everyday sentences
cargo run --release -p fastime-cli -- bench --scheme pinyin --tones none
```

## History

The original `SunIME` MVP commits are preserved in this repository (tagged `prototype-sunime`), merged with the full `src-tauri/ime` evolution history from Meridian.
