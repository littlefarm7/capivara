//! Ponte JNI para o app Android (`app.capivara.Native`).
//!
//! O Kotlin prepara os motores embutidos (Python, yt-dlp, ffmpeg, QuickJS), chama
//! `Native.start(configJson, host)` e recebe a porta do servidor local, que a
//! WebView abre. O servidor é o mesmo do desktop; o `host` recebe os avisos de
//! arquivo pronto, abrir/compartilhar e sair.

use crate::{api, engines, host, state};
use jni::objects::{GlobalRef, JClass, JObject, JString, JValue};
use jni::sys::jint;
use jni::{JNIEnv, JavaVM};
use serde::Deserialize;
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

#[derive(Deserialize)]
struct Config {
    /// pasta de dados (motores, modelos, configurações)
    data: String,
    /// pasta padrão dos downloads
    output: String,
    /// senha de acesso ao servidor local (outros apps do aparelho também enxergam 127.0.0.1)
    token: String,
    python: Option<String>,
    ytdlp: Option<String>,
    #[serde(default)]
    env: BTreeMap<String, String>,
}

static LAST_ERROR: Mutex<String> = Mutex::new(String::new());
static PORT: Mutex<i32> = Mutex::new(0);

struct JavaHost {
    vm: JavaVM,
    obj: GlobalRef,
}

impl JavaHost {
    fn call(&self, method: &str, sig: &str, path: Option<&Path>, flag: Option<bool>) {
        let Ok(mut env) = self.vm.attach_current_thread_permanently() else { return };
        let mut args: Vec<JValue> = vec![];
        let s;
        if let Some(p) = path {
            let Ok(js) = env.new_string(p.display().to_string()) else { return };
            s = js;
            args.push(JValue::Object(&s));
        }
        if let Some(b) = flag {
            args.push(JValue::Bool(b as u8));
        }
        if env.call_method(self.obj.as_obj(), method, sig, &args).is_err() {
            let _ = env.exception_clear();
        }
    }
}

impl host::Host for JavaHost {
    fn file_ready(&self, path: &Path) {
        self.call("onFileReady", "(Ljava/lang/String;)V", Some(path), None);
    }
    fn open(&self, path: &Path, share: bool) {
        self.call("onOpenFile", "(Ljava/lang/String;Z)V", Some(path), Some(share));
    }
    fn quit(&self) {
        self.call("onQuit", "()V", None, None);
    }
}

fn start(env: &mut JNIEnv, config: &JString, host_obj: &JObject) -> anyhow::Result<i32> {
    let cfg: String = env.get_string(config)?.into();
    let cfg: Config = serde_json::from_str(&cfg)?;
    let vm = env.get_java_vm()?;
    let obj = env.new_global_ref(host_obj)?;
    host::set(Box::new(JavaHost { vm, obj }));
    engines::set_embedded(engines::Embedded {
        python: cfg.python.map(PathBuf::from),
        ytdlp: cfg.ytdlp.map(PathBuf::from),
        env: cfg.env.into_iter().collect(),
    });
    let _ = state::DEFAULT_OUTPUT.set(PathBuf::from(&cfg.output));
    let paths = engines::Paths::new(Some(PathBuf::from(&cfg.data)))?;
    let token = cfg.token;

    let (tx, rx) = std::sync::mpsc::channel::<anyhow::Result<u16>>();
    std::thread::Builder::new().name("capivara-server".into()).spawn(move || {
        let rt = match tokio::runtime::Builder::new_multi_thread().enable_all().build() {
            Ok(rt) => rt,
            Err(e) => return drop(tx.send(Err(e.into()))),
        };
        rt.block_on(async move {
            let listener = match tokio::net::TcpListener::bind(("127.0.0.1", 0)).await {
                Ok(l) => l,
                Err(e) => return drop(tx.send(Err(e.into()))),
            };
            let port = listener.local_addr().map(|a| a.port()).unwrap_or(0);
            let st = state::AppState::new(paths, false, Some(token));
            let app = api::router(st);
            let _ = tx.send(Ok(port));
            let _ = axum::serve(listener, app).await;
        });
    })?;
    let port = rx.recv()??;
    Ok(port as i32)
}

/// `Native.start(configJson: String, host: Any): Int` — porta, ou -1 (ver `lastError`).
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_capivara_Native_start<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, config: JString<'l>, host_obj: JObject<'l>) -> jint {
    let mut port = PORT.lock().unwrap();
    if *port > 0 {
        // O processo continua vivo entre aberturas da Activity: reaproveita o servidor.
        return *port;
    }
    match start(&mut env, &config, &host_obj) {
        Ok(p) => {
            *port = p;
            p
        }
        Err(e) => {
            *LAST_ERROR.lock().unwrap() = format!("{e:#}");
            -1
        }
    }
}

/// `Native.lastError(): String`
#[unsafe(no_mangle)]
pub extern "system" fn Java_app_capivara_Native_lastError<'l>(env: JNIEnv<'l>, _c: JClass<'l>) -> jni::sys::jstring {
    let msg = LAST_ERROR.lock().unwrap().clone();
    env.new_string(msg).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}
