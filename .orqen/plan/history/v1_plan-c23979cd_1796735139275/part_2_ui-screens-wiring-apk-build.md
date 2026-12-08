# Part 2: UI Screens, Wiring & APK Build

- **Part ID:** `part-2`
- **Plan ID:** `plan-c23979cd` (v1)
- **Assigned Agent:** `agent-01`
- **Dependencies:** None

## Objective & Scope
Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: ## Normalized Task Brief
**Primary Objective:** Start building this based on our finalized discussion.

### Final Agreed Requirements & Decisions
- Start building this based on our finalized discussion.

### Rejected / Superseded Ideas (DO NOT IMPLEMENT)
- ผมต้องการให้เอาไอ้ลูกโลกที่อยู่ตรงข้างบนน่ะแถบข้างบนในแชทอ่ะเอาออกไปคือเราไม่จำเป็นต้องไว้ตรงนั้นเพราะว่าเรามีอยู่ตรงแถบข้างล่างอยู่แล้วแล้วก็ผมต้องการให้เพิ่มแถบใหม่ไว้ตรงหน้าแชทตรงนี้ในโปรเจคอ่ะเพิ่มแถบใหม่เป็นแถบที่เอ

### Full Conversation Context (5 messages)
- Owner: ผมต้องการให้เอาไอ้ลูกโลกที่อยู่ตรงข้างบนน่ะแถบข้างบนในแชทอ่ะเอาออกไปคือเราไม่จำเป็นต้องไว้ตรงนั้นเพราะว่าเรามีอยู่ตรงแถบข้างล่างอยู่แล้วแล้วก็ผมต้องการให้เพิ่มแถบใหม่ไว้ตรงหน้าแชทตรงนี้ในโปรเจคอ่ะเพิ่มแถบใหม่เป็นแถบที่เอาไว้ตรวจสอบ AI Swarms แต่ละตัวที่มันถูกสร้างขึ้นมาหรือเราสร้างขึ้นมาสามารถเข้าไปตั้งค่า AI แต่ละตัวได้ตรวจสอบแต่ละตัวได้แล้วก็สามารถที่จะทำการตรวจสอบแบบ real time ได้ว่าตัวนี้กำลังทำอะไรอยู่แบบนี้คือเราสามารถตรวจสอบได้หมดเลยทุกอย่างได้เป็นอย่างดี แล้วก็ส่วนในเรื่องของในแถบ ไฟล์ ผมต้องการให้มันเรียงแบบปกติเลยแบบเดิมเรียงแบบปกติเหมือนพวกโปรเจคทั่วๆไปที่มันเรียงอ่ะเรียงแบบปกติแต่ท
- SPV: SPV ไม่สามารถตอบกลับได้ชั่วคราว (Completed 32 tool-assisted turn(s) (38 tool execution(s)).)

สถานะทีมล่าสุด (0/2 กำลังทำงาน):
- SPV (Team Leader / Architect / QA): [PLANNING] Waiting for team kickoff
- Dev (Software Engineer): [WAITING] Idle

(กดปุ่ม Live Logs ด้านบนเพื่อดูรายละเอียดการทำงานของ AI ทุกตัวได้เลยครับ)
- Owner: Start building this based on our finalized discussion.
- Owner: ผมต้องการให้เอาไอ้ลูกโลกที่อยู่ตรงข้างบนน่ะแถบข้างบนในแชทอ่ะเอาออกไปคือเราไม่จำเป็นต้องไว้ตรงนั้นเพราะว่าเรามีอยู่ตรงแถบข้างล่างอยู่แล้วแล้วก็ผมต้องการให้เพิ่มแถบใหม่ไว้ตรงหน้าแชทตรงนี้ในโปรเจคอ่ะเพิ่มแถบใหม่เป็นแถบที่เอาไว้ตรวจสอบ AI Swarms แต่ละตัวที่มันถูกสร้างขึ้นมาหรือเราสร้างขึ้นมาสามารถเข้าไปตั้งค่า AI แต่ละตัวได้ตรวจสอบแต่ละตัวได้แล้วก็สามารถที่จะทำการตรวจสอบแบบ real time ได้ว่าตัวนี้กำลังทำอะไรอยู่แบบนี้คือเราสามารถตรวจสอบได้หมดเลยทุกอย่างได้เป็นอย่างดี แล้วก็ส่วนในเรื่องของในแถบ ไฟล์ ผมต้องการให้มันเรียงแบบปกติเลยแบบเดิมเรียงแบบปกติเหมือนพวกโปรเจคทั่วๆไปที่มันเรียงอ่ะเรียงแบบปกติแต่ท
- Owner: Start building this based on our finalized discussion.

