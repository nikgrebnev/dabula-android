**[English](README.md)** | **Русский** | **[Портал документации](https://nikgrebnev.github.io/dabula-android/?lang=ru)** | **[Конструктор QR и маршрутов](https://nikgrebnev.github.io/dabula-android/constructor/?lang=ru)** | **[Для LLM (`llms.txt`)](llms.txt)** | **[Dabula Core](https://github.com/nikgrebnev/dabula)**

# Dabula VPN for Android

**Dabula VPN for Android** (`org.dabula.vpn`) — это open-source Material 3 Android VPN-клиент без телеметрии, работающий на базе Go-движка **Dabula / Nebula** (`app/libs/dabula.aar`, собираемого из [nikgrebnev/nebula (`dabula/v1.12`)](https://github.com/nikgrebnev/nebula/tree/dabula/v1.12) / [Dabula Core](https://github.com/nikgrebnev/dabula)). Приложение работает на **Android 8.0+ (API 26)** для **ARM64 (`arm64-v8a`)** при **нулевом использовании Google Play Services, MLKit и Firebase**, предоставляя мультисетевой muxing, живую маршрутизацию отдельных приложений на свои выходы, split-horizon DNS `*.mesh`, синхронизацию с Control Plane с подписью Ed25519 и криптографически проверяемое самообновление в одном автономном APK.

---

## Ключевые возможности

- **Ноль проприетарных SDK и шифрование в Android Keystore:** только AndroidX + CameraX + ZXing (`com.google.zxing:core`) — без Google Play Services, MLKit, Firebase и аналитики. Все профили, ключи и токены синхронизации хранятся исключительно в `EncryptedSharedPreferences` на базе Android Keystore (`android:allowBackup="false"`, `FLAG_SECURE` при импорте QR).
- **Мультисетевой Mesh Mux (до 8 сетей):** одновременная работа до **8 сетей Nebula** (`MultiNode`) через один TUN-интерфейс Android `VpnService` (`100.64.250.2`), переключение основной сети в 1 нажатие, выбор физического канала при роуминге и отказоустойчивость по каждой сети.
- **Разделение по приложениям и живые выходы (API 26+ / 29+):** глобальные режимы **Все приложения**, **Все, кроме выбранных** и **Только выбранные** (Whitelist) на Android 8.0+, а также живые правила выбора сети и выходного узла для каждого приложения через UID-маршрутизацию `ConnectivityManager` (`Node.setAppRoutes` / `Node.setAppExitRules`) на **Android 10+ (API 29+)** без переподключения туннеля. Пакет `org.dabula.vpn` всегда исключён из захвата TUN.
- **Переключение выходов в 1 касание, телеметрия релеев и Группы выходов:** выберите **`Авто (быстрейший)`**, закрепите конкретный шлюз или ограничьте failover через **Группы выходов** (и синхронизированные пресеты сети), наблюдая пути `Напрямую` / `через <relay>`, RTT (`мс`) и потери пакетов (`%`).
- **Локальный Mesh DNS (`100.64.250.53`) и доменные маршруты:** встроенный split-horizon Mesh DNS перехватывает запросы на порт 53 внутри TUN, локально разрешает `*.mesh` и применяет синхронизированные и локальные правила доменов (`Напрямую`, `Группа выходов`, `IP выхода`) без утечек DNS.
- **Мгновенный импорт `dabula1:` QR и `dabula://`:** сканируйте QR-коды `dabula1:` офлайн через CameraX/ZXing (или выберите скриншот из галереи), открывайте deep-link ссылки `dabula://import?p=...` / `dabula://enroll?p=...` или отправляйте текст через Android Share (`ACTION_SEND`). Умное сопоставление по SHA-256 отпечатку Root CA / Issuer обновляет существующую сеть на месте с сохранением правил для приложений и доменов.
- **Живая синхронизация с Control Plane и автообновление сертификатов:** загружает подписанные Ed25519 бандлы топологии, защищает обновления **45-секундным Dead Man's Switch** с автооткатом при потере связи, поддерживает опциональное ручное подтверждение и незаметно продлевает Sub-CA сертификаты телефона внутри mesh (`onCertRenewed`).
- **Тест нагрузки выходов на базе gVisor и статистика трафика:** проверяйте скорость одного выхода, всех выходов или 30-секундный стресс-тест прямо через встроенный стек gVisor с проверкой внешнего IP (`check_ip`), а также просматривайте графики SQLite (`1м` / `15м` / `1ч` онлайн; `24ч` / `7д` / `30д` история; топ-15 приложений).
- **Карта сети и панель VPN в loopback-изолированном WebView:** открывайте живой граф сети (`http://127.0.0.1:4280/map`) и `vpn_panel` (`http://127.0.0.1:4288`) в `WebToolActivity`, строго ограниченном адресом `127.0.0.1` через `LoopbackUrlValidator` и `network_security_config.xml`.
- **Переключатель языка в приложении (`Системный / English / Русский`) и плитка Quick Settings:** меняйте язык сразу для нативных экранов и встроенных WebView (`?lang=en` / `?lang=ru`), а также управляйте туннелем и смотрите активный выход (`Вкл (<выход>)` на API 29+) из шторки быстрых настроек.
- **Проверяемое самообновление через GitHub Releases:** проверяет релизы `nikgrebnev/dabula-android` строго по HTTPS и требует совпадения **контрольной суммы SHA-256**, **защиты от отката `longVersionCode`**, **сертификата подписи APK** и **ID пакета `org.dabula.vpn`** перед запуском установщика Android.

---

## Визуальный обзор

| Главный экран и выбор выходов | Маршруты для приложений и свои выходы |
| --- | --- |
| [![Главный экран со списком активных выходов](docs/assets/android-home-ru.png)](docs/ru/quickstart.md) | [![Поприложенческая маршрутизация и выбор выходов](docs/assets/android-apps-ru.png)](docs/ru/routing-and-dns.md) |
| **Синхронизация с Control Plane и диагностика** | **Конструктор QR и маршрутов (офлайн веб-инструмент)** |
| [![Вкладка Ещё с синхронизацией Control Plane](docs/assets/android-more-sync-ru.png)](docs/ru/tools-and-sync.md) | [![Интерактивный конструктор провижининга и QR для Android](docs/assets/constructor-ru.png)](docs/ru/constructor.md) |

---

## Быстрая установка и подключение за 3 шага

Скачайте свежий подписанный APK и файл `SHA256SUMS` на странице **[GitHub Releases](https://github.com/nikgrebnev/dabula-android/releases/latest)**:

```sh
# Опционально: проверьте целостность APK перед установкой
sha256sum -c SHA256SUMS --ignore-missing
```

1. **Установите APK** на Android 8.0+ (`arm64-v8a`), разрешив установку из неизвестных источников при запросе (дальнейшие обновления проверяются и ставятся внутри **Ещё → Обновление приложения**).
2. **Импортируйте профиль `dabula1:`** из `vpn_panel` (**Phones**) или **[Конструктора QR и маршрутов](https://nikgrebnev.github.io/dabula-android/constructor/?lang=ru)**:
   - Нажмите **Сканировать QR** (или **Выбрать фото** из галереи),
   - Перейдите по ссылке `dabula://import?p=dabula1:...`, либо
   - Отправьте/вставьте токен `dabula1:...` через Android Share (`ACTION_SEND`).
3. **Нажмите Подключить** на вкладке **Главная**, подтвердите системный запрос `VpnService` и выберите **`Авто (быстрейший)`** или закрепите нужный выходной узел (`eu-fi-1`, `de-fra-1`, `us-nyc-1`).

Подробную пошаговую инструкцию (включая настройку Sub-CA `phone_vpn:` и `isolated_exit_cidrs`) смотрите в руководстве **[Быстрый старт](docs/ru/quickstart.md)**.

---

## Карта документации

### Руководства пользователя и администратора (`docs/ru/`)

| Руководство | Содержание |
| --- | --- |
| [Быстрый старт](docs/ru/quickstart.md) | Требования, проверка и установка APK, 3 способа импорта QR/ссылки, переключение выходов, выбор языка, тест нагрузки выходов, плитка Quick Settings. |
| [Провижининг и безопасность](docs/ru/provisioning.md) | Офлайн Sub-CA (`nebula-cert sign-subca`), YAML `phone_vpn:`, `isolated_exit_cidrs` + `exit_nat_only`, форматы `dabula1:`/`dabula://`, умная замена по CA, отзыв. |
| [Маршрутизация, мультисетевой Mux и Mesh DNS](docs/ru/routing-and-dns.md) | До 8 параллельных сетей, выходы `Авто`/вручную и Группы выходов, split-режимы приложений, живые выходы на API 29+, DNS `100.64.250.53` (`*.mesh`) и правила доменов. |
| [Диагностика, встроенные инструменты и Live Sync](docs/ru/tools-and-sync.md) | Статистика SQLite, тест нагрузки выходов gVisor, loopback Карта сети (`127.0.0.1:4280/map`) и Web Panel (`:4288`), живые логи, Ed25519-синхронизация + Dead Man's Switch, самообновление. |
| [Интерактивный конструктор QR и маршрутов](docs/ru/constructor.md) | Автономный браузерный конструктор ([`docs/constructor/index.html`](docs/constructor/index.html)) без бэкенда для генерации QR `dabula1:`, ссылок `dabula://`, YAML `phone_vpn:` и команд Sub-CA. |
| [Сборка из исходников](docs/ru/building.md) | Сборка `app/libs/dabula.aar` через `./scripts/sync-aar.sh` (`gomobile bind -trimpath`), тесты, Android Lint, релизная подпись и проверка отсутствия Play Services. |
| [Устранение неполадок](docs/ru/troubleshooting.md) | Решение конфликта Always-On «Блокировать подключения без VPN», настройки батареи Doze, отличия API 26–28 и 29+, отключение Private DNS для `*.mesh`, откаты синхронизации. |

### Интерактивные инструменты и машиночитаемые спецификации (для LLM)

| Ресурс | Назначение |
| --- | --- |
| [`docs/constructor/index.html`](docs/constructor/index.html) | Автономный офлайн/онлайн **[Конструктор QR и маршрутов](https://nikgrebnev.github.io/dabula-android/constructor/?lang=ru)** |
| [`llms.txt`](llms.txt) | Краткий индекс `llmstxt.org` со ссылками на документацию Android и ядра Dabula |
| [`llms-full.txt`](llms-full.txt) | Единый файл полной документации в Markdown для LLM и AI-агентов |
| [`docs/llm/android-deployment.ru.md`](docs/llm/android-deployment.ru.md) | Детерминированный playbook развёртывания и провижининга Android для AI-агентов ([English](docs/llm/android-deployment.md)) |
| [`docs/llm/provisioning-schema.json`](docs/llm/provisioning-schema.json) | JSON Schema Draft 2020-12 для `Dabula1Payload`, `MultiNodeConfig`, `DomainRouteRule`, `AppExitRule` и `PhoneVpnServerConfig` |
| [Документация Dabula Core](https://nikgrebnev.github.io/dabula/?lang=ru) | Серверный кластер, Control Plane, `exit_nat`, `phone_vpn` и транспортная документация ([`nikgrebnev/dabula`](https://github.com/nikgrebnev/dabula)) |

---

## Требования и сборка из исходников

- **Среда выполнения:** Android 8.0+ (API 26), `arm64-v8a`; выбор индивидуального выхода для приложений и отображение активного выхода на плитке Quick Settings требуют Android 10+ (API 29).
- **Инструменты сборки:** JDK 17+ (проверено на Zulu JDK 21), Android SDK (Compile/Target SDK 35, Min SDK 26), а также Go 1.24+, `gomobile` и Android NDK при пересборке `app/libs/dabula.aar`.

```sh
# 1. Опционально: пересоберите воспроизводимое Go-ядро (-trimpath) из nikgrebnev/nebula
git clone -b dabula/v1.12 https://github.com/nikgrebnev/nebula.git ../nebula-upstream-work
./scripts/sync-aar.sh

# 2. Запустите unit-тесты, Android Lint и соберите Debug / Release APK
./gradlew :app:testDebugUnitTest lintDebug :app:assembleDebug :app:assembleRelease
```

Параметры релизной подписи (`DABULA_KEYSTORE_PATH`, `DABULA_KEYSTORE_PASSWORD`, `DABULA_KEY_ALIAS`, `DABULA_KEY_PASSWORD`) считываются из игнорируемого git файла `local.properties` или переменных окружения. Подробности — в **[Сборке из исходников](docs/ru/building.md)**.

---

## Безопасность и лицензия

- **Строгая loopback-изоляция и локальные ключи:** открытый HTTP-трафик глобально отключён (`android:usesCleartextTraffic="false"`), `http://127.0.0.1` разрешён исключительно для локальной диагностики; все ключи и профили зашифрованы на устройстве в Android Keystore.
- **Лицензия:** открытый исходный код под [лицензией LICENSE](LICENSE) со встроенным Go-ядром Dabula / Nebula ([nikgrebnev/dabula](https://github.com/nikgrebnev/dabula), наследие Slack Nebula под лицензией MIT с использованием gVisor netstack).
