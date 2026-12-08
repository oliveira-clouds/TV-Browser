//! Núcleo Rust do bloqueio de anúncios: engine do Brave (adblock-rust) via JNI.
//! Snapshot em disco para inicialização rápida; consultas bloqueadas pelo Mutex.
use adblock::engine::Engine;
use adblock::lists::{FilterSet, ParseOptions};
use adblock::request::Request;
use adblock::resources::{Resource, ResourceType};
use jni::objects::{JObject, JObjectArray, JString};
use jni::sys::{jboolean, jsize, jstring};
use jni::JNIEnv;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Mutex;

static ENGINE: Mutex<Option<Engine>> = Mutex::new(None);
static RULES: AtomicUsize = AtomicUsize::new(0);

/// Corpo JS do script dedicado aos anúncios do player do YouTube
/// (bloco ===yt-player-ads.js do asset, decodificado no jniInit).
static YT_JS: Mutex<Option<String>> = Mutex::new(None);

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

/// Conta linhas de regra (ignora comentários e vazias) nas listas em disco.
fn count_rules(paths: &[String]) -> usize {
    let mut n = 0usize;
    for p in paths {
        if let Ok(text) = std::fs::read_to_string(p) {
            for line in text.lines() {
                let t = line.trim();
                if t.is_empty() || t.starts_with('!') || t.starts_with('[') {
                    continue;
                }
                n += 1;
            }
        }
    }
    n
}

/// Parseia o arquivo de scriptlets (assets/scriptlets.js copiado para filesDir
/// pelo Kotlin). Formato: linha `===nome.js alias1.js ...` seguida do corpo JS
/// (multi-linha) até o próximo header. O Resource.content exige base64, então
/// o corpo é codificado aqui no carregamento.
fn push_resource(out: &mut Vec<Resource>, name: String, aliases: Vec<String>, body: String) {
    use base64::Engine as _;
    out.push(Resource {
        name,
        aliases,
        kind: ResourceType::Template,
        content: base64::engine::general_purpose::STANDARD.encode(body.as_bytes()),
        dependencies: Vec::new(),
        permission: Default::default(),
    });
}

fn parse_scriptlet_resources(text: &str) -> Vec<Resource> {
    let mut out = Vec::new();
    let mut name = String::new();
    let mut aliases: Vec<String> = Vec::new();
    let mut body = String::new();
    for line in text.lines() {
        let t = line.trim_end();
        if t.is_empty() {
            continue;
        }
        if let Some(rest) = t.strip_prefix("===") {
            if !name.is_empty() && !body.is_empty() {
                push_resource(
                    &mut out,
                    std::mem::take(&mut name),
                    std::mem::take(&mut aliases),
                    std::mem::take(&mut body),
                );
            }
            let mut it = rest.split_whitespace();
            name = it.next().unwrap_or("").to_string();
            aliases = it.map(|s| s.to_string()).collect();
            body.clear();
        } else if !name.is_empty() {
            body.push_str(t);
            body.push('\n');
        }
    }
    if !name.is_empty() && !body.is_empty() {
        push_resource(&mut out, name, aliases, body);
    }
    out
}

/// init(snapshot, filter_paths[], resources_path) -> true. Caminho rápido: desserializa o
/// snapshot; senão reconstrói o motor a partir das listas e regrava o snapshot.
#[no_mangle]
pub extern "system" fn Java_com_tvbrowser_Adblock_jniInit(
    mut env: JNIEnv,
    _this: JObject,
    snapshot: JString,
    filters: JObjectArray,
    resources: JString,
) -> jboolean {
    let snap_path = txt(&mut env, &snapshot);
    let res_path = txt(&mut env, &resources);

    // caminhos das listas (lidos sempre: a contagem de regras vale também no
    // caminho rápido do snapshot)
    let n = env.get_array_length(&filters).unwrap_or(0) as jsize;
    let mut paths: Vec<String> = Vec::with_capacity(n as usize);
    for i in 0..n {
        if let Ok(o) = env.get_object_array_element(&filters, i) {
            paths.push(txt(&mut env, &JString::from(o)));
        }
    }

    let mut engine = Engine::default();
    let loaded = std::fs::read(&snap_path)
        .ok()
        .filter(|b| !b.is_empty())
        .map(|b| engine.deserialize(&b).is_ok())
        .unwrap_or(false);

    if !loaded {
        let mut set = FilterSet::new(false);
        for raw in &paths {
            // o Kotlin passa caminhos dos arquivos de listas; lê o conteúdo
            // (se não for um caminho válido, usa a string direta como lista)
            let text = std::fs::read_to_string(raw).unwrap_or_else(|_| raw.clone());
            if !text.is_empty() {
                set.add_filter_list(text, ParseOptions::default());
            }
        }
        engine = Engine::new_with_filter_set(set);
        let _ = std::fs::write(&snap_path, engine.serialize());
    }

    // Os resources (corpos JS dos scriptlets) não fazem parte do snapshot:
    // registramos sempre, tanto no caminho rápido quanto na reconstrução.
    let scriptlets = std::fs::read_to_string(&res_path)
        .map(|t| parse_scriptlet_resources(&t))
        .unwrap_or_default();

    if let Some(r) = scriptlets.iter().find(|r| r.name == "yt-player-ads.js") {
        use base64::Engine as _;
        if let Ok(b) = base64::engine::general_purpose::STANDARD.decode(&r.content) {
            if let Ok(s) = String::from_utf8(b) {
                if let Ok(mut g) = YT_JS.lock() {
                    *g = Some(s);
                }
            }
        }
    }

    if !scriptlets.is_empty() {
        engine.use_resources(scriptlets);
    }

    match ENGINE.lock() {
        Ok(mut g) => {
            *g = Some(engine);
            RULES.store(count_rules(&paths), Ordering::Relaxed);
            1
        }
        Err(_) => 0,
    }
}

/// stats() -> {"ok":bool,"rules":n} — estado do motor e nº aproximado de regras.
#[no_mangle]
pub extern "system" fn Java_com_tvbrowser_Adblock_jniStats(
    _env: JNIEnv,
    _this: JObject,
) -> jstring {
    let mut env = _env;
    let ok = match ENGINE.lock() {
        Ok(g) => g.is_some(),
        Err(_) => false,
    };
    let rules = RULES.load(Ordering::Relaxed);
    jstr(&mut env, format!("{{\"ok\":{},\"rules\":{}}}", ok, rules))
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

    // Anúncios do player do YouTube: script dedicado anexado ao JS injetado
    // nas páginas do YouTube (o engine não conhece essas regras).
    let mut js = r.injected_script;
    let lower = url.to_lowercase();
    if lower.contains("youtube.com") || lower.contains("youtu.be") {
        if let Ok(g) = YT_JS.lock() {
            if let Some(body) = g.as_ref() {
                js.push_str("\ntry{\n");
                js.push_str(body);
                js.push_str("\n}catch(e){}\n");
            }
        }
    }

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
    json.push_str(&esc(&js));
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
