//! Settings, dictionary management, learning inspection and hints API for the
//! standalone Android app (`cn.yuxiaoqiu.fastime`).
//!
//! Pure Rust with zero Android dependencies so every operation is tested on
//! the desktop (`cargo test -p fastime-android`). The thin Android JNI bridge
//! lives in `settings_jni.rs`.

use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use fastime_config::{ForgetRequest, HostConfig, ImeDirs, MergeKind, pending_merges, request_merge};
use fastime_dict::catalog::{Catalog, CatalogEntry};
use fastime_dict::format::upgrade::upgrade_in_place;
use fastime_dict::rime::{ImportOptions, import as import_rime_dict};
use fastime_dict::{DictError, DictFile, DictKind, SyllableTable};
use fastime_engine::learn::{FileLearner, MemoryLearner};
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Serialize)]
pub struct DictInfo {
    pub file: String,
    pub id: String,
    pub name: String,
    pub description: String,
    pub authors: Vec<String>,
    pub license: String,
    pub languages: Vec<String>,
    pub kind: String,
    pub schemes: Vec<String>,
    pub toned: bool,
    pub version: String,
    pub entries: u64,
    pub size_bytes: u64,
    pub enabled: bool,
    pub priority: i32,
    pub state: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct ImportSummary {
    pub file: String,
    pub name: String,
    pub entries: u64,
    pub toned: bool,
    pub license: String,
    pub upgraded: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct LearnedItem {
    pub text: String,
    pub code: Option<String>,
    pub count: u32,
    pub is_user_word: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct LearnedSummary {
    pub total_words: usize,
    pub total_weights: usize,
    pub items: Vec<LearnedItem>,
}

#[derive(Debug, Clone, Serialize)]
pub struct HintsStatus {
    pub count: usize,
    pub sample: Vec<String>,
}

#[derive(Debug, Clone, Serialize)]
pub struct LearnTransferSummary {
    pub words: usize,
    pub weights: usize,
    pub choices: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct LearnManifest {
    format: u32,
    kind: String,
}

const LEARN_MANIFEST_FILE: &str = "manifest.json";
const LEARN_MANIFEST_FORMAT: u32 = 1;
const LEARN_MANIFEST_KIND: &str = "ime-learn";

fn kind_label(kind: DictKind) -> &'static str {
    match kind {
        DictKind::Chinese => "chinese",
        DictKind::Latin => "latin",
        DictKind::Mixed => "mixed",
        DictKind::Symbol => "symbol",
    }
}

fn now_unix() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

/// Loads `host.json` from `<root>` (normalized; returns defaults when absent).
pub fn load_config(root: impl AsRef<Path>) -> Result<HostConfig, String> {
    let dirs = ImeDirs::new(root.as_ref());
    fastime_config::load(&dirs.root).map_err(|e| e.to_string())
}

/// Validates and atomically writes `host.json` under `<root>`.
pub fn save_config_json(root: impl AsRef<Path>, json: &str) -> Result<HostConfig, String> {
    let dirs = ImeDirs::new(root.as_ref());
    dirs.ensure().map_err(|e| e.to_string())?;
    let cfg: HostConfig = serde_json::from_str(json).map_err(|e| format!("invalid config JSON: {e}"))?;
    let cfg = cfg.normalized();
    fastime_config::save(&dirs.root, &cfg).map_err(|e| e.to_string())?;
    Ok(cfg)
}

/// Lists every dictionary in `<root>/dicts/catalog.toml` enriched with `.mdict` v3 metadata.
pub fn list_dicts(root: impl AsRef<Path>) -> Result<Vec<DictInfo>, String> {
    let dirs = ImeDirs::new(root.as_ref());
    let dicts_dir = dirs.dicts();
    let mut catalog = Catalog::load(&dicts_dir).map_err(|e| e.to_string())?;
    catalog.entries.sort_by_key(|e| e.priority);

    let mut out = Vec::with_capacity(catalog.entries.len());
    for entry in catalog.entries {
        let path = dicts_dir.join(&entry.file);
        let size_bytes = std::fs::metadata(&path).map(|m| m.len()).unwrap_or(0);
        match DictFile::open(&path) {
            Ok(file) => {
                let m = file.meta();
                out.push(DictInfo {
                    file: entry.file,
                    id: m.id.clone(),
                    name: if m.name.is_empty() { entry.name } else { m.name.clone() },
                    description: m.description.clone(),
                    authors: m.authors.clone(),
                    license: if m.license.is_empty() {
                        entry.license
                    } else {
                        m.license.clone()
                    },
                    languages: m.languages.clone(),
                    kind: kind_label(m.kind).to_string(),
                    schemes: m.schemes.clone(),
                    toned: m.toned,
                    version: m.version.clone(),
                    entries: m.entries,
                    size_bytes,
                    enabled: entry.enabled,
                    priority: entry.priority,
                    state: "ready".into(),
                });
            }
            Err(DictError::NeedsUpgrade(_)) => {
                let meta = DictFile::metadata_of(&path).ok().map(|(_, m)| m);
                out.push(DictInfo {
                    file: entry.file,
                    id: meta.as_ref().map(|m| m.id.clone()).unwrap_or_default(),
                    name: entry.name,
                    description: meta.as_ref().map(|m| m.description.clone()).unwrap_or_default(),
                    authors: meta.as_ref().map(|m| m.authors.clone()).unwrap_or_default(),
                    license: entry.license,
                    languages: meta.as_ref().map(|m| m.languages.clone()).unwrap_or_default(),
                    kind: meta
                        .as_ref()
                        .map(|m| kind_label(m.kind).to_string())
                        .unwrap_or_else(|| "chinese".into()),
                    schemes: meta.as_ref().map(|m| m.schemes.clone()).unwrap_or_default(),
                    toned: meta.as_ref().is_some_and(|m| m.toned),
                    version: meta.as_ref().map(|m| m.version.clone()).unwrap_or_default(),
                    entries: entry.entries,
                    size_bytes,
                    enabled: entry.enabled,
                    priority: entry.priority,
                    state: "needs_upgrade".into(),
                });
            }
            Err(e) => {
                out.push(DictInfo {
                    file: entry.file,
                    id: String::new(),
                    name: entry.name,
                    description: e.to_string(),
                    authors: Vec::new(),
                    license: entry.license,
                    languages: Vec::new(),
                    kind: "chinese".into(),
                    schemes: Vec::new(),
                    toned: false,
                    version: String::new(),
                    entries: entry.entries,
                    size_bytes,
                    enabled: entry.enabled,
                    priority: entry.priority,
                    state: "error".into(),
                });
            }
        }
    }
    Ok(out)
}

/// Directly imports a precompiled `.mdict` file (zero YAML parsing on mobile).
/// Validates the binary header, upgrades v1/v2 in-place if needed, copies into
/// `<root>/dicts/` and upserts `catalog.toml`.
pub fn import_mdict(root: impl AsRef<Path>, src: impl AsRef<Path>) -> Result<ImportSummary, String> {
    let src = src.as_ref();
    if !src.is_file() {
        return Err(format!("file not found: {}", src.display()));
    }
    let dirs = ImeDirs::new(root.as_ref());
    dirs.ensure().map_err(|e| e.to_string())?;
    let dicts_dir = dirs.dicts();
    std::fs::create_dir_all(&dicts_dir).map_err(|e| e.to_string())?;

    let raw_name = src
        .file_name()
        .and_then(|n| n.to_str())
        .ok_or("invalid dictionary filename")?;
    let safe_name = sanitize_filename(raw_name);
    let dest_name = if safe_name.ends_with(".mdict") {
        safe_name
    } else {
        format!("{safe_name}.mdict")
    };
    let tmp_dest = dicts_dir.join(format!(".{dest_name}.import-{}", std::process::id()));
    let final_dest = dicts_dir.join(&dest_name);

    std::fs::copy(src, &tmp_dest).map_err(|e| format!("copy failed: {e}"))?;

    let mut upgraded = false;
    let open_res = match DictFile::open(&tmp_dest) {
        Ok(f) => Ok(f),
        Err(DictError::NeedsUpgrade(_)) => {
            let table = SyllableTable::new();
            match upgrade_in_place(&tmp_dest, &table) {
                Ok(_) => {
                    upgraded = true;
                    DictFile::open(&tmp_dest)
                }
                Err(e) => Err(e),
            }
        }
        Err(e) => Err(e),
    };

    let dict = match open_res {
        Ok(d) => d,
        Err(e) => {
            let _ = std::fs::remove_file(&tmp_dest);
            return Err(format!("invalid .mdict file: {e}"));
        }
    };
    let meta = dict.meta().clone();
    drop(dict);

    if let Err(e) = std::fs::rename(&tmp_dest, &final_dest) {
        let _ = std::fs::remove_file(&tmp_dest);
        return Err(format!("cannot install {}: {e}", final_dest.display()));
    }

    let mut catalog = Catalog::load(&dicts_dir).map_err(|e| e.to_string())?;
    let priority = catalog
        .get(&dest_name)
        .map(|e| e.priority)
        .unwrap_or_else(|| catalog.next_priority());
    let display_name = if meta.name.is_empty() {
        dest_name.trim_end_matches(".mdict").to_string()
    } else {
        meta.name.clone()
    };
    catalog.upsert(CatalogEntry {
        file: dest_name.clone(),
        name: display_name.clone(),
        enabled: true,
        priority,
        entries: meta.entries,
        license: meta.license.clone(),
        imported_unix: now_unix(),
    });
    catalog.save(&dicts_dir).map_err(|e| e.to_string())?;

    Ok(ImportSummary {
        file: dest_name,
        name: display_name,
        entries: meta.entries,
        toned: meta.toned,
        license: meta.license,
        upgraded,
    })
}

/// Imports a Rime `.dict.yaml` source tree into `<root>/dicts/` and registers it.
pub fn import_rime(
    root: impl AsRef<Path>,
    src: impl AsRef<Path>,
    license: Option<String>,
) -> Result<ImportSummary, String> {
    let dirs = ImeDirs::new(root.as_ref());
    dirs.ensure().map_err(|e| e.to_string())?;
    let dicts_dir = dirs.dicts();
    let table = SyllableTable::new();
    let opts = ImportOptions {
        license: license.filter(|s| !s.trim().is_empty()),
        ..Default::default()
    };
    let report = import_rime_dict(src.as_ref(), &dicts_dir, &opts, &table).map_err(|e| e.to_string())?;
    let dict = DictFile::open(&report.output).map_err(|e| e.to_string())?;
    let meta = dict.meta().clone();

    let mut catalog = Catalog::load(&dicts_dir).map_err(|e| e.to_string())?;
    let mut entry = CatalogEntry::from_report(&report, &meta);
    entry.priority = catalog
        .get(&entry.file)
        .map(|e| e.priority)
        .unwrap_or_else(|| catalog.next_priority());
    let file = entry.file.clone();
    let name = entry.name.clone();
    catalog.upsert(entry);
    catalog.save(&dicts_dir).map_err(|e| e.to_string())?;

    Ok(ImportSummary {
        file,
        name,
        entries: meta.entries,
        toned: meta.toned,
        license: meta.license,
        upgraded: false,
    })
}

/// Enables or disables a dictionary in `catalog.toml`.
pub fn set_dict_enabled(root: impl AsRef<Path>, file: &str, enabled: bool) -> Result<bool, String> {
    let dirs = ImeDirs::new(root.as_ref());
    let dicts_dir = dirs.dicts();
    let mut catalog = Catalog::load(&dicts_dir).map_err(|e| e.to_string())?;
    let changed = catalog.set_enabled(file, enabled);
    if changed {
        catalog.save(&dicts_dir).map_err(|e| e.to_string())?;
    }
    Ok(changed)
}

/// Moves a dictionary up (`delta < 0`) or down (`delta > 0`) in priority order.
pub fn move_dict(root: impl AsRef<Path>, file: &str, delta: i32) -> Result<bool, String> {
    let dirs = ImeDirs::new(root.as_ref());
    let dicts_dir = dirs.dicts();
    let mut catalog = Catalog::load(&dicts_dir).map_err(|e| e.to_string())?;
    catalog.entries.sort_by_key(|e| e.priority);
    let Some(idx) = catalog.entries.iter().position(|e| e.file == file) else {
        return Ok(false);
    };
    let target = if delta < 0 {
        idx.saturating_sub(1)
    } else {
        (idx + 1).min(catalog.entries.len().saturating_sub(1))
    };
    if target == idx {
        return Ok(false);
    }
    catalog.entries.swap(idx, target);
    for (i, entry) in catalog.entries.iter_mut().enumerate() {
        entry.priority = i as i32;
    }
    catalog.save(&dicts_dir).map_err(|e| e.to_string())?;
    Ok(true)
}

/// Removes a dictionary from `catalog.toml` and deletes its `.mdict` file.
pub fn remove_dict(root: impl AsRef<Path>, file: &str) -> Result<bool, String> {
    let dirs = ImeDirs::new(root.as_ref());
    let dicts_dir = dirs.dicts();
    let mut catalog = Catalog::load(&dicts_dir).map_err(|e| e.to_string())?;
    let removed = catalog.remove(file);
    if removed {
        catalog.save(&dicts_dir).map_err(|e| e.to_string())?;
        let path: PathBuf = dicts_dir.join(file);
        if path.is_file() {
            let _ = std::fs::remove_file(path);
        }
    }
    Ok(removed)
}

/// Reads effective learned tables (`learn/` plus any queued `learn/merge/` requests)
/// without mutating disk, so newly imported Meridian backups appear immediately.
fn effective_learner(dirs: &ImeDirs) -> Result<MemoryLearner, String> {
    let mut learner = FileLearner::read(&dirs.learn()).map_err(|e| e.to_string())?;
    for pending in pending_merges(dirs).unwrap_or_default() {
        let Ok(req) = pending.request else { continue };
        let Ok(incoming) = FileLearner::read(&pending.path) else {
            continue;
        };
        match req.kind {
            MergeKind::Add => learner.absorb(&incoming),
            MergeKind::Replace => learner = incoming,
        }
    }
    Ok(learner)
}

/// Reads the learned tables for display in settings (filtered by optional substring).
pub fn list_learned(root: impl AsRef<Path>, query: Option<&str>, limit: usize) -> Result<LearnedSummary, String> {
    let dirs = ImeDirs::new(root.as_ref());
    let learner = effective_learner(&dirs)?;
    let q = query.map(str::trim).filter(|s| !s.is_empty());

    let mut items: Vec<LearnedItem> = Vec::new();
    for ((code, text), &count) in learner.words() {
        if q.is_none_or(|needle| text.contains(needle) || code.contains(needle)) {
            items.push(LearnedItem {
                text: text.clone(),
                code: Some(code.clone()),
                count,
                is_user_word: true,
            });
        }
    }
    for (text, &count) in learner.weights() {
        if items.iter().any(|it| it.text == *text) {
            continue;
        }
        if q.is_none_or(|needle| text.contains(needle)) {
            items.push(LearnedItem {
                text: text.clone(),
                code: None,
                count,
                is_user_word: false,
            });
        }
    }
    items.sort_by(|a, b| b.count.cmp(&a.count).then_with(|| a.text.cmp(&b.text)));
    items.truncate(limit.clamp(1, 500));

    Ok(LearnedSummary {
        total_words: learner.words().len(),
        total_weights: learner.weights().len(),
        items,
    })
}

/// Exports the effective learned tables + Meridian-compatible `manifest.json` into `out_dir`.
pub fn export_learn_dir(root: impl AsRef<Path>, out_dir: impl AsRef<Path>) -> Result<LearnTransferSummary, String> {
    let dirs = ImeDirs::new(root.as_ref());
    let out = out_dir.as_ref();
    std::fs::create_dir_all(out).map_err(|e| e.to_string())?;
    let learner = effective_learner(&dirs)?;
    FileLearner::write_tables(out, &learner).map_err(|e| e.to_string())?;
    let manifest = LearnManifest {
        format: LEARN_MANIFEST_FORMAT,
        kind: LEARN_MANIFEST_KIND.into(),
    };
    let manifest_bytes = serde_json::to_vec(&manifest).map_err(|e| e.to_string())?;
    std::fs::write(out.join(LEARN_MANIFEST_FILE), manifest_bytes).map_err(|e| e.to_string())?;
    Ok(LearnTransferSummary {
        words: learner.words().len(),
        weights: learner.weights().len(),
        choices: learner.choices().len(),
    })
}

/// Validates an unpacked Meridian / FastIME learn backup directory (with optional `manifest.json`
/// and `user*.tsv` tables) and queues an atomic merge request for `:ime`.
pub fn import_learn_dir(
    root: impl AsRef<Path>,
    src_dir: impl AsRef<Path>,
    replace: bool,
) -> Result<LearnTransferSummary, String> {
    let src = src_dir.as_ref();
    let manifest_path = src.join(LEARN_MANIFEST_FILE);
    if manifest_path.is_file() {
        let text = std::fs::read_to_string(&manifest_path).map_err(|e| format!("manifest.json: {e}"))?;
        let manifest: LearnManifest = serde_json::from_str(&text).map_err(|e| format!("manifest.json: {e}"))?;
        if manifest.format > LEARN_MANIFEST_FORMAT {
            return Err(format!(
                "learn backup format {} is newer than supported",
                manifest.format
            ));
        }
        if manifest.kind != LEARN_MANIFEST_KIND {
            return Err(format!(
                "not a Meridian/FastIME learn backup (kind {:?})",
                manifest.kind
            ));
        }
    }
    let incoming = FileLearner::read(src).map_err(|e| format!("cannot read learned tables: {e}"))?;
    let summary = LearnTransferSummary {
        words: incoming.words().len(),
        weights: incoming.weights().len(),
        choices: incoming.choices().len(),
    };
    if summary.words == 0 && summary.weights == 0 && summary.choices == 0 {
        return Err("备份中未找到任何学习词条（缺少 user*.tsv 或内容为空）".into());
    }
    let dirs = ImeDirs::new(root.as_ref());
    dirs.ensure().map_err(|e| e.to_string())?;
    let kind = if replace { MergeKind::Replace } else { MergeKind::Add };
    request_merge(&dirs, kind, src).map_err(|e| e.to_string())?;
    Ok(summary)
}

/// Issues a forget request that the `:ime` process applies on next refresh.
pub fn forget_word(root: impl AsRef<Path>, text: &str) -> Result<(), String> {
    let dirs = ImeDirs::new(root.as_ref());
    dirs.ensure().map_err(|e| e.to_string())?;
    fastime_config::request_forget(&dirs, &ForgetRequest::Word { text: text.to_string() }).map_err(|e| e.to_string())
}

/// Requests forgetting all learned history.
pub fn forget_all(root: impl AsRef<Path>) -> Result<(), String> {
    let dirs = ImeDirs::new(root.as_ref());
    dirs.ensure().map_err(|e| e.to_string())?;
    fastime_config::request_forget(&dirs, &ForgetRequest::Everything).map_err(|e| e.to_string())
}

/// Returns the current context hints summary from `<root>/context/memory-hints.json`.
pub fn hints_status(root: impl AsRef<Path>) -> Result<HintsStatus, String> {
    let dirs = ImeDirs::new(root.as_ref());
    let hints = fastime_config::load_hints(&dirs).unwrap_or_default();
    let count = hints.len();
    let sample = hints.into_iter().take(12).collect();
    Ok(HintsStatus { count, sample })
}

/// Clears `<root>/context/memory-hints.json`.
pub fn clear_hints(root: impl AsRef<Path>) -> Result<(), String> {
    let dirs = ImeDirs::new(root.as_ref());
    let path = dirs.hints_file();
    if path.is_file() {
        std::fs::remove_file(path).map_err(|e| e.to_string())?;
    }
    Ok(())
}

fn sanitize_filename(raw: &str) -> String {
    let cleaned: String = raw
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_') {
                c
            } else {
                '_'
            }
        })
        .collect();
    let trimmed = cleaned.trim_start_matches('.');
    if trimmed.is_empty() {
        "dictionary.mdict".into()
    } else {
        trimmed.to_string()
    }
}

