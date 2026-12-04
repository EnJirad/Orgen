package com.orqen.harness.runtime

import android.content.Context
import com.orqen.harness.cloud.CloudBuildStore

/**
 * Global policy helper for the "Build with GitHub Actions only" setting.
 *
 * Every coding agent bridge (Antigravity, Claude Code, DeepSeek Harness) checks this
 * before sending any prompt in ANY project. When enabled, local on-device APK builds
 * are strictly forbidden and all Android builds must go through GitHub Actions.
 */
object CloudBuildPolicy {
    fun isBuildOnlyEnabled(context: Context): Boolean =
        runCatching { CloudBuildStore(context).buildOnlyEnabled }.getOrDefault(false)

    fun directive(context: Context): String? =
        if (isBuildOnlyEnabled(context)) MANDATORY_DIRECTIVE else null

    internal const val MANDATORY_DIRECTIVE: String = """
<github_actions_build_only>
MANDATORY GLOBAL SETTING: "Build with GitHub Actions only" is ENABLED for ALL projects.
1. NEVER build an APK locally on this phone. Do NOT run `gradle`, `./gradlew`, `assembleDebug`, `assembleRelease`, or any local Android Gradle build command under any circumstances. Never decide on your own to bypass this rule.
2. When creating or modifying an Android project, edit and verify the source files cleanly, then finish your turn so Orqen pushes the project to GitHub and runs the GitHub Actions build automatically. If GitHub Actions reports a failure, inspect the remote build logs and fix every error until the GitHub Actions build succeeds.
3. PER-PROJECT SIGNING KEY: Always preserve each project's existing signing key / keystore configuration on GitHub Actions. Never replace, regenerate, or overwrite a project's signing key when rebuilding, so every APK remains update-compatible with previous installs.
4. When GitHub Actions succeeds, Orqen automatically pulls ONLY the succeeded APK into the project and displays Install and Download buttons in chat right after your summary message.
</github_actions_build_only>
"""
}
