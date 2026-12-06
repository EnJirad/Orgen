# สรุปงานอัปเกรด Orgen — MCP, Context, Coding Settings และพฤติกรรม Agent

- **Repo:** https://github.com/EnJirad/Orgen.git (branch `main`)
- **Commit สุดท้ายที่ build ผ่าน:** `26531ff` (CI run 82)
- **APK:** `debug.apk` — 52,277,536 ไบต์, sha256 `348bd4f7…52f03af7`
- **ลงนาม:** v3, certificate sha256 `5393691E…A7162DA87F` (คีย์เดิม ไม่เปลี่ยน — ตรงกับ run 78 และ 81)
- **อ้างอิงที่ศึกษา:** AndroidHarness (MIT License, Copyright (c) 2026 Sanuu7) — ใช้เฉพาะแนวคิด ไม่ได้คัดลอกโค้ด (บันทึกไว้ใน `ATTRIBUTION.md`)

---

## 1. แก้ปัญหา MCP HTTP 400 (Authorization รูปแบบผิด)

สาเหตุที่พบ: หน้าจอเดิมเติมคำว่า `Bearer ` ให้ทุกค่าเสมอ ผู้ใช้ที่วางค่าเต็มมาแล้วจึงได้
`Bearer Bearer <token>` และเซิร์ฟเวอร์ตอบ `HTTP 400: Authorization ... is badly formatted`

สิ่งที่ทำ:

- เพิ่ม `McpAuthNormalizer` เป็นจุดเดียวที่แปลงข้อมูลล็อกอินเป็น header
  - รับได้ทั้ง token ดิบ (`ghp_xxx`) และค่าที่มี scheme อยู่แล้ว (`Bearer ghp_xxx`)
  - ยุบ `Bearer` ที่ซ้ำให้เหลือตัวเดียว, ตัด label `Authorization:` ที่เผลอวางมาทั้งบรรทัด
  - **ไม่แตะ** `Basic` / `Token` / `ApiKey` / `JWT` ฯลฯ (เก็บ credential เดิมทุกไบต์ แก้แค่ตัวพิมพ์ของ scheme)
  - ค่า `Bearer` เปล่า ๆ คืนค่าเป็น "ไม่มี header" เพราะเป็นค่าที่ทำให้เกิด 400 ตรง ๆ
  - รวม `Authorization` ที่ซ้ำกันแบบไม่สนตัวพิมพ์ใหญ่เล็ก ให้เหลือรายการเดียว
  - ตรวจชื่อ header และค่าที่มี CR/LF ก่อนส่ง
  - ข้อความ error ไม่พาค่า token ออกมา และไม่ส่ง token เข้า context ของ AI
- หน้าจอ MCP และ native config ของ runtime เรียกผ่าน normalizer นี้ทั้งหมด
- เพิ่ม preset **GitHub MCP** (`https://api.githubcopilot.com/mcp/`, `Authorization: Bearer YOUR_GITHUB_PAT`)
- หน้าเชื่อมต่อแสดง **สถานะ auth** (`bearer` / `custom` / `none`) โดยไม่แสดงค่า secret

## 2. ความเข้ากันได้ของ MCP

- ตรวจชนิด transport อัตโนมัติ (AUTO / Streamable HTTP / Legacy SSE / STDIO) และปฏิเสธการผสมที่ไม่ถูกต้องแทนการเดา
- **fallback ไป Legacy SSE เฉพาะเมื่อเซิร์ฟเวอร์ไม่รองรับ transport แรกเท่านั้น** — ถ้าล้มเหลวเพราะ 401/403/400 ที่เกี่ยวกับ auth จะไม่ fallback เพื่อไม่ให้ปัญหาล็อกอินถูกกลบ
- รับ OAuth/Bearer/Basic/API key/custom headers, env vars และ import JSON config
- probe มี protocol negotiation, initialize handshake, session, pagination, reconnect/timeout อยู่แล้ว และรายงาน tools/resources/prompts/capabilities/protocol version

