use std::path::Path;
use std::sync::Arc;

use jni::JNIEnv;
use jni::objects::{JClass, JFloatArray, JObject, JObjectArray, JString, JValue};
use jni::sys::{jboolean, jint, jlong, jobjectArray, jstring};
use tinyasr::{Models, Transcription, Word};

const WORD_CLASS: &str = "com/nexo/asr/plugin/TinyAsrWord";
const WORD_CTOR_SIG: &str = "(Ljava/lang/String;JJZ)V";
const RUNTIME_EXCEPTION_CLASS: &str = "java/lang/RuntimeException";

struct LoadedModels {
    models: Models,
    lid: Option<tinyasr::lid::Model>,
}

struct ActiveTranscription {
    // Drop order matches field declaration order in Rust: `inner` MUST be
    // dropped before `_owner` so the borrowed `&Models` stays valid until drop.
    inner: Transcription<'static>,
    _owner: Arc<LoadedModels>,
}

fn throw_runtime(env: &mut JNIEnv<'_>, message: &str) {
    if !env.exception_check().unwrap_or(false) {
        let _ = env.throw_new(RUNTIME_EXCEPTION_CLASS, message);
    }
}

fn optional_jstring(env: &mut JNIEnv<'_>, value: JString<'_>) -> Result<Option<String>, String> {
    if value.is_null() {
        return Ok(None);
    }
    let s: String = env
        .get_string(&value)
        .map_err(|e| format!("Failed to read JNI string: {e}"))?
        .into();
    let trimmed = s.trim();
    if trimmed.is_empty() {
        Ok(None)
    } else {
        Ok(Some(trimmed.to_owned()))
    }
}

fn required_jstring(
    env: &mut JNIEnv<'_>,
    value: JString<'_>,
    name: &str,
) -> Result<String, String> {
    optional_jstring(env, value)?
        .ok_or_else(|| format!("Required argument '{name}' must not be null or empty"))
}

fn read_pcm_array(env: &JNIEnv<'_>, pcm: &JFloatArray<'_>) -> Result<Vec<f32>, String> {
    if pcm.is_null() {
        return Ok(Vec::new());
    }
    let len = env
        .get_array_length(pcm)
        .map_err(|e| format!("Failed to read PCM array length: {e}"))?;
    if len <= 0 {
        return Ok(Vec::new());
    }
    let mut samples = vec![0.0f32; len as usize];
    env.get_float_array_region(pcm, 0, &mut samples)
        .map_err(|e| format!("Failed to copy PCM samples: {e}"))?;
    Ok(samples)
}

fn seconds_to_millis(seconds: f32) -> i64 {
    if !seconds.is_finite() || seconds <= 0.0 {
        0
    } else {
        (f64::from(seconds) * 1000.0).round() as i64
    }
}

fn normalize_code_match(a: &str, b: &str) -> bool {
    a.len() == b.len()
        && a.bytes().zip(b.bytes()).all(|(x, y)| {
            x.eq_ignore_ascii_case(&y) || (matches!(x, b'-' | b'_') && matches!(y, b'-' | b'_'))
        })
}

fn resolve_language(supported: &[&str], requested: Option<&str>) -> Result<String, String> {
    if supported.is_empty() {
        return Err("TinyASR model exposes no supported languages".to_owned());
    }
    if let Some(raw) = requested {
        let trimmed = raw.trim();
        if !trimmed.is_empty() && !trimmed.eq_ignore_ascii_case("auto") {
            if let Some(&exact) = supported
                .iter()
                .find(|&&c| normalize_code_match(c, trimmed))
            {
                return Ok(exact.to_owned());
            }
            let req_base = trimmed.split(['-', '_']).next().unwrap_or(trimmed);
            if let Some(&matched) = supported.iter().find(|&&c| {
                let c_base = c.split(['-', '_']).next().unwrap_or(c);
                normalize_code_match(c_base, req_base)
            }) {
                return Ok(matched.to_owned());
            }
        }
    }
    Ok(supported[0].to_owned())
}

