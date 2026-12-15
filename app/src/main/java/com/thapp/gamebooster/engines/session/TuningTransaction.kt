package com.thapp.gamebooster.engines.session

import com.thapp.gamebooster.R
import com.thapp.gamebooster.core.command.SessionMutationPolicy
import com.thapp.gamebooster.core.command.TuningSpec
import com.thapp.gamebooster.infrastructure.ipc.NativeIpcBridge
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

interface TuningJournal {
    fun load(): List<TuningEntry>
    fun save(entries: List<TuningEntry>)

    fun corruptionReport(): String? = null
}

interface TuningTransport {
    suspend fun read(key: String): String?
    suspend fun write(key: String, value: String): Boolean
    suspend fun restore(entry: TuningEntry): Boolean = write(entry.key, entry.before)
}

data class TuningOutcome(
    val verified: Boolean,
    val pending: Boolean,
    val detail: String,
    val previousState: String? = null,
    val newState: String? = null,
    val failed: Boolean = false,
    val unsupported: Boolean = false,
    val authorizationDenied: Boolean = false,
) {
    val verification: com.thapp.gamebooster.core.result.VerificationStatus
        get() = when {
            verified -> com.thapp.gamebooster.core.result.VerificationStatus.VERIFIED
            pending -> com.thapp.gamebooster.core.result.VerificationStatus.ROLLBACK_PENDING
            authorizationDenied -> com.thapp.gamebooster.core.result.VerificationStatus.AUTHORIZATION_DENIED
            unsupported -> com.thapp.gamebooster.core.result.VerificationStatus.NOT_SUPPORTED
            else -> com.thapp.gamebooster.core.result.VerificationStatus.FAILED
        }
}

