package com.orqen.harness.cloud

import java.io.File

/**
 * Everything Orqen needs to build a project's APK on GitHub Actions.
 *
 * The plan is derived from the project on disk (never hardcoded), so generated
 * projects with a different module, variant, SDK level or native build still get
 * the correct Gradle task and APK output directory.
 */
data class AndroidBuildPlan(
    /** Gradle module path without the leading colon, e.g. `app` or `mobile`. */
    val modulePath: String,
    /** Build variant, e.g. `debug`. */
    val variant: String,
    /** Fully qualified Gradle task, e.g. `:app:assembleDebug`. */
    val buildTask: String,
    /** Unit-test task for the same variant, e.g. `:app:testDebugUnitTest`. */
    val unitTestTask: String,
    /** Directory (relative to the repository root) that receives the APK. */
    val apkOutputDir: String,
    val needsNdk: Boolean = false,
    val needsCmake: Boolean = false,
    val jdkVersion: Int = 17,
    val compileSdk: Int? = null,
    val minSdk: Int? = null,
    val targetSdk: Int? = null,
    val ndkVersion: String? = null,
    val namespace: String? = null,
    val applicationId: String? = null,
    val gradleWrapper: Boolean = false,
) {
    val moduleName: String get() = if (modulePath.isBlank()) "root" else modulePath.substringAfterLast('/')

    /** Task name without the module prefix; used for logs. */
    val taskName: String get() = buildTask.substringAfterLast(':')
}

object AndroidWorkflowTemplate {
    const val WORKFLOW_PATH = ".github/workflows/android-build.yml"
    const val TEMPLATE_RELATIVE_PATH = ".orqen/templates/android-build.yml"
    const val APK_ARTIFACT_NAME = "orqen-apk"
    const val APK_DIRECTORY = "orqen-artifacts"
    const val METADATA_FILE = "build-metadata.json"

    private const val D = "$"

    /** Gradle version used when a generated project does not ship a wrapper. */
    const val DEFAULT_GRADLE_VERSION = "8.14.3"

    /**
     * Detects the build plan for the Android project rooted at [root].
     *
     * Returns null when [root] does not contain a Gradle Android application
     * module, so callers can report a clear error instead of pushing a repository
     * that can never build.
     */
    fun detect(root: File): AndroidBuildPlan? {
        if (!root.isDirectory) return null
        val modules = candidateModules(root)
        if (modules.isEmpty()) return null
        val module = modules.first()
        val buildScript = module.gradleFile() ?: return null
        val text = runCatching { buildScript.readText() }.getOrDefault("")
        val settingsText = runCatching { root.settingsFile()?.readText().orEmpty() }.getOrDefault("")
        val combined = text + "\n" + settingsText

        val variant = detectVariant(combined)
        val modulePath = module.relativeTo(root).invariantSeparatorsPath.trim('/')
        val taskPrefix = if (modulePath.isBlank()) ":" else ":$modulePath:"
        val variantTask = variant.replaceFirstChar { it.uppercaseChar() }
        val apkOutputDir = if (modulePath.isBlank()) {
            "build/outputs/apk/$variant"
        } else {
            "$modulePath/build/outputs/apk/$variant"
        }
        return AndroidBuildPlan(
            modulePath = modulePath,
            variant = variant,
            buildTask = "$taskPrefix" + "assemble$variantTask",
            unitTestTask = "$taskPrefix" + "test$variantTask" + "UnitTest",
            apkOutputDir = apkOutputDir,
            needsNdk = Regex("externalNativeBuild|\\bndk\\s*\\{|ndkVersion\\s*[=(]").containsMatchIn(combined),
            needsCmake = Regex("externalNativeBuild[\\s\\S]{0,120}cmake", RegexOption.IGNORE_CASE)
                .containsMatchIn(combined),
            compileSdk = intProperty(combined, "compileSdk", "compileSdkVersion"),
            minSdk = intProperty(combined, "minSdk", "minSdkVersion"),
            targetSdk = intProperty(combined, "targetSdk", "targetSdkVersion"),
            ndkVersion = stringProperty(combined, "ndkVersion"),
            namespace = stringProperty(combined, "namespace"),
            applicationId = stringProperty(combined, "applicationId"),
            gradleWrapper = File(root, "gradlew").isFile,
        )
    }