#[cfg(test)]
mod tests {
    use fastime_dict::{DictWriter, Metadata};
    use tempfile::tempdir;

    use super::*;

    fn build_sample_mdict(path: &Path, name: &str, toned: bool) {
        let table = SyllableTable::new();
        let mut w = DictWriter::new();
        if toned {
            w.add_toned("ni hao", "你好", fastime_dict::pack_tones(&[2, 3]), 1000);
        } else {
            w.add("ni hao", "你好", 1000);
        }
        let meta = Metadata {
            id: format!("test-{name}"),
            name: name.into(),
            description: "sample".into(),
            authors: vec!["FastIME".into()],
            license: "GPL-3.0-only".into(),
            languages: vec!["zh-Hans".into()],
            kind: DictKind::Chinese,
            schemes: vec!["pinyin".into(), "grid".into()],
            toned,
            ..Default::default()
        };
        w.write(path, &meta, &table).unwrap();
    }

    #[test]
    fn config_round_trips_through_json() {
        let tmp = tempdir().unwrap();
        let cfg = load_config(tmp.path()).unwrap();
        assert_eq!(cfg.page_size, 5);
        let updated = serde_json::json!({
            "version": 1,
            "scheme": "grid",
            "page_size": 7,
            "punctuation": "full_width",
            "learning": true,
            "private_apps": ["com.example.vault"],
            "debug_log": false,
            "context_apps": [],
            "prediction": true,
            "haptic_feedback": true,
            "key_preview": false,
            "keyboard_height_percent": 112,
            "long_press_ms": 260
        });
        let saved = save_config_json(tmp.path(), &updated.to_string()).unwrap();
        assert_eq!(saved.page_size, 7);
        assert!(!saved.key_preview);
        assert_eq!(load_config(tmp.path()).unwrap().keyboard_height_percent, 112);
    }

