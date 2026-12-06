package moe.rukamori.archivetune.playback.engine

/**
 * Decisão sobre bytes parciais de streaming guardados em `stream_v2_YT_MUSIC_<id>`.
 *
 * O download grava os bytes na chave legada (`<id>`) e sobrescreve o formato salvo (itag/tamanho)
 * com o formato do download. O streaming guarda bytes parciais em `stream_v2_*`, possivelmente de
 * outro itag. Se o player retomar esse parcial "fixando" o itag do download, o ExoPlayer junta bytes
 * de duas codificações diferentes: áudio corrompido (visto nas faixas do Mix diário, que vêm do
 * histórico e costumam ter parcial + download). Regra: bytes de streaming só ficam se descrevem o
 * mesmo arquivo que o formato salvo; na dúvida, o parcial (que é só cache) é descartado e baixado de novo.
 * Os bytes do download (chave legada) nunca são descartados aqui.
 */
internal fun shouldEvictPartialStreamBytes(
    formatContentLength: Long,
    streamHasBytes: Boolean,
    streamRecordedLength: Long?,
    legacyHasBytes: Boolean,
    legacyRecordedLength: Long?,
): Boolean {
    if (!streamHasBytes) return false
    if (formatContentLength <= 0L) return false
    val streamLen = streamRecordedLength?.takeIf { it > 0L }
    if (streamLen != null) return streamLen != formatContentLength
    // Tamanho do parcial desconhecido: se o formato salvo é o do download, o parcial veio de outro pedido.
    val legacyLen = legacyRecordedLength?.takeIf { it > 0L }
    return legacyHasBytes && legacyLen == formatContentLength
}

/**
 * Tamanho total a usar para um conteúdo em cache: o que o próprio cache registrou ao gravar os bytes
 * é a verdade sobre o arquivo guardado; o formato salvo no banco pode ter sido trocado por outro pedido.
 */
internal fun preferRecordedContentLength(formatLength: Long?, recordedLength: Long?): Long? {
    val rec = recordedLength?.takeIf { it > 0L }
    val fmt = formatLength?.takeIf { it > 0L }
    return rec ?: fmt
}
