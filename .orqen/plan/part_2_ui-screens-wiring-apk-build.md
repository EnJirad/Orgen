# Part 2: UI Screens, Wiring & APK Build

- **Part ID:** `part-2`
- **Plan ID:** `plan-8dabec8a` (v1)
- **Assigned Agent:** `agent-01`
- **Dependencies:** None

## Objective & Scope
Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: ## Normalized Task Brief
**Primary Objective:** Start building this based on our finalized discussion.

--- SPV SYNTHESIZED PLAN ---
[HELP to=Dev] รับงานต่อจาก SPV ครับ — แผนปิดงานรอบนี้ (ตาม spec `.orqen/plan/part_1_core-logic-models-state.md` + `part_2_ui-screens-wiring-apk-build.md`):

1. **ตรวจซ้ำ 3 จุดของฟีเจอร์ที่ทำไว้ใน commit `085897d`** — (ก) top bar หน้าแชทใน `OrqenApp.kt` ต้องไม่มี globe (globe อยู่แค่แถบล่าง/Browser tab), (ข) `SwarmInspectorTab.kt` ต้องอ่านสถานะจาก `SwarmCoordinator` จริง ไม่มีข้อมูล hardcode/placeholder, (ค) แท็บไฟล์เรียง folders-first ตามชื่อ ไม่เรียงตามเวลา (ดู `FileFreshness.kt`)
2. **รัน unit tests ที่เกี่ยวข้อง** — `./gradlew testDebugUnitTest` โดยเน้นชุด `swarm/`, `ui` และ `FileFreshnessHeatTest` — ต้องผ่านจริงทั้งหมด
3. **Build Debug APK** — `./gradlew assembleDebug` ให้ exit code 0 แล้วแจ้งกลับ (ตอนนี้ verify_apk ยืนยันว่ายังไม่มี APK ใน workspace — นี่คือ deliverable หลักที่ต้องปิด)
4. **เก็บกวาดไฟล์ temp** — `ai_office_config.json`, `verification-ledger.tsv`, `.orqen_chat.json` อย่าคอมมิตค้างไว้ถ้าไม่จำเป็น
5. รายงานกลับ SPV เมื่อเสร็จ พร้อม exit codes จริง ผมจะตรวจอิสระ (build + verify_apk + ไล่ dead code จากการถอด globe + ครบถ้วนของ strings แท็บ Swarms ทุกภาษา) ก่อนปิดงาน

สวัสดีครับ En — ผมเปิด workspace ตรวจสอบสถานะล่าสุดด้วยตัวเองแล้ว สรุปให้ฟังตรง ๆ ครับ

## สิ่งที่มีอยู่แล้วในโปรเจกต์ (จากการตรวจจริง)

**โค้ดฟีเจอร์ทั้ง 3 ข้อที่เราคุยกันอยู่ใน repo ครบแล้ว** (commit `085897d` และตามมาด้วย `a09f8e3`, `88127d5`, `7c81e32`):
- **ลูกโลกในแถบบนหน้าแชทถูกถอดออกแล้ว** — top bar เหลือปุ่มแชท, Context ring, APK manager, overflow menu เท่านั้น ลูกโลกยังอยู่แค่ในแถบล่าง (Browser tab) ตามที่ตกลง
- **แท็บ AI Swarms ใหม่** — `WorkspaceTab.SWARMS` พร้อมไฟล์ `app/src/main/java/com/orqen/harness/ui/SwarmInspectorTab.kt` ที่แสดงสถานะ real-time ของ agent แต่ละตัวและเข้าไปตั้งค่ารายตัวได้
- **แท็บไฟล์เรียงแบบปกติ** — folders-first ตามชื่อไฟล์ ไม่เรียงตามเวลา พร้อมสีแสดงความสดใหม่ (`FileFreshness.kt`) และมีการเก็บกวาด dead code ที่เหลือจากการเปลี่ยนการเรียงแล้ว (`a09f8e3`)

## สิ่งที่ยังค้าง (ตรวจพบด้วยเครื่องมือจริง)

