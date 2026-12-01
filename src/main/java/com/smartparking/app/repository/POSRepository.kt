package com.smartparking.app.repository

import com.google.firebase.firestore.FirebaseFirestore
import com.smartparking.app.model.*
import com.smartparking.app.util.AppLogger
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.util.*

class POSRepository(
    val db: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val audit: AuditRepository = AuditRepository(db)
) {

    private var lastValidPrecos: PrecoConfig? = null

    /**
     * Busca os preços configurados no sistema.
     */
    suspend fun getPrecos(): PrecoConfig {
        return try {
            AppLogger.info("Buscando preços...", "POSRepository")
            val snapshot = db.collection("configuracoes" + com.smartparking.app.util.DemoManager.getSuffix())
                .document("tabela_atual")
                .get()
                .await()
            
            if (snapshot.exists()) {
                val config = snapshot.toObject(PrecoConfig::class.java)
                if (config != null) {
                    lastValidPrecos = config
                    AppLogger.info("Preços carregados com sucesso.", "POSRepository")
                    config
                } else {
                    AppLogger.warn("Falha na conversão de PrecoConfig. Usando fallback.", "POSRepository")
                    lastValidPrecos ?: PrecoConfig()
                }
            } else {
                AppLogger.warn("Documento tabela_atual não encontrado. Usando fallback.", "POSRepository")
                lastValidPrecos ?: PrecoConfig()
            }
        } catch (e: Exception) {
            AppLogger.error("Erro ao buscar preços (voltando para cache/padrão)", e, "POSRepository")
            // Retorna o último válido ou um objeto novo com valores padrão
            lastValidPrecos ?: PrecoConfig()
        }
    }

    /**
     * Busca os dados globais do estacionamento.
     */
    suspend fun getEstacionamentoConfig(): EstacionamentoConfig {
        return try {
            val suffix = com.smartparking.app.util.DemoManager.getSuffix()
            val snapshot = db.collection("configuracoes$suffix").document("global").get().await()
            if (snapshot.exists()) {
                snapshot.toObject(EstacionamentoConfig::class.java) ?: EstacionamentoConfig()
            } else {
                EstacionamentoConfig(nome = "ParaFatec Parking")
            }
        } catch (e: Exception) {
            AppLogger.error("Erro ao buscar config estacionamento", e, "POSRepository")
            EstacionamentoConfig(nome = "ParaFatec Parking")
        }
    }

    /**
     * Converte um DocumentSnapshot para RegistroDiaria de forma resiliente.
     * Trata manualmente campos que podem vir com tipos inconsistentes (ex: capacetes).
     */
    fun convertDocToRegistro(doc: com.google.firebase.firestore.DocumentSnapshot): RegistroDiaria? {
        return try {
            if (!doc.exists()) return null
            
            // Tentativa inicial de desserialização padrão
            val reg = try {
                doc.toObject(RegistroDiaria::class.java)
            } catch (e: Exception) {
                null
            }
            
            // Correção resiliente para o campo 'capacetes'
            val rawCapacetes = doc.get("capacetes")
            val correctCapacetes = when (rawCapacetes) {
                is List<*> -> rawCapacetes.mapNotNull { (it as? Number)?.toInt() }
                is String -> {
                    if (rawCapacetes.isBlank()) emptyList<Int>()
                    else rawCapacetes.split(",").mapNotNull { it.trim().toIntOrNull() }
                }
                is Number -> listOf(rawCapacetes.toInt())
                else -> emptyList<Int>()
            }
            
            // Tenta o campo fallback 'capacete' (singular) se a lista estiver vazia
            val finalCapacetes = if (correctCapacetes.isNotEmpty()) correctCapacetes else {
                val fallback = doc.getLong("capacete")?.toInt()
                if (fallback != null) listOf(fallback) else (reg?.capacetes ?: emptyList())
            }

            if (reg != null) {
                reg.copy(
                    id = doc.id,
                    capacetes = finalCapacetes
                )
            } else {
                // Reconstrução manual completa se o toObject falhou
                RegistroDiaria(
                    id = doc.id,
                    placa = doc.getString("placa") ?: "ERRO",
                    veiculoTipo = doc.getLong("veiculoTipo")?.toInt() ?: 1,
                    entradaTimestamp = doc.getLong("entradaTimestamp") ?: System.currentTimeMillis(),
                    status = doc.getLong("status")?.toInt() ?: 0,
                    mensalIstaIdRef = doc.getString("mensalIstaIdRef"),
                    valorDiariaEntrada = doc.getDouble("valorDiariaEntrada") ?: 0.0,
                    capacetes = finalCapacetes,
                    origem = doc.getString("origem"),
                    impresso = doc.getBoolean("impresso") ?: false
                )
            }
        } catch (e: Exception) {
            AppLogger.error("Falha crítica ao converter documento: ${doc.id}", e, "POSRepository")
            null
        }
    }

    /**
     * Busca estatísticas de movimento para o relatório.
     */
    /**
     * Helper to parse DD/MM/YYYY to millis
     */
    private fun parseDateToMillis(dateStr: String?): Long {
        if (dateStr.isNullOrEmpty()) return 0L
        return try {
            val parts = dateStr.split("/")
            if (parts.size != 3) return 0L
            val cal = Calendar.getInstance()
            cal.set(Calendar.DAY_OF_MONTH, parts[0].toInt())
            cal.set(Calendar.MONTH, parts[1].toInt() - 1)
            cal.set(Calendar.YEAR, parts[2].toInt())
            cal.set(Calendar.HOUR_OF_DAY, 0)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            cal.timeInMillis
        } catch (e: Exception) {
            0L
        }
    }

    /**
     * Busca estatísticas de movimento para o relatório.
     */
    suspend fun getMovementStats(isMonth: Boolean = false): Map<String, Any> {
        return try {
            val calendar = Calendar.getInstance()
            calendar.set(Calendar.HOUR_OF_DAY, 0)
            calendar.set(Calendar.MINUTE, 0)
            calendar.set(Calendar.SECOND, 0)
            calendar.set(Calendar.MILLISECOND, 0)
            
            if (isMonth) {
                calendar.set(Calendar.DAY_OF_MONTH, 1)
            }
            
            val startTime = calendar.timeInMillis
            val suffix = com.smartparking.app.util.DemoManager.getSuffix()
            
            // 1. Fetch Diaristas/Entries
            val entradasSnapshot = db.collection("patio_diarias$suffix")
                .whereGreaterThanOrEqualTo("entradaTimestamp", startTime)
                .get()
                .await()

            // Fetch exits separately to avoid composite index requirements
            val pagamentosSnapshot = db.collection("patio_diarias$suffix")
                .whereGreaterThanOrEqualTo("saidaTimestamp", startTime)
                .get()
                .await()

            var diaristasCount = 0
            var mensalistasCount = 0
            var valorDiurno = 0.0
            var valorNoturno = 0.0

            // Contagem de entradas
            entradasSnapshot.documents.forEach { doc ->
                val data = doc.data
                val mId = data?.get("mensalIstaIdRef") ?: data?.get("mensalistaIdRef") ?: data?.get("mensalistaId")
                if (mId == null) {
                    diaristasCount++
                } else {
                    mensalistasCount++
                }
            }
            
            // Faturamento Diaristas
            pagamentosSnapshot.documents.forEach { doc ->
                val data = doc.data
                val isPaid = (data?.get("isPago") as? Boolean) ?: (data?.get("pago") as? Boolean) ?: false
                
                if (isPaid) {
                    val valor = (data?.get("valorCobrado") as? Number)?.toDouble() ?: 0.0
                    val period = (data?.get("entryPeriod") as? Number)?.toInt() ?: (data?.get("periodo") as? Number)?.toInt() ?: 1
                    
                    if (period == 3) {
                        valorNoturno += valor
                    } else {
                        valorDiurno += valor
                    }
                }
            }

            // 2. Fetch Mensalista Payments
            val mensalistasSnap = db.collection("mensalistas$suffix").get().await()
            for (mDoc in mensalistasSnap.documents) {
                val pSnap = mDoc.reference.collection("pagamentos").get().await()
                pSnap.documents.forEach { pDoc ->
                    val pData = pDoc.data
                    val pTs = (pData?.get("timestamp") as? Number)?.toLong() 
                        ?: parseDateToMillis(pData?.get("dataPagamento") as? String)
                    
                    if (pTs >= startTime) {
                        val valor = (pData?.get("valorPago") as? Number)?.toDouble() ?: 0.0
                        val period = (pData?.get("periodoPaid") as? Number)?.toInt() 
                            ?: (mDoc.data?.get("periodo") as? Number)?.toInt() ?: 1
                        
                        if (period == 3) {
                            valorNoturno += valor
                        } else {
                            valorDiurno += valor
                        }
                    }
                }
            }
            
            AppLogger.info("Coleta de movimento concluída: $diaristasCount diaristas, $mensalistasCount mensalistas.", "POSRepository")
            
            mapOf(
                "total_diaristas" to diaristasCount,
                "total_mensalistas" to mensalistasCount,
                "valor_diurno" to valorDiurno,
                "valor_noturno" to valorNoturno,
                "total_valor" to (valorDiurno + valorNoturno),
                "periodo" to (if (isMonth) "Mês" else "Dia")
            )
        } catch (e: Exception) {
            AppLogger.error("Erro ao carregar estatísticas de movimento (isMonth=$isMonth)", e, "POSRepository")
            mapOf(
                "total_diaristas" to 0,
                "total_mensalistas" to 0,
                "total_valor" to 0.0,
                "valor_diurno" to 0.0,
                "valor_noturno" to 0.0,
                "periodo" to "Erro",
                "error" to (e.message ?: "Erro desconhecido")
            )
        }
    }

    /**
     * Busca estatísticas de movimento para o relatório anual.
     * Agrupa os dados por mês para o ano vigente.
     */
    suspend fun getAnnualMovementStats(): List<Map<String, Any>> {
        return try {
            val calendar = Calendar.getInstance()
            val currentYear = calendar.get(Calendar.YEAR)
            
            calendar.set(Calendar.MONTH, 0)
            calendar.set(Calendar.DAY_OF_MONTH, 1)
            calendar.set(Calendar.HOUR_OF_DAY, 0)
            calendar.set(Calendar.MINUTE, 0)
            calendar.set(Calendar.SECOND, 0)
            calendar.set(Calendar.MILLISECOND, 0)
            
            val startTime = calendar.timeInMillis
            val suffix = com.smartparking.app.util.DemoManager.getSuffix()
            
            // 1. Diaristas
            val querySaidasSnapshot = db.collection("patio_diarias$suffix")
                .whereGreaterThanOrEqualTo("saidaTimestamp", startTime)
                .get()
                .await()

            // Agrupando por mês (0-11)
            val mensal = mutableMapOf<Int, MutableMap<String, Any>>()
            
            querySaidasSnapshot.documents.forEach { doc ->
                val data = doc.data
                val isPaid = (data?.get("isPago") as? Boolean) ?: (data?.get("pago") as? Boolean) ?: false
                
                if (isPaid) {
                    val cal = Calendar.getInstance()
                    val saidaTs = (data?.get("saidaTimestamp") as? Number)?.toLong() ?: 0L
                    cal.timeInMillis = saidaTs
                    val mes = cal.get(Calendar.MONTH)
                    
                    val stats = mensal.getOrPut(mes) {
                        mutableMapOf(
                            "mes" to mes,
                            "total_valor" to 0.0,
                            "count_diaristas" to 0,
                            "diaristas_diurno" to 0,
                            "diaristas_noturno" to 0
                        )
                    }
                    
                    val valor = (data?.get("valorCobrado") as? Number)?.toDouble() ?: 0.0
                    stats["total_valor"] = (stats["total_valor"] as Double) + valor
                    
                    val mId = data?.get("mensalIstaIdRef") ?: data?.get("mensalistaIdRef") ?: data?.get("mensalistaId")
                    if (mId == null) {
                        stats["count_diaristas"] = (stats["count_diaristas"] as Int) + 1
                        val period = (data?.get("entryPeriod") as? Number)?.toInt() ?: 1
                        if (period == 3) {
                            stats["diaristas_noturno"] = (stats["diaristas_noturno"] as Int) + 1
                        } else {
                            stats["diaristas_diurno"] = (stats["diaristas_diurno"] as Int) + 1
                        }
                    }
                }
            }

            // 2. Mensalista Payments
            val mensalistasSnap = db.collection("mensalistas$suffix").get().await()
            for (mDoc in mensalistasSnap.documents) {
                val pSnap = mDoc.reference.collection("pagamentos").get().await()
                pSnap.documents.forEach { pDoc ->
                    val pData = pDoc.data
                    val pTs = (pData?.get("timestamp") as? Number)?.toLong() 
                        ?: parseDateToMillis(pData?.get("dataPagamento") as? String)
                    
                    if (pTs >= startTime) {
                        val cal = Calendar.getInstance()
                        cal.timeInMillis = pTs
                        val mes = cal.get(Calendar.MONTH)

                        val stats = mensal.getOrPut(mes) {
                            mutableMapOf(
                                "mes" to mes,
                                "total_valor" to 0.0,
                                "count_diaristas" to 0,
                                "diaristas_diurno" to 0,
                                "diaristas_noturno" to 0
                            )
                        }
                        val valor = (pData?.get("valorPago") as? Number)?.toDouble() ?: 0.0
                        val period = (pData?.get("periodoPaid") as? Number)?.toInt() 
                            ?: (mDoc.data?.get("periodo") as? Number)?.toInt() ?: 1
                        
                        stats["total_valor"] = (stats["total_valor"] as Double) + valor
                        if (period == 3) {
                            stats["diaristas_noturno"] = (stats["diaristas_noturno"] as Int) + 0 // Same logic as Mobile for counts
                        }
                    }
                }
            }
            
            AppLogger.info("Relatório anual gerado para ${mensal.size} meses.", "POSRepository")
            mensal.values.sortedBy { (it["mes"] as Number).toInt() }.toList()
        } catch (e: Exception) {
            AppLogger.error("Erro ao gerar relatório anual", e, "POSRepository")
            emptyList()
        }
    }

    /**
     * Busca mensalistas por status.
     */
    suspend fun getMensalistasByStatus(status: Int? = null): List<Mensalista> {
        return try {
            AppLogger.info("Buscando mensalistas (status=$status)...", "POSRepository")
            val collection = db.collection("mensalistas" + com.smartparking.app.util.DemoManager.getSuffix())
            val query = if (status != null) {
                collection.whereEqualTo("statusPagamento", status)
            } else {
                collection
            }
            val result = query.get().await().documents.mapNotNull { doc ->
                doc.toObject(Mensalista::class.java)?.apply { this.id = doc.id }
            }
            AppLogger.info("Total de mensalistas carregados: ${result.size}", "POSRepository")
            result
        } catch (e: Exception) {
            AppLogger.error("Erro ao buscar mensalistas", e, "POSRepository")
            emptyList()
        }
    }

    /**
     * Busca os últimos pagamentos de um mensalista para compor o relatório.
     */
    suspend fun getHistoricoPagamentos(mensalistaId: String): List<PagamentoMensalidade> {
        if (mensalistaId.isBlank()) return emptyList()
        return try {
            val snapshot = db.collection("mensalistas" + com.smartparking.app.util.DemoManager.getSuffix())
                .document(mensalistaId)
                .collection("pagamentos")
                .get()
                .await()
            
            snapshot.toObjects(PagamentoMensalidade::class.java)
                .sortedWith(compareByDescending<PagamentoMensalidade> { it.anoReferencia }.thenByDescending { it.mesReferencia })
                .take(10)
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    /**
     * Busca um mensalista pelo seu token de QR Code.
     * Retorna Result.success(null) se não encontrado, Result.failure se houver erro de rede.
     */
    suspend fun findMensalistaByQrToken(token: String): Result<Mensalista?> {
        if (token.isBlank()) return Result.success(null)
        return try {
            val snapshot = withTimeout(12_000L) {
                db.collection("mensalistas" + com.smartparking.app.util.DemoManager.getSuffix())
                    .whereEqualTo("qrToken", token)
                    .limit(1)
                    .get()
                    .await()
            }
            Result.success(if (snapshot.isEmpty) null else snapshot.documents[0].toObject(Mensalista::class.java)?.apply { this.id = snapshot.documents[0].id })
        } catch (e: Exception) {
            AppLogger.error("Erro de rede ao buscar mensalista por token", e, "POSRepository")
            Result.failure(e)
        }
    }

    /**
     * Busca um registro do pátio pelo ID do documento.
     * Retorna Result.success(null) se não encontrado, Result.failure se houver erro de rede.
     */
    suspend fun getRegistroById(id: String): Result<RegistroDiaria?> {
        if (id.isBlank()) return Result.success(null)
        return try {
            val snapshot = withTimeout(12_000L) {
                db.collection("patio_diarias" + com.smartparking.app.util.DemoManager.getSuffix())
                    .document(id)
                    .get()
                    .await()
            }
            Result.success(if (snapshot.exists()) {
                snapshot.toObject(RegistroDiaria::class.java)?.apply { this.id = snapshot.id }
            } else null)
        } catch (e: Exception) {
            AppLogger.error("Erro de rede ao buscar registro por ID", e, "POSRepository")
            Result.failure(e)
        }
    }

    /**
     * Processa um QR Code lido e retorna um resultado tipado e seguro.
     * NUNCA usa fallback por placa — cada resultado é sempre rastreável ao token original.
     */
    suspend fun processarQrCode(rawToken: String): QrScanResult {
        val normalizedToken = rawToken.trim()

        AppLogger.info("Processando QR: raw='$rawToken' normalized='$normalizedToken'", "QrScan")

        // PASSO 1: Buscar mensalista pelo token (caso principal)
        val mensalistaResult = findMensalistaByQrToken(normalizedToken)

        if (mensalistaResult.isFailure) {
            return QrScanResult.ErroDeComunicacao(
                rawToken = rawToken,
                mensagem = "Falha ao consultar cadastro de mensalistas. Verifique a conexão e tente novamente."
            )
        }

        val mensalista = mensalistaResult.getOrNull()

        if (mensalista != null) {
            // Mensalista encontrado → verificar se está no pátio
            AppLogger.info("Mensalista encontrado: ${mensalista.nome} (id=${mensalista.id})", "QrScan")
            return try {
                val ativo = withTimeout(12_000L) {
                    getRegistroAtivoByMensalistaId(mensalista.id)
                }
                if (ativo != null) {
                    AppLogger.info("Mensalista no pátio → checkout: ${ativo.placa}", "QrScan")
                    QrScanResult.MensalistaCheckout(registro = ativo, mensalista = mensalista)
                } else {
                    AppLogger.info("Mensalista fora do pátio → entrada: ${mensalista.nome}", "QrScan")
                    QrScanResult.MensalistaEntrada(mensalista = mensalista)
                }
            } catch (e: Exception) {
                AppLogger.error("Erro de rede ao verificar pátio do mensalista", e, "QrScan")
                QrScanResult.ErroDeComunicacao(
                    rawToken = rawToken,
                    mensagem = "Mensalista encontrado, mas falha ao verificar o pátio. Tente novamente."
                )
            }
        }

        // PASSO 2: Não é mensalista → tentar como ID de diária (document ID)
        AppLogger.info("Token não é mensalista, tentando como ID de diária...", "QrScan")
        val registroResult = getRegistroById(rawToken)

        if (registroResult.isFailure) {
            return QrScanResult.ErroDeComunicacao(
                rawToken = rawToken,
                mensagem = "Falha ao consultar registros de pátio. Verifique a conexão e tente novamente."
            )
        }

        val registro = registroResult.getOrNull()

        if (registro != null && registro.status == 0) {
            AppLogger.info("Diarista ativo encontrado por ID: ${registro.placa}", "QrScan")
            return QrScanResult.DiaristaCheckout(registro = registro)
        }

        if (registro != null && registro.status != 0) {
            AppLogger.warn("QR de diarista já finalizado (status=${registro.status}): ${registro.placa}", "QrScan")
        } else {
            AppLogger.warn("QR não reconhecido em nenhuma coleção: normalized='$normalizedToken'", "QrScan")
        }

        // PASSO 3: Nenhum resultado → não encontrado (sem fallback por placa)
        return QrScanResult.NaoEncontrado
    }

    /**
     * Busca um mensalista pelo seu ID.
     */
    suspend fun getMensalistaById(id: String): Mensalista? {
        if (id.isBlank()) return null
        return try {
            val snapshot = db.collection("mensalistas" + com.smartparking.app.util.DemoManager.getSuffix())
                .document(id)
                .get()
                .await()
            if (snapshot.exists()) {
                val m = snapshot.toObject(Mensalista::class.java)?.apply { this.id = snapshot.id }
                if (m?.status == "removido") null else m
            } else null
        } catch (e: Exception) {
            AppLogger.error("Erro ao buscar mensalista por ID", e, "POSRepository")
            null
        }
    }

    /**
     * Verifica se um mensalista já possui um registro ativo (status=0) no pátio.
     */
    suspend fun getRegistroAtivoByMensalistaId(mId: String): RegistroDiaria? {
        return try {
            val snapshot = db.collection("patio_diarias" + com.smartparking.app.util.DemoManager.getSuffix())
                .whereEqualTo("mensalIstaIdRef", mId)
                .whereEqualTo("status", 0)
                .limit(1)
                .get()
                .await()
            if (snapshot.isEmpty) null else convertDocToRegistro(snapshot.documents[0])
        } catch (e: Exception) {
            AppLogger.error("Erro ao buscar registro ativo por mensalista ID", e, "POSRepository")
            null
        }
    }

    /**
     * Busca um registro ativo no pátio pela placa (Segurança de Concorrência).
     */
    suspend fun getRegistroAtivoByPlaca(placa: String): RegistroDiaria? {
        return try {
            val snapshot = db.collection("patio_diarias" + com.smartparking.app.util.DemoManager.getSuffix())
                .whereEqualTo("placa", placa.uppercase())
                .whereEqualTo("status", 0)
                .limit(1)
                .get()
                .await()
            if (snapshot.isEmpty) null else snapshot.documents[0].toObject(RegistroDiaria::class.java)
        } catch (e: Exception) {
            AppLogger.error("Erro ao buscar registro ativo por placa", e, "POSRepository")
            null
        }
    }

    /**
     * Atualiza um registro existente no Firestore.
     */
    suspend fun atualizarRegistro(registro: RegistroDiaria): Boolean {
        if (registro.id.isBlank()) return false
        return try {
            db.collection("patio_diarias" + com.smartparking.app.util.DemoManager.getSuffix())
                .document(registro.id)
                .set(registro)
                .await()
            true
        } catch (e: Exception) {
            AppLogger.error("Erro ao atualizar registro", e, "POSRepository")
            false
        }
    }

    /**
     * Realiza o checkout físico de um registro.
     */
    suspend fun realizarCheckout(registro: RegistroDiaria): Boolean {
        if (registro.id.isBlank()) {
            AppLogger.error("Falha no checkout: ID do registro está em branco", null, "POSRepository")
            return false
        }
        return try {
            val updates = mapOf<String, Any?>(
                "saidaTimestamp" to registro.saidaTimestamp,
                "isPago" to registro.isPago,
                "valorCobrado" to registro.valorCobrado,
                "formaPagamento" to registro.formaPagamento,
                "metodoPagamento" to registro.metodoPagamento,
                "status" to registro.status
            )
            
            db.collection("patio_diarias" + com.smartparking.app.util.DemoManager.getSuffix())
                .document(registro.id)
                .update(updates)
                .await()
            
            // Audit Log
            audit.logAction(
                acao = "UPDATE",
                entidade = "patio",
                entidadeId = registro.id,
                resumo = "Check-out realizado: ${registro.placa} (R$ ${registro.valorCobrado})"
            )
            true
        } catch (e: Exception) {
            AppLogger.error("Erro ao realizar checkout", e, "POSRepository")
            false
        }
    }

    /**
     * Registra entrada de diarista.
     */
    suspend fun registrarEntradaDiarista(
        placa: String, 
        tipo: Int, 
        periodo: Int, 
        mensalistaId: String? = null, 
        valorDiaria: Double? = null, 
        capacetes: List<Int> = emptyList(),
        isPago: Boolean = false,
        formaPagamento: Int? = null,
        metodoPagamento: String? = null
    ): RegistroDiaria {
        val docRef = db.collection("patio_diarias" + com.smartparking.app.util.DemoManager.getSuffix()).document()
        val registro = RegistroDiaria(
            id = docRef.id,
            placa = placa.uppercase(),
            veiculoTipo = tipo,
            entryPeriod = periodo,
            entradaTimestamp = System.currentTimeMillis(),
            mensalIstaIdRef = mensalistaId,
            valorDiariaEntrada = valorDiaria,
            capacetes = capacetes,
            capacete = capacetes.firstOrNull(),
            isPago = isPago,
            formaPagamento = formaPagamento,
            metodoPagamento = metodoPagamento,
            status = 0
        )
        try {
            docRef.set(registro).await()
            
            // Audit Log
            audit.logAction(
                acao = "CREATE",
                entidade = "patio",
                entidadeId = registro.id,
                resumo = "Check-in realizado: ${registro.placa}${if(isPago) " (PAGO: $metodoPagamento)" else ""}"
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return registro
    }

    suspend fun deletarRegistro(id: String): Boolean {
        if (id.isBlank()) return false
        return try {
            db.collection("patio_diarias" + com.smartparking.app.util.DemoManager.getSuffix())
                .document(id)
                .delete()
                .await()
            
            // Audit Log
            audit.logAction(
                acao = "DELETE",
                entidade = "patio",
                entidadeId = id,
                resumo = "Exclusão de registro de pátio ID: $id"
            )
            true
        } catch (e: Exception) {
            AppLogger.error("Erro ao deletar registro", e, "POSRepository")
            false
        }
    }

    /**
     * Busca todos os registros de DIARISTAS ativos no pátio.
     */
    suspend fun getRegistrosAtivosDiaristas(): List<RegistroDiaria> {
        return try {
            val snapshot = db.collection("patio_diarias" + com.smartparking.app.util.DemoManager.getSuffix())
                .whereEqualTo("status", 0)
                .whereEqualTo("mensalIstaIdRef", null)
                .get()
                .await()
            snapshot.documents.mapNotNull { convertDocToRegistro(it) }
        } catch (e: Exception) {
            AppLogger.error("Erro ao buscar diaristas ativos", e, "POSRepository")
            emptyList()
        }
    }

    suspend fun getRegistrosAtivosMensalistas(): List<RegistroDiaria> {
        return try {
            val snapshot = db.collection("patio_diarias" + com.smartparking.app.util.DemoManager.getSuffix())
                .whereEqualTo("status", 0)
                .get()
                .await()
            // Filtra manualmente os que possuem ID de mensalista usando o conversor resiliente
            snapshot.documents.mapNotNull { convertDocToRegistro(it) }.filter { it.mensalIstaIdRef != null }
        } catch (e: Exception) {
            AppLogger.error("Erro ao buscar mensalistas ativos", e, "POSRepository")
            emptyList()
        }
    }

    /**
     * Retorna um mapa de todos os ganchos ocupados e seus respectivos registros.
     * Esta função é resiliente a tipos de dados (String/Number) e unifica Diaristas e Mensalistas.
     */
    suspend fun getMapaOcupacaoGanchos(): Map<Int, RegistroDiaria> {
        return try {
            val mapa = mutableMapOf<Int, RegistroDiaria>()
            val snapshot = db.collection("patio_diarias" + com.smartparking.app.util.DemoManager.getSuffix())
                .whereEqualTo("status", 0)
                .get()
                .await()
            
            snapshot.documents.forEach { doc ->
                val reg = convertDocToRegistro(doc)
                if (reg != null) {
                    reg.capacetes.forEach { hook ->
                        mapa[hook] = reg
                    }
                }
            }
            mapa
        } catch (e: Exception) {
            AppLogger.error("Erro ao mapear ocupação de ganchos", e, "POSRepository")
            emptyMap()
        }
    }

    /**
     * Busca ganchos livres em tempo real e sugere uma quantidade específica.
     * Útil para evitar oferecer o mesmo gancho para processos concorrentes.
     */
    suspend fun getSugestaoGanchosLivres(quantidade: Int): List<Int> {
        if (quantidade <= 0) return emptyList()
        return try {
            val precos = getPrecos()
            val totalGanchos = precos.vagasCapacete
            if (totalGanchos <= 0) return emptyList()

            val ocupados = getMapaOcupacaoGanchos().keys
            val livres = mutableListOf<Int>()
            
            for (i in 1..totalGanchos) {
                if (!ocupados.contains(i)) {
                    livres.add(i)
                    if (livres.size == quantidade) break
                }
            }
            livres
        } catch (e: Exception) {
            AppLogger.error("Erro ao sugerir ganchos livres", e, "POSRepository")
            emptyList()
        }
    }

    /**
     * Busca tokens de auto-atendimento pendentes.
     */
    suspend fun getRegistrosAutoAtendimentoPendentes(): List<RegistroAutoAtendimento> {
        return try {
            val suffix = com.smartparking.app.util.DemoManager.getSuffix()
            val snapshot = db.collection("pendentes_registro$suffix")
                .whereEqualTo("concluido", false)
                .get()
                .await()
            
            try {
                snapshot.toObjects(RegistroAutoAtendimento::class.java)
            } catch (e: Exception) {
                AppLogger.error("Erro ao converter documentos de tokens: ${e.message}", e, "POSRepository")
                // Fallback catch-all for single documents
                snapshot.documents.mapNotNull { doc ->
                    try {
                        doc.toObject(RegistroAutoAtendimento::class.java)
                    } catch (ex: Exception) {
                        AppLogger.error("Falha no documento ${doc.id}: ${ex.message}", ex, "POSRepository")
                        null
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.error("Erro ao buscar tokens pendentes", e, "POSRepository")
            emptyList()
        }
    }

    /**
     * Gera um novo token de auto-atendimento.
     */
    suspend fun gerarRegistroAutoAtendimento(token: String, placa: String, veiculoTipo: Int): Boolean {
        return try {
            val suffix = com.smartparking.app.util.DemoManager.getSuffix()
            val reg = RegistroAutoAtendimento(
                id = token.uppercase(),
                placa = placa.uppercase(),
                veiculoTipo = veiculoTipo,
                criadoEm = System.currentTimeMillis(),
                concluido = false
            )
            db.collection("pendentes_registro$suffix")
                .document(reg.id)
                .set(reg)
                .await()
            
            audit.logAction(
                acao = "CREATE",
                entidade = "auto_atendimento",
                entidadeId = reg.id,
                resumo = "Gerado token auto-atendimento: ${reg.id} para placa: ${reg.placa}"
            )
            true
        } catch (e: Exception) {
            AppLogger.error("Erro ao gerar token auto-atendimento", e, "POSRepository")
            false
        }
    }

    /**
     * Remove um token de auto-atendimento.
     */
    suspend fun deletarRegistroAutoAtendimento(id: String): Boolean {
        if (id.isBlank()) return false
        return try {
            val suffix = com.smartparking.app.util.DemoManager.getSuffix()
            db.collection("pendentes_registro$suffix")
                .document(id)
                .delete()
                .await()
            
            audit.logAction(
                acao = "DELETE",
                entidade = "auto_atendimento",
                entidadeId = id,
                resumo = "Token auto-atendimento removido: $id"
            )
            true
        } catch (e: Exception) {
            AppLogger.error("Erro ao deletar token auto-atendimento", e, "POSRepository")
            false
        }
    }
}
