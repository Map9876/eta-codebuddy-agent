package io.github.mangi.eta.wbcheckin

import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelSource
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * WorkBuddy 一键模型配置：把登录 token 变成 ETA 的一个 OpenAI 兼容 provider，
 * 并设为当前选中 → 用户直接和 WorkBuddy 的 AI 对话（全自动，无需手填）。
 * 模型与费率来自 WorkBuddy /v3/config，动态拉取。
 */
internal object WbModelSetup {
    const val PROVIDER_ID = "wb-workbuddy-provider"

    data class WbModel(val id: String, val name: String, val credits: String)

    private val http = OkHttpClient()

    /** 拉 WorkBuddy 模型清单 + 费率。 */
    suspend fun fetchModels(account: WbAccount): List<WbModel> = withContext(Dispatchers.IO) {
        val base = if (account.domain.contains("workbuddy.ai", true)) "https://www.workbuddy.ai" else "https://www.codebuddy.cn"
        val req = Request.Builder()
            .url("$base/v3/config")
            .header("Authorization", "Bearer ${account.accessToken}")
            .header("User-Agent", "CLI/2.63.2 CodeBuddy/2.63.2")
            .header("X-CodeBuddy-Request", "1")
            .header("Accept", "application/json")
            .build()
        val doc = try {
            http.newCall(req).execute().use { resp ->
                runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrDefault(JSONObject())
            }
        } catch (e: Exception) { JSONObject() }
        val models = doc.optJSONObject("data")?.optJSONArray("models") ?: return@withContext emptyList()
        (0 until models.length()).mapNotNull { i ->
            val m = models.optJSONObject(i) ?: return@mapNotNull null
            val id = m.optString("id")
            if (id.isEmpty()) return@mapNotNull null
            WbModel(id, m.optString("name").ifEmpty { id }, m.optString("credits"))
        }
    }

    /** 一键配置：建/更新 provider（含模型+费率），设为当前选中。返回是否成功。 */
    suspend fun apply(account: WbAccount, models: List<WbModel>): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = if (account.domain.contains("workbuddy.ai", true)) "https://www.workbuddy.ai/v2" else "https://www.codebuddy.cn/v2"
            val etaModels = models.map { m ->
                Model(
                    id = "wb-${m.id}",
                    modelId = m.id,
                    displayName = if (m.credits.isEmpty()) m.name else "${m.name} · ${m.credits}",
                    ownedBy = "WorkBuddy",
                    isEnabled = true,
                    toolCall = true,
                    supportsTemperature = true,
                    source = ModelSource.MANUAL,
                )
            }
            val provider = OpenAiCompatibleProviderSetting(
                id = PROVIDER_ID,
                name = "WorkBuddy",
                baseUrl = base,
                sourceType = ProviderSourceTypes.CUSTOM,
                apiKey = account.accessToken,
                isEnabled = true,
                models = etaModels,
            )
            val existing = ProviderRepository.providerById(PROVIDER_ID)
            if (existing == null) ProviderRepository.addProvider(provider)
            else ProviderRepository.updateProvider(provider)

            ProviderRepository.repairSelection()
            val first = etaModels.firstOrNull()
            RuntimeConfigRepository.setSelectedProviderId(PROVIDER_ID)
            RuntimeConfigRepository.setSelectedModelId(first?.id)
            Result.success("已配置 ${etaModels.size} 个模型，当前：${first?.displayName ?: "无"}")
        }.getOrElse { Result.failure(it) }
    }
}
