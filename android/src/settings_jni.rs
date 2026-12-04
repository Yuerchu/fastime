//! JNI surface for the standalone FastIME Android settings UI
//! (`cn.yuxiaoqiu.fastime.data.SettingsBridge`).
#![allow(non_snake_case)]

use std::ptr::null_mut;

use jni::JNIEnv;
use jni::objects::{JClass, JString};
use jni::sys::{JNI_FALSE, JNI_TRUE, jboolean, jint, jstring};

use crate::jni::{IO, fail, guard, json_out, optional_string, string};
use crate::settings;

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeLoadConfig(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
) -> jstring {
    guard(&mut env, null_mut(), |env| {
        let root = string(env, &data_dir)?;
        let cfg = settings::load_config(root).map_err(|e| fail(IO, e))?;
        json_out(env, &cfg)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeSaveConfig(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
    config_json: JString,
) -> jstring {
    guard(&mut env, null_mut(), |env| {
        let root = string(env, &data_dir)?;
        let json = string(env, &config_json)?;
        let cfg = settings::save_config_json(root, &json).map_err(|e| fail(IO, e))?;
        json_out(env, &cfg)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeListDicts(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
) -> jstring {
    guard(&mut env, null_mut(), |env| {
        let root = string(env, &data_dir)?;
        let list = settings::list_dicts(root).map_err(|e| fail(IO, e))?;
        json_out(env, &list)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeImportMdict(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
    src_path: JString,
) -> jstring {
    guard(&mut env, null_mut(), |env| {
        let root = string(env, &data_dir)?;
        let src = string(env, &src_path)?;
        let summary = settings::import_mdict(root, src).map_err(|e| fail(IO, e))?;
        json_out(env, &summary)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeImportRime(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
    src_path: JString,
    license: JString,
) -> jstring {
    guard(&mut env, null_mut(), |env| {
        let root = string(env, &data_dir)?;
        let src = string(env, &src_path)?;
        let lic = optional_string(env, &license)?;
        let summary = settings::import_rime(root, src, lic).map_err(|e| fail(IO, e))?;
        json_out(env, &summary)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeSetDictEnabled(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
    file: JString,
    enabled: jboolean,
) -> jboolean {
    guard(&mut env, JNI_FALSE, |env| {
        let root = string(env, &data_dir)?;
        let file = string(env, &file)?;
        let ok = settings::set_dict_enabled(root, &file, enabled != JNI_FALSE).map_err(|e| fail(IO, e))?;
        Ok(if ok { JNI_TRUE } else { JNI_FALSE })
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeMoveDict(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
    file: JString,
    delta: jint,
) -> jboolean {
    guard(&mut env, JNI_FALSE, |env| {
        let root = string(env, &data_dir)?;
        let file = string(env, &file)?;
        let ok = settings::move_dict(root, &file, delta).map_err(|e| fail(IO, e))?;
        Ok(if ok { JNI_TRUE } else { JNI_FALSE })
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeRemoveDict(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
    file: JString,
) -> jboolean {
    guard(&mut env, JNI_FALSE, |env| {
        let root = string(env, &data_dir)?;
        let file = string(env, &file)?;
        let ok = settings::remove_dict(root, &file).map_err(|e| fail(IO, e))?;
        Ok(if ok { JNI_TRUE } else { JNI_FALSE })
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeListLearned(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
    query: JString,
    limit: jint,
) -> jstring {
    guard(&mut env, null_mut(), |env| {
        let root = string(env, &data_dir)?;
        let q = optional_string(env, &query)?;
        let summary = settings::list_learned(root, q.as_deref(), limit.max(1) as usize).map_err(|e| fail(IO, e))?;
        json_out(env, &summary)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeForgetWord(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
    text: JString,
) {
    guard(&mut env, (), |env| {
        let root = string(env, &data_dir)?;
        let text = string(env, &text)?;
        settings::forget_word(root, &text).map_err(|e| fail(IO, e))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeForgetAll(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
) {
    guard(&mut env, (), |env| {
        let root = string(env, &data_dir)?;
        settings::forget_all(root).map_err(|e| fail(IO, e))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeHintsStatus(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
) -> jstring {
    guard(&mut env, null_mut(), |env| {
        let root = string(env, &data_dir)?;
        let status = settings::hints_status(root).map_err(|e| fail(IO, e))?;
        json_out(env, &status)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeClearHints(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
) {
    guard(&mut env, (), |env| {
        let root = string(env, &data_dir)?;
        settings::clear_hints(root).map_err(|e| fail(IO, e))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeExportLearnDir(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
    out_dir: JString,
) -> jstring {
    guard(&mut env, null_mut(), |env| {
        let root = string(env, &data_dir)?;
        let out = string(env, &out_dir)?;
        let summary = settings::export_learn_dir(root, out).map_err(|e| fail(IO, e))?;
        json_out(env, &summary)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_cn_yuxiaoqiu_fastime_data_SettingsBridge_nativeImportLearnDir(
    mut env: JNIEnv,
    _class: JClass,
    data_dir: JString,
    src_dir: JString,
    replace: jboolean,
) -> jstring {
    guard(&mut env, null_mut(), |env| {
        let root = string(env, &data_dir)?;
        let src = string(env, &src_dir)?;
        let summary = settings::import_learn_dir(root, src, replace != JNI_FALSE).map_err(|e| fail(IO, e))?;
        json_out(env, &summary)
    })
}