--- SPV SYNTHESIZED PLAN ---
สวัสดีครับ En — ผมตรวจสอบ workspace ล่าสุดแล้ว สรุปสถานการณ์และแผนให้ฟังตรง ๆ เลยครับ

## สถานะปัจจุบันของโปรเจกต์

**ของที่ทำเสร็จแล้ว (commit `085897d` อยู่ใน repo แล้ว):**
1. **ลูกโลก (globe) ในแถบบนของหน้าแชทถูกเอาออกแล้ว** — ผมเช็คโค้ดจริงที่ `OrqenApp.kt` แถบ top bar ของหน้าแชท (บรรทัด ~5089) เหลือแค่ปุ่มแชท, Context ring, APK manager, overflow menu พร้อมคอมเมนต์ในโค้ดระบุชัดว่า "the top bar carries no second globe shortcut" — globe ยังอยู่แค่ในแถบล่าง (Browser tab) ตามที่ En ขอ
2. **แท็บ AI Swarms ใหม่** — `WorkspaceTab.SWARMS` (ไอคอน Hub) อยู่ถัดจากแท็บ Files แล้ว พร้อมไฟล์ใหม่ `SwarmInspectorTab.kt` (1,095 บรรทัด) ที่แสดงสถานะ real-time ของ agent แต่ละตัว + editor ตั้งค่ารายตัว และ `SwarmCoordinator` ถูกแก้ให้ publish สถานะจริงของแต่ละ worker
3. **แท็บไฟล์เรียงแบบปกติ** — โค้ดเรียงแบบ folders-first + ชื่อไฟล์ และแสดงความสดใหม่ (freshness) เป็นสีของแถวแทนการเรียงตามเวลา พร้อมโหมด View/Edit ในตัวดูไฟล์

**สิ่งที่ยังค้าง:**
- **ยังไม่มี Debug APK ที่ build สำเร็จ** ใน workspace (ผมรัน verify_apk แล้วยืนยันว่ายังไม่มี) — นี่คืองานหลักที่ต้องปิดให้ได้รอบนี้
- มีไฟล์ temp ใน repo (`ai_office_config.json`, `verification-ledger.tsv`, `.orqen_chat.json`) ที่ควรเก็บกวาดให้เรียบร้อย

## แผนทำงานรอบนี้ (ส่งต่อให้ Dev ทันที)

**เป้าหมาย:** ยืนยันว่าฟีเจอร์ทั้ง 3 ข้อที่ตกลงกันทำงานจริงและปิดจ็อบด้วย APK ที่ build ผ่าน

1. **Dev: ตรวจซ้ำ 3 จุด** — (ก) top bar หน้าแชทไม่มี globe, (ข) SwarmInspectorTab อ่านสถานะจาก coordinator จริงไม่ใช่ข้อมูลปลอม, (ค) FilesTab เรียง folders-first ไม่เรียงตามเวลา
2. **Dev: รัน unit tests** ที่เกี่ยวข้อง (`Swarm*Test`, `ui` tests) และ build Debug APK ให้ผ่านจริง
3. **SPV (ผม): ตรวจอิสระ** — ผมจะรัน test + verify APK ด้วยตัวเอง ตรวจว่าไม่มี dead code จากการถอด globe ค้างอยู่ (เช่น `orderEntriesByRecency` ที่ไม่มีที่ไหนเรียกแล้ว) และเช็คว่า strings ของแท็บ Swarms ครบทุกภาษา
4. **เก็บกวาดไฟล์ temp** ก่อนปิดงาน

เริ่มมอบงานให้ Dev ทำตามแผนนี้ทันทีครับ แล้วผมจะรายงานผลการทดสอบจริงกลับมาให้ทราบอีกครั้ง

Implement and verify 'UI Screens, Wiring & APK Build' within project 'Orgen'.

