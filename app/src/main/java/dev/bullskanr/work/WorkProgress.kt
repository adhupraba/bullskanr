package dev.bullskanr.work

import androidx.work.Data
import androidx.work.workDataOf
import dev.bullskanr.pipeline.ActiveModel

/** Unique WorkManager name of "Analyse now" and scheduled full runs. */
const val ANALYSIS_WORK = "analysis"

/** Unique name of the periodic backlog reading while charging. */
const val CATCHUP_WORK = "catchup"

/** Unique name of the hourly breaking-news check. */
const val WATCH_WORK = "watch"

/** Unique-work prefix of a just-added stock's fetch ([RunScheduler.fetchStock]); one per symbol. */
const val FETCH_WORK = "fetch"

/** Progress keys a running [AnalysisWorker] publishes for the UI. */
const val KEY_PROGRESS = "progress"

private const val KEY_MODEL = "model"

private const val KEY_MODEL_PHONE = "modelOnPhone"

private const val KEY_MODEL_NOTE = "modelNote"

/** A run's progress as WorkManager carries it to the UI: the current step and the model reading news. */
fun progressData(
    step: String,
    model: ActiveModel?,
): Data =
    workDataOf(
        KEY_PROGRESS to step,
        KEY_MODEL to model?.name,
        KEY_MODEL_PHONE to (model?.onPhone == true),
        KEY_MODEL_NOTE to model?.note,
    )

fun Data.activeModel(): ActiveModel? =
    getString(KEY_MODEL)?.let { ActiveModel(it, getBoolean(KEY_MODEL_PHONE, false), getString(KEY_MODEL_NOTE)) }