1. **ยังไม่มี Debug APK ที่ build สำเร็จ** — ผมรัน `verify_apk` แล้วผลคือ "No non-empty APK found for variant 'debug'" นี่คืองานหลักที่ต้องปิดให้ได้รอบนี้
2. **Part 1 (Core Logic, Models & State) ยังสถานะ READY/PENDING** ใน execution state — ต้องยืนยันผ่าน review ให้เรียบร้อย
3. มีไฟล์ temp ค้างใน working tree (`ai_office_config.json`, `.orqen_chat.json`) ที่ต้องเก็บก่อนปิดงาน

## แผนปิดงานรอบนี้ (ผมส่งให้ Dev ทำทันทีแล้ว)

1. **Dev ตรวจซ้ำ 3 จุดขอ

Implement and verify 'UI Screens, Wiring & APK Build' within project 'Orgen'.

## Background & Existing Project Analysis
Detected stack: ANDROID_KOTLIN_GRADLE | Build system: GRADLE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ATTRIBUTION.md, LICENSE, PRIVACY.md, README.md, app/, assets/, build.gradle.kts, dist/, docs/, fastlane/, fdroid/, gradle.properties, gradle/
Sample source files (120 total): .ai/orqen-brand-assets.zip, .github/FUNDING.yml, .github/workflows/android-build.yml, .gitignore, .gitmodules, .orqen/last-build.tsv, .orqen/plan/overview.md, .orqen/plan/part_1_core-logic-models-state.md, .orqen/plan/part_2_ui-screens-wiring-apk-build.md, .orqen/state/execution.json, .orqen/state/parts.json, .orqen/templates/android-build.yml, .orqen/verification-ledger.tsv, .vscode/tasks.json, ATTRIBUTION.md

## Requirements
- Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: ## Normalized Task Brief
**Primary Objective:** Start building this based on our finalized discussion.

--- SPV SYNTHESIZED PLAN ---
[HELP to=Dev] รับงานต่อจาก SPV ครับ — แผนปิดงานรอบนี้ (ตาม spec `.orqen/plan/part_1_core-logic-models-state.md` + `part_2_ui-screens-wiring-apk-build.md`):

1. **ตรวจซ้ำ 3 จุดของฟีเจอร์ที่ทำไว้ใน commit `085897d`** — (ก) top bar หน้าแชทใน `OrqenApp.kt` ต้องไม่มี globe (globe อยู่แค่แถบล่าง/Browser tab), (ข) `SwarmInspectorTab.kt` ต้องอ่านสถานะจาก `SwarmCoordinator` จริง ไม่มีข้อมูล hardcode/placeholder, (ค) แท็บไฟล์เรียง folders-first ตามชื่อ ไม่เรียงตามเวลา (ดู `FileFreshness.kt`)
2. **รัน unit tests ที่เกี่ยวข้อง** — `./gradlew testDebugUnitTest` โดยเน้นชุด `swarm/`, `ui` และ `FileFreshnessHeatTest` — ต้องผ่านจริงทั้งหมด
3. **Build Debug APK** — `./gradlew assembleDebug` ให้ exit code 0 แล้วแจ้งกลับ (ตอนนี้ verify_apk ยืนยันว่ายังไม่มี APK ใน workspace — นี่คือ deliverable หลักที่ต้องปิด)
4. **เก็บกวาดไฟล์ temp** — `ai_office_config.json`, `verification-ledger.tsv`, `.orqen_chat.json` อย่าคอมมิตค้างไว้ถ้าไม่จำเป็น
5. รายงานกลับ SPV เมื่อเสร็จ พร้อม exit codes จริง ผมจะตรวจอิสระ (build + verify_apk + ไล่ dead code จากการถอด globe + ครบถ้วนของ strings แท็บ Swarms ทุกภาษา) ก่อนปิดงาน

สวัสดีครับ En — ผมเปิด workspace ตรวจสอบสถานะล่าสุดด้วยตัวเองแล้ว สรุปให้ฟังตรง ๆ ครับ

## สิ่งที่มีอยู่แล้วในโปรเจกต์ (จากการตรวจจริง)