    #[test]
    fn direct_mdict_import_toggle_reorder_and_remove() {
        let tmp = tempdir().unwrap();
        let data = tmp.path().join("ime");
        let src_a = tmp.path().join("alpha.mdict");
        let src_b = tmp.path().join("beta.mdict");
        build_sample_mdict(&src_a, "alpha", true);
        build_sample_mdict(&src_b, "beta", false);

        let r1 = import_mdict(&data, &src_a).unwrap();
        assert!(r1.toned);
        assert_eq!(r1.entries, 1);
        let r2 = import_mdict(&data, &src_b).unwrap();
        assert!(!r2.toned);

        let list = list_dicts(&data).unwrap();
        assert_eq!(list.len(), 2);
        assert_eq!(list[0].name, "alpha");
        assert!(list[0].toned);
        assert_eq!(list[0].authors, vec!["FastIME"]);

        assert!(move_dict(&data, "beta.mdict", -1).unwrap());
        assert_eq!(list_dicts(&data).unwrap()[0].name, "beta");

        assert!(set_dict_enabled(&data, "alpha.mdict", false).unwrap());
        assert!(!list_dicts(&data).unwrap()[1].enabled);

        assert!(remove_dict(&data, "alpha.mdict").unwrap());
        assert_eq!(list_dicts(&data).unwrap().len(), 1);
    }

