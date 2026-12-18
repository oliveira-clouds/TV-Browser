# TV Browser

Navegador para Android TV com bloqueio de anúncios em Rust, teclado de TV próprio,
favoritos com ícones, histórico, limpeza e player nativo. APK ~6–9 MB, Android 5.1+
(armv7/arm64).

## Recursos

### Bloqueio de anúncios (nível uBlock/Brave)
- Engine [adblock-rust](https://github.com/brave/adblock-rust) via JNI, com snapshot em disco para inicialização rápida
- Listas: EasyList + EasyPrivacy + EasyList Brasil + uBlock filters + AdGuard pt-BR, rebaixadas automaticamente a cada 24 h
- Bloqueio de rede + filtros cosméticos (específicos do site e genéricos por classes/ids)
- Status do motor visível nas Configurações (ex.: "Motor de bloqueio: OK · 48.000 regras")
- Contador de anúncios bloqueados na página atual (menu → Configurações)
- Scriptlets uBO (`##+js`): executa os 19 principais (set-constant, aopr, aeld,
  json-prune, nowoif etc.) com os corpos embutidos no app e injetados pelo engine
- Anúncios no player do YouTube (estratégia Brave): as chaves de anúncio
  (`adPlacements`/`adSlots`/`playerAds`) são podadas do JSON do player antes de o
  player processar (trap do `ytInitialPlayerResponse`, `JSON.parse`, fetch/XHR de
  `/youtubei/v1/player`) e endpoints de anúncio são bloqueados na rede; o script
  roda no document start (WebView 107+). Rede de segurança para o que escapar:
  botão "Pular" clicado sozinho, banners escondidos e, quando um anúncio sem
  botão de pular começa a tocar, ele é silenciado e levado ao fim no instante
  seguinte (detecção por eventos de vídeo, sem esperar a varredura periódica)

### Navegação estilo TV (10-foot)
- **Cursor de mouse virtual a 60 fps**: setas movem o ponteiro, OK clica, hover real
  (efeitos `:hover` dos sites funcionam) e rolagem automática nas bordas da tela
- **Teclado de TV próprio**: QWERTY + números + símbolos + `ç`, teclas `.com` / `.br` /
  `https://` prontas e faixa de autocomplete (favoritos, histórico e sugestões do Google).
  Funciona na barra de endereço e dentro dos campos de qualquer site
- Favoritos com favicon (☆ na barra) e grid na página inicial
- Histórico com horário; limpeza de histórico, cache e cookies em um menu próprio
- Configurações: Adblock ligado/desligado, Player Nativo Automático, Modo Desktop
  e Verificar Atualização do App
- Busca por voz no botão de microfone do controle (quando o aparelho tem serviço de voz)
- Precisão automática do cursor no player em tela cheia: passos menores e menos aceleração
- Downloads delegados ao gerenciador do sistema: notificação de progresso e arquivo salvo na pasta Download
- Modo Desktop solicita a versão PC dos sites
- Modo Anônimo nas Configurações: não grava histórico, cookies nem cache da sessão
- Otimizado para 1 GB de RAM: renderer liberado sob pressão de memória e contadores limpos
- Barra de progresso no topo durante o carregamento: a página mostra o avanço
  real (porcentagem do WebView) em vez de parecer travada

### Player nativo
- Stack oficial Android TV (Media3 + Leanback): controles de transporte, timeline e botões
- Abre automaticamente HLS (`.m3u8`), DASH (`.mpd`) e MP4 detectados na página,
  inclusive streams do YouTube (vídeo + áudio mesclados em um único player)
- Se o stream falhar (DRM, URL expirada), volta ao player do site **sem recarregar a página**
- Botão "Pular Abertura (+01:20)" nos primeiros 3 minutos de vídeos longos
- Alternância de tela Ajustar/Preencher; foco de áudio correto com outros apps

### Atualização pelo próprio app
- Menu → Configurações → **Verificar Atualização do App**: consulta a release
  "latest" no GitHub, compara a versão publicada com a instalada e, se houver
  nova versão, baixa o APK e abre o instalador da TV (FileProvider)
- Para publicar uma nova versão, crie a tag `vX.Y.Z` na branch main: o CI
  compila, assina e anexa `TV-Browser-X.Y.Z.apk` à Release automaticamente
- Em Android 8+ a TV pode pedir para liberar "Fontes desconhecidas" para o
  TV Browser (Configurações → Segurança e Restrições) na primeira instalação
- A assinatura é fixa (mesma keystore), então as atualizações instalam por
  cima da versão já presente na TV, mantendo dados e configurações

## Controles

| Tecla | Navegador | Player |
|---|---|---|
| Setas | mover o cursor (ponteiro) | navegar nos controles |
| OK | clicar | pausar / retomar |
| BACK | esconder teclado · voltar (2× sai) | sair |
| MENU | menu (Histórico / Limpeza / Configurações) | — |
| SEARCH | barra de endereço e busca | — |
| Botão de voz | busca por voz | — |
| CH+/CH- (PgUp/PgDn) | rolar a página | — |
| Play/Pause | reproduz stream capturado ou pausa o vídeo do site | pausar / retomar |
| Botão ☆ | adicionar/remover favorito | — |

No player: ←/→ ±15 s, "Tela: Ajustar/Preencher" entre os botões secundários e
"Pular Abertura" aparece automaticamente no começo de vídeos longos.

## Limitações conhecidas

- A poda do JSON do player depende do formato atual do YouTube; se o formato mudar, resta a rede de segurança (pular/encerrar) até uma atualização das camadas
- DRM (Globoplay pago etc.) não funciona em WebView — conteúdo aberto funciona
- Redirecionamentos de uBO (`$redirect`) não são suportados
- A busca por voz depende de serviço de reconhecimento instalado no aparelho


