package com.thapp.gamebooster.ui.boost.catalog

import androidx.compose.runtime.Immutable
import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.operation.CatalogTextKey
import com.thapp.gamebooster.core.operation.CatalogExecutionPolicy
import com.thapp.gamebooster.core.operation.OperationId
import com.thapp.gamebooster.core.operation.OperationMode
import com.thapp.gamebooster.core.operation.OperationRegistry

enum class ActionLevelFilter(@param:androidx.annotation.StringRes val labelRes: Int) {
    ALL(R.string.diagnostic_all),
    ACTIVATED(R.string.phase3_filter_activated),
    NORMAL(R.string.diagnostic_normal),
    SHELL(R.string.diagnostic_shell),
    ROOT(R.string.diagnostic_root),
}

data class CatalogOption(val value: String, val label: String)

@Immutable
data class CatalogActionItem(
    val number: Int,
    val level: ActionLevelFilter,
    val category: String,
    val title: String,
    val mechanism: String,
    val options: List<CatalogOption>,
    val blockReason: String?,
    val manualWarning: String?,
) {
    val descriptor get() = OperationRegistry.get(operationId)
    val requiresGame get() = descriptor.requiresGame
    val operationId: OperationId get() = requireNotNull(OperationId.fromLegacyNumber(number))
    val isSupportedOnDevice: Boolean get() = blockReason == null
    val searchKey: String = "$title\n$category\n$mechanism\n${operationId.name}".lowercase()
}

private val NORMAL_LEVEL_OVERRIDES = setOf(
    OperationId.DESACTIVAR_VIBRACION_HAPTICA_EN_PARTIDA,
    OperationId.FIJAR_BRILLO_MANUAL_DESACTIVAR_ADAPTATIVO,
)

object BoostActionCatalog {
    private val catalogOrder = compareBy<CatalogActionItem>(
        { levelOrder(it.level) },
        { if (it.isSupportedOnDevice) 0 else 1 },
        { it.number },
    )
    @Volatile private var cachedLocaleCatalog: Pair<String, List<CatalogActionItem>>? = null

    fun peekCached(localeTag: String): List<CatalogActionItem>? =
        cachedLocaleCatalog?.takeIf { it.first == localeTag }?.second

    fun cachedForLocale(
        localeTag: String,
        resolve: (CatalogTextKey) -> String,
    ): List<CatalogActionItem> {
        peekCached(localeTag)?.let { return it }
        return allActions(resolve).also { cachedLocaleCatalog = localeTag to it }
    }

    fun allActions(resolve: (CatalogTextKey) -> String): List<CatalogActionItem> =
        OperationRegistry.descriptors.filter { it.showInCatalog }.map { descriptor ->
            val num = descriptor.id.legacyNumber
            val effectiveLevel = when {
                descriptor.id in NORMAL_LEVEL_OVERRIDES -> ActionLevelFilter.NORMAL
                descriptor.id.requiredMode == OperationMode.NORMAL -> ActionLevelFilter.NORMAL
                descriptor.id.requiredMode == OperationMode.SHELL -> ActionLevelFilter.SHELL
                else -> ActionLevelFilter.ROOT
            }
            val effectiveOptions = when (descriptor.id) {
                OperationId.RECORDATORIO_DE_PAUSA_SALUDABLE -> listOf(CatalogOption("30", "30 min"),
                    CatalogOption("45", "45 min"), CatalogOption(
                    "60", "60 min"))
                OperationId.GAME_MODE_API_MODO_PERFORMANCE -> listOf(CatalogOption("1", "Standard"),
                    CatalogOption("2", "Performance"), CatalogOption(
                    "3", "Battery"))
                OperationId.REDUCCION_DE_RESOLUCION_AL_85_SAFE_TEST -> listOf(CatalogOption("1.0", "100%"),
                    CatalogOption("0.85", "85%"), CatalogOption("0.75", "75%"))
                OperationId.FORZAR_120HZ_PEAK_MIN_REFRESH_RATE -> listOf(CatalogOption("60", "60 Hz"),
                    CatalogOption("90", "90 Hz"), CatalogOption("120", "120 Hz"))
                OperationId.GOBERNADOR_CPU_A_PERFORMANCE_EN_TODOS_LOS_CLUSTERES -> listOf(
                    CatalogOption("schedutil", "schedutil"), CatalogOption("performance", "performance"))
                OperationId.LIMITAR_FRECUENCIA_MAXIMA_AL_85_ANTI_THROTTLING -> listOf(
                    CatalogOption("equilibrado", "85%"), CatalogOption("ahorro", "70%"), CatalogOption(
                    "competitivo", "100%"))
                OperationId.GOBERNADOR_GPU_DEVFREQ_A_PERFORMANCE -> listOf(CatalogOption("msm-adreno-tz",
                    "msm-adreno-tz"), CatalogOption("performance",
                    "performance"), CatalogOption("simple_ondemand", "simple_ondemand"))
                OperationId.FIJAR_FRECUENCIA_MINIMA_DE_GPU_AL_ESCALON_MEDIO -> listOf(CatalogOption("low",
                    "Low"), CatalogOption("medium", "Medium"))
                OperationId.LIMITAR_CORRIENTE_DE_CARGA_MIENTRAS_SE_JUEGA_1_5A -> listOf(
                    CatalogOption("1500000", "1.5 A"), CatalogOption("1000000", "1.0 A"))
                else -> descriptor.options.map { CatalogOption(it.value, resolve(it.label)) }
            }
            val effectiveBlockReason = CatalogExecutionPolicy.blockReason(descriptor)?.let(resolve)
            val effectiveWarning = descriptor.manualWarning?.let(resolve)
                ?: if (effectiveLevel == ActionLevelFilter.ROOT) {
                    resolve(CatalogTextKey.EXPERIMENTAL_GLOBAL_CHANGE_IT_MAY_WORSEN_POWER_USE_LATE_34)
                } else null
            CatalogActionItem(
                number = num,
                level = effectiveLevel,
                category = resolve(descriptor.category),
                title = resolve(descriptor.displayTitle),
                mechanism = resolve(descriptor.displayMechanism),
                options = effectiveOptions,
                blockReason = effectiveBlockReason,
                manualWarning = effectiveWarning,
            )
        }.sortedWith(catalogOrder)

    fun filterActions(
        levelFilter: ActionLevelFilter,
        query: String,
        actions: List<CatalogActionItem>,
        activatedNumbers: Set<Int> = emptySet(),
    ): List<CatalogActionItem> {
        val cleanQuery = query.trim().lowercase()
        if (levelFilter == ActionLevelFilter.ALL && cleanQuery.isEmpty()) return actions
        val numberQuery = cleanQuery.toIntOrNull()?.takeIf { it.toString() == cleanQuery }
        return actions.filter { item ->
            val matchesFilter = when (levelFilter) {
                ActionLevelFilter.ALL -> true
                ActionLevelFilter.ACTIVATED -> item.number in activatedNumbers
                else -> item.level == levelFilter
            }
            matchesFilter && (cleanQuery.isEmpty() || item.number == numberQuery ||
                item.searchKey.contains(cleanQuery))
        }
    }

    private fun levelOrder(level: ActionLevelFilter): Int = when (level) {
        ActionLevelFilter.NORMAL -> 0
        ActionLevelFilter.SHELL -> 1
        ActionLevelFilter.ROOT -> 2
        else -> 3
    }
}
