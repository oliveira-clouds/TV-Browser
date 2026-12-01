# TV Browser

Navegador para Android TV com bloqueio de anúncios em Rust. APK ~5–8 MB, Android 5.1+ (armv7/arm64).

## Recursos

- **Bloqueio nível uBlock/Brave** — engine [adblock-rust](https://github.com/brave/adblock-rust) via JNI:
  - Listas: EasyList + EasyPrivacy + EasyList Brasil + uBlock filters + AdGuard pt-BR
  - Bloqueio de rede + filtros cosméticos (específicos e genéricos por classes/ids)
  - Listas rebaixadas automaticamente a cada 24 h
- **Cursor de TV**: setas saltam entre elementos clicáveis; OK clica; rola a página quando não há nada adiante
- **Player integrado** (ExoPlayer): OK pausa, ←/→ ±10 s, ↑/↓ velocidade, BACK sai
- Links de vídeo (.mp4/.m3u8/…) abrem direto no player
- Botão **MENU**: barra de endereço/busca (usa o teclado da TV, inclusive voz)

## Controles

| Tecla | Navegador | Player / vídeo em tela cheia |
|---|---|---|
| Setas | mover cursor (salta entre clicáveis) | ←/→ ±10 s, ↑/↓ velocidade |
| OK | clicar | pausa/retoma |
| BACK | voltar (2× sai) | sair |
| MENU | endereço/busca | — |

## Limitações conhecidas

- Anúncios dentro do player do YouTube não são bloqueáveis (só via lista)
- DRM (Globoplay pago etc.) não funciona em WebView — conteúdo aberto funciona
- Sem scriptlets/redirects de uBO ainda (`##+js`), planejado para v1