## Background & Existing Project Analysis
Detected stack: ANDROID_KOTLIN_GRADLE | Build system: GRADLE | Git: true
Top-level entries: .ai/, .github/, .gitignore, .gitmodules, .orqen/, .orqen_chat.json, .vscode/, ATTRIBUTION.md, LICENSE, PRIVACY.md, README.md, app/, assets/, build.gradle.kts, dist/, docs/, fastlane/, fdroid/, gradle.properties, gradle/
Sample source files (120 total): .ai/orqen-brand-assets.zip, .github/FUNDING.yml, .github/workflows/android-build.yml, .gitignore, .gitmodules, .orqen/ai_office_config.json, .orqen/templates/android-build.yml, .orqen/verification-ledger.tsv, .vscode/tasks.json, ATTRIBUTION.md, LICENSE, PRIVACY.md, README.md, app/build.gradle.kts, app/proguard-rules.pro

## Requirements
- Build Jetpack Compose / Android UI screens, connect to core logic/state, run tests, and assemble verified debug APK for: ## Normalized Task Brief
**Primary Objective:** Start building this based on our finalized discussion.

### Final Agreed Requirements & Decisions
- Start building this based on our finalized discussion.

### Rejected / Superseded Ideas (DO NOT IMPLEMENT)
- ผมต้องการให้เอาไอ้ลูกโลกที่อยู่ตรงข้างบนน่ะแถบข้างบนในแชทอ่ะเอาออกไปคือเราไม่จำเป็นต้องไว้ตรงนั้นเพราะว่าเรามีอยู่ตรงแถบข้างล่างอยู่แล้วแล้วก็ผมต้องการให้เพิ่มแถบใหม่ไว้ตรงหน้าแชทตรงนี้ในโปรเจคอ่ะเพิ่มแถบใหม่เป็นแถบที่เอ

### Full Conversation Context (5 messages)
- Owner: ผมต้องการให้เอาไอ้ลูกโลกที่อยู่ตรงข้างบนน่ะแถบข้างบนในแชทอ่ะเอาออกไปคือเราไม่จำเป็นต้องไว้ตรงนั้นเพราะว่าเรามีอยู่ตรงแถบข้างล่างอยู่แล้วแล้วก็ผมต้องการให้เพิ่มแถบใหม่ไว้ตรงหน้าแชทตรงนี้ในโปรเจคอ่ะเพิ่มแถบใหม่เป็นแถบที่เอาไว้ตรวจสอบ AI Swarms แต่ละตัวที่มันถูกสร้างขึ้นมาหรือเราสร้างขึ้นมาสามารถเข้าไปตั้งค่า AI แต่ละตัวได้ตรวจสอบแต่ละตัวได้แล้วก็สามารถที่จะทำการตรวจสอบแบบ real time ได้ว่าตัวนี้กำลังทำอะไรอยู่แบบนี้คือเราสามารถตรวจสอบได้หมดเลยทุกอย่างได้เป็นอย่างดี แล้วก็ส่วนในเรื่องของในแถบ ไฟล์ ผมต้องการให้มันเรียงแบบปกติเลยแบบเดิมเรียงแบบปกติเหมือนพวกโปรเจคทั่วๆไปที่มันเรียงอ่ะเรียงแบบปกติแต่ท
- SPV: SPV ไม่สามารถตอบกลับได้ชั่วคราว (Completed 32 tool-assisted turn(s) (38 tool execution(s)).)

สถานะทีมล่าสุด (0/2 กำลังทำงาน):
- SPV (Team Leader / Architect / QA): [PLANNING] Waiting for team kickoff
- Dev (Software Engineer): [WAITING] Idle

