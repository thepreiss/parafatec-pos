package com.smartparking.app.model

import com.smartparking.app.model.Mensalista
import com.smartparking.app.model.RegistroDiaria

/**
 * Resultado tipado do processamento de um QR Code.
 * Garante que o app nunca exiba dados não relacionados ao código lido.
 */
sealed class QrScanResult {

    /** QR lido com sucesso: mensalista sem registro ativo → abrir entrada */
    data class MensalistaEntrada(val mensalista: Mensalista) : QrScanResult()

    /** QR lido com sucesso: mensalista com registro ativo → abrir checkout */
    data class MensalistaCheckout(val registro: RegistroDiaria, val mensalista: Mensalista) : QrScanResult()

    /** QR lido com sucesso: diarista com registro ativo → abrir checkout */
    data class DiaristaCheckout(val registro: RegistroDiaria) : QrScanResult()

    /** QR lido, mas não corresponde a nenhum registro conhecido */
    object NaoEncontrado : QrScanResult()

    /** Falha de comunicação com o servidor (rede/timeout) – permite retry */
    data class ErroDeComunicacao(val rawToken: String, val mensagem: String) : QrScanResult()
}
