package com.orqen.harness.runtime

import android.content.Context
import com.orqen.harness.cloud.CloudBuildStore
import com.orqen.harness.cloud.SharedPreferencesCloudBuildStorage

/**
 * Global policy helper for the "Build with GitHub Actions only" setting.
 *
 * Every coding agent bridge (Antigravity, Claude Code, DeepSeek Harness) checks this
 * before sending any prompt in ANY project. When enabled, local on-device APK builds
 * are strictly forbidden and all Android builds must go through GitHub Actions.
 */
object CloudBuildPolicy {
    fun isBuildOnlyEnabled(context: Context): Boolean =
        runCatching { CloudBuildStore(SharedPreferencesCloudBuildStorage(context)).buildOnlyEnabled }.getOrDefault(false)

    fun directive(context: Context): String? =
        if (isBuildOnlyEnabled(context)) MANDATORY_DIRECTIVE else null

    internal const val MANDATORY_DIRECTIVE: String = """
<github_actions_build_only>
MANDATORY GLOBAL SETTING: "Build with GitHub Actions only" is ENABLED for ALL projects.
1. NEVER build an APK locally on this phone. Do NOT run `gradle`, `./gradlew`, `assembleDebug`, `assembleRelease`, or any local Android Gradle build command under any circumstances. Never decide on your own to bypass this rule.
2. Push changes to GitHub using the connected GitHub account (`git push` / `gh`) and ALWAYS monitor the GitHub Actions build run (`gh run list` / `gh run watch` / `gh run view --log-failed`) until it finishes. If the build fails for any reason, inspect the exact error reported by GitHub Actions, fix the code/tests/configuration, push again, and repeat until the GitHub Actions APK build SUCCEEDS and meets the user's goal.
3. PER-PROJECT SIGNING KEY: Always preserve each project's existing signing key / keystore configuration on GitHub Actions. Never replace, regenerate, or overwrite a project's signing key when rebuilding, so every APK remains update-compatible with previous installs.
4. When GitHub Actions succeeds, Orqen automatically clears any previous APK in the project's `apk/` folder, downloads `orqen-debug-apk.zip` from GitHub Actions into `apk/`, extracts and verifies the new APK, and displays Install and Download buttons in chat right after your summary message.
</github_actions_build_only>
"""
}