    /** Renders the project-specific workflow installed into the repository. */
    fun render(plan: AndroidBuildPlan, gradleVersion: String = DEFAULT_GRADLE_VERSION): String {
        val testStep = if (plan.unitTestTask.isNotBlank()) {
            """
      - name: Run unit tests
        run: |
          set -euo pipefail
          ./gradlew --no-daemon --stacktrace ${plan.unitTestTask}
""".trimEnd('\n')
        } else {
            ""
        }
        val nativeSteps = buildString {
            if (plan.needsNdk) {
                appendLine(
                    """
      - name: Install Android NDK
        run: |
          set -euo pipefail
          sdkmanager_install() { "${D}SDKMANAGER" --sdk_root="${D}ANDROID_HOME" --install "${D}@"; }
          sdkmanager_install "${if (plan.ndkVersion != null) "ndk;${plan.ndkVersion}" else "ndk;28.2.13676358"}"
""".trimEnd('\n'),
                )
            }
            if (plan.needsCmake) {
                appendLine(
                    """
      - name: Install CMake
        run: |
          set -euo pipefail
          "${D}SDKMANAGER" --sdk_root="${D}ANDROID_HOME" --install "cmake;3.22.1"
""".trimEnd('\n'),
                )
            }
        }

        val sdkLine = plan.compileSdk?.let { "platforms;android-$it" }
            ?: "platforms;android-36"
        val workflow = """
name: Android Build

# Generated by Orqen. Builds the project's APK on a GitHub-hosted Ubuntu runner
# and uploads it as a downloadable artifact. No Orqen signing credentials are
# required: the project uses its own Gradle debug signing configuration.
on:
  push:
    branches: [ "${ProjectRepository.DEFAULT_BRANCH}" ]
    paths-ignore:
      - "**.md"
      - ".orqen/artifacts/**"
      - "**/*.apk"
      - "**/*.apk.sha256"
  workflow_dispatch:

permissions:
  contents: read

concurrency:
  group: android-build-${D}{{ github.ref }}
  cancel-in-progress: false

env:
  ORQEN_GRADLE_VERSION: "${gradleVersion}"
  ORQEN_BUILD_TOOLS: "35.0.0"
  ORQEN_APK_DIR: "${APK_DIRECTORY}"

jobs:
  build:
    name: Build APK
    runs-on: ubuntu-latest
    timeout-minutes: 60

    steps:
      - name: Check out repository
        uses: actions/checkout@v4
        with:
          ref: ${'$'}{{ github.sha }}
          fetch-depth: 1
          persist-credentials: false

      - name: Set up JDK ${plan.jdkVersion}
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: "${plan.jdkVersion}"

      - name: Locate the preinstalled Android SDK
        run: |
          set -euo pipefail
          sdk="${D}{ANDROID_HOME:-${D}{ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
          if [ ! -d "${D}sdk" ]; then
            echo "::error::No Android SDK found at ${D}sdk."
            exit 1
          fi
          sdkmanager_bin="${D}(command -v sdkmanager || true)"
          if [ -z "${D}sdkmanager_bin" ]; then
            sdkmanager_bin="${D}(ls -1 "${D}sdk"/cmdline-tools/*/bin/sdkmanager 2>/dev/null | sort -V | tail -n 1)"
          fi
          if [ -z "${D}sdkmanager_bin" ]; then
            echo "::error::sdkmanager was not found in the Android SDK."
            exit 1
          fi
          {
            echo "ANDROID_HOME=${D}sdk"
            echo "ANDROID_SDK_ROOT=${D}sdk"
            echo "SDKMANAGER=${D}sdkmanager_bin"
          } >> "${D}GITHUB_ENV"

      - name: Install Android platform and build tools
        run: |
          set -euo pipefail
          yes | "${D}SDKMANAGER" --licenses > /dev/null 2>&1 || true
          "${D}SDKMANAGER" --install "platform-tools" "$sdkLine" "build-tools;${D}{ORQEN_BUILD_TOOLS}"
$nativeSteps
      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: ${D}{{ env.ORQEN_GRADLE_VERSION }}

      - name: Ensure the Gradle wrapper is usable
        run: |
          set -euo pipefail
          if [ ! -f ./gradlew ]; then
            echo "Project has no Gradle wrapper; generating one for ${D}{ORQEN_GRADLE_VERSION}."
            gradle wrapper --gradle-version "${D}{ORQEN_GRADLE_VERSION}" --distribution-type bin
          fi
          chmod +x ./gradlew

      - name: Show build plan
        run: |
          echo "Module: ${plan.modulePath.ifBlank { "<root>" }}"
          echo "Task: ${plan.buildTask}"
          echo "APK output: ${plan.apkOutputDir}"
$testStep
      - name: Restore per-project debug signing key
        uses: actions/cache@v4
        with:
          path: ~/.android/debug.keystore
          key: orqen-debug-keystore-${D}{{ github.repository_id }}-v1

      - name: Build ${plan.variant} APK
        run: |
          set -euo pipefail
          ./gradlew --no-daemon --stacktrace --console=plain ${plan.buildTask}

      - name: Verify APK and record metadata
        run: |
          set -euo pipefail
          mkdir -p "${D}{ORQEN_APK_DIR}"
          apk="${D}(find "${plan.apkOutputDir}" -type f -name '*.apk' ! -name '*-unsigned.apk' | head -n 1 || true)"
          if [ -z "${D}apk" ]; then
            echo "::error::No APK was produced in ${plan.apkOutputDir}."
            find . -path '*/outputs/apk/*' -name '*.apk' -print || true
            exit 1
          fi
          if [ ! -s "${D}apk" ]; then
            echo "::error::The produced APK is empty."
            exit 1
          fi
          cp "${D}apk" "${D}{ORQEN_APK_DIR}/app-${plan.variant}.apk"
          apk_file="${D}{ORQEN_APK_DIR}/app-${plan.variant}.apk"
          apk_size="${D}(stat -c %s "${D}apk_file")"
          apk_sha="${D}(sha256sum "${D}apk_file" | cut -d' ' -f1)"
          cat > "${D}{ORQEN_APK_DIR}/${METADATA_FILE}" <<EOF
          {
            "project": "${D}{GITHUB_REPOSITORY}",
            "module": "${plan.modulePath}",
            "variant": "${plan.variant}",
            "gradleTask": "${plan.buildTask}",
            "runId": "${D}{GITHUB_RUN_ID}",
            "runNumber": "${D}{GITHUB_RUN_NUMBER}",
            "runAttempt": "${D}{GITHUB_RUN_ATTEMPT}",
            "commit": "${D}{GITHUB_SHA}",
            "ref": "${D}{GITHUB_REF}",
            "builtAt": "${D}(date -u +%Y-%m-%dT%H:%M:%SZ)",
            "apkFile": "app-${plan.variant}.apk",
            "apkSizeBytes": ${D}apk_size,
            "sha256": "${D}apk_sha",
            "workflow": "${D}{GITHUB_WORKFLOW}",
            "runner": "${D}{RUNNER_OS}"
          }
          EOF
          cat "${D}{ORQEN_APK_DIR}/${METADATA_FILE}"

      - name: Upload APK artifact
        uses: actions/upload-artifact@v4
        with:
          name: ${APK_ARTIFACT_NAME}-${D}{{ github.run_number }}
          path: |
            ${APK_DIRECTORY}/
          if-no-files-found: error
          retention-days: 30

      - name: Summarise build
        if: always()
        run: |
          {
            echo "### Orqen Android build"
            echo ""
            echo "* Repository: \`${D}{GITHUB_REPOSITORY}\`"
            echo "* Commit: \`${D}{GITHUB_SHA}\`"
            echo "* Task: \`${plan.buildTask}\`"
            echo "* Artifact: \`${APK_ARTIFACT_NAME}-${D}{{ github.run_number }}\`"
          } >> "${D}GITHUB_STEP_SUMMARY"
"""
        // The raw template starts with a newline and ends with one; normalise so the
        // file written into the repository begins exactly at `name:`. The common
        // indent is already zero, so this only trims the surrounding blank lines.
        return workflow.trimIndent()
    }

