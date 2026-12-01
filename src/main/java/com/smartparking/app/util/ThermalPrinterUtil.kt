package com.smartparking.app.util

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.journeyapps.barcodescanner.BarcodeEncoder

object ThermalPrinterUtil {

    // Comandos ESC/POS Básicos
    private val ESC_ALIGN_LEFT = byteArrayOf(0x1b, 0x61, 0x00)
    private val ESC_ALIGN_CENTER = byteArrayOf(0x1b, 0x61, 0x01)
    private val ESC_ALIGN_RIGHT = byteArrayOf(0x1b, 0x61, 0x02)
    private val ESC_FONT_BOLD_ON = byteArrayOf(0x1b, 0x45, 0x01)
    private val ESC_FONT_BOLD_OFF = byteArrayOf(0x1b, 0x45, 0x00)
    private val ESC_FONT_SIZE_NORMAL = byteArrayOf(0x1d, 0x21, 0x00)
    private val ESC_FONT_SIZE_DOUBLE = byteArrayOf(0x1d, 0x21, 0x11)
    private val ESC_FONT_SIZE_MEDIUM = byteArrayOf(0x1d, 0x21, 0x01)
    private val ESC_INIT = byteArrayOf(0x1b, 0x40)
    private val LF = byteArrayOf(0x0a)
    private val ESC_CUT = byteArrayOf(0x1d, 0x56, 0x01) // Corte de papel (se suportado)

    /**
     * Gera o cabeçalho padrão com dados do estacionamento.
     */
    private fun getEstacionamentoHeader(config: com.smartparking.app.model.EstacionamentoConfig): List<Byte> {
        val bytes = mutableListOf<Byte>()
        bytes.addAll(ESC_ALIGN_CENTER.toList())
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll(ESC_FONT_SIZE_NORMAL.toList())
        bytes.addAll(config.nome.uppercase().toByteArray().toList())
        bytes.addAll(LF.toList())
        if (config.cnpj.isNotBlank()) {
            bytes.addAll("CNPJ: ${config.cnpj}".toByteArray().toList())
            bytes.addAll(LF.toList())
        }
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll(ESC_FONT_SIZE_NORMAL.toList())
        if (config.endereco.isNotBlank()) {
            bytes.addAll(config.endereco.toByteArray().toList())
            bytes.addAll(LF.toList())
        }
        if (config.telefone.isNotBlank()) {
            bytes.addAll("Tel: ${config.telefone}".toByteArray().toList())
            bytes.addAll(LF.toList())
        }
        bytes.addAll("--------------------------------".toByteArray().toList())
        bytes.addAll(LF.toList())
        return bytes
    }

