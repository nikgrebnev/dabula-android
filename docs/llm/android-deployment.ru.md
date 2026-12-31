# Dabula VPN for Android — Руководство для LLM и AI-агентов

> Детерминированный справочник без догадок для AI-агентов разработки и эксплуатации, подключающих Android-устройства к кластеру Dabula / Nebula или собирающих `dabula-android` (`org.dabula.vpn`) из исходников. Каждая константа, endpoint, схема JSON и инвариант проверены по исходному коду `dabula-android` и ядру Dabula Go (`mobile/`, `phone_profile.go`, `phone_issuer.go`, `phone_vpn_config.go`, `controlplane/`).

---

## 1. Индексы, схемы и артефакты

### Репозитории и портал документации
- **Репозиторий Android-клиента:** `https://github.com/nikgrebnev/dabula-android` (ветка `main`)
- **Последний подписанный APK:** `https://github.com/nikgrebnev/dabula-android/releases/latest`
- **Портал документации:** `https://nikgrebnev.github.io/dabula-android/`
- **Конструктор QR и deep-link:** `https://nikgrebnev.github.io/dabula-android/constructor/`
- **Репозиторий ядра Dabula:** `https://github.com/nikgrebnev/dabula` (ветка `main`; зеркало `https://github.com/nikgrebnev/nebula`, ветка `dabula/v1.12`)
- **LLM-индекс ядра Dabula:** `https://raw.githubusercontent.com/nikgrebnev/dabula/main/llms.txt`

### Машиночитаемые индексы и JSON-схемы Android
| Артефакт | Raw GitHub URL | GitHub Pages URL | Назначение |
| --- | --- | --- | --- |
| Компактный индекс (`llms.txt`) | `https://raw.githubusercontent.com/nikgrebnev/dabula-android/main/llms.txt` | `https://nikgrebnev.github.io/dabula-android/llms.txt` | Индекс `llmstxt.org` со ссылками на все EN/RU/LLM-доки, схему, конструктор и ядро Dabula. |
| Полный бандл (`llms-full.txt`) | `https://raw.githubusercontent.com/nikgrebnev/dabula-android/main/llms-full.txt` | `https://nikgrebnev.github.io/dabula-android/llms-full.txt` | Единый файл, объединяющий `llms.txt`, этот документ и все файлы `docs/en/*.md`. |
| JSON-схема (`provisioning-schema.json`) | `https://raw.githubusercontent.com/nikgrebnev/dabula-android/main/docs/llm/provisioning-schema.json` | `https://nikgrebnev.github.io/dabula-android/llm/provisioning-schema.json` | JSON Schema Draft 2020-12 для `Dabula1Payload`, `MultiNodeConfig`, `DomainRouteRule`, `AppExitRule` и `PhoneVpnServerConfig`. |
| Гайд для агентов (EN) | `https://raw.githubusercontent.com/nikgrebnev/dabula-android/main/docs/llm/android-deployment.md` | `https://nikgrebnev.github.io/dabula-android/#/llm/android-deployment` | Англоязычный детерминированный runbook. |
| Гайд для агентов (RU) | `https://raw.githubusercontent.com/nikgrebnev/dabula-android/main/docs/llm/android-deployment.ru.md` | `https://nikgrebnev.github.io/dabula-android/#/llm/android-deployment.ru` | Русскоязычное зеркало runbook. |

---

## 2. Жёсткие инварианты Android и провижининга (НЕ нарушать)

1. **Максимум 8 одновременных сетей:** `MultiNodeConfigBuilder.MAX_ACTIVE_NETWORKS = 8` (синхронно с `maxMuxNetworks = 8` в `mobile/mux.go`). Включённые сети сверх 8 отбрасываются; все активные сети делят один `VpnService` TUN-интерфейс (`100.64.250.2/32`, IPv6 sinkhole `fd00:dab0::2/128`, MTU `1280`).
2. **Минимальные версии Android и ограничения по API:**
   - **Android 8.0 (API 26, `minSdk = 26`)** — минимум для работы приложения и split-tunneling (`SplitMode.ALL`, `EXCLUDE_SELECTED`, `INCLUDE_ONLY`).
   - **Android 10 (API 29)** обязателен для **поприложенческой маршрутизации по exit-нодам** (`ConnectivityManager.getConnectionOwnerUid` + `Node.setAppExitRules` / `MultiNode.setAppRoutes`) и для **подзаголовка плитки Quick Settings** (`DabulaTileService`). На API 26–28 `resolveConnectionUID` возвращает `-1`.
