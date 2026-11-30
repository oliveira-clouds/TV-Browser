//! Núcleo Rust do bloqueio de anúncios: engine do Brave (adblock-rust) via JNI.
//! Snapshot em disco para inicialização rápida; consultas bloqueadas pelo Mutex.
use adblock::engine::Engine;
use adblock::lists::{FilterSet, ParseOptions};
use adblock::request::Request;
use jni::objects::{JObject, JObjectArray, JString};
use jni::sys::{jboolean, jsize, jstring};
use jni::JNIEnv;
use std::sync::Mutex;

static ENGINE: Mutex<Option<Engine>> = Mutex::new(None);

fn txt(env: &mut JNIEnv, j: &JString) -> String {
    env.get_string(j).map(String::from).unwrap_or_default()
}

fn esc(s: &str) -> String {
    let mut o = String::with_capacity(s.len() + 8);
    for c in s.chars() {
        match c {
            '"' => o.push_str("\\\""),
            '\\' => o.push_str("\\\\"),
            '\n' => o.push_str("\\n"),
            '\r' => o.push_str("\\r"),
            '\t' => o.push_str("\\t"),
            c if (c as u32) < 0x20 => o.push_str(&format!("\\u{:04x}", c as u32)),
            c => o.push(c),
        }
    }
    o
}

fn jstr(env: &mut JNIEnv, s: String) -> jstring {
    env.new_string(s).map(|v| v.into_raw()).unwrap_or(std::ptr::null_mut())
}

/// init(snapshot, filter_paths[]) -> true. Caminho rápido: desserializa o
/// snapshot; senão reconstrói o motor a partir das listas e regrava o snapshot.
#[no_mangle]
pub extern "system" fn Java_com_tvbrowser_Adblock_jniInit(
    mut env: JNIEnv,
    _this: JObject,
    snapshot: JString,
    filters: JObjectArray,
) -> jboolean {
    let snap_path = txt(&mut env, &snapshot);

    let mut engine = Engine::default();
    let loaded = std::fs::read(&snap_path)
        .ok()
        .filter(|b| !b.is_empty())
        .map(|b| engine.deserialize(&b).is_ok())
        .unwrap_or(false);

    if !loaded {
        let n = env.get_array_length(&filters).unwrap_or(0) as jsize;
        let mut set = FilterSet::new(false);
        for i in 0..n {
            let obj = match env.get_object_array_element(&filters, i) {
                Ok(o) => o,
                Err(_) => continue,
            };
            let raw = txt(&mut env, &JString::from_raw(obj.as_raw()));
            // o Kotlin passa caminhos dos arquivos de listas; lê o conteúdo
            // (se não for um caminho válido, usa a string direta como lista)
            let text = std::fs::read_to_string(&raw).unwrap_or(raw);
            if !text.is_empty() {
                set.add_filter_list(text, ParseOptions::default());
            }
        }
        engine = Engine::new_with_filter_set(set);
        let _ = std::fs::write(&snap_path, engine.serialize());
    }

    match ENGINE.lock() {
        Ok(mut g) => {
            *g = Some(engine);
            1
        }
        Err(_) => 0,
    }
}

/// check(url, source_url, request_type) -> true quando a requisição deve ser bloqueada.
#[no_mangle]
pub extern "system" fn Java_com_tvbrowser_Adblock_jniCheck(
    mut env: JNIEnv,
    _this: JObject,
    url: JString,
    source: JString,
    rtype: JString,
) -> jboolean {
    let guard = match ENGINE.lock() {
        Ok(g) => g,
        Err(_) => return 0,
    };
    let engine = match guard.as_ref() {
        Some(e) => e,
        None => return 0,
    };
    let url = txt(&mut env, &url);
    let source = txt(&mut env, &source);
    let rtype = txt(&mut env, &rtype);
    match Request::new(&url, &source, &rtype, "get") {
        Ok(r) => engine.check_network_request(&r).should_block() as jboolean,
        Err(_) => 0,
    }
}

/// cosmetic(url) -> {"hide":["sel",...],"js":"..."} — regras específicas do site + scriptlets.
#[no_mangle]
pub extern "system" fn Java_com_tvbrowser_Adblock_jniCosmetic(
    mut env: JNIEnv,
    _this: JObject,
    url: JString,
) -> jstring {
    let guard = match ENGINE.lock() {
        Ok(g) => g,
        Err(_) => return std::ptr::null_mut(),
    };
    let engine = match guard.as_ref() {
        Some(e) => e,
        None => return std::ptr::null_mut(),
    };
    let url = txt(&mut env, &url);
    let r = engine.url_cosmetic_resources(&url);

    let mut json = String::from("{\"hide\":[");
    for (i, s) in r.hide_selectors.iter().enumerate() {
        if i > 0 {
            json.push(',');
        }
        json.push('"');
        json.push_str(&esc(s));
        json.push('"');
    }
    json.push_str("],\"js\":\"");
    json.push_str(&esc(&r.injected_script));
    json.push_str("\"}");
    jstr(&mut env, json)
}

/// generic(url, classes, ids) -> ["sel",...] — regras genéricas (##.classe) para as
/// classes/ids coletados na página; respeita exceções e $generichide.
#[no_mangle]
pub extern "system" fn Java_com_tvbrowser_Adblock_jniGeneric(
    mut env: JNIEnv,
    _this: JObject,
    url: JString,
    classes: JString,
    ids: JString,
) -> jstring {
    let guard = match ENGINE.lock() {
        Ok(g) => g,
        Err(_) => return std::ptr::null_mut(),
    };
    let engine = match guard.as_ref() {
        Some(e) => e,
        None => return std::ptr::null_mut(),
    };
    let url = txt(&mut env, &url);
    let classes = txt(&mut env, &classes);
    let ids = txt(&mut env, &ids);

    let r = engine.url_cosmetic_resources(&url);
    if r.generichide {
        return jstr(&mut env, "[]".to_string());
    }
    let c: Vec<&str> = classes
        .split('\u{1}')
        .flat_map(|s| s.split(' '))
        .filter(|s| !s.is_empty())
        .collect();
    let i: Vec<&str> = ids.split('\u{1}').filter(|s| !s.is_empty()).collect();
    let sels = engine.hidden_class_id_selectors(c.iter().map(|s| *s), i.iter().map(|s| *s), &r.exceptions);

    let mut json = String::from("[");
    for (n, s) in sels.iter().enumerate() {
        if n > 0 {
            json.push(',');
        }
        json.push('"');
        json.push_str(&esc(s));
        json.push('"');
    }
    json.push(']');
    jstr(&mut env, json)
}
