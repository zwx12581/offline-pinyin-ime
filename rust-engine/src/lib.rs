//! JNI bridge for the Rust candidate engine (Rust edition APK).
//! Java side: com.zwx.ime.RustEngine. All state lives in one
//! Mutex<Engine>; candidate queries are short and the IME already
//! serialises them, so a plain lock is fine and race-free.

mod engine;
mod tables;

use engine::Engine;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jint, jstring};
use jni::JNIEnv;
use std::sync::Mutex;

static ENGINE: Mutex<Option<Engine>> = Mutex::new(None);

fn jstr(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(|v| v.into()).unwrap_or_default()
}

/// Load lexicon + bigram from gz bytes (same assets the Java
/// engine loads). Returns true only when entries actually loaded.
#[no_mangle]
pub extern "system" fn Java_com_zwx_ime_RustEngine_nativeLoad(
    env: JNIEnv,
    _class: JClass,
    lexicon: JByteArray,
    bigram: JByteArray,
) -> jboolean {
    let lex = match env.convert_byte_array(&lexicon) {
        Ok(v) if !v.is_empty() => v,
        _ => return 0,
    };
    let big = env.convert_byte_array(&bigram).unwrap_or_default();
    let mut e = Engine::new();
    if e.load_bytes(&lex).is_err() || e.entry_count() == 0 {
        return 0;
    }
    if !big.is_empty() {
        let _ = e.load_bigram_bytes(&big);
    }
    e.warm_up();
    if let Ok(mut slot) = ENGINE.lock() {
        *slot = Some(e);
        1
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_zwx_ime_RustEngine_nativeReady(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    match ENGINE.lock() {
        Ok(slot) => {
            if slot.is_some() {
                1
            } else {
                0
            }
        }
        Err(_) => 0,
    }
}

/// Candidates as "consumed\ttext" lines. Empty string = no result
/// (Java falls back to its own engine).
#[no_mangle]
pub extern "system" fn Java_com_zwx_ime_RustEngine_nativeCandidates(
    mut env: JNIEnv,
    _class: JClass,
    code: JString,
    prev: JString,
    limit: jint,
    nine: jboolean,
    fuzzy_flags: jint,
) -> jstring {
    let code = jstr(&mut env, &code);
    let prev = jstr(&mut env, &prev);
    let mut out = String::new();
    if let Ok(mut slot) = ENGINE.lock() {
        if let Some(e) = slot.as_mut() {
            e.set_fuzzy(
                fuzzy_flags & 1 != 0,
                fuzzy_flags & 2 != 0,
                fuzzy_flags & 4 != 0,
                fuzzy_flags & 8 != 0,
            );
            let lim = if limit > 0 { limit as usize } else { 30 };
            let cands = if nine != 0 {
                e.candidates9(&code, &prev, lim)
            } else {
                e.candidates(&code, &prev, lim)
            };
            for c in cands {
                out.push_str(&c.consumed.to_string());
                out.push('\t');
                out.push_str(&c.text);
                out.push('\n');
            }
        }
    }
    match env.new_string(out) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