    /**
     * Gera um ticket de entrada simplificado.
     */
    fun getEntradaTicket(placa: String, tipo: String, valor: Double = 0.0, obs: String = "", title: String = "ENTRADA", config: com.smartparking.app.model.EstacionamentoConfig? = null, capacetes: List<Int> = emptyList()): ByteArray {
        val bytes = mutableListOf<Byte>()
        bytes.addAll(ESC_INIT.toList())
        
        if (config != null) {
            bytes.addAll(getEstacionamentoHeader(config))
        }
        
        bytes.addAll(ESC_ALIGN_CENTER.toList())
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll(ESC_FONT_SIZE_NORMAL.toList())
        bytes.addAll(title.toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll(ESC_FONT_SIZE_NORMAL.toList())
        bytes.addAll("--------------------------------".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_ALIGN_LEFT.toList())
        bytes.addAll("PLACA: $placa".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("TIPO: $tipo".toByteArray().toList())
        bytes.addAll(LF.toList())
        if (valor > 0) {
            bytes.addAll("VALOR DIÁRIA: R$ ${String.format("%.2f", valor)}".toByteArray().toList())
            bytes.addAll(LF.toList())
        }
        if (capacetes.isNotEmpty()) {
            bytes.addAll(ESC_FONT_BOLD_ON.toList())
            val ganchosStr = capacetes.joinToString(", ") { it.toString().padStart(2, '0') }
            bytes.addAll("GANCHOS CAPACETE: #$ganchosStr".toByteArray().toList())
            bytes.addAll(ESC_FONT_BOLD_OFF.toList())
            bytes.addAll(LF.toList())
        }
        val data = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        bytes.addAll("DATA: $data".toByteArray().toList())
        bytes.addAll(LF.toList())
        if (obs.isNotBlank()) {
            bytes.addAll("OBS: $obs".toByteArray().toList())
            bytes.addAll(LF.toList())
        }
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        return bytes.toByteArray()
    }

    /**
     * Gera um ticket de saída/recibo.
     */
    fun getSaidaTicket(
        placa: String, 
        tipo: String, 
        entrada: Long, 
        saida: Long, 
        valor: Double,
        cliente: String = "DIARISTA",
        title: String = "RECIBO DE SAIDA",
        config: com.smartparking.app.model.EstacionamentoConfig? = null
    ): ByteArray {
        val bytes = mutableListOf<Byte>()
        val sdf = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault())
        
        bytes.addAll(ESC_INIT.toList())
        if (config != null) {
            bytes.addAll(getEstacionamentoHeader(config))
        }
        bytes.addAll(ESC_ALIGN_CENTER.toList())
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll(ESC_FONT_SIZE_NORMAL.toList())
        bytes.addAll(title.toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll(ESC_FONT_SIZE_NORMAL.toList())
        bytes.addAll("--------------------------------".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_ALIGN_LEFT.toList())
        bytes.addAll("CLIENTE: $cliente".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("PLACA: $placa ($tipo)".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("ENTRADA: ${sdf.format(java.util.Date(entrada))}".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("SAIDA:   ${sdf.format(java.util.Date(saida))}".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("--------------------------------".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll("TOTAL: R$ ${String.format("%.2f", valor)}".toByteArray().toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        return bytes.toByteArray()
    }

    /**
     * Gera um ticket de entrada para Diarista.
     */
    fun getDiaristaEntryTicket(
        placa: String, 
        data: String, 
        valorBase: Double, 
        regId: String, 
        config: com.smartparking.app.model.EstacionamentoConfig, 
        capacetes: List<Int> = emptyList(),
        isPago: Boolean = false,
        metodoPagamento: String? = null
    ): ByteArray {
        val bytes = mutableListOf<Byte>()
        
        bytes.addAll(ESC_INIT.toList())
        // Cabeçalho dinâmico
        bytes.addAll(getEstacionamentoHeader(config))
        
        bytes.addAll(ESC_ALIGN_CENTER.toList())
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll("COMPROVANTE DE ENTRADA".toByteArray().toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll("--------------------------------".toByteArray().toList())
        bytes.addAll(LF.toList())
        
        bytes.addAll(ESC_ALIGN_LEFT.toList())
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll("PLACA: $placa".toByteArray().toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll("ENTRADA: $data".toByteArray().toList())
        bytes.addAll(LF.toList())
        
        if (isPago) {
            bytes.addAll(ESC_FONT_BOLD_ON.toList())
            bytes.addAll("STATUS: >>> PAGO <<<".toByteArray().toList())
            bytes.addAll(LF.toList())
            bytes.addAll("VALOR PAGO: R$ ${String.format("%.2f", valorBase)}".toByteArray().toList())
            bytes.addAll(LF.toList())
            bytes.addAll("FORMA: ${metodoPagamento?.uppercase() ?: "N/A"}".toByteArray().toList())
            bytes.addAll(ESC_FONT_BOLD_OFF.toList())
            bytes.addAll(LF.toList())
        } else {
            bytes.addAll("VALOR DIÁRIA: R$ ${String.format("%.2f", valorBase)}".toByteArray().toList())
            bytes.addAll(LF.toList())
        }
        
        if (capacetes.isNotEmpty()) {
            bytes.addAll(ESC_FONT_BOLD_ON.toList())
            val ganchosStr = capacetes.joinToString(", ") { it.toString().padStart(2, '0') }
            bytes.addAll("GANCHOS CAPACETE: #$ganchosStr".toByteArray().toList())
            bytes.addAll(ESC_FONT_BOLD_OFF.toList())
            bytes.addAll(LF.toList())
        }
        
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_ALIGN_CENTER.toList())
        if (isPago) {
            bytes.addAll("Pagamento confirmado na entrada".toByteArray().toList())
        } else {
            bytes.addAll("Apresente o QR Code no Checkout".toByteArray().toList())
        }
        bytes.addAll(LF.toList())
        
        bytes.addAll(LF.toList())
        
        // Adicionar QR CODE
        val qrBitmap = generateQRCode(regId, 250)
        if (qrBitmap != null) {
            bytes.addAll(decodeBitmapToESC(qrBitmap).toList())
        }
        
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        
        return bytes.toByteArray()
    }

    /**
     * Gera um ticket com apenas o QR Code e o Nome do Mensalista.
     */
    fun getQRCodeOnlyTicket(nome: String, config: com.smartparking.app.model.EstacionamentoConfig? = null): ByteArray {
        val bytes = mutableListOf<Byte>()
        bytes.addAll(ESC_INIT.toList())
        if (config != null) {
            bytes.addAll(getEstacionamentoHeader(config))
        }
        bytes.addAll(ESC_ALIGN_CENTER.toList())
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll(ESC_FONT_SIZE_NORMAL.toList())
        bytes.addAll("QR CODE ACESSO".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll(ESC_FONT_SIZE_NORMAL.toList())
        bytes.addAll(LF.toList())
        
        bytes.addAll("MENSALISTA: $nome".toByteArray().toList())
        bytes.addAll(LF.toList())
        
        bytes.addAll(LF.toList())
        // O QR Code Bitmap será adicionado via SunmiPrinterHelper.printRaw ou similar
        return bytes.toByteArray()
    }

    /**
     * Relatório Completo do Mensalista.
     */
    fun getMensalistaDetailTicket(
        m: com.smartparking.app.model.Mensalista, 
        historico: List<com.smartparking.app.model.PagamentoMensalidade>
    ): ByteArray {
        val bytes = mutableListOf<Byte>()
        
        bytes.addAll(ESC_INIT.toList())
        bytes.addAll(ESC_ALIGN_CENTER.toList())
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll("RELATORIO MENSALISTA".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll("--------------------------------".toByteArray().toList())
        bytes.addAll(LF.toList())
        
        bytes.addAll(ESC_ALIGN_LEFT.toList())
        bytes.addAll("NOME: ${m.nome}".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("END: ${m.endereco}, ${m.numero}".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("CIDADE: ${com.smartparking.app.util.CityMapper.getCityName(m.cidadeIbge)}".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("CEL: ${m.celular}".toByteArray().toList())
        bytes.addAll(LF.toList())
        
        val cursoNome = when(m.curso) {
            1 -> "ADS"
            2 -> "GESTAO EMPRESARIAL"
            3 -> "JOGOS DIGITAIS"
            4 -> "LOGISTICA"
            5 -> "PRODUCAO TEXTIL"
            6 -> "SEGURANCA DA INFO."
            7 -> "TEXTIL E MODA"
            8 -> "OUTROS"
            else -> "N/A"
        }
        bytes.addAll("CURSO: $cursoNome (${m.semestre}º SEM)".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("INICIO: ${m.dataInicio}".toByteArray().toList())
        bytes.addAll(LF.toList())
        
        val statusText = when(m.statusPagamento) {
            0 -> "EM DIA"
            1 -> "EM ATRASO"
            else -> "NAO PAGO"
        }
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll("SITUACAO: $statusText".toByteArray().toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll(LF.toList())
        
        bytes.addAll("--------------------------------".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("VEICULOS:".toByteArray().toList())
        bytes.addAll(LF.toList())
        m.veiculos.forEach { v ->
            val tipo = when(v.tipo) { 1 -> "(MOTO)"; 2 -> "(CARRO)"; else -> "(BIKE)" }
            bytes.addAll("- ${v.placa} $tipo".toByteArray().toList())
            bytes.addAll(LF.toList())
        }
        
        bytes.addAll("--------------------------------".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("HISTORICO DE PAGAMENTOS:".toByteArray().toList())
        bytes.addAll(LF.toList())
        
        if (historico.isEmpty()) {
            bytes.addAll("(Nenhum registro encontrado)".toByteArray().toList())
            bytes.addAll(LF.toList())
        } else {
            historico.forEach { p ->
                val ref = "${String.format("%02d", p.mesReferencia)}/${p.anoReferencia}"
                bytes.addAll("Ref: $ref | Venc: ${p.dataVencimento}".toByteArray().toList())
                bytes.addAll(LF.toList())
                bytes.addAll("Pago: ${p.dataPagamento} | R$ ${String.format("%.2f", p.valorPago)}".toByteArray().toList())
                bytes.addAll(LF.toList())
                if (p.observacoes.isNotBlank()) {
                    bytes.addAll("Obs: ${p.observacoes}".toByteArray().toList())
                    bytes.addAll(LF.toList())
                }
                bytes.addAll(".".toByteArray().toList()) // Separador sutil
                bytes.addAll(LF.toList())
            }
        }
        
        bytes.addAll("--------------------------------".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_ALIGN_CENTER.toList())
        bytes.addAll("ParaFatec - Gestao Inteligente".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        
        return bytes.toByteArray()
    }

    /**
     * Gera um QRCode como Bitmap.
     */
    fun generateQRCode(text: String, size: Int = 300): Bitmap? {
        return try {
            val bitMatrix = MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
            BarcodeEncoder().createBitmap(bitMatrix)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Converte um Bitmap em comandos ESC/POS (Raster Bit Image).
     * Este é um algoritmo simplificado para impressoras térmicas comuns.
     */
    fun decodeBitmapToESC(bitmap: Bitmap): ByteArray {
        val width = bitmap.width
        val height = bitmap.height
        val output = mutableListOf<Byte>()

        // Comando ESC/POS para imprimir imagem bit-a-bit
        // GS v 0 p wL wH hL hH
        val bytesWidth = (width + 7) / 8
        output.add(0x1d)
        output.add(0x76)
        output.add(0x30)
        output.add(0x00)
        output.add((bytesWidth % 256).toByte())
        output.add((bytesWidth / 256).toByte())
        output.add((height % 256).toByte())
        output.add((height / 256).toByte())

        for (i in 0 until height) {
            for (j in 0 until bytesWidth) {
                var temp = 0
                for (k in 0 until 8) {
                    val x = j * 8 + k
                    if (x < width) {
                        val pixel = bitmap.getPixel(x, i)
                        val gray = (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)) / 3
                        if (gray < 128) {
                            temp = temp or (1 shl (7 - k))
                        }
                    }
                }
                output.add(temp.toByte())
            }
        }
        return output.toByteArray()
    }

    /**
     * Gera um ticket para Auto Atendimento de Mensalista.
     */
    fun getAutoAtendimentoTokenTicket(token: String, placa: String, config: com.smartparking.app.model.EstacionamentoConfig): ByteArray {
        val bytes = mutableListOf<Byte>()
        bytes.addAll(ESC_INIT.toList())
        
        // Cabeçalho
        bytes.addAll(getEstacionamentoHeader(config))
        
        bytes.addAll(ESC_ALIGN_CENTER.toList())
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll("AUTO ATENDIMENTO".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("CADASTRO MENSALISTA".toByteArray().toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll("--------------------------------".toByteArray().toList())
        bytes.addAll(LF.toList())
        
        bytes.addAll(ESC_ALIGN_CENTER.toList())
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll("TOKEN: $token".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("SENHA/PLACA: $placa".toByteArray().toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll("--------------------------------".toByteArray().toList())
        bytes.addAll(LF.toList())

        // Instruções
        bytes.addAll(ESC_ALIGN_LEFT.toList())
        bytes.addAll("COMO REALIZAR O CADASTRO:".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("1. Use o QR Code abaixo ou".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("   acesse o link no celular:".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("   parafatec-autoatendimento.web.app".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("2. Informe o TOKEN e a PLACA".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("3. Preencha todos os seus dados".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("4. O pagamento deve ser feito".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("   diretamente ao gestor.".toByteArray().toList())
        bytes.addAll(LF.toList())
        
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_ALIGN_CENTER.toList())
        bytes.addAll("O acesso sera liberado apos a".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("confirmacao do pagamento.".toByteArray().toList())
        bytes.addAll(LF.toList())
        
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        
        return bytes.toByteArray()
    }

    /**
     * Gera um ticket focado na retirada de capacete (fonte grande).
     */
    fun getRetiradaCapaceteTicket(
        numGancho: Int,
        placa: String,
        cliente: String,
        config: com.smartparking.app.model.EstacionamentoConfig? = null
    ): ByteArray {
        val bytes = mutableListOf<Byte>()
        bytes.addAll(ESC_INIT.toList())
        
        if (config != null) {
            bytes.addAll(getEstacionamentoHeader(config))
        }

        bytes.addAll(ESC_ALIGN_CENTER.toList())
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll(ESC_FONT_SIZE_NORMAL.toList())
        bytes.addAll("SOLICITACAO DE RETIRADA".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("CAPACETE".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_FONT_SIZE_DOUBLE.toList()) // Fonte Gigante
        bytes.addAll(ESC_FONT_BOLD_ON.toList())
        bytes.addAll("GANCHO: #${numGancho.toString().padStart(2, '0')}".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_FONT_BOLD_OFF.toList())
        bytes.addAll(ESC_FONT_SIZE_NORMAL.toList())
        
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_FONT_SIZE_MEDIUM.toList())
        bytes.addAll("PLACA: $placa".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll("CLIENTE: ${cliente.uppercase()}".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(ESC_FONT_SIZE_NORMAL.toList())
        
        bytes.addAll(LF.toList())
        val data = java.text.SimpleDateFormat("dd/MM HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        bytes.addAll("Emisso: $data".toByteArray().toList())
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        bytes.addAll(LF.toList())
        
        return bytes.toByteArray()
    }
}
