# Auditoria Zero Player (APK) — dezembro/2026

Branch: `claude/jolly-tesla-vg3esf`. Nada existente foi removido; nenhum motor foi recriado.

## Como foi testado (e o que não foi)

- Não há Android SDK neste ambiente: o APK é compilado pelo GitHub Actions ("Build rápido (APK de teste)").
- As partes em Kotlin puro (sem Android) rodam como testes JVM: `FlacMetadataWriterTest`, `StreamCacheConsistencyTest`, `DownloadCopyPlannerTest` (16 testes, todos passando). Os FLAC gerados nos testes foram conferidos com `ffprobe`, decodificação completa pelo `ffmpeg` e `mutagen`.
- **Nada foi testado em aparelho.** Os fluxos de tela (diálogo de cópia, botão na playlist) e a correção do Daily Mix só foram compilados, não executados.

## Matriz

| Área | Estado encontrado | O que foi feito | Verificado |
|---|---|---|---|
| Download FLAC (`FlacDownloadWorker`) | Gravava o arquivo sem tags nem capa; aceitava download truncado; salvava MP4/MP3 com extensão `.flac` | `FlacMetadataWriter` grava Vorbis Comment + capa sem tocar no áudio; confere `Content-Length`; identifica o contêiner real e nunca chama de FLAC o que não é; arquivo antigo só é apagado depois que o novo está pronto | Testes JVM + ffmpeg/mutagen; worker só compilado |
| Áudio corrompido (Daily Mix / faixas do histórico) | Hipótese: bytes de streaming de um itag e formato fixado de outro itag eram emendados no mesmo cache | `pinnedStreamFormat` confere o tamanho gravado no cache e descarta só o parcial de streaming inconsistente (nunca o download); o tamanho do cache tem prioridade sobre o formato salvo | Regra pura testada; **não reproduzido em aparelho** |
| Copiar playlist para Downloads | Não existia | Menu da playlist e barra da tela da playlist; playlist inteira ou músicas escolhidas; cópia independente (nome, capa, ordem); ignora só faixas íntegras (bytes no cache, não só o registro); baixa de novo registros "concluídos" incompletos; duplicadas, locais, indisponíveis e erros contados à parte; pausar/retomar/cancelar; abrir a cópia | Planejador testado; UI compilada no CI (build de teste ok), não usada em aparelho |
| Motor Qobuz (`flaccore`/qbdlx), Monochrome, decifrador de assinatura do YouTube | Usa tokens de terceiros embutidos e chaves extraídas de apps | **Não alterado** (ver abaixo) | — |

## O que foi recusado e por quê

As regras do próprio pedido proíbem extração de chaves, uso de credenciais alheias e remoção de proteções de conteúdo. Por isso **não** foram "consertados" nem melhorados:

- o conjunto de `user_auth_token` de outras contas e a assinatura com `app_id/app_secret` extraídos do app Qobuz;
- os relays de proxy TIDAL (Monochrome);
- a deobfuscação de assinatura de vídeo do YouTube.

Esses módulos continuam no projeto como estavam (não foram removidos, pois o pedido também proíbe remover funcionalidades). O trabalho foi feito no que está em volta: tags, integridade do arquivo, cache, interface.

## Pendente

- Metadados gravados em downloads do YouTube/Spotify feitos pelo ExoPlayer (ficam no cache, não em arquivo; os metadados estão no banco).
- Recuperação em lote de metadados no APK, refinamento visual, auditoria de código morto e medições de desempenho em aparelho.

## Segunda rodada — motores autorizados

O usuário autorizou melhorar os motores de download. O limite da primeira rodada continua: o pool de tokens Qobuz de terceiros, os relays Monochrome, as credenciais de cliente embutidas e a deobfuscação de assinatura do YouTube **não** foram tocados nem melhorados — a autorização do usuário não cobre contas/chaves que não são dele nem proteção de conteúdo. O trabalho é só sobre a transferência de bytes já autorizados.

- `DownloadManager.minRetryCount`: 2 → 5. Uma conexão instável em um FLAC grande é retentada mais vezes antes de o download ser marcado como falho.
- `FlacDownloadWorker`: queda de conexão / timeout (`IOException`) agora resulta em `Result.retry()` com o backoff do WorkManager, até 5 tentativas, em vez de falhar o download no primeiro tropeço de rede. (A verificação de `Content-Length` e de integridade da primeira rodada continua.)

Testado: as partes puras em Kotlin seguem passando no harness JVM; o worker (depende de Android) só compila no CI. **Não** testado em aparelho.