(กดปุ่ม Live Logs ด้านบนเพื่อดูรายละเอียดการทำงานของ AI ทุกตัวได้เลยครับ)
- Owner: Start building this based on our finalized discussion.
- Owner: ผมต้องการให้เอาไอ้ลูกโลกที่อยู่ตรงข้างบนน่ะแถบข้างบนในแชทอ่ะเอาออกไปคือเราไม่จำเป็นต้องไว้ตรงนั้นเพราะว่าเรามีอยู่ตรงแถบข้างล่างอยู่แล้วแล้วก็ผมต้องการให้เพิ่มแถบใหม่ไว้ตรงหน้าแชทตรงนี้ในโปรเจคอ่ะเพิ่มแถบใหม่เป็นแถบที่เอาไว้ตรวจสอบ AI Swarms แต่ละตัวที่มันถูกสร้างขึ้นมาหรือเราสร้างขึ้นมาสามารถเข้าไปตั้งค่า AI แต่ละตัวได้ตรวจสอบแต่ละตัวได้แล้วก็สามารถที่จะทำการตรวจสอบแบบ real time ได้ว่าตัวนี้กำลังทำอะไรอยู่แบบนี้คือเราสามารถตรวจสอบได้หมดเลยทุกอย่างได้เป็นอย่างดี แล้วก็ส่วนในเรื่องของในแถบ ไฟล์ ผมต้องการให้มันเรียงแบบปกติเลยแบบเดิมเรียงแบบปกติเหมือนพวกโปรเจคทั่วๆไปที่มันเรียงอ่ะเรียงแบบปกติแต่ท
- Owner: Start building this based on our finalized discussion.

--- SPV SYNTHESIZED PLAN ---
สวัสดีครับ En — ผมตรวจสอบ workspace ล่าสุดแล้ว สรุปสถานการณ์และแผนให้ฟังตรง ๆ เลยครับ

## สถานะปัจจุบันของโปรเจกต์

**ของที่ทำเสร็จแล้ว (commit `085897d` อยู่ใน repo แล้ว):**
1. **ลูกโลก (globe) ในแถบบนของหน้าแชทถูกเอาออกแล้ว** — ผมเช็คโค้ดจริงที่ `OrqenApp.kt` แถบ top bar ของหน้าแชท (บรรทัด ~5089) เหลือแค่ปุ่มแชท, Context ring, APK manager, overflow menu พร้อมคอมเมนต์ในโค้ดระบุชัดว่า "the top bar carries no second globe shortcut" — globe ยังอยู่แค่ในแถบล่าง (Browser tab) ตามที่ En ขอ
2. **แท็บ AI Swarms ใหม่** — `WorkspaceTab.SWARMS` (ไอคอน Hub) อยู่ถัดจากแท็บ Files แล้ว พร้อมไฟล์ใหม่ `SwarmInspectorTab.kt` (1,095 บรรทัด) ที่แสดงสถานะ real-time ของ agent แต่ละตัว + editor ตั้งค่ารายตัว และ `SwarmCoordinator` ถูกแก้ให้ publish สถานะจริงของแต่ละ worker
3. **แท็บไฟล์เรียงแบบปกติ** — โค้ดเรียงแบบ folders-first + ชื่อไฟล์ และแสดงความสดใหม่ (freshness) เป็นสีของแถวแทนการเรียงตามเวลา พร้อมโหมด View/Edit ในตัวดูไฟล์

**สิ่งที่ยังค้าง:**
- **ยังไม่มี Debug APK ที่ build สำเร็จ** ใน workspace (ผมรัน verify_apk แล้วยืนยันว่ายังไม่มี) — นี่คืองานหลักที่ต้องปิดให้ได้รอบนี้
- มีไฟล์ temp ใน repo (`ai_office_config.json`, `verification-ledger.tsv`, `.orqen_chat.json`) ที่ควรเก็บกวาดให้เรียบร้อย

## แผนทำงานรอบนี้ (ส่งต่อให้ Dev ทันที)

**เป้าหมาย:** ยืนยันว่าฟีเจอร์ทั้ง 3 ข้อที่ตกลงกันทำงานจริงและปิดจ็อบด้วย APK ที่ build ผ่าน

1. **Dev: ตรวจซ้ำ 3 จุด** — (ก) top bar หน้าแชทไม่มี globe, (ข) SwarmInspectorTab อ่านสถานะจาก coordinator จริงไม่ใช่ข้อมูลปลอม, (ค) FilesTab เรียง folders-first ไม่เรียงตามเวลา
2. **Dev: รัน unit tests** ที่เกี่ยวข้อง (`Swarm*Test`, `ui` tests) และ build Debug APK ให้ผ่านจริง
3. **SPV (ผม): ตรวจอิสระ** — ผมจะรัน test + verify APK ด้วยตัวเอง ตรวจว่าไม่มี dead code จากการถอด globe ค้างอยู่ (เช่น `orderEntriesByRecency` ที่ไม่มีที่ไหนเรียกแล้ว) และเช็คว่า strings ของแท็บ Swarms ครบทุกภาษา
4. **เก็บกวาดไฟล์ temp** ก่อนปิดงาน

