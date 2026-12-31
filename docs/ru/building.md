# Сборка из исходников

В этом руководстве описаны сборка мобильного Go-ядра (`dabula.aar`), запуск unit-тестов и Android Lint, создание подписанных релизных APK и проверка отсутствия Google Play Services.

---

## 1. Требования

| Инструмент | Версия / Конфигурация | Примечания |
| --- | --- | --- |
| **JDK** | JDK 17+ (проверено на **Zulu JDK 21**) | Задайте `JAVA_HOME` (целевая версия JVM для `compileOptions` / `kotlinOptions` — 17). |
| **Android SDK** | Compile/Target SDK **35**, Min SDK **26** | Задайте `ANDROID_HOME` (например, `$HOME/Library/Android/sdk`). |
| **Android NDK** | Установлен в `$ANDROID_HOME/ndk/<version>` | Требуется только при пересборке `dabula.aar`; `build-aar.sh` автоматически выбирает новейший NDK, если `ANDROID_NDK_HOME` не задан. |
| **Go и `gomobile`** | **Go 1.24+** и `golang.org/x/mobile/cmd/gomobile` | Требуются только при пересборке `app/libs/dabula.aar` из `nikgrebnev/nebula`. |

---

## 2. Синхронизация Go-ядра (`./scripts/sync-aar.sh`)

`dabula-android` встраивает Go-движок Dabula / Nebula (`app/libs/dabula.aar`), собираемый из сопутствующего репозитория `nikgrebnev/nebula` (ветка `dabula/v1.12`):

```sh
git clone -b dabula/v1.12 https://github.com/nikgrebnev/nebula.git ../nebula-upstream-work
./scripts/sync-aar.sh
```

Если копия Nebula расположена в другом каталоге, передайте `NEBULA_DIR`:

```sh
NEBULA_DIR=/path/to/nebula ./scripts/sync-aar.sh
```

### Что выполняют `scripts/sync-aar.sh` и `mobile/build-aar.sh`

1. Запускают `../nebula-upstream-work/mobile/build-aar.sh --out app/libs/dabula.aar`.
2. Копируют исходники Go во временный каталог без `.git`, чтобы `gomobile` не записывал локальные пути рабочего пространства в `BuildInfo`.
3. Выполняют `gomobile bind` с параметрами:
   - `-trimpath -ldflags="-s -w"` (воспроизводимый очищенный бинарник без локальных путей)
   - `-target=android/arm64` (`arm64-v8a`)
   - `-androidapi=26` (Android 8.0+)
   - `-javapkg=org.dabula.vpn.core`

---

## 3. Запуск тестов и сборка Debug / Release APK

Все задачи Gradle запускаются из корня репозитория `dabula-android`:

```sh
# Unit-тесты + Debug APK + Release APK
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

Также можно запустить Android Lint:

```sh
./gradlew lintDebug
```

- **Debug APK:** `app/build/outputs/apk/debug/app-debug.apk` (задача `copyDebugApk` также автоматически копирует его в **`dabula.apk`** в корне репозитория).
- **Release APK:** `app/build/outputs/apk/release/app-release.apk` (с включённой минификацией R8 `isMinifyEnabled = true` и сжатием ресурсов `isShrinkResources = true`).

---

## 4. Настройка подписи релиза (`local.properties`)

`app/build.gradle.kts` считывает параметры релизной подписи сначала из **игнорируемого git файла `local.properties`**, а при его отсутствии — из переменных окружения:

```properties
DABULA_KEYSTORE_PATH=/path/to/release.jks
DABULA_KEYSTORE_PASSWORD=your-store-password
DABULA_KEY_ALIAS=dabula
DABULA_KEY_PASSWORD=your-key-password
```

> [!CAUTION]
> **Никогда не коммитьте** хранилища ключей, пароли или `local.properties` в git. Учтите также, что встроенный механизм самообновления (`UpdateChecker.verifyApkSigningCerts`) привязывает будущие обновления к сертификату подписи установленного APK — всегда подписывайте официальные релизы одним и тем же релизным ключом.

Если свойства подписи не заданы, `./gradlew :app:assembleRelease` всё равно соберёт неподписанный release APK.

---

## 5. Проверка отсутствия Play Services / MLKit / Firebase

Dabula VPN гарантирует отсутствие проприетарных SDK Google или телеметрии:

1. **Зависимости (`app/build.gradle.kts`):** только AndroidX (`core-ktx`, `appcompat`, `material`, `constraintlayout`, `fragment-ktx`, `recyclerview`, `lifecycle-runtime-ktx`, `webkit`, `security-crypto`), CameraX (`camera-core`, `camera-camera2`, `camera-lifecycle`, `camera-view`), `com.google.zxing:core` (декодирование QR на чистой Java), `kotlinx-coroutines-android` и `app/libs/dabula.aar`.
2. **Проверка разрешённого графа зависимостей:**

   ```sh
   ./gradlew :app:dependencies --configuration releaseRuntimeClasspath \
     | grep -iE "play-services|gms|firebase|mlkit|crashlytics|analytics" || echo "Clean: zero Play Services / Firebase / MLKit"
   ```

3. **Проверки манифеста и сети (`app/src/main/AndroidManifest.xml`):**
   - `android:allowBackup="false"`
   - `android:usesCleartextTraffic="false"` с `network_security_config.xml`, разрешающим только loopback `127.0.0.1`.
   - Никаких метаданных или разрешений `com.google.android.gms.*`.