class TuningTransaction(
    private val journal: TuningJournal,
    private val transport: TuningTransport,
    private val resolveText: (Int, Array<out Any?>) -> String,
    private val ownerActionNumber: () -> Int? = { null },
) {
    private fun text(@androidx.annotation.StringRes id: Int, vararg arguments: Any?): String =
        resolveText(id, arguments)

    private val angleKeys = setOf("angle_gl_driver_selection_pkgs", "angle_gl_driver_selection_values")

    suspend fun applyTuningChanges(changes: List<Pair<String, String>>, boot: Int): TuningOutcome {
        require(changes.map { it.first }.distinct().size == changes.size)
        require(changes.all { TuningSpec.validValue(it.first, it.second) })
        require(changes.all { SessionMutationPolicy.canApply(it.first) }) {
            text(R.string.transaction_message_retired_setting_only_recovery_of_the_previous_snapshot_0)
        }
        require(changes.none { it.first in TuningSpec.restoreOnlyKeys }) {
            text(R.string.transaction_message_historical_key_allowed_only_for_recovery_1)
        }
        require(changes.none { it.first in angleKeys } || changes.map { it.first }.containsAll(angleKeys))
        val saved = journal.load()
        journal.corruptionReport()?.let {
            return TuningOutcome(
                false,
                true,
                text(R.string.transaction_message_corrupt_journal_settings_will_not_be_written_1_s_2, it),
            )
        }
        if (saved.any { entry -> changes.any { it.first == entry.key } }) {
            return TuningOutcome(
                false,
                true,
                text(R.string.transaction_message_restore_the_previous_setting_first_3),
            )
        }
        val entries = mutableListOf<TuningEntry>()
        val observed = mutableListOf<Pair<String, String>>()
        for ((key, desired) in changes) {
            currentCoroutineContext().ensureActive()
            val before = transport.read(key) ?: return TuningOutcome(
                false,
                saved.isNotEmpty(),
                text(R.string.transaction_message_could_not_read_1_s_4, key),
            )
            if (!TuningSpec.validValue(key, before)) {
                return TuningOutcome(
                    false,
                    saved.isNotEmpty(),
                    text(R.string.transaction_message_previous_state_cannot_be_recovered_1_s_5, key),
                )
            }
            observed += key to before
            if (key in angleKeys || !TuningSpec.same(key, before, desired)) {
                entries += TuningEntry(
                    key = key,
                    before = before,
                    requested = desired,
                    boot = boot,
                    ownerActionNumber = ownerActionNumber(),
                )
            }
        }
        val previous = observed.joinToString("\n") { "${it.first}=${it.second}" }
        val requested = changes.joinToString("\n") { "${it.first}=${it.second}" }
        if (entries.isEmpty()) {
            return TuningOutcome(
                true,
                saved.isNotEmpty(),
                text(R.string.transaction_message_the_setting_already_matches_no_modification_was_made_6),
                previous,
                requested,
            )
        }
        if (NativeIpcBridge.isAvailable) {
            require(
                NativeIpcBridge.validateTuningTransaction(
                    packKeyList(saved.map { it.key }),
                    packKeyList(entries.map { it.key }),
                ),
            ) {
                text(R.string.transaction_message_restore_the_previous_setting_first_3)
            }
        }
        journal.save(saved + entries)
        try {
            for (entry in entries) {
                currentCoroutineContext().ensureActive()
                check(transport.read(entry.key)?.let { TuningSpec.same(entry.key, it, entry.before) } == true) {
                    text(R.string.transaction_message_external_change_1_s_7, entry.key)
                }
                check(transport.write(entry.key, entry.requested)) {
                    text(R.string.transaction_message_write_not_confirmed_1_s_8, entry.key)
                }
                check(transport.read(entry.key)?.let { TuningSpec.same(entry.key, it, entry.requested) } == true) {
                    text(R.string.transaction_message_readback_differs_1_s_9, entry.key)
                }
            }
            return TuningOutcome(
                true,
                saved.isNotEmpty(),
                text(R.string.transaction_message_configuration_read_and_verified_this_does_not_demonstra_10),
                previous,
                requested,
            )
        } catch (error: Exception) {
            val recovery = withContext(NonCancellable) {
                try {
                    withTimeout(12_000L) { restore(boot, entries.map { it.key }.toSet()) }
                } catch (failure: Exception) {
                    TuningOutcome(
                        false,
                        true,
                        text(R.string.transaction_message_recovery_pending_1_s_11, failure.message),
                    )
                }
            }
            if (error is CancellationException) throw error
            return TuningOutcome(
                false,
                recovery.pending,
                text(R.string.transaction_message_application_incomplete_1_s_2_s_12, error.message, recovery.detail),
                previous,
                if (recovery.pending) {
                    text(R.string.transaction_message_state_unconfirmed_rollback_pending_13)
                } else {
                    previous
                },
                failed = true,
                authorizationDenied = (error as? TuningCommandFailure)?.denied == true,
            )
        }
    }

    suspend fun restore(boot: Int, keys: Set<String>? = null): TuningOutcome {
        journal.corruptionReport()?.let { report ->
            return TuningOutcome(
                false,
                true,
                text(R.string.transaction_message_corrupt_recovery_record_retained_for_diagnostics_1_s_14, report),
            )
        }
        var remaining = try {
            journal.load()
        } catch (error: Exception) {
            return TuningOutcome(
                false,
                true,
                text(R.string.transaction_message_unreadable_record_retained_1_s_15, error.message),
            )
        }
        journal.corruptionReport()?.let {
            return TuningOutcome(
                false,
                true,
                text(R.string.transaction_message_corrupt_record_recovery_pending_1_s_16, it),
            )
        }
        val messages = mutableListOf<String>()
        val angle = remaining.filter { it.key in angleKeys }
        if (angle.isNotEmpty() && (keys == null || keys.any { it in angleKeys })) {
            try {
                check(angle.map { it.key }.toSet() == angleKeys) {
                    text(R.string.transaction_message_incomplete_angle_record_manual_recovery_required_17)
                }
                for (entry in angle) {
                    val value = transport.read(entry.key)
                    check(
                        value != null && (
                            TuningSpec.same(entry.key, value, entry.before) ||
                                TuningSpec.same(entry.key, value, entry.requested)
                            ),
                    ) {
                        text(R.string.transaction_message_external_change_or_failed_read_in_angle_18)
                    }
                }
                for (entry in angle.asReversed()) {
                    if (transport.read(entry.key)?.let { TuningSpec.same(entry.key, it, entry.before) } != true) {
                        check(transport.restore(entry)) {
                            text(R.string.transaction_message_angle_write_failed_19)
                        }
                    }
                }
                check(
                    angle.all { entry ->
                        transport.read(entry.key)?.let { TuningSpec.same(entry.key, it, entry.before) } == true
                    },
                )
                val next = remaining.filterNot { it.key in angleKeys }
                journal.save(next)
                remaining = next
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                messages += text(R.string.transaction_message_angle_pending_1_s_20, error.message)
            }
        }
        for (entry in remaining.asReversed().filter { it.key !in angleKeys && (keys == null || it.key in keys) }) {
            currentCoroutineContext().ensureActive()
            try {
                if (TuningSpec.isRoot(entry.key) && (entry.boot < 0 || boot < 0)) {
                    messages += text(R.string.transaction_message_unknown_boot_1_s_21, entry.key)
                    continue
                }
                if (!(TuningSpec.isRoot(entry.key) && entry.boot != boot)) {
                    val current = transport.read(entry.key)
                    if (current == null) {
                        messages += text(R.string.transaction_message_no_reading_1_s_22, entry.key)
                        continue
                    }
                    if (!TuningSpec.same(entry.key, current, entry.before)) {
                        if (!TuningSpec.same(entry.key, current, entry.requested)) {
                            messages += text(R.string.transaction_message_1_s_the_external_change_is_preserved_23, entry.key)
                        } else if (
                            !transport.restore(entry) ||
                            transport.read(entry.key)?.let { TuningSpec.same(entry.key, it, entry.before) } != true
                        ) {
                            messages += text(R.string.transaction_message_recovery_pending_1_s_24, entry.key)
                            continue
                        }
                    }
                } else {
                    messages += text(
                        R.string.transaction_message_setting_from_another_boot_the_current_boot_is_preserved_25,
                    )
                }
                val next = remaining.filterNot { it.key == entry.key }
                journal.save(next)
                remaining = next
            } catch (_: com.thapp.gamebooster.core.command.RecordedProcessEnded) {
                val next = remaining - entry
                journal.save(next)
                remaining = next
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                messages += text(R.string.transaction_message_1_s_pending_2_s_26, entry.key, error.message)
            }
        }
        val pending = remaining.any { keys == null || it.key in keys }
        return TuningOutcome(
            !pending,
            pending,
            messages.joinToString(" ").ifBlank {
                text(R.string.transaction_message_restoration_verified_27)
            },
        )
    }

    private companion object {
        fun packKeyList(keys: List<String>): ByteArray {
            val out = ByteArrayOutputStream(2 + keys.size * 32)
            out.write(keys.size and 0xff)
            out.write((keys.size ushr 8) and 0xff)
            for (key in keys) {
                val bytes = key.toByteArray(Charsets.UTF_8)
                out.write(bytes.size and 0xff)
                out.write((bytes.size ushr 8) and 0xff)
                out.write(bytes)
            }
            return out.toByteArray()
        }
    }
}
