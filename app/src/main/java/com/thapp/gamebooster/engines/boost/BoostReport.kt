package com.thapp.gamebooster.engines.boost

data class BoostReport(
    val packageName: String,
    val gameLabel: String,
    val steps: List<BoostStep>,
) {
    val appliedStepCount: Int
        get() = steps.count { step ->
            step.executionResult == BoostStep.ExecutionResult.APPLIED
        }

    val failedStepCount: Int
        get() = steps.count { step ->
            step.executionResult == BoostStep.ExecutionResult.FAILED
        }

    val notExecutedStepCount: Int
        get() = steps.count { step ->
            step.executionResult == BoostStep.ExecutionResult.NOT_EXECUTED
        }
}
