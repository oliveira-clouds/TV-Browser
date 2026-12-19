# TV Browser

Navegador leve para Android TV, feito para ser usado só com o controle remoto.
Bloqueia anúncios e rastreadores, tem player de vídeo próprio e se atualiza pelo
próprio app. APK de ~6–9 MB, funciona em TVs com Android 5.1 ou mais novo
(pouca RAM não é problema).

## O que ele faz

- **Navegação sem anúncios**: páginas abrem sem anúncios e sem rastreadores,
  inclusive no YouTube, com as listas de bloqueio sempre atualizadas
- **Player de vídeo próprio**: vídeos e transmissões (HLS, DASH, MP4 e YouTube)
  abrem em um player nativo de TV, com escolha de qualidade, "Pular Abertura" e
  zoom Ajustar/Preencher — mais rápido que o player dentro da página
- **Feito para o controle**: cursor de tela com clique no OK, teclado completo na
  tela (com ç, `.com` e autocomplete) e busca por voz no botão do microfone
- **Favoritos com ícone** na página inicial e histórico com horário
- **Limpeza** de histórico, cache e cookies num menu próprio
- **Modo Anônimo** quando não quiser deixar registro da sessão
- **Modo Desktop** para pedir a versão de computador dos sites
- **Downloads** pelo gerenciador do sistema, com notificação de progresso e
  arquivo salvo na pasta Download
- **Atualização pelo próprio app**: MENU → Configurações → Verificar Atualização
  do App
- Otimizado para TVs de 1 GB de RAM

## Instalar

1. Na aba [Releases](https://github.com/oliveira-clouds/TV-Browser/releases),
   baixe o `TV-Browser-X.Y.Z.apk` mais recente
2. Copie para a TV (pendrive ou rede) e abra o arquivo
3. Se a TV avisar sobre "fontes desconhecidas", permita a instalação para o
   TV Browser (Configurações → Segurança e Restrições) e confirme

## Atualizar

Dentro do app: **MENU → Configurações → Verificar Atualização do App**.
Se existir versão nova, ele baixa e abre o instalador; confirme para atualizar
por cima, sem perder favoritos e histórico.

## Controles

| Tecla | No navegador | No player |
|---|---|---|
| Setas | mover o cursor | navegar nos controles |
| OK | clicar | pausar / retomar |
| BACK | esconder teclado · voltar (2× sai) | sair |
| MENU | menu (Histórico / Limpeza / Configurações) | — |
| SEARCH | barra de endereço e busca | — |
| Botão de voz | busca por voz | — |
| CH+ / CH− | rolar a página | — |
| Play/Pause | tocar stream / pausar o vídeo | pausar / retomar |
| ☆ (favorito) | salvar ou remover a página | — |

No player: ←/→ adiantam ou voltam 15 s, a qualidade do vídeo fica nos controles
secundários e o "Pular Abertura" aparece sozinho no começo de vídeos longos.

## Requisitos e limitações

- Android 5.1 ou mais novo (armv7 ou arm64), ~6–9 MB de espaço
- Vídeos com DRM (Globoplay e serviços pagos) não abrem no navegador;
  conteúdo aberto funciona
- A busca por voz depende de serviço de reconhecimento instalado na TV
