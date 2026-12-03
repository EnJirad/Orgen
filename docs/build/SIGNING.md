# Orqen release signing

Android only allows an APK to update an existing installation when the new APK
is signed with **the same key**. Orqen therefore signs every build with one
persistent 4096-bit RSA key that is never regenerated.

## Where the key lives

| Location | Contents |
| --- | --- |
| GitHub Actions secret `ORQEN_KEYSTORE_B64` | base64 of the JKS keystore |
| GitHub Actions secret `ORQEN_STORE_PASSWORD` | keystore password |
| GitHub Actions secret `ORQEN_KEY_ALIAS` | `orqen` |
| GitHub Actions secret `ORQEN_KEY_PASSWORD` | key password (same value) |
| Workspace `.signing/orqen-release.jks` | local working copy, **never committed** (`.gitignore`) |

Secrets are write-only on GitHub: they cannot be read back. The local copy in
`.signing/` is the only recoverable backup, so keep the workspace.

## Certificate

```
Subject : CN=Orqen, OU=Release, O=Orqen, L=Bangkok, ST=Bangkok, C=TH
Key     : RSA 4096, SHA384withRSA
Valid   : 2026-12-03 .. 2056-11-25 (10950 days)
SHA-256 : 53:93:69:1E:5F:53:16:9B:76:DC:9E:CD:C3:BD:98:EB:83:A2:9C:49:52:96:2A:77:5F:AE:9C:A7:16:2D:A8:7F
```

The fingerprint is committed in `docs/build/signing-fingerprint.txt`. The
workflow refuses to publish an APK whose signer certificate does not match it,
so a corrupted secret or an accidentally regenerated key fails loudly instead
of silently breaking future updates.

## Signature schemes

The release APK is aligned and signed with `apksigner` using v1, v2 and v3.
AGP drops the v1 (JAR) signature for `minSdk >= 24`, and several OEM package
installers (Infinix, some Samsung/Motorola builds, vivo) reject v2/v3-only
APKs as invalid. Signing after the Gradle build keeps all three schemes.

## Rotating the key (do not do this for normal releases)

Rotating the key **breaks in-place updates**: users must uninstall the app and
lose its data. Rotation is only acceptable for a fork that is installed fresh.
If it is ever required:

1. Generate a new keystore.
2. Update the four `ORQEN_*` secrets and `docs/build/signing-fingerprint.txt`
   in the same commit.
3. Tell users that a clean install is required.