3. **Обязательное исключение `org.dabula.vpn` из TUN:** `SplitTunnelConfig.plan()` и `DabulaVpnService` **всегда** исключают `org.dabula.vpn` из TUN (через `disallowedPackages` в режимах `ALL`/`EXCLUDE_SELECTED` и фильтрацию `allowedPackages` в `INCLUDE_ONLY` с fallback). Внешние UDP-сокеты защищаются вызовом `VpnService.protect(fd)` через `PlatformCallback.protectSocket`.
4. **Конфликт Always-On VPN «Блокировать подключения без VPN»:** При использовании `SplitMode.EXCLUDE_SELECTED` (или `INCLUDE_ONLY` / прямых исключений приложений) системный переключатель Android **«Блокировать подключения без VPN» (Block connections without VPN)** ДОЛЖЕН быть **ВЫКЛЮЧЕН**. Иначе Android блокирует трафик исключённых приложений, идущий в обход TUN.
5. **Локальный Mesh DNS и системный Private DNS (DoT):** При включении Mesh DNS адрес DNS в TUN устанавливается на `100.64.250.53` (`SplitTunnelConfig.MESH_DNS_SERVER_IP`) вместо `1.1.1.1` / `8.8.8.8`. Если в Android включён системный **Private DNS (DoT)** с внешним хостом, система отправляет DNS по TCP/853 мимо `100.64.250.53` и домены `*.mesh` не резолвятся. Отключите Private DNS на устройстве при использовании `*.mesh`.
6. **Строго loopback-режим `WebToolActivity` (`WebView`):** `WebToolActivity`, `LoopbackUrlValidator` и `network_security_config.xml` (`usesCleartextTraffic="false"` глобально) разрешают **только** `http://127.0.0.1:<port>` для базовых портов `4280` (`/map`) и `4288` (`vpn_panel`) плюс активных loopback-портов сетей из `MultiNodeStatus`. Любые не-loopback хосты, `https://`, userinfo и внешние подресурсы блокируются (`403 Forbidden`).
7. **Ноль Google Play Services / Firebase / MLKit и строгий самообновлятор:**
   - Сканер QR работает локально через CameraX + ZXing (`com.google.zxing:core`) без Google Play Services, Firebase и MLKit.
   - `UpdateChecker` запрашивает `https://api.github.com/repos/nikgrebnev/dabula-android/releases/latest` и проверяет: только HTTPS (включая до 5 редиректов), обязательный SHA-256 чексуммы релиза, защиту от отката (`candidateCode > installedCode` по `longVersionCode`) и совпадение **SHA-256 подписи сертификата** с установленным APK (`verifyApkSigningCerts`).
8. **Изоляция телефонов на сервере (best practice):** Всегда сочетайте `phone_vpn:` с:
   - Ограниченным **Sub-CA** (`nebula-cert sign-subca`) строго на CIDR пула телефонов (с хранением `ca.key` офлайн).
   - **`isolated_exit_cidrs`** на CIDR пула телефонов, чтобы телефоны не имели прямого доступа к произвольным узлам mesh.
   - **`firewall.inbound[].exit_nat_only: true`** на exit-шлюзах, чтобы трафик телефонов шёл только через `exit_nat` в интернет без доступа к локальной сети exit-ноды.
9. **Формат `dabula1:` — бинарный TLV, НЕ JSON:** Строка `dabula1:...` содержит префикс `dabula1:`, unpadded `base64url` и поток **raw DEFLATE (RFC 1951)** поверх бинарного TLV (теги `0x01`–`0x0B`, максимум 64 КиБ после распаковки и 128 КиБ в закодированном виде). **Не** кодируйте JSON напрямую в `dabula1:`. Генерируйте профили через `POST /api/phones/issue` или `EncodePhoneProfileQR`, а безопасно читайте метаданные через `Mobile.inspectQR(qr)`.

---