**โค้ดฟีเจอร์ทั้ง 3 ข้อที่เราคุยกันอยู่ใน repo ครบแล้ว** (commit `085897d` และตามมาด้วย `a09f8e3`, `88127d5`, `7c81e32`):
- **ลูกโลกในแถบบนหน้าแชทถูกถอดออกแล้ว** — top bar เหลือปุ่มแชท, Context ring, APK manager, overflow menu เท่านั้น ลูกโลกยังอยู่แค่ในแถบล่าง (Browser tab) ตามที่ตกลง
- **แท็บ AI Swarms ใหม่** — `WorkspaceTab.SWARMS` พร้อมไฟล์ `app/src/main/java/com/orqen/harness/ui/SwarmInspectorTab.kt` ที่แสดงสถานะ real-time ของ agent แต่ละตัวและเข้าไปตั้งค่ารายตัวได้
- **แท็บไฟล์เรียงแบบปกติ** — folders-first ตามชื่อไฟล์ ไม่เรียงตามเวลา พร้อมสีแสดงความสดใหม่ (`FileFreshness.kt`) และมีการเก็บกวาด dead code ที่เหลือจากการเปลี่ยนการเรียงแล้ว (`a09f8e3`)

## สิ่งที่ยังค้าง (ตรวจพบด้วยเครื่องมือจริง)

1. **ยังไม่มี Debug APK ที่ build สำเร็จ** — ผมรัน `verify_apk` แล้วผลคือ "No non-empty APK found for variant 'debug'" นี่คืองานหลักที่ต้องปิดให้ได้รอบนี้
2. **Part 1 (Core Logic, Models & State) ยังสถานะ READY/PENDING** ใน execution state — ต้องยืนยันผ่าน review ให้เรียบร้อย
3. มีไฟล์ temp ค้างใน working tree (`ai_office_config.json`, `.orqen_chat.json`) ที่ต้องเก็บก่อนปิดงาน

## แผนปิดงานรอบนี้ (ผมส่งให้ Dev ทำทันทีแล้ว)

1. **Dev ตรวจซ้ำ 3 จุดขอ
- Preserve existing working functionality and follow project architecture.

## Architecture & Implementation Approach
Collaborate in parallel with other coding agents on disjoint files/modules, inspect workspace interfaces, and implement cleanly.

## Relevant Files & Modules
- `.github/FUNDING.yml`
- `.gitignore`
- `.vscode/tasks.json`
- `LICENSE`
- `README.md`

## Required MCP Tools & Permissions
- Tools: workspace_files, terminal_gradle
- Permissions: workspace:read, workspace:write, terminal:execute_tests

## Implementation Steps
1. Read .orqen/plan/part_2_ui-screens-wiring-apk-build.md and inspect relevant project files.
2. Implement changes cleanly for: Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: ## Normalized Task Brief
**Primary Objective:** Start building this based on our finalized discussion.

--- SPV SYNTHESIZED PLAN ---
[HELP to=Dev] รับงานต่อจาก SPV ครับ — แผนปิดงานรอบนี้ (ตาม spec `.orqen/plan/part_1_core-logic-models-state.md` + `part_2_ui-screens-wiring-apk-build.md`):

1. **ตรวจซ้ำ 3 จุดของฟีเจอร์ที่ทำไว้ใน commit `085897d`** — (ก) top bar หน้าแชทใน `OrqenApp.kt` ต้องไม่มี globe (globe อยู่แค่แถบล่าง/Browser tab), (ข) `SwarmInspectorTab.kt` ต้องอ่านสถานะจาก `SwarmCoordinator` จริง ไม่มีข้อมูล hardcode/placeholder, (ค) แท็บไฟล์เรียง folders-first ตามชื่อ ไม่เรียงตามเวลา (ดู `FileFreshness.kt`)
2. **รัน unit tests ที่เกี่ยวข้อง** — `./gradlew testDebugUnitTest` โดยเน้นชุด `swarm/`, `ui` และ `FileFreshnessHeatTest` — ต้องผ่านจริงทั้งหมด
3. **Build Debug APK** — `./gradlew assembleDebug` ให้ exit code 0 แล้วแจ้งกลับ (ตอนนี้ verify_apk ยืนยันว่ายังไม่มี APK ใน workspace — นี่คือ deliverable หลักที่ต้องปิด)
4. **เก็บกวาดไฟล์ temp** — `ai_office_config.json`, `verification-ledger.tsv`, `.orqen_chat.json` อย่าคอมมิตค้างไว้ถ้าไม่จำเป็น
5. รายงานกลับ SPV เมื่อเสร็จ พร้อม exit codes จริง ผมจะตรวจอิสระ (build + verify_apk + ไล่ dead code จากการถอด globe + ครบถ้วนของ strings แท็บ Swarms ทุกภาษา) ก่อนปิดงาน

