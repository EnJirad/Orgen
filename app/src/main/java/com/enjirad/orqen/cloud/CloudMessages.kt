package com.enjirad.orqen.cloud

import androidx.annotation.StringRes
import com.enjirad.orqen.R

/**
 * Language-independent identity of a cloud build status message.
 *
 * The engine writes a stable key plus its arguments to every record. The UI turns
 * that pair into text in the language the user picked, so a status keeps following
 * the in-app language even after the record is reloaded from disk or the app is
 * restarted. Records written before this key existed keep their English [message].
 */
enum class CloudMessageKey(@StringRes val stringRes: Int) {
    PREPARING_REPOSITORY(R.string.cloud_msg_preparing),
    PUSHING_TO_REPOSITORY(R.string.cloud_msg_pushing),
    WAITING_FOR_ACTIONS(R.string.cloud_msg_waiting),
    DISPATCHING_WORKFLOW(R.string.cloud_msg_dispatching),
    NO_CHANGES_TO_PUBLISH(R.string.cloud_msg_no_changes),
    BUILDING_RUN(R.string.cloud_msg_building_run),
    DOWNLOADING_APK(R.string.cloud_msg_downloading),
    SUCCEEDED(R.string.cloud_msg_succeeded),
    RUN_FAILED(R.string.cloud_msg_run_failed),
    AI_FIXING(R.string.cloud_msg_ai_fixing),
    PUSHING_FIX(R.string.cloud_msg_pushing_fix),
    WAITING_FOR_FIX(R.string.cloud_msg_waiting_fix),
    CANCELLED(R.string.cloud_msg_cancelled),
    STEP(R.string.cloud_msg_step),
    ;

    companion object {
        fun fromName(name: String?): CloudMessageKey? =
            entries.firstOrNull { it.name == name }
    }
}