## 3. Детерминированные рецепты провижининга и сборки

Все примеры используют синтетические адреса RFC 5737 / RFC 1918 (`10.100.0.0/24`, `198.51.100.10`, `203.0.113.21`, `cp.example.com`). Замените их на адреса целевого кластера.

### Рецепт A — Серверный Sub-CA + `phone_vpn` -> выпуск QR / `dabula://` для Android

1. **Сгенерируйте офлайн Root CA и ограниченный Phone Sub-CA (`nebula-cert`):**
   ```sh
   mkdir -p pki && cd pki
   nebula-cert ca -name "example-mesh Root CA" -duration 43800h -out-crt ca.crt -out-key ca.key

   nebula-cert sign-subca \
     -ca-crt ca.crt -ca-key ca.key \
     -name "phone-subca" \
     -networks "10.100.0.128/26" \
     -unsafe-networks "0.0.0.0/0" \
     -groups "phones,exit-guests" \
     -duration 17520h \
     -out-crt phone-subca.crt -out-key phone-subca.key

   cat ca.crt phone-subca.crt > ca-bundle.crt

   nebula-cert sign -ca-crt ca.crt -ca-key ca.key \
     -name "issuer-node" -ip "10.100.0.11/24" -groups "phone-admins,mesh" \
     -out-crt issuer-node.crt -out-key issuer-node.key
   chmod 0600 *.key
   # Уберите ca.key в офлайн-хранилище; на ноду скопируйте ca.crt, ca-bundle.crt, phone-subca.{crt,key}, issuer-node.{crt,key}
   ```

2. **Настройте `phone_vpn:` и изоляцию на ноде-эмитенте (`/etc/nebula/config.yml`):**
   ```yaml
   pki:
     ca: /etc/nebula/ca-bundle.crt
     cert: /etc/nebula/issuer-node.crt
     key: /etc/nebula/issuer-node.key

   static_host_map:
     "10.100.0.1": ["198.51.100.10:4242"]

   lighthouse:
     am_lighthouse: false
     interval: 60
     hosts: ["10.100.0.1"]
     link_report_interval: 15s

   isolated_exit_cidrs:
     - "10.100.0.128/26"

   phone_vpn:
     enabled: true
     state_file: /var/lib/dabula/phones.json
     issuer_cert: /etc/nebula/phone-subca.crt
     issuer_key: /etc/nebula/phone-subca.key
     root_ca_cert: /etc/nebula/ca.crt
     pool_cidr: "10.100.0.128/26"
     default_ttl: 8760h
     admin_groups: ["phone-admins"]
     exits: ["10.100.0.21", "10.100.0.22"]

   vpn_panel:
     enabled: true
     listen: 127.0.0.1:4288
     state_dir: /var/run/nebula-vpn-panel

   status:
     listen: 127.0.0.1:4280
   ```
   На каждом exit-шлюзе (`10.100.0.21`, `10.100.0.22`) укажите `ca-bundle.crt` в `pki.ca`, включите `exit_nat` и задайте `exit_nat_only: true` во входящих правилах для группы телефонов:
   ```yaml
   isolated_exit_cidrs:
     - "10.100.0.128/26"
   firewall:
     inbound:
       - proto: any
         port: any
         group: phones
         local_cidr: 0.0.0.0/0
         exit_nat_only: true
   ```

3. **Проверьте конфиг, запустите ноду и вызовите `POST /api/phones/issue`:**
   ```sh
   sudo nebula -test -config /etc/nebula/config.yml
   sudo systemctl restart nebula
   ```
   Выпустите профиль через loopback `vpn_panel` (с заголовком `X-CSRF-Token`):
   ```sh
   CSRF="$(curl -s http://127.0.0.1:4288/api/status | jq -r '.csrfToken')"
   RESP="$(curl -s -X POST http://127.0.0.1:4288/api/phones/issue \
     -H 'Content-Type: application/json' \
     -H "X-CSRF-Token: ${CSRF}" \
     -d '{"name":"pixel-ops","ttlHours":8760}')"
   QR_TOKEN="$(printf '%s' "$RESP" | jq -r '.qrText')"
   printf 'Deep link: dabula://import?p=%s\n' "$QR_TOKEN"
   ```
   - `RESP.phone` содержит запись `PhoneRecord` (`fp`, `ip`, `n`, `ifp`, `ea` и т. д.).
   - `RESP.qrText` — строка `dabula1:...`; `RESP.qrPngDataUrl` — готовый PNG QR-код `data:image/png;base64,...`.

