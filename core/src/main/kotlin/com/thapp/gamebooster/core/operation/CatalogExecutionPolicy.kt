package com.thapp.gamebooster.core.operation

object CatalogExecutionPolicy {
    val rootAdapters: Set<Int> = setOf(
        86, 89, 92, 94, 95, 96, 97, 98, 101, 102, 111, 116, 123, 124, 126, 128, 129,
    )
    val replacementAdapters: Set<Int> = setOf(
        4, 17, 22, 27, 30, 38, 39, 40, 42, 43, 54, 55, 57, 58, 63, 64,
        66, 67, 68, 69, 81, 83, 84, 85, 125, 147, 148,
    ) + rootAdapters
    val adapterValidatedInputs: Set<Int> =
        (replacementAdapters - setOf(4, 38, 54, 58, 67, 101)) + setOf(20, 26, 60, 61)

    fun requiresManualConfirmation(descriptor: OperationDescriptor): Boolean =
        descriptor.manualWarning != null || descriptor.id.requiredMode == OperationMode.ROOT ||
            descriptor.id == OperationId.BLOQUEAR_NOTIFICACIONES_DE_APPS_NO_JUEGO

    fun blockReason(descriptor: OperationDescriptor): CatalogTextKey? =
        if (descriptor.id.legacyNumber in replacementAdapters) null else descriptor.blockReason
}
