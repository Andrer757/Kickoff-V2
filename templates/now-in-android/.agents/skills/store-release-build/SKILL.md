---
name: store-release-build
description: Generic workflow to bump versions, tag, build, sign, verify, and archive Android store bundles (AAB) and QA APKs for Google Play release. Use when asked to create a store release, build a signed release bundle, or run the release protocol.
---

# Android Store Release & Build Protocol

Generic workflow to bump versions, tag, build, sign, verify, and archive production Android App Bundles (AAB) and optional QA APKs for Google Play or internal distribution.

---

## 1. Prerequisites & Secret Hygiene

1. **Java Runtime:** Use **JDK 21** (supported range: `21..23`, matching `gradle/gradle-daemon-jvm.properties`). Export `JAVA_HOME` if the system default differs.
2. **Signing Credentials (Never Hardcoded):** Read signing inputs exclusively from environment variables or a secret manager (e.g., `pass-cli`, CI secrets). Never write raw passwords, key aliases, or keystores into git, skills, scripts, or logs.
   - `ANDROID_KEYSTORE_FILE` — path to the release keystore (`.jks` / `.keystore`)
   - `ANDROID_KEYSTORE_PASSWORD` — keystore password
   - `ANDROID_KEY_ALIAS` — signing key alias
   - `ANDROID_KEY_PASSWORD` — key password
3. **Output Directory:** `RELEASE_OUTPUT_DIR` (defaults to `build/releases/<VERSION>`; keep gitignored, never commit release binaries).
4. **Variant Detection:** Default Gradle tasks are `:app:bundleRelease` and `:app:assembleRelease`. If the project defines product flavors (e.g., `prod`/`qa`), inspect `app/build.gradle.kts` or run `./gradlew :app:tasks --group=build` to select the matching `bundle<Flavor>Release` / `assemble<Flavor>Qa` tasks.

---

## 2. Release Protocol Steps

Given a target version `<VERSION>` (e.g., `1.2.0`):

### Step 1: Pre-Flight Checks
Ensure a clean working tree and passing checks:
```bash
git status --short
./kickoff verify --mode full --json   # or ./gradlew check
```

### Step 2: Create Release Branch
Detect the base branch (`develop` if present, else `main`):
```bash
BASE_BRANCH="$(git show-ref --verify --quiet refs/heads/develop && echo develop || echo main)"
git checkout "$BASE_BRANCH" && git pull
git checkout -b "release/<VERSION>" "$BASE_BRANCH"
```

### Step 3: Bump Version
In `app/build.gradle.kts`:
- Increment `versionCode` by `1`.
- Set `versionName = "<VERSION>"`.
- Update any version line tracked in `README.md` if present.

Commit the bump:
```bash
git commit -am "chore(release): version <VERSION>"
```

### Step 4: Create & Push Annotated Tag
Match the repository's existing tag convention (`git tag --list | tail -n 5`, defaulting to `v<VERSION>`):
```bash
TAG="v<VERSION>"
git tag -a "$TAG" -m "Release $TAG"
git push origin "$TAG"
```

### Step 5: Build & Verify Signed AAB
Inject signing parameters from environment variables (using the detected release bundle task if flavored):
```bash
./gradlew :app:bundleRelease \
  -Pandroid.injected.signing.store.file="$ANDROID_KEYSTORE_FILE" \
  -Pandroid.injected.signing.store.password="$ANDROID_KEYSTORE_PASSWORD" \
  -Pandroid.injected.signing.key.alias="$ANDROID_KEY_ALIAS" \
  -Pandroid.injected.signing.key.password="$ANDROID_KEY_PASSWORD"

AAB_PATH="$(find app/build/outputs/bundle -name '*.aab' | head -n 1)"
JARSIGNER="${JAVA_HOME:+$JAVA_HOME/bin/}jarsigner"
"$JARSIGNER" -verify "$AAB_PATH"
```

### Step 6: Build Optional QA / Verification APK
Only when requested, build the release or QA APK with the same injected signing properties:
```bash
./gradlew :app:assembleRelease \
  -Pandroid.injected.signing.store.file="$ANDROID_KEYSTORE_FILE" \
  -Pandroid.injected.signing.store.password="$ANDROID_KEYSTORE_PASSWORD" \
  -Pandroid.injected.signing.key.alias="$ANDROID_KEY_ALIAS" \
  -Pandroid.injected.signing.key.password="$ANDROID_KEY_PASSWORD"
```

### Step 7: Archive Artifacts & R8 Mapping
```bash
OUT_DIR="${RELEASE_OUTPUT_DIR:-build/releases/<VERSION>}"
APP_SLUG="<app-slug>"
mkdir -p "$OUT_DIR"

cp "$AAB_PATH" "$OUT_DIR/${APP_SLUG}-<VERSION>-release.aab"

MAPPING_PATH="$(find app/build/outputs/mapping -name 'mapping.txt' | head -n 1 || true)"
[ -n "$MAPPING_PATH" ] && cp "$MAPPING_PATH" "$OUT_DIR/${APP_SLUG}-<VERSION>-mapping.txt"

APK_PATH="$(find app/build/outputs/apk -name '*.apk' | head -n 1 || true)"
[ -n "$APK_PATH" ] && cp "$APK_PATH" "$OUT_DIR/${APP_SLUG}-<VERSION>-qa.apk"
```

### Step 8: Merge & Cleanup
```bash
git checkout main && git pull
git merge --no-ff --no-edit "release/<VERSION>"
git push origin main

if git show-ref --verify --quiet refs/heads/develop; then
  git checkout develop && git pull
  git merge --no-ff --no-edit "release/<VERSION>"
  git push origin develop
fi

git branch -d "release/<VERSION>"
```

---

## 3. Verification Checklist

- [ ] Annotated tag `<TAG>` exists on `origin`.
- [ ] Signed `.aab` archived in `$RELEASE_OUTPUT_DIR` and `jarsigner -verify` passed.
- [ ] R8 `mapping.txt` archived (when `isMinifyEnabled = true`).
- [ ] Optional QA `.apk` archived (if requested).
- [ ] No signing credentials written to disk or committed to git.
- [ ] Mainline branch(es) pushed with `--no-ff` merge commits and clean working tree.