fn words_to_java_array<'local>(
    env: &mut JNIEnv<'local>,
    words: &[Word],
) -> Result<JObjectArray<'local>, String> {
    let word_class = env
        .find_class(WORD_CLASS)
        .map_err(|e| format!("Failed to find {WORD_CLASS}: {e}"))?;
    let array = env
        .new_object_array(words.len() as i32, &word_class, JObject::null())
        .map_err(|e| format!("Failed to allocate TinyAsrWord array: {e}"))?;

    for (index, word) in words.iter().enumerate() {
        let text_obj = env
            .new_string(&word.text)
            .map_err(|e| format!("Failed to allocate word JNI string: {e}"))?;
        let start_ms = seconds_to_millis(word.start);
        let end_ms = seconds_to_millis(word.end).max(start_ms);
        let join_flag: jboolean = u8::from(word.join);
        let word_obj = env
            .new_object(
                &word_class,
                WORD_CTOR_SIG,
                &[
                    JValue::Object(&text_obj),
                    JValue::Long(start_ms),
                    JValue::Long(end_ms),
                    JValue::Bool(join_flag),
                ],
            )
            .map_err(|e| format!("Failed to construct TinyAsrWord: {e}"))?;
        env.set_object_array_element(&array, index as i32, &word_obj)
            .map_err(|e| format!("Failed to set TinyAsrWord array element: {e}"))?;
        let _ = env.delete_local_ref(word_obj);
        let _ = env.delete_local_ref(text_obj);
    }

    Ok(array)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nexo_asr_plugin_TinyAsrNative_nativeVersion(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
) -> jint {
    tinyasr::version() as jint
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nexo_asr_plugin_TinyAsrNative_nativeLoad<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    asr_path: JString<'local>,
    vad_path: JString<'local>,
    para_path: JString<'local>,
    lid_path: JString<'local>,
    threads: jint,
) -> jlong {
    let result = (|| -> Result<jlong, String> {
        let asr = required_jstring(&mut env, asr_path, "asrPath")?;
        let vad = required_jstring(&mut env, vad_path, "vadPath")?;
        let para = optional_jstring(&mut env, para_path)?;
        let lid = optional_jstring(&mut env, lid_path)?;
        let thread_count = threads.clamp(1, 8) as usize;

        let mut models =
            Models::load_file(&asr, &vad).map_err(|e| format!("TinyASR model load failed: {e}"))?;
        if let Some(ref para_file) = para {
            models
                .set_para_file(Some(Path::new(para_file)))
                .map_err(|e| format!("TinyPar load failed: {e}"))?;
        }
        models.set_threads(thread_count);

        let loaded_lid = match lid {
            Some(ref lid_file) => {
                let mut lid_model = tinyasr::lid::Model::from_file(lid_file)
                    .map_err(|e| format!("TinyLID load failed: {e}"))?;
                let vad_bytes =
                    std::fs::read(&vad).map_err(|e| format!("Failed to read VAD for LID: {e}"))?;
                lid_model
                    .set_vad(&vad_bytes)
                    .map_err(|e| format!("TinyLID set_vad failed: {e}"))?;
                lid_model.set_threads(thread_count);
                Some(lid_model)
            }
            None => None,
        };

        let boxed = Arc::new(LoadedModels {
            models,
            lid: loaded_lid,
        });
        Ok(Arc::into_raw(boxed) as jlong)
    })();

    match result {
        Ok(handle) => handle,
        Err(msg) => {
            throw_runtime(&mut env, &msg);
            0
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nexo_asr_plugin_TinyAsrNative_nativeRelease(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    models_handle: jlong,
) {
    if models_handle == 0 {
        return;
    }
    // SAFETY: `models_handle` was created by `Arc::into_raw` in `nativeLoad`
    // and is released exactly once here.
    unsafe {
        drop(Arc::from_raw(models_handle as *const LoadedModels));
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nexo_asr_plugin_TinyAsrNative_nativeSupportedLangs<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    models_handle: jlong,
) -> jobjectArray {
    if models_handle == 0 {
        throw_runtime(&mut env, "TinyASR models handle is null");
        return std::ptr::null_mut();
    }
    // SAFETY: `models_handle` is a live `Arc<LoadedModels>` pointer while held by caller.
    let loaded = unsafe { &*(models_handle as *const LoadedModels) };
    let langs = loaded.models.langs();

    let result = (|| -> Result<JObjectArray<'local>, String> {
        let string_class = env
            .find_class("java/lang/String")
            .map_err(|e| format!("Failed to find java/lang/String: {e}"))?;
        let array = env
            .new_object_array(langs.len() as i32, &string_class, JObject::null())
            .map_err(|e| format!("Failed to allocate langs array: {e}"))?;
        for (idx, code) in langs.iter().enumerate() {
            let jstr = env
                .new_string(code)
                .map_err(|e| format!("Failed to allocate lang string: {e}"))?;
            env.set_object_array_element(&array, idx as i32, &jstr)
                .map_err(|e| format!("Failed to populate langs array: {e}"))?;
            let _ = env.delete_local_ref(jstr);
        }
        Ok(array)
    })();

    match result {
        Ok(array) => array.into_raw(),
        Err(msg) => {
            throw_runtime(&mut env, &msg);
            std::ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nexo_asr_plugin_TinyAsrNative_nativeDetectLanguage<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    models_handle: jlong,
    pcm_16k: JFloatArray<'local>,
) -> jstring {
    if models_handle == 0 {
        throw_runtime(&mut env, "TinyASR models handle is null");
        return std::ptr::null_mut();
    }
    // SAFETY: `models_handle` is a live `Arc<LoadedModels>` pointer while held by caller.
    let loaded = unsafe { &*(models_handle as *const LoadedModels) };
    let Some(ref lid) = loaded.lid else {
        return std::ptr::null_mut();
    };

    let result = (|| -> Result<Option<String>, String> {
        let samples = read_pcm_array(&env, &pcm_16k)?;
        if samples.is_empty() {
            return Ok(None);
        }
        let candidates = loaded.models.langs();
        Ok(lid.detect(&samples, &candidates).map(|(lang, _prob)| lang))
    })();

    match result {
        Ok(Some(lang)) => match env.new_string(lang) {
            Ok(s) => s.into_raw(),
            Err(e) => {
                throw_runtime(&mut env, &format!("Failed to allocate detected lang: {e}"));
                std::ptr::null_mut()
            }
        },
        Ok(None) => std::ptr::null_mut(),
        Err(msg) => {
            throw_runtime(&mut env, &msg);
            std::ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nexo_asr_plugin_TinyAsrNative_nativeStartSession<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    models_handle: jlong,
    language: JString<'local>,
    beam: jint,
) -> jlong {
    if models_handle == 0 {
        throw_runtime(&mut env, "TinyASR models handle is null");
        return 0;
    }

    let result = (|| -> Result<jlong, String> {
        let requested_lang = optional_jstring(&mut env, language)?;
        let raw_ptr = models_handle as *const LoadedModels;
        // SAFETY: `models_handle` came from `Arc::into_raw`; incrementing strong
        // count before `Arc::from_raw` clones ownership without consuming caller's handle.
        let owner = unsafe {
            Arc::increment_strong_count(raw_ptr);
            Arc::from_raw(raw_ptr)
        };
        let resolved_lang = resolve_language(&owner.models.langs(), requested_lang.as_deref())?;
        let beam_width = if beam <= 0 {
            tinyasr::DEFAULT_BEAM
        } else {
            beam as usize
        };

        let models_ptr: *const Models = &owner.models;
        // SAFETY: `owner` keeps `LoadedModels` alive on the heap at a stable
        // address for the entire lifetime of `ActiveTranscription`, and struct
        // field drop order guarantees `inner` drops before `_owner`.
        let models_ref: &'static Models = unsafe { &*models_ptr };
        let inner = Transcription::new(models_ref, &resolved_lang, beam_width)
            .map_err(|e| format!("TinyASR session creation failed: {e}"))?;

        let session = Box::new(ActiveTranscription {
            inner,
            _owner: owner,
        });
        Ok(Box::into_raw(session) as jlong)
    })();

    match result {
        Ok(handle) => handle,
        Err(msg) => {
            throw_runtime(&mut env, &msg);
            0
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nexo_asr_plugin_TinyAsrNative_nativePushPcm<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    session_handle: jlong,
    pcm_16k: JFloatArray<'local>,
) -> jobjectArray {
    if session_handle == 0 {
        throw_runtime(&mut env, "TinyASR session handle is null");
        return std::ptr::null_mut();
    }
    // SAFETY: `session_handle` is a live `Box<ActiveTranscription>` owned by caller.
    let session = unsafe { &mut *(session_handle as *mut ActiveTranscription) };

    let result = (|| -> Result<JObjectArray<'local>, String> {
        let samples = read_pcm_array(&env, &pcm_16k)?;
        if !samples.is_empty() {
            session.inner.push(&samples);
        }
        let mut emitted = Vec::new();
        for piece in session.inner.by_ref() {
            emitted.extend(piece);
        }
        words_to_java_array(&mut env, &emitted)
    })();

    match result {
        Ok(array) => array.into_raw(),
        Err(msg) => {
            throw_runtime(&mut env, &msg);
            std::ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nexo_asr_plugin_TinyAsrNative_nativeFinishSession<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    session_handle: jlong,
) -> jobjectArray {
    if session_handle == 0 {
        throw_runtime(&mut env, "TinyASR session handle is null");
        return std::ptr::null_mut();
    }
    // SAFETY: `session_handle` is a live `Box<ActiveTranscription>` owned by caller.
    let session = unsafe { &mut *(session_handle as *mut ActiveTranscription) };

    session.inner.finish();
    let mut emitted = Vec::new();
    for piece in session.inner.by_ref() {
        emitted.extend(piece);
    }

    match words_to_java_array(&mut env, &emitted) {
        Ok(array) => array.into_raw(),
        Err(msg) => {
            throw_runtime(&mut env, &msg);
            std::ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_nexo_asr_plugin_TinyAsrNative_nativeCloseSession(
    _env: JNIEnv<'_>,
    _class: JClass<'_>,
    session_handle: jlong,
) {
    if session_handle == 0 {
        return;
    }
    // SAFETY: `session_handle` was created by `Box::into_raw` in `nativeStartSession`
    // and is released exactly once here.
    unsafe {
        drop(Box::from_raw(session_handle as *mut ActiveTranscription));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolve_language_matches_exact_and_subtag() {
        let supported = ["en", "es", "it", "pt"];
        assert_eq!(resolve_language(&supported, Some("es")).unwrap(), "es");
        assert_eq!(resolve_language(&supported, Some("ES")).unwrap(), "es");
        assert_eq!(resolve_language(&supported, Some("pt-BR")).unwrap(), "pt");
        assert_eq!(resolve_language(&supported, Some("en_US")).unwrap(), "en");
        assert_eq!(resolve_language(&supported, Some("auto")).unwrap(), "en");
        assert_eq!(resolve_language(&supported, None).unwrap(), "en");
        assert_eq!(resolve_language(&supported, Some("ja")).unwrap(), "en");
    }

    #[test]
    fn seconds_to_millis_clamps_invalid_values() {
        assert_eq!(seconds_to_millis(-1.0), 0);
        assert_eq!(seconds_to_millis(f32::NAN), 0);
        assert_eq!(seconds_to_millis(0.0), 0);
        assert_eq!(seconds_to_millis(1.2345), 1235);
    }
}
