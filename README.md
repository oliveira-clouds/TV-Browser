# TV Browser

Navegador para **Android TV** focado em três coisas: **APK < 15 MB**, **bloqueio de anúncios de verdade** e **controle remoto de primeira classe** — rodando até em TVs com **1 GB de RAM e Android 5.1**.

[![CI](https://github.com/oliveira-clouds/TV-Browser/actions/workflows/build.yml/badge.svg)](https://github.com/oliveira-clouds/TV-Browser/actions/workflows/build.yml)

## Arquitetura

Estratégia híbrida: o sistema WebView (custo 0 MB) renderiza, uma biblioteca **Rust** bloqueia anúncios via JNI, e o **Media3/ExoPlayer** toca vídeo com decodificação por hardware.

| Camada | Escolha | Por quê |
|---|---|---|
| Motor de renderização | System WebView | 0 MB no APK; atualizado pelo Play em TVs recentes |
| Bloqueio de anúncios | `adblock` (Rust) via JNI | O mesmo motor do Brave; filtros de rede **e** cosméticos |
| Player de vídeo | Media3/ExoPlayer | HLS/DASH, `MediaCodec` por hardware, buffers baixos para 1 GB de RAM |
| UI | Kotlin puro (framework) | Sem Compose/AppCompat/Material — tema `android:Theme.Material` |
| Listas | EasyList + EasyList Brasil + EasyPrivacy + uBlock | Gzip no APK (~1-2 MB), atualização diária via `JobScheduler` |

## Recursos

- Bloqueio de rede (`shouldInterceptRequest` -> Rust) e ocultação cosmética (CSS injetado por página)
- Player otimizado para TV: OK = play/pause, `←`/`→` = ±10 s, `↑`/`↓` = velocidade, Back 2x = sair
- Cursor de TV sobre páginas web (enumeração JS + moldura nativa + movimento por vizinho mais próximo)
- Teclado de tela próprio navegável por D-pad (IMEs de TV baratos costumam ser ruins)
- Única permissão: `INTERNET`
- Orçamento de tamanho verificado no CI: **build falha se o APK universal passar de 15 MB**

## Estrutura

```
TV-Browser/
├── app/                     # Aplicativo Android TV (Kotlin)
│   └── src/main/java/com/oliveira/tvbrowser/
│       ├── BrowserActivity.kt     # Navegador + cursor de TV + teclado
│       ├── TvWebViewClient.kt     # Intercepção de requisições (bloqueio)
│       ├── AdBlockEngine.kt       # Ponte JNI com o núcleo Rust
│       ├── FilterListManager.kt   # Snapshot/listas (inicialização rápida)
│       ├── FilterUpdateService.kt # Atualização diária das listas
│       ├── ScreenKeyboard.kt      # Teclado de tela para D-pad
│       └── PlayerActivity.kt      # Player Media3 com controles de TV
├── rust-core/               # Núcleo Rust (libtv_adblock.so)
│   └── src/
│       ├── engine.rs        # Motor de bloqueio (construção/consulta/snapshot)
│       └── jni_bridge.rs    # Exportações JNI
├── scripts/
│   ├── build_rust.sh        # cargo-ndk -> app/src/main/jniLibs
│   └── pack_lists.py        # Baixa as listas e gera o gzip do APK
├── lists/lists.json         # Manifesto das listas de filtros
└── .github/workflows/build.yml
```

## Compilar

### CI (GitHub Actions)

Todo push em `main` compila automaticamente: JDK 17 -> Rust (stable, dois ABIs) -> NDK r27d -> `cargo-ndk` -> Gradle 8.10.2. Os APKs ficam nos **artifacts** da execução; tags `v*` publicam **Release**. A compilação também **falha se o APK universal exceder 15 MB**.

### Local

```bash
# 1. Pré-requisitos: rustup (stable + targets Android), Android SDK + NDK r27+
rustup target add armv7-linux-androideabi aarch64-linux-android
cargo install cargo-ndk

# 2. Núcleo Rust -> jniLibs
export ANDROID_NDK_HOME=/caminho/do/ndk
./scripts/build_rust.sh

# 3. Listas de filtros -> assets
python3 scripts/pack_lists.py

# 4. APK
gradle assembleRelease        # gere o wrapper primeiro: gradle wrapper
```

## Assinar releases (opcional, para tags `v*`)

```bash
keytool -genkey -v -keystore tv-browser.keystore -alias tvb -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 tv-browser.keystore   # cole o resultado no secret KEYSTORE_BASE64
```

Secrets necessários: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Em pull requests o keystore nunca é descriptografado — os APKs saem sem assinar.

## Orçamento de tamanho (universal, estimativa)

| Componente | Tamanho aprox. |
|---|---|
| Código Kotlin + recursos | ~200 KB |
| Media3/ExoPlayer (R8) | ~2,5-3,5 MB |
| `libtv_adblock.so` (armv7 + arm64, `opt-level=z`, LTO) | ~1,5-3 MB |
| Listas de filtros (gzip) | ~1-2 MB |
| **Total** | **~6-10 MB** (limite: 15 MB) |

## Limitações conhecidas

- **YouTube**: anúncios in-stream não são bloqueáveis via WebView (exigem o player oficial; contornável com playability parcial — fora do escopo inicial)
- **Iframes cross-origin**: regras cosméticas não atravessam a fronteira de origem
- **Android 5.x/6**: WebView antigo pode quebrar sites modernos (mitigável orientando a atualização do WebView pelo Play)

## Roadmap

- [x] Esqueleto do projeto + CI com orçamento de APK
- [ ] POCs: performance do bloqueio (serialização/snapshot), cursor de TV, player com controle
- [ ] MVP navegável (abas? inicialmente não — uma sessão, foco em velocidade)
- [ ] Polimento de TV (boot na última página, perfis baixa-RAM, listas adicionais)
- [ ] Distribuição (releases assinados por tag, Play Store se couber no orçamento)

## KPIs

- APK universal < 15 MB (meta interna: < 12 MB)
- Inicialização a frio < 2 s (com snapshot do motor)
- Latência p50 de decisão de bloqueio < 50 µs
- Chegar a qualquer link visível em <= 5 toques do controle
