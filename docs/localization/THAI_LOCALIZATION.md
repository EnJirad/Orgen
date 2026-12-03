# Thai localization

Thai (`th`) is a first-class language in Orqen, not a partial translation. English
(`en`) is the default and the fallback.

## Coverage

Measured on the current tree:

| Metric | Value |
| --- | --- |
| String resources in `values/` | 1439 |
| String resources in `values-th/` | 1439 |
| Missing Thai keys | 0 |
| Files translated | 14 of 14 |
| Plurals with a required `other` quantity | all |

Per file:

| File | Keys |
| --- | --- |
| `strings.xml` | 390 |
| `strings_workspace.xml` | 184 |
| `strings_messages.xml` | 177 |
| `strings_runtime.xml` | 140 |
| `strings_settings.xml` | 116 |
| `strings_android.xml` | 110 |
| `strings_backup.xml` | 53 |
| `strings_models.xml` | 50 |
| `strings_skills.xml` | 40 |
| `strings_files.xml` | 26 |
| `strings_mcp_servers.xml` | 25 |
| `strings_fixes.xml` | 19 |
| `strings_recovery.xml` | 9 |
| `strings_whats_new.xml` | 5 |

## Validating

The check used to produce the numbers above:

```bash
python3 - <<'PY'
import re, glob, os
def keys(p):
    return set(re.findall(r'<(?:string|plurals)\s+name="([^"]+)"', open(p, encoding='utf-8').read()))
total_en = total_th = 0
for f in sorted(glob.glob('app/src/main/res/values/strings*.xml')):
    th = f.replace('/values/', '/values-th/')
    en_k, th_k = keys(f), keys(th) if os.path.exists(th) else set()
    total_en += len(en_k); total_th += len(th_k)
    if en_k - th_k:
        print('missing in', th, sorted(en_k - th_k)[:10])
print('en', total_en, 'th', total_th)
PY
```

Resource references are also checked: every `R.string.*` used in Kotlin must exist in
`values/`, otherwise the build fails at the Kotlin/AAPT stage.

## Rules applied

**Translated**
- Every user-visible label, button, title, description, dialog, error, empty state,
  loading state, onboarding step, notification channel name and settings entry.
- Thai copy is written for a professional developer audience, using established Thai
  technical vocabulary rather than literal word-for-word translation.

**Not translated**
- API identifiers, model IDs (`deepseek-v4-flash`, `claude-sonnet-4-6`), protocol names
  (`Anthropic Messages`, `OpenAI-compatible`), HTTP headers, CLI flags, file paths,
  shell commands and version numbers.
- `Orqen` itself.
- Format specifiers and markup (`%1$s`, `%1$d`, `\n`, `<b>…</b>`).

**Placeholders**
Every `%1$s` / `%1$d` present in English is present in Thai with the same argument
index. A checker compares the sorted placeholder sets per key.

## Thai text handling in the UI

1. **Line height.** Thai has tall stacked vowels and tone marks that are clipped when
   line height equals font size. Text styles that render Thai body copy set an
   explicit `lineHeight` above the font size (the tree already carries 46 such
   overrides). New Thai-facing text should follow this; where no override exists the
   Material default applies.
2. **Fixed heights.** Some compact rows in the app use explicit heights (151
   `height(...)` calls). Those are icon and control rows; any container that holds
   Thai prose should use wrap content instead. This remains a review guideline rather
   than an enforced rule.
3. **Wrapping.** Thai has no spaces between words. Compose wraps at grapheme clusters
   on API 28+, so `softWrap = true` with a generous `maxLines` is preferred over
   manual splitting, and `maxLines = 1` should not be used for Thai body text.
4. **Numbers and dates.** Digits stay Arabic numerals (`0-9`), which is standard in
   Thai technical UIs. Dates and times are formatted with the device locale rather
   than hardcoded patterns.
5. **Mixed content.** Strings that embed a Latin identifier (for example a model name)
   keep the identifier in Latin and translate the sentence around it.

## Language selection and persistence

| Behaviour | Implementation |
| --- | --- |
| Languages offered | English, Thai, plus the legacy upstream locales still present |
| Persisted choice | `AppPreferences` → `orqen_preferences`, read and written by `LocaleHelper` |
| Applied to the app | `LocaleHelper.wrap(context)` creates a locale-overridden `Context` |
| Survives restart | Yes — read from preferences before the first composition |
| First launch | Follows the system language when it is one of the supported ones, otherwise English |
| Change from Settings | General → Language, applied immediately without a restart |

Thai is present in `AppLanguage`, in `xml/locales_config.xml` (so Android 13+ per-app
language settings list it), and in the Settings language picker.

## Adding a new language

1. Copy `app/src/main/res/values/strings*.xml` into `values-<tag>/`.
2. Translate only user-visible text; keep keys, order and placeholders identical.
3. Add the tag to `xml/locales_config.xml` and to `AppLanguage`.
4. Run the validation script above; missing keys must be zero before merging.

## Known gaps

- The legacy locales (`es`, `zh`, `ar`, `hi`, `ru`, `el`) are inherited from upstream
  and were not re-verified key by key. They are best-effort, and English fills any gaps.
- No automated screenshot test asserts Thai layout; visual verification needs a
  device or emulator with the Thai locale.