    #[test]
    fn meridian_learn_backup_exports_and_imports_immediately() {
        let tmp = tempdir().unwrap();
        let src_meridian = tmp.path().join("meridian-export");
        std::fs::create_dir_all(&src_meridian).unwrap();
        std::fs::write(src_meridian.join("manifest.json"), r#"{"format":1,"kind":"ime-learn"}"#).unwrap();
        std::fs::write(src_meridian.join("user.tsv"), "子午线\t12\n快速输入\t5\n").unwrap();
        std::fs::write(src_meridian.join("user-words.tsv"), "zi wu xian\t子午线\t4\n").unwrap();

        let data = tmp.path().join("fastime");
        let imp = import_learn_dir(&data, &src_meridian, false).unwrap();
        assert_eq!(imp.words, 1);
        assert_eq!(imp.weights, 2);

        // Pending merge is reflected immediately in list_learned before :ime wakes up.
        let listed = list_learned(&data, None, 50).unwrap();
        assert_eq!(listed.total_words, 1);
        assert_eq!(listed.total_weights, 2);
        assert_eq!(listed.items[0].text, "快速输入"); // weight=5 vs word=4

        // Round-trip export includes manifest.json + tables.
        let out_dir = tmp.path().join("exported");
        let exp = export_learn_dir(&data, &out_dir).unwrap();
        assert_eq!(exp.words, 1);
        assert!(out_dir.join("manifest.json").is_file());
        assert!(out_dir.join("user-words.tsv").is_file());
    }
}
