# Геораспределённое объектное хранилище

Репозиторий дипломного проекта по адаптивному размещению, репликации и сжатию объектов.

- [Приложения](apps/) и [библиотеки](libraries/) — исходный код.
- [Запуск стенда и адреса](deploy/compose/README.md) · [Воспроизводимые эксперименты](docs/experiments/README.md).
- [Спецификации реализации](docs/implementation/README.md) и [поэтапный план разработки](docs/implementation/plan.md) — сценарии семи модулей, контракты, схемы PostgreSQL и критерии приёмки по ADR 001–022.
- [Документация проекта](docs/README.md) — контекст диплома, сценарии загрузки и чтения, сверка с материалами семестров.
- [Русско-английский словарь архитектуры](docs/терминология.md) — имена компонентов для схем и текста диплома.
- [Реестр архитектурных решений](docs/adr/README.md) — согласованные решения и открытые вопросы. Новые решения и уточнения ведём в `docs/adr/`.

## Структура и сборка

Репозиторий объединяет консоль и четыре сервиса в `apps/`, а расчётное ядро и Java SDK — в `libraries/`. Для JVM-модулей используются общий Gradle Wrapper и корневой `settings.gradle.kts`, для каждого модуля — собственный `build.gradle.kts`. У каждого приложения свой Dockerfile. Стенд запускается через Docker Compose. [Целевое дерево и переход с Maven](docs/adr/020-структура-проекта.md)

## Модуль принятия решений

[policy-engine](libraries/policy-engine/) — расчётное ядро на Java 21 из [прототипа 8-го семестра](https://github.com/glebpav/geo-object-storage-optimizer/tree/a2d07b8). Вызов `ScenarioCalculationService.create().calculate(scenario)` проверяет сценарий, рассчитывает рекомендуемые состояния и правила для классов объектов и сравнивает стоимость с базовыми стратегиями. Для живого объекта `CalculateRevisionPolicyUseCase` получает снимок текущей редакции из основного каталога. При дефиците модель выбирает регионы для обязательных копий и указывает проверенное исходное представление. Сценарный API сохранён для сравнения стратегий.

Для сборки установите JDK 25. Из корня выполните `./gradlew :libraries:policy-engine:build` (Windows — `gradlew.bat :libraries:policy-engine:build`). Wrapper загружает Gradle 9.7.1. Библиотека сохраняет совместимость байткода с Java 21.

## Запуск прототипа

Из корня проекта выполните:

```sh
./deploy/compose/configure.sh
docker compose -f deploy/compose/compose.yaml -f deploy/compose/compose.demo.yaml up -d --build --wait
```

На полном стенде консоль доступна по адресу [https://localhost:18448](https://localhost:18448). Доверенный сертификат
находится в `deploy/compose/.local/tls.pem`. Войдите под пользователем `admin` с паролем из локального файла
`deploy/compose/.local/admin-password`. Создать бакет, назначить права и выбрать класс объекта можно в консоли.
Загрузку и скачивание выполняет [Java SDK с примером PUT и GET](libraries/storage-client-sdk/README.md). Для сквозной демонстрации через
браузер и SDK см. [сценарий размещения](apps/admin-console/e2e/placement.mjs).

```sh
./gradlew build
npm ci --prefix apps/admin-console
npm run build --prefix apps/admin-console
```

Spring-приложения используют Java 25. Локальный Docker нужен интеграционным тестам PostgreSQL.
Проверки физического хранилища, барьеров, multipart и отказов имеют отдельные команды в документации стенда.

## Работа с репозиторием

Стек разработки, правила слоёв, стиль Java и React и проверки перед завершением задачи описаны в [AGENTS.md](AGENTS.md). Заголовки и описания коммитов пишем на английском языке.