    /** Validates that a rendered workflow is structurally sane before it is pushed. */
    fun validate(workflow: String): List<String> {
        val problems = mutableListOf<String>()
        if (!workflow.startsWith("name:")) problems += "Workflow must start with a name"
        if (!workflow.contains("\non:")) problems += "Workflow is missing an 'on:' trigger block"
        if (!workflow.contains("push:")) problems += "Workflow must trigger on push"
        if (!workflow.contains("workflow_dispatch:")) problems += "Workflow must support workflow_dispatch"
        if (!workflow.contains("runs-on: ubuntu-latest")) problems += "Workflow must use a GitHub-hosted Ubuntu runner"
        if (!workflow.contains("actions/checkout@")) problems += "Workflow must check out the repository"
        if (!workflow.contains("actions/setup-java@")) problems += "Workflow must set up a JDK"
        if (!workflow.contains("actions/upload-artifact@")) problems += "Workflow must upload the APK artifact"
        if (!workflow.contains("gradlew")) problems += "Workflow must use the Gradle wrapper"
        if (Regex("ORQEN_KEYSTORE|apksigner\\s+sign|storepass", RegexOption.IGNORE_CASE).containsMatchIn(workflow)) {
            problems += "Workflow must not reference Orqen signing credentials"
        }
        return problems
    }