สวัสดีครับ En — ผมเปิด workspace ตรวจสอบสถานะล่าสุดด้วยตัวเองแล้ว สรุปให้ฟังตรง ๆ ครับ

## สิ่งที่มีอยู่แล้วในโปรเจกต์ (จากการตรวจจริง)

**โค้ดฟีเจอร์ทั้ง 3 ข้อที่เราคุยกันอยู่ใน repo ครบแล้ว** (commit `085897d` และตามมาด้วย `a09f8e3`, `88127d5`, `7c81e32`):
- **ลูกโลกในแถบบนหน้าแชทถูกถอดออกแล้ว** — top bar เหลือปุ่มแชท, Context ring, APK manager, overflow menu เท่านั้น ลูกโลกยังอยู่แค่ในแถบล่าง (Browser tab) ตามที่ตกลง
- **แท็บ AI Swarms ใหม่** — `WorkspaceTab.SWARMS` พร้อมไฟล์ `app/src/main/java/com/orqen/harness/ui/SwarmInspectorTab.kt` ที่แสดงสถานะ real-time ของ agent แต่ละตัวและเข้าไปตั้งค่ารายตัวได้
- **แท็บไฟล์เรียงแบบปกติ** — folders-first ตามชื่อไฟล์ ไม่เรียงตามเวลา พร้อมสีแสดงความสดใหม่ (`FileFreshness.kt`) และมีการเก็บกวาด dead code ที่เหลือจากการเปลี่ยนการเรียงแล้ว (`a09f8e3`)

## สิ่งที่ยังค้าง (ตรวจพบด้วยเครื่องมือจริง)

1. **ยังไม่มี Debug APK ที่ build สำเร็จ** — ผมรัน `verify_apk` แล้วผลคือ "No non-empty APK found for variant 'debug'" นี่คืองานหลักที่ต้องปิดให้ได้รอบนี้
2. **Part 1 (Core Logic, Models & State) ยังสถานะ READY/PENDING** ใน execution state — ต้องยืนยันผ่าน review ให้เรียบร้อย
3. มีไฟล์ temp ค้างใน working tree (`ai_office_config.json`, `.orqen_chat.json`) ที่ต้องเก็บก่อนปิดงาน

## แผนปิดงานรอบนี้ (ผมส่งให้ Dev ทำทันทีแล้ว)

1. **Dev ตรวจซ้ำ 3 จุดขอ
3. Run unit/integration tests and fix any errors.

## Testing & Verification Procedures
- Inspect actual changed files in workspace.
- Execute real automated tests and capture exit code.
- Run Gradle assembleDebug and verify non-empty APK artifact.
- Independent review by agent-01.

## Acceptance Criteria
- [ ] All requirements for 'UI Screens, Wiring & APK Build' implemented in real workspace files.
- [ ] Automated tests pass with exit code 0.
- [ ] Independent reviewer records REVIEW_APPROVED.
- [ ] Debug APK builds cleanly and is verified non-empty on disk.

## Risks & Recovery Strategy
- On tool/provider timeout or failure, preserve modified files and resume from last valid checkpoint.
- If review or tests fail, schedule targeted remediation without resetting completed Parts.

## Expected Deliverables
- Verified source changes for UI Screens, Wiring & APK Build
- .orqen/reports/part_2_report.md
- app/build/outputs/apk/debug/*.apk