## 3. Context Configuration (Settings → Context & Usage)

- preset 8K / 16K / 32K / 64K / 128K / 200K / 256K / 512K / 1M / 2M / Custom และ Auto
- แยกขอบเขต Global / Provider / Model / Chat (chat ชนะ model ชนะ provider ชนะ global)
- ตั้ง Maximum Context Tokens, Reserved Output Tokens, Maximum Output Tokens, Auto Compaction, Compaction Threshold, Manual Compact
- **Effective Limit ถูก clamp ด้วยความสามารถจริงของโมเดล** — ถ้าตั้งเกินจะแสดงหมายเหตุว่าเกินความสามารถและใช้ค่าเพดานจริง ไม่กล่าวอ้างเกินจริง
- ค่าที่มีผลถูกส่งเข้า telemetry และแถบ Context ด้านบนผ่าน `EffectiveContextLimitsRegistry` (ตัวเลขบนแถบบนจึงตรงกับค่าที่ใช้จริง)
- **ข้อจำกัดที่ต้องบอกตรง ๆ:** แอปนี้ไม่สามารถเปลี่ยน context window ของ CLI (Claude Code / Antigravity) ได้ ค่าที่ตั้งจึงเป็น "งบประมาณ context ของ Orqen" ที่ใช้คำนวณ/บีบอัด/แสดงผล ไม่ใช่การตั้งค่าภายในตัว CLI
- Swarm Worker แต่ละตัวได้งบของตัวเอง คำนวณจาก window ของโมเดลของสมาชิกตัวนั้น ลบ reserved output

## 4. Coding Settings + พฤติกรรม Agent

โหมดสิทธิ์ 4 แบบ พร้อมผลจริง:

| โหมด | พฤติกรรม |
|---|---|
| `CONFIRM_ALL` | ถามทุกอย่าง รวมถึงการอ่านไฟล์ |
| `CONFIRM_RISKY` | อ่านได้อิสระ ถามก่อนแก้ไฟล์และรันคำสั่ง |
| `FULL_AUTO` | ทำงานอัตโนมัติใน workspace แต่ยังถามก่อนลบไฟล์และก่อนคำสั่งอันตราย |
| `FULL_ACCESS` | ให้สิทธิ์เต็มตามสิทธิ์ของ OS/runtime (ผู้ใช้ต้องเลือกเอง) |

- **ติดตั้งแพกเกจถามอนุมัติทุกโหมด** (apt/pkg/npm/pip/gem/cargo ฯลฯ)
- Remembered Approvals: ดูได้/เพิกถอนได้ และ **ไม่ถูกแชร์ข้ามโปรเจกต์** (ผูกกับ projectId)
- บังคับใช้จริงที่: คำสั่ง terminal, การติดตั้งแพกเกจ, การติดตั้ง agent, git commit/push, การ dispatch Swarm
- map ลง runtime จริง: `permissions.defaultMode` + allow rules ของ Claude Code ถูกเขียนใหม่ทุกครั้งก่อนเริ่ม session
- **ข้อจำกัดที่ต้องบอกตรง ๆ:** ในโหมดที่ต้องยืนยัน ตัว CLI ไม่สามารถเด้งถามกลางรันได้ Orqen จึงไม่ติดตั้ง hook ที่ auto-allow (เดิม hook อนุญาตทุกอย่างเสมอ ซึ่งจะทำให้โหมดยืนยันไม่มีความหมาย) ผลคือเครื่องมือที่เสี่ยงจะถูกปฏิเสธแทนที่จะถูกอนุญาตเงียบ ๆ — งาน coding แบบไม่ต้องเฝ้าจึงควรใช้ `FULL_AUTO`
- Antigravity ยังใช้ `--dangerously-skip-permissions` เพราะเป็นเงื่อนไขที่ runtime แบบ headless ต้องใช้ — Orqen ไม่สามารถ intercept tool call ภายในได้ จึงไม่กล่าวอ้างว่าบังคับใช้โหมดได้เต็มรูปแบบกับ runtime นี้
- ไม่มีการลดข้อจำกัดของ Android และไม่ขอ root