4. **Импорт на Android:**
   - Отсканируйте `RESP.qrPngDataUrl` в `QrScanActivity` (CameraX + ZXing), **или**
   - Откройте ссылку `dabula://import?p=<dabula1:...>` или `dabula://enroll?p=<dabula1:...>` (`DeepLinkParser.parseUri`), **или**
   - Передайте текст через Android Share (`ACTION_SEND`) / диалог вставки.
   - `QrPayloadMatcher` сопоставляет существующие профили по SHA-256 от TLV-тегов `root_ca_cert` (`0x04`) и `issuer_cert` (`0x05`), обновляя сертификат без потери привязок приложений и выбранного exit.

---

### Рецепт B — Флот Android под управлением Control Plane

Используйте для централизованной рассылки `exit_groups`, `domain_routes` и автоматического перевыпуска Sub-CA сертификатов (`auto_renew`).

1. **Опишите `exit_groups`, `domain_routes` и `phone_vpn` в `/etc/dabula/topology.yaml`:**
   ```yaml
   version: 1
   rev: 1

   network:
     name: "example-mesh"
     cidr: "10.100.0.0/24"
     dns_domain: "mesh"
     mobile_mtu: 1280
     cipher: "aes"
     isolated_exit_cidrs: ["10.100.0.128/26"]
     phone_vpn:
       pool_cidr: "10.100.0.128/26"
       admin_groups: ["phone-admins"]
       default_ttl: "8760h"
       state_file: "/var/lib/dabula/phones.json"
       exit_group: "eu-exits"
     control_plane:
       mesh_url: "http://10.100.0.1:4299"
       bootstrap_url: "https://cp.example.com"

   exit_groups:
     eu-exits:
       label: "EU Exit Pool"
       exits: ["de-fra-1"]

   domain_routes:
     - pattern: "*.internal.example.com"
       action: "direct"
     - pattern: "*.egress.example.com"
       exit_group: "eu-exits"
   ```
   Проверьте и примените топологию на узле Control Plane согласно инструкции `nikgrebnev/dabula`.

