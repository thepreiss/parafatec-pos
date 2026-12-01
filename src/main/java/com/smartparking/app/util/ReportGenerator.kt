package com.smartparking.app.util

import com.smartparking.app.model.Mensalista
import com.smartparking.app.model.RegistroDiaria
import java.text.SimpleDateFormat
import java.util.*

object ReportGenerator {

    private val formatter = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault())

    fun formatDailyMovement(stats: Map<String, Any>): String {
        val sb = StringBuilder()
        sb.append("=== RELATORIO DE MOVIMENTO ===\n")
        sb.append("Periodo: ${stats["periodo"]}\n")
        if (stats["error"] != null) {
            sb.append("ERRO: ${stats["error"]}\n")
        }
        sb.append("Data: ${formatter.format(Date())}\n")
        sb.append("--------------------------------\n")
        
        sb.append("VEICULOS (ENTRADAS):\n")
        sb.append("Diaristas: ${stats["total_diaristas"] ?: 0}\n")
        sb.append("Mensalistas: ${stats["total_mensalistas"] ?: 0}\n")
        sb.append("--------------------------------\n")
        
        sb.append("FATURAMENTO (PAGOS):\n")
        sb.append("Turno Diurno:  R$ ${String.format("%.2f", stats["valor_diurno"] ?: 0.0)}\n")
        sb.append("Turno Noturno: R$ ${String.format("%.2f", stats["valor_noturno"] ?: 0.0)}\n")
        sb.append("--------------------------------\n")
        sb.append("TOTAL GERAL:   R$ ${String.format("%.2f", stats["total_valor"] ?: 0.0)}\n")
        sb.append("--------------------------------\n")
        sb.append("ParaFatec - Gestao Inteligente\n")
        return sb.toString()
    }

    fun formatMensalistaStatus(mensalistas: List<Mensalista>, title: String): String {
        val sb = StringBuilder()
        sb.append("=== LISTA DE MENSALISTAS ===\n")
        sb.append("Filtro: $title\n")
        sb.append("Total: ${mensalistas.size}\n")
        sb.append("--------------------------------\n")
        mensalistas.forEach { m ->
            sb.append("${m.nome.take(20).padEnd(20)} | ${getStatusLabel(m.statusPagamento)}\n")
        }
        sb.append("--------------------------------\n")
        return sb.toString()
    }

    fun formatGroupedMensalistas(mensalistas: List<Mensalista>): String {
        val sb = StringBuilder()
        sb.append("=== LISTA GERAL MENSALISTAS ===\n")
        sb.append("Data: ${formatter.format(Date())}\n")
        sb.append("Total: ${mensalistas.size}\n")
        sb.append("--------------------------------\n")

        val emDia = mensalistas.filter { it.statusPagamento == 0 }
        val emAtraso = mensalistas.filter { it.statusPagamento == 1 }
        val naoPago = mensalistas.filter { it.statusPagamento >= 2 }

        fun appendSection(title: String, list: List<Mensalista>) {
            sb.append("\n$title (${list.size})\n")
            sb.append("--------------------------------\n")
            if (list.isEmpty()) {
                sb.append("(Vazio)\n")
            } else {
                list.forEach { m ->
                    sb.append("- ${m.nome.take(28)}\n")
                }
            }
        }

        appendSection("EM DIA", emDia)
        appendSection("EM ATRASO", emAtraso)
        appendSection("NAO PAGO", naoPago)

        sb.append("\n--------------------------------\n")
        sb.append("ParaFatec - Gestao Inteligente\n")
        return sb.toString()
    }

    fun formatAnnualMovement(data: List<Map<String, Any>>): String {
        val sb = StringBuilder()
        val currentYear = Calendar.getInstance().get(Calendar.YEAR)
        sb.append("=== FATURAMENTO ANUAL $currentYear ===\n")
        sb.append("Data: ${formatter.format(Date())}\n")
        sb.append("--------------------------------\n")
        
        val mesesNomes = arrayOf("JAN", "FEV", "MAR", "ABR", "MAI", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ")
        var totalAcumulado = 0.0

        data.forEach { stats ->
            val mesIdx = (stats["mes"] as? Number)?.toInt() ?: 0
            val totalMes = (stats["total_valor"] as? Number)?.toDouble() ?: 0.0
            val diaristas = (stats["count_diaristas"] as? Number)?.toInt() ?: 0
            val dDiurno = (stats["diaristas_diurno"] as? Number)?.toInt() ?: 0
            val dNoturno = (stats["diaristas_noturno"] as? Number)?.toInt() ?: 0
            
            totalAcumulado += totalMes
            
            sb.append("${mesesNomes[mesIdx]}: R$ ${String.format("%.2f", totalMes)}\n")
            sb.append("Diaristas: $diaristas (D:$dDiurno / N:$dNoturno)\n")
            sb.append(".\n")
        }

        sb.append("--------------------------------\n")
        sb.append("TOTAL ACUMULADO: R$ ${String.format("%.2f", totalAcumulado)}\n")
        sb.append("--------------------------------\n")
        sb.append("ParaFatec - Gestao Inteligente\n")
        return sb.toString()
    }

    private fun getStatusLabel(status: Int): String {
        return when (status) {
            0 -> "EM DIA"
            1 -> "ATRASO"
            else -> "N/PAGO"
        }
    }
}
