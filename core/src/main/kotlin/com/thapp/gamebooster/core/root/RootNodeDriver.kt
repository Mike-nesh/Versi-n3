package com.thapp.gamebooster.core.root

import com.thapp.gamebooster.core.result.OperationReport
import com.thapp.gamebooster.engines.session.TuningEntry

data class NodeMutationRequest(
    val path: String,
    val targetValue: String,
    val allowedValues: Set<String>? = null,
    val validator: ((String) -> Boolean)? = null,
)

interface RootSnapshotStore {
    val activeActionNumber: Int?
        get() = null

    fun load(): List<TuningEntry>
    fun save(entries: List<TuningEntry>)
}

interface RootNodeDriver {
    suspend fun exists(path: String): Boolean
    suspend fun read(path: String): String?
    suspend fun write(path: String, value: String): Boolean
    suspend fun restore(path: String, value: String): Boolean = write(path, value)
    suspend fun listDirectories(parentPath: String, prefix: String): List<String>
    suspend fun pidOf(packageName: String): Int?
    fun deviceCodeName(): String
    fun deviceModel(): String
    fun isCharging(): Boolean
    fun bootId(): Int
}

data class NineStepResult(
    val verified: Boolean,
    val rolledBack: Boolean,
    val unsupported: Boolean,
    val stepsCompleted: Int,
    val previousState: String?,
    val newState: String,
    val report: OperationReport,
)