เริ่มมอบงานให้ Dev ทำตามแผนนี้ทันทีครับ แล้วผมจะรายงานผลการทดสอบจริงกลับมาให้ทราบอีกครั้ง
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

### Final Agreed Requirements & Decisions
- Start building this based on our finalized discussion.

### Rejected / Superseded Ideas (DO NOT IMPLEMENT)
- ผมต้องการให้เอาไอ้ลูกโลกที่อยู่ตรงข้างบนน่ะแถบข้างบนในแชทอ่ะเอาออกไปคือเราไม่จำเป็นต้องไว้ตรงนั้นเพราะว่าเรามีอยู่ตรงแถบข้างล่างอยู่แล้วแล้วก็ผมต้องการให้เพิ่มแถบใหม่ไว้ตรงหน้าแชทตรงนี้ในโปรเจคอ่ะเพิ่มแถบใหม่เป็นแถบที่เอ

### Full Conversation Context (5 messages)
- Owner: ผมต้องการให้เอาไอ้ลูกโลกที่อยู่ตรงข้างบนน่ะแถบข้างบนในแชทอ่ะเอาออกไปคือเราไม่จำเป็นต้องไว้ตรงนั้นเพราะว่าเรามีอยู่ตรงแถบข้างล่างอยู่แล้วแล้วก็ผมต้องการให้เพิ่มแถบใหม่ไว้ตรงหน้าแชทตรงนี้ในโปรเจคอ่ะเพิ่มแถบใหม่เป็นแถบที่เอาไว้ตรวจสอบ AI Swarms แต่ละตัวที่มันถูกสร้างขึ้นมาหรือเราสร้างขึ้นมาสามารถเข้าไปตั้งค่า AI แต่ละตัวได้ตรวจสอบแต่ละตัวได้แล้วก็สามารถที่จะทำการตรวจสอบแบบ real time ได้ว่าตัวนี้กำลังทำอะไรอยู่แบบนี้คือเราสามารถตรวจสอบได้หมดเลยทุกอย่างได้เป็นอย่างดี แล้วก็ส่วนในเรื่องของในแถบ ไฟล์ ผมต้องการให้มันเรียงแบบปกติเลยแบบเดิมเรียงแบบปกติเหมือนพวกโปรเจคทั่วๆไปที่มันเรียงอ่ะเรียงแบบปกติแต่ท
- SPV: SPV ไม่สามารถตอบกลับได้ชั่วคราว (Completed 32 tool-assisted turn(s) (38 tool execution(s)).)

สถานะทีมล่าสุด (0/2 กำลังทำงาน):
- SPV (Team Leader / Architect / QA): [PLANNING] Waiting for team kickoff
- Dev (Software Engineer): [WAITING] Idle

(กดปุ่ม Live Logs ด้านบนเพื่อดูรายละเอียดการทำงานของ AI ทุกตัวได้เลยครับ)
- Owner: Start building this based on our finalized discussion.
- Owner: ผมต้องการให้เอาไอ้ลูกโลกที่อยู่ตรงข้างบนน่ะแถบข้างบนในแชทอ่ะเอาออกไปคือเราไม่จำเป็นต้องไว้ตรงนั้นเพราะว่าเรามีอยู่ตรงแถบข้างล่างอยู่แล้วแล้วก็ผมต้องการให้เพิ่มแถบใหม่ไว้ตรงหน้าแชทตรงนี้ในโปรเจคอ่ะเพิ่มแถบใหม่เป็นแถบที่เอาไว้ตรวจสอบ AI Swarms แต่ละตัวที่มันถูกสร้างขึ้นมาหรือเราสร้างขึ้นมาสามารถเข้าไปตั้งค่า AI แต่ละตัวได้ตรวจสอบแต่ละตัวได้แล้วก็สามารถที่จะทำการตรวจสอบแบบ real time ได้ว่าตัวนี้กำลังทำอะไรอยู่แบบนี้คือเราสามารถตรวจสอบได้หมดเลยทุกอย่างได้เป็นอย่างดี แล้วก็ส่วนในเรื่องของในแถบ ไฟล์ ผมต้องการให้มันเรียงแบบปกติเลยแบบเดิมเรียงแบบปกติเหมือนพวกโปรเจคทั่วๆไปที่มันเรียงอ่ะเรียงแบบปกติแต่ท
- Owner: Start building this based on our finalized discussion.