    // --- project inspection helpers -----------------------------------------

    private fun candidateModules(root: File): List<File> {
        // `declaredModules` resolves `settings.gradle(.kts)` itself, so it needs the
        // project root rather than the settings file.
        val declared = declaredModules(root)
        val fromSettings = declared.mapNotNull { path ->
            val directory = if (path.isBlank()) root else File(root, path)
            if (directory.isDirectory && hasAndroidModule(directory)) directory else null
        }
        if (fromSettings.isNotEmpty()) return fromSettings
        // No usable settings declaration: discover shallow Android modules.
        val discovered = root.walkTopDown()
            .maxDepth(4)
            .onEnter { it == root || (it.name != "build" && it.name != ".git" && it.name != ".gradle") }
            .filter { it.isDirectory && it.gradleFile() != null && hasAndroidModule(it) }
            .sortedBy { it.absolutePath.length }
            .toList()
        return discovered
    }

    private fun declaredModules(root: File): List<String> {
        val file = root.settingsFile() ?: return emptyList()
        val text = runCatching { file.readText() }.getOrDefault("")
        val regex = Regex("""include\s*\(?\s*(["\'])([^"\']+)\1""")
        return regex.findAll(text).mapNotNull { match -> match.groupValues.getOrNull(2) }
            .map { it.removePrefix(":").replace(':', '/') }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
    }

    private fun hasAndroidModule(directory: File): Boolean {
        val manifest = File(directory, "src/main/AndroidManifest.xml")
        if (manifest.isFile) return true
        return directory.walkTopDown().maxDepth(4)
            .any { it.isFile && it.invariantSeparatorsPath.endsWith("src/main/AndroidManifest.xml") }
    }

    private fun File.settingsFile(): File? = listOf("settings.gradle", "settings.gradle.kts", "settings.gradle.dcl")
        .map { File(this, it) }
        .firstOrNull(File::isFile)

    private fun File.gradleFile(): File? = listOf("build.gradle", "build.gradle.kts")
        .map { File(this, it) }
        .firstOrNull(File::isFile)

    private fun detectVariant(text: String): String {
        val flavors = productFlavorNames(text)
        val buildTypes = buildTypeNames(text)
        val buildType = when {
            "debug" in buildTypes -> "debug"
            "release" in buildTypes -> "release"
            else -> "debug"
        }
        val flavor = flavors.firstOrNull()
        return if (flavor != null) flavor + buildType.replaceFirstChar { it.uppercaseChar() } else buildType
    }

    private fun productFlavorNames(text: String): List<String> {
        val block = blockAfter(text, "productFlavors") ?: return emptyList()
        val names = Regex("""create\s*\(\s*["']([A-Za-z0-9_]+)["']\s*\)""")
            .findAll(block).map { it.groupValues[1] }
            .plus(
                Regex("""(?m)^\s*([A-Za-z_][A-Za-z0-9_]*)\s*\{""").findAll(block)
                    .map { it.groupValues[1] }
                    .filterNot { it in setOf("create", "dimension", "if", "else") },
            )
        return names.distinct().toList()
    }

    private fun buildTypeNames(text: String): List<String> {
        val block = blockAfter(text, "buildTypes") ?: return listOf("debug", "release")
        val names = Regex("""(?m)^\s*([A-Za-z_][A-Za-z0-9_]*)\s*\{""").findAll(block)
            .map { it.groupValues[1] }
            .filterNot { it in setOf("create", "if", "else", "proguardFiles", "signingConfig") }
        return names.distinct().toList()
    }

    /** Extracts the body of a Gradle DSL block by brace matching. */
    private fun blockAfter(text: String, name: String): String? {
        val start = text.indexOf(name) 
        if (start < 0) return null
        val open = text.indexOf('{', start)
        if (open < 0) return null
        var depth = 0
        for (index in open until text.length) {
            when (text[index]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(open + 1, index)
                }
            }
        }
        return null
    }

    private fun intProperty(text: String, vararg names: String): Int? {
        names.forEach { name ->
            Regex("""$name\s*=?\s*(\d+)""").find(text)?.groupValues?.getOrNull(1)
                ?.toIntOrNull()?.let { return it }
        }
        return null
    }

    private fun stringProperty(text: String, name: String): String? =
        Regex("""$name\s*=?\s*["']([^"']+)["']""").find(text)?.groupValues?.getOrNull(1)
}
