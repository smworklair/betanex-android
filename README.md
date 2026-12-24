# betanex-android

Компактный нативный Android-клиент для бэкенда [betaNEX](https://gitlab.com/Smworkspace/betaNEX) (`cmd/nexd`, Go + PostgreSQL + двойная запись).

![Живые скриншоты betanex-android на Android 36](docs/screenshots.png)

## Быстрый просмотр (без запуска сервера)
1. Скачайте готовый APK из раздела [**Releases**](https://github.com/smworklair/betanex-android/releases) (или соберите `./gradlew assembleDebug`).
2. Нажмите **«Открыть демо без сервера (Room)»** — сразу откроются счета, проводки (`Дт = Кт`) и переключатель **«Онлайн / Офлайн»**, чтобы проверить сохранение операций в очередь Room (`PENDING`) и безопасную повторную отправку с тем же `Idempotency-Key`.
3. Для подключения к реальному `cmd/nexd` используйте форму входа ниже (`POST /api/v1/auth/login` с `httpOnly`-cookie `nex_session`).

## Стек
- **Kotlin 2.3**, **Jetpack Compose**, **Material 3**
- **MVI** (`FinanceState` / `FinanceIntent` / `FinanceEffect` + `StateFlow` / `Channel`)
- **Coroutines & Flow**, **Clean Architecture** (`domain` / `data` / `ui`)
- **Retrofit + OkHttp + Kotlinx Serialization** (`auth/login`, `finance/accounts`, `finance/entries`, RFC 9457, `InMemoryCookieJar`, `DynamicBaseUrlInterceptor`)
- **Room (SQLite)** — локальный кэш счетов и персистентная очередь `OutboxEntity`
- **Koin** — DI (`AppModule.kt`)
- **TransferOutbox** — очередь переводов с `Idempotency-Key` (`PENDING` → безопасный повтор без двойного списания)
- **JUnit 4 + MockWebServer + `kotlinx-coroutines-test`** (8 тестов) + GitHub Actions & GitLab CI

## Запуск тестов и сборка
```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
```