--- SPV SYNTHESIZED PLAN ---
สวัสดีครับ En — ผมตรวจสอบ workspace ล่าสุดแล้ว สรุปสถานการณ์และแผนให้ฟังตรง ๆ เลยครับ

## สถานะปัจจุบันของโปรเจกต์

**ของที่ทำเสร็จแล้ว (commit `085897d` อยู่ใน repo แล้ว):**
1. **ลูกโลก (globe) ในแถบบนของหน้าแชทถูกเอาออกแล้ว** — ผมเช็คโค้ดจริงที่ `OrqenApp.kt` แถบ top bar ของหน้าแชท (บรรทัด ~5089) เหลือแค่ปุ่มแชท, Context ring, APK manager, overflow menu พร้อมคอมเมนต์ในโค้ดระบุชัดว่า "the top bar carries no second globe shortcut" — globe ยังอยู่แค่ในแถบล่าง (Browser tab) ตามที่ En ขอ
2. **แท็บ AI Swarms ใหม่** — `WorkspaceTab.SWARMS` (ไอคอน Hub) อยู่ถัดจากแท็บ Files แล้ว พร้อมไฟล์ใหม่ `SwarmInspectorTab.kt` (1,095 บรรทัด) ที่แสดงสถานะ real-time ของ agent แต่ละตัว + editor ตั้งค่ารายตัว และ `SwarmCoordinator` ถูกแก้ให้ publish สถานะจริงของแต่ละ worker
3. **แท็บไฟล์เรียงแบบปกติ** — โค้ดเรียงแบบ folders-first + ชื่อไฟล์ และแสดงความสดใหม่ (freshness) เป็นสีของแถวแทนการเรียงตามเวลา พร้อมโหมด View/Edit ในตัวดูไฟล์

**สิ่งที่ยังค้าง:**
- **ยังไม่มี Debug APK ที่ build สำเร็จ** ใน workspace (ผมรัน verify_apk แล้วยืนยันว่ายังไม่มี) — นี่คืองานหลักที่ต้องปิดให้ได้รอบนี้
- มีไฟล์ temp ใน repo (`ai_office_config.json`, `verification-ledger.tsv`, `.orqen_chat.json`) ที่ควรเก็บกวาดให้เรียบร้อย

## แผนทำงานรอบนี้ (ส่งต่อให้ Dev ทันที)

**เป้าหมาย:** ยืนยันว่าฟีเจอร์ทั้ง 3 ข้อที่ตกลงกันทำงานจริงและปิดจ็อบด้วย APK ที่ build ผ่าน

1. **Dev: ตรวจซ้ำ 3 จุด** — (ก) top bar หน้าแชทไม่มี globe, (ข) SwarmInspectorTab อ่านสถานะจาก coordinator จริงไม่ใช่ข้อมูลปลอม, (ค) FilesTab เรียง folders-first ไม่เรียงตามเวลา
2. **Dev: รัน unit tests** ที่เกี่ยวข้อง (`Swarm*Test`, `ui` tests) และ build Debug APK ให้ผ่านจริง
3. **SPV (ผม): ตรวจอิสระ** — ผมจะรัน test + verify APK ด้วยตัวเอง ตรวจว่าไม่มี dead code จากการถอด globe ค้างอยู่ (เช่น `orderEntriesByRecency` ที่ไม่มีที่ไหนเรียกแล้ว) และเช็คว่า strings ของแท็บ Swarms ครบทุกภาษา
4. **เก็บกวาดไฟล์ temp** ก่อนปิดงาน

เริ่มมอบงานให้ Dev ทำตามแผนนี้ทันทีครับ แล้วผมจะรายงานผลการทดสอบจริงกลับมาให้ทราบอีกครั้ง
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
