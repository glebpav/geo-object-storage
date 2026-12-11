<h1 align="center">Геораспределённое объектное хранилище</h1>

<p align="center">
  Дипломный проект по адаптивному хранению файлов в трёх регионах.<br>
  Java SDK выбирает регион для быстрой загрузки, а математическая модель решает, где хранить копии и когда их сжимать.
</p>

<p align="center">
  <img alt="Java 25" src="https://img.shields.io/badge/Java-25-B94F2A?style=flat-square">
  <img alt="Spring Boot" src="https://img.shields.io/badge/Spring%20Boot-44752E?style=flat-square&amp;logo=springboot&amp;logoColor=white">
  <img alt="Apache Kafka" src="https://img.shields.io/badge/Apache%20Kafka-343A46?style=flat-square&amp;logo=apachekafka&amp;logoColor=white">
  <img alt="PostgreSQL" src="https://img.shields.io/badge/PostgreSQL-37698B?style=flat-square&amp;logo=postgresql&amp;logoColor=white">
  <img alt="SeaweedFS с API S3" src="https://img.shields.io/badge/SeaweedFS-S3-38796D?style=flat-square">
  <br>
  <img alt="React" src="https://img.shields.io/badge/React-14657C?style=flat-square&amp;logo=react&amp;logoColor=white">
  <img alt="TypeScript" src="https://img.shields.io/badge/TypeScript-3178C6?style=flat-square&amp;logo=typescript&amp;logoColor=white">
  <img alt="Gradle Kotlin DSL" src="https://img.shields.io/badge/Gradle-Kotlin%20DSL-31545B?style=flat-square&amp;logo=gradle&amp;logoColor=white">
  <img alt="Docker Compose" src="https://img.shields.io/badge/Docker%20Compose-246FA6?style=flat-square&amp;logo=docker&amp;logoColor=white">
</p>

## Как файл проходит через систему

1. **Загрузка.** SDK оценивает задержку и скорость передачи до регионов A, B и C. Клиент получает подтверждение, когда регион записал файл в S3, а основной каталог зарегистрировал первую копию.
2. **Размещение.** Сервис политики учитывает класс хранения, спрос и минимальное число копий. Региональные сервисы получают команды через Kafka и передают байты напрямую между хранилищами.
3. **Чтение.** SDK находит доступную копию и возвращает исходные байты, даже если она сжата. Для скачивания в обычном браузере можно выдать временную ссылку.

[![Топология A, B и C. В регионе B два экземпляра сервиса используют общий каталог PostgreSQL и одно хранилище S3.](docs/diagrams/топология-трёх-регионов.svg)](docs/diagrams/топология-трёх-регионов.svg)

## Консоль управления

В карточке объекта видны текущая редакция, класс хранения и регионы с готовыми копиями. Здесь можно сменить класс и проследить, как система выполняет новый план.

[![Карточка объекта reports/acceptance.bin с двумя готовыми копиями GZIP в регионах A и B](docs/diagrams/консоль-размещения.png)](docs/diagrams/консоль-размещения.png)

## Быстрый запуск

Для запуска нужны Docker с Compose, JDK 25 и OpenSSL. Обе команды выполняются из корня репозитория.

```sh
./deploy/compose/configure.sh
docker compose -f deploy/compose/compose.yaml -f deploy/compose/compose.demo.yaml up -d --build --wait
```

Откройте [консоль на localhost:18448](https://localhost:18448). Пользователь — `admin`, пароль лежит в `deploy/compose/.local/admin-password`, сертификат стенда — в `deploy/compose/.local/tls.pem`. [Пример загрузки и скачивания через SDK](libraries/storage-client-sdk/README.md)

## Что лежит в репозитории

| Каталог | Содержимое |
| --- | --- |
| [`apps/`](apps/) | Сервисы управления, хранения, политики и идентификации, а также веб-консоль |
| [`libraries/`](libraries/) | Java SDK и расчётное ядро математической модели |
| [`deploy/compose/`](deploy/compose/README.md) | Топология стенда, настройки запуска и сквозные проверки |
| [`docs/`](docs/README.md) | [Архитектурные решения](docs/adr/README.md), [схемы](docs/diagrams/) и [результаты экспериментов](docs/experiments/README.md) |