2. **Настройте Control Plane Sync на Android:**
   - Укажите в настройках сети (`NetworkSyncConfig`):
     - `control_plane_url`: URL Control Plane внутри mesh (например `http://10.100.0.1:4299`, трафик идёт через встроенный gVisor HTTP-мост в `mobile/sync_bridge.go`).
     - `control_plane_public_key`: 32-байтный публичный ключ Ed25519 Control Plane в Base64.
     - `cp_network_id` и `cp_node_id`.
   - При старте туннеля (`DabulaVpnService.configureSyncAndDnsOnStartLocked`) вызывается `MultiNode.configureControlPlaneSync(netId, syncCfgJson)` (`enabled: true`, `auto_apply`, `state_dir`, `qr_payload`, `binary_version`), запуская `SyncAgent` (опрос каждые `60s`, откат Dead Man's Switch `45s`) и `RenewalAgent` (`auto_renew: true`, `renew_before_hours: 336`).

3. **Проверка живой синхронизации и перевыпуска на Android:**
   - **Синхронизация бандла:** при новой ревизии Control Plane срабатывает `PlatformCallback.onConfigSynced` (или `onSyncPendingApproval` при ручном подтверждении) -> `ProfileStore` сохраняет `exit_groups` и `domain_routes` -> `DomainRouteMerger.toCoreJson` применяет правила через `node.updateExitGroups` и `node.setDomainRoutes` без разрыва VPN.
   - **Автообновление сертификата:** при приближении срока истечения (`renew_before_hours`) или `force_rotate` `RenewalAgent` обновляет ключ/сертификат по mesh и вызывает `PlatformCallback.onCertRenewed`, обновляя `dabula1:` в `EncryptedSharedPreferences` (Android Keystore).

---

### Рецепт C — Воспроизводимая сборка из исходников (`dabula.aar` + APK)

**Требования:**
- JDK 17+ (проверено на Zulu JDK 21) и `JAVA_HOME`.
- Android SDK (Compile SDK 35, `minSdk 26`, `arm64-v8a`), `ANDROID_HOME` и `ANDROID_NDK_HOME`.
- Go 1.24+ и `gomobile` (`gomobile init`) — только при пересборке `app/libs/dabula.aar`.

1. **Склонируйте репозитории рядом и соберите `app/libs/dabula.aar`:**
   ```sh
   git clone https://github.com/nikgrebnev/dabula-android.git
   git clone -b dabula/v1.12 https://github.com/nikgrebnev/nebula.git nebula-upstream-work
   cd dabula-android
   ./scripts/sync-aar.sh
   ```
   `scripts/sync-aar.sh` запускает `../nebula-upstream-work/mobile/build-aar.sh --out app/libs/dabula.aar` из временного каталога без `.git` с флагами `gomobile bind -trimpath -ldflags="-s -w" -target=android/arm64 -androidapi=26 -javapkg=org.dabula.vpn.core`, исключая утечку локальных путей в `libgojni.so`.

2. **Запустите unit-тесты и соберите debug APK:**
   ```sh
   ./gradlew :app:testDebugUnitTest :app:assembleDebug
   ```
   (Для lint и release-сборки с ключом подписи `DABULA_KEYSTORE_*`: `./gradlew :app:lintDebug :app:assembleRelease`.)

---

## 4. Матрица проверки и устранения сбоев

| Область / Симптом | Где и как проверять | Причина и точное решение |
| --- | --- | --- |
| **Скорость, внешний IP, путь** | **Ещё -> Load Test** (`LoadTestBottomSheet`): пресеты **Active Exit** (`1 MiB`), **All Exits** (`exits:["all"]`), **Sustained** (`30s`). | Проверьте `external_ip`, `mbps`, `ttfb_ms`, `chunks_ok/failed`, `direct` vs `via <relay>`. Если `external_ip` равен IP провайдера, проверьте `SplitMode` и отключите в Android **«Блокировать подключения без VPN»**. |
| **Карта сети / Web Panel** | **Ещё -> Карта сети** (`http://127.0.0.1:4280/map`) или **Расширенная панель** (`http://127.0.0.1:4288`) в `WebToolActivity`. | Любые не-loopback URL блокируются (`403`) в `LoopbackUrlValidator`. Убедитесь, что VPN запущен и `org.dabula.vpn` исключён из TUN. |
| **Живые логи** | **Ещё -> Логи** (`LogsBottomSheet` / `VpnStateBus`) или `adb logcat -s DabulaVpnService:*`. | Отображают `ProtectSocket`, `ResolveConnectionUID`, события `SyncBridge` и Go-ядра без сторонних трекеров. |
| **Отзыв телефона** | На ноде с `vpn_panel`: `POST /api/phones/revoke` с `{"scope":"phone","target":"<fp>"}` (или `"issuer"` / `"all"`). | Протокол `PhoneSync` распространяет отзыв по mesh и мгновенно разрывает туннель; в Control Plane статус `revoked` становится `true`. |
| **Откат конфигурации Sync** | Проверьте `last_rollback_reason`, `current_rev`, `last_good_rev`, `last_error` в статусе синхронизации. | Dead Man's Switch (окно `45s` в `controlplane/sync_agent.go`) автоматически откатывает конфиг на `last_known_good.yml` при потере связи с Control Plane. Исправьте `topology.yaml` и увеличьте `rev`. |
| **Не резолвятся домены `*.mesh`** | Включите Mesh DNS (`100.64.250.53` в TUN) в настройках. | Выключите системный **Private DNS (DoT)** в Android или проверьте `network.dns_domain` и `mesh_dns.enabled: true` на серверах. |
| **Отказ самообновления** | Вызовите **Проверить обновления** (`UpdateChecker`). | Ошибки `INSECURE_URL`, `MISSING_CHECKSUM`, `CHECKSUM_MISMATCH`, `DOWNGRADE_BLOCKED` (`longVersionCode <= installed`) или `SIGNING_MISMATCH` (другой ключ подписи). При смене ключа подписи переустановите APK вручную через `adb install`. |
