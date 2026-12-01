package com.smartparking.app.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val releaseNotes: String
)

/**
 * Gerencia todo o ciclo de atualização do ParaFatec POS.
 *
 * Design para API 22+ (Android 5.1 Sunmi V1):
 * - Sem dependência do DownloadManager (comportamento inconsistente em AOSP)
 * - Download direto HttpURLConnection → cacheDir (sem permissão de storage)
 * - Progresso em tempo real via callback na Main thread
 * - Retry automático em 3 tentativas com backoff
 */
class UpdateManager(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())

    // ──────────────────────────────────────────────
    // 1. VERIFICAÇÃO DE VERSÃO
    // ──────────────────────────────────────────────

    /**
     * Busca o update.json no servidor e retorna as informações da versão disponível.
     * Sempre ignora cache HTTP para garantir leitura da versão mais recente.
     * Retorna null em caso de falha de rede.
     */
    suspend fun checkForUpdates(url: String): UpdateInfo? = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            AppLogger.info("Verificando update em: $url", "UpdateManager")
            connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 12_000
            connection.readTimeout   = 12_000
            connection.useCaches     = false
            connection.setRequestProperty("Cache-Control", "no-cache, no-store, must-revalidate")
            connection.setRequestProperty("Pragma", "no-cache")
            connection.setRequestProperty("Expires", "0")
            connection.connect()

            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                AppLogger.warn("update.json retornou HTTP $responseCode", "UpdateManager")
                return@withContext null
            }

            val jsonString = connection.inputStream.bufferedReader(Charsets.UTF_8).readText()
            AppLogger.info("update.json recebido: $jsonString", "UpdateManager")

            val json = JSONObject(jsonString)
            val remoteVersion = json.getInt("versionCode")
            val localVersion  = getInstallVersionCode()

            AppLogger.info("Comparação de versão → Local: $localVersion | Servidor: $remoteVersion", "UpdateManager")

            UpdateInfo(
                versionCode  = remoteVersion,
                versionName  = json.getString("versionName"),
                apkUrl       = json.getString("apkUrl"),
                releaseNotes = json.optString("releaseNotes", "")
            )
        } catch (e: Exception) {
            AppLogger.error("Erro ao verificar atualizações", e, "UpdateManager")
            null
        } finally {
            connection?.disconnect()
        }
    }

    // ──────────────────────────────────────────────
    // 2. DOWNLOAD E INSTALAÇÃO
    // ──────────────────────────────────────────────

    /**
     * Baixa o ZIP da nova versão diretamente para o cacheDir do app (sem permissão de storage),
     * extrai o APK e abre o instalador nativo do Android.
     *
     * @param updateInfo  Dados da versão a instalar.
     * @param onProgress  Callback chamado na Main thread com progresso 0-100. -1 = indeterminado.
     * @param onError     Callback chamado na Main thread com mensagem de erro legível.
     */
    fun downloadAndInstall(
        updateInfo: UpdateInfo,
        onProgress: (Int) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        // Use externalCacheDir se disponível para melhor compatibilidade com o instalador do sistema em APIs antigas
        val storageDir = context.externalCacheDir ?: context.cacheDir
        val zipFile = File(storageDir, "parafatec_update.zip")
        val apkFile = File(storageDir, "parafatec_update.apk")
        
        if (zipFile.exists()) zipFile.delete()
        if (apkFile.exists()) apkFile.delete()

        AppLogger.info("Iniciando download: ${updateInfo.apkUrl}", "UpdateManager")

        // Executa em background sem Coroutine para compatibilidade com API 22
        Thread {
            var attempt = 0
            var lastError = "Erro desconhecido"

            while (attempt < 3) {
                attempt++
                AppLogger.info("Download tentativa $attempt/3", "UpdateManager")

                try {
                    val downloaded = downloadFile(
                        url      = updateInfo.apkUrl,
                        dest     = zipFile,
                        onProgress = { pct -> mainHandler.post { onProgress(pct) } }
                    )

                    if (!downloaded) {
                        lastError = "Falha no download (tentativa $attempt)"
                        Thread.sleep(1500)
                        continue
                    }

                    // Download OK — extrair APK
                    AppLogger.info("Download concluído. Extraindo APK...", "UpdateManager")
                    mainHandler.post { onProgress(-1) } // indeterminado durante extração

                    val extracted = extractApkFromZip(zipFile, apkFile)
                    if (!extracted) {
                        lastError = "Arquivo ZIP corrompido ou APK não encontrado."
                        break
                    }

                    AppLogger.info("APK extraído: ${apkFile.length()} bytes. Abrindo instalador...", "UpdateManager")

                    mainHandler.post {
                        onProgress(100)
                        installApk(apkFile)
                    }
                    return@Thread

                } catch (e: Exception) {
                    lastError = "Erro de rede: ${e.message}"
                    AppLogger.error("Erro no download (tentativa $attempt)", e, "UpdateManager")
                    if (attempt < 3) Thread.sleep(2000)
                }
            }

            // Todas as tentativas falharam
            val finalError = lastError
            AppLogger.error("Download falhou após 3 tentativas: $finalError", null, "UpdateManager")
            mainHandler.post { onError("Falha no download após 3 tentativas.\n$finalError") }

        }.apply { isDaemon = true; start() }
    }

    // ──────────────────────────────────────────────
    // 3. MÉTODOS AUXILIARES PRIVADOS
    // ──────────────────────────────────────────────

    /**
     * Baixa uma URL para um arquivo local, reportando progresso 0-100.
     * Retorna true se bem-sucedido.
     */
    private fun downloadFile(
        url: String,
        dest: File,
        onProgress: (Int) -> Unit
    ): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 30_000
            connection.readTimeout   = 60_000
            connection.useCaches     = false
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.connect()

            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                AppLogger.warn("Download retornou HTTP ${connection.responseCode}", "UpdateManager")
                return false
            }

            val contentLength = connection.contentLength // -1 se desconhecido
            var downloaded = 0L

            connection.inputStream.use { input ->
                FileOutputStream(dest).use { output ->
                    val buffer = ByteArray(8192)
                    var bytesRead: Int
                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        output.write(buffer, 0, bytesRead)
                        downloaded += bytesRead
                        if (contentLength > 0) {
                            val pct = ((downloaded * 100) / contentLength).toInt()
                            onProgress(pct.coerceIn(0, 99))
                        }
                    }
                    output.flush()
                }
            }

            AppLogger.info("Arquivo baixado: ${dest.length()} bytes em ${dest.absolutePath}", "UpdateManager")
            dest.exists() && dest.length() > 0
        } catch (e: Exception) {
            AppLogger.error("Erro no downloadFile", e, "UpdateManager")
            false
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Extrai o primeiro arquivo .apk encontrado no ZIP para o destino.
     * Retorna true se extraído com sucesso.
     */
    private fun extractApkFromZip(zipFile: File, apkDest: File): Boolean {
        return try {
            zipFile.inputStream().use { fis ->
                ZipInputStream(fis).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)) {
                            AppLogger.info("Extraindo entrada ZIP: ${entry.name}", "UpdateManager")
                            FileOutputStream(apkDest).use { out ->
                                zip.copyTo(out)
                            }
                            return@use true
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                    AppLogger.warn("Nenhum .apk encontrado no ZIP", "UpdateManager")
                    false
                }
            }
        } catch (e: Exception) {
            AppLogger.error("Erro ao extrair ZIP", e, "UpdateManager")
            false
        }
    }

    /**
     * Abre o instalador nativo do Android para o APK fornecido.
     * Compatível com API 22 (Android 5.1) até as versões mais recentes.
     */
    private fun installApk(file: File) {
        try {
            if (!file.exists()) {
                AppLogger.error("Arquivo APK não encontrado para instalação", null, "UpdateManager")
                return
            }

            val intent = Intent(Intent.ACTION_VIEW)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                // Android 7.0+ requer FileProvider
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                intent.setDataAndType(uri, "application/vnd.android.package-archive")
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                AppLogger.info("Instalando via FileProvider: $uri", "UpdateManager")
            } else {
                // Android < 7.0 (incluindo Android 5 e 6) funciona melhor com file:// em locais públicos
                // Garante que o arquivo seja legível para o processo do instalador
                file.setReadable(true, false)
                val uri = Uri.fromFile(file)
                intent.setDataAndType(uri, "application/vnd.android.package-archive")
                AppLogger.info("Instalando via Uri.fromFile: $uri", "UpdateManager")
            }

            context.startActivity(intent)
            AppLogger.info("Intent do instalador disparada", "UpdateManager")
        } catch (e: Exception) {
            AppLogger.error("Erro ao abrir instalador do APK", e, "UpdateManager")
        }
    }

    // ──────────────────────────────────────────────
    // 4. VERSÃO LOCAL
    // ──────────────────────────────────────────────

    /**
     * Retorna o versionCode do APK atualmente instalado no dispositivo.
     * Compatível com API 22 (usa o campo deprecated pInfo.versionCode).
     */
    fun getInstallVersionCode(): Int {
        return try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pInfo.longVersionCode.toInt()
            } else {
                pInfo.versionCode
            }
        } catch (e: Exception) {
            AppLogger.error("Erro ao ler versionCode instalado", e, "UpdateManager")
            0
        }
    }
}