## 5. Resume Prompt

- อยู่ใน Settings → Coding พร้อมคำอธิบายและพรอมต์เริ่มต้นตามที่กำหนด
- แก้ไขได้หลายบรรทัด, Save, Reset to default, ตั้งระดับ global หรือเฉพาะแชท, เว้นว่าง = ใช้พรอมต์ที่มีมาให้
- มี **operation ledger** (บันทึกสิ่งที่ทำไปแล้ว) เก็บสถานะ COMPLETED / FAILED / UNCERTAIN / RUNNING
- เมื่อกลับมาทำงานต่อ: ผลที่สำเร็จแล้วถือเป็นข้อมูลจริง (authoritative), รายการที่ยังไม่แน่ชัดถูกทำเครื่องหมายให้ตรวจก่อน, และพรอมต์ที่ส่งให้ agent มีทั้งพรอมต์ resume และ ledger ต่อท้าย
- resume prompt ไม่สามารถข้าม Permission Policy ได้ (ยังต้องผ่าน policy ทุกครั้ง)

## 6. การต่อเข้ากับ UI จริง

- เพิ่มเมนู **Context & Usage** และ **Coding** ในหน้า Settings และผูกกับ MainViewModel / AppUiState / AppPreferences จริง (ไม่ใช่หน้าจอเปล่า)
- ไอคอน Context บนแถบบนเปิด Settings ที่ section Context ได้ทันที
- เมนู MoreVert ของแชทมีตัวเลือกโหมดสิทธิ์ **สำหรับแชทนี้เท่านั้น**
- มี dialog ขออนุมัติก่อนทุก action ที่ policy สั่งให้ถาม (อนุมัติ/ปฏิเสธ/จำไว้)
- ค่าทั้งหมดถูกบันทึกและคงอยู่หลังปิดแอป รองรับ Light/Dark ตามธีมเดิม

## 7. การตรวจสอบและเทสต์

เพิ่ม unit test ที่รันใน CI จริง:

- `McpAuthNormalizerTest` — การ normalize, การยุบ Bearer ซ้ำ, Basic/custom scheme, header ซ้ำ, การตรวจค่า
- `McpTransportDetectionTest` — ตรวจ transport, HTTP เฉพาะ loopback, URL ที่มี credential, CR/LF ใน header, Bearer ซ้ำ, import JSON
- `ContextSettingsTest` — การ clamp ตามโมเดล, ลำดับความสำคัญของ scope, reserved output, threshold, JSON round-trip
- `PermissionPolicyTest` — ทุกโหมด, install ถามเสมอ, คำสั่งอันตราย, remembered approval ข้ามโปรเจกต์, mapping ลง runtime

**สิ่งที่ยังไม่ได้ทดสอบ (บอกตามจริง):** ไม่มีการรันบนอุปกรณ์จริงหรือ emulator ในรอบนี้, ไม่ได้ทดสอบกับเซิร์ฟเวอร์ MCP ภายนอกจริงทุกราย, และไม่ได้ทดสอบ OAuth browser flow แบบ end-to-end — ทั้งหมดนี้ตรวจได้จากโค้ดและ unit test เท่านั้น

## 8. Build และ APK

- build ผ่าน GitHub Actions เท่านั้น (ไม่ build ในเครื่อง)
- run 82 สำเร็จบน commit `26531ff`
- APK ถูก publish กลับเข้า repo พร้อม sha256 และ build-info
- ตรวจแล้ว: sha256 ตรง, เป็น APK ที่ถูกต้อง (มี `classes.dex`, `AndroidManifest.xml`), ลงนาม v3 ด้วยคีย์เดิม
