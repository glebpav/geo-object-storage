# Java SDK

Для приложения в этом Gradle-проекте добавьте в его `build.gradle.kts` зависимость `implementation(project(":libraries:storage-client-sdk"))`. Подготовьте доверие к HTTPS-сертификату стенда. Сертификат клиента для локального стенда находится в `deploy/compose/.local/tls.pem`; пример создания отдельного `SSLContext` доступен в [сквозном тесте SDK](../../apps/admin-console/e2e/ConsoleSdkObject.java).

## Загрузить и скачать файл

Создайте бакет в консоли и назначьте сервисному аккаунту права на запись и чтение. Передайте приложению UUID бакета, client ID и путь к секрету. Этот фрагмент рассчитан на JVM с настроенным truststore.

```java
var http = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
var session = OAuthSession.service(
        http,
        URI.create("https://localhost:18447"),
        System.getenv("STORAGE_CLIENT_ID"),
        Files.readString(Path.of(System.getenv("STORAGE_CLIENT_SECRET_FILE"))).strip()
);
var bucket = UUID.fromString(System.getenv("STORAGE_BUCKET_ID"));
try (var storage = new StorageClient(
        URI.create("https://localhost:18443"),
        null,
        http,
        session,
        Duration.ofSeconds(60)
)) {
    var receipt = storage.put(
            bucket,
            "reports/day.csv",
            Path.of("day.csv"),
            "text/csv"
    );
    storage.downloadTo(
            bucket,
            "reports/day.csv",
            Path.of("copy.csv")
    );
}
```

`StorageClient` находится в пакете `io.geostore.sdk`, `OAuthSession` в `io.geostore.sdk.auth`. Один экземпляр можно использовать для нескольких передач. При смене сети вызывайте `networkChanged()`. Для интерактивного пользователя предусмотрен вход через браузер с PKCE и обновление пользовательской сессии. [Контракт SDK](../../docs/implementation/client-sdk.md)

## Повтор и замена

Для восстановления после перезапуска приложения сохраните UUID операции до первого PUT. Передайте его в перегрузку `put` вместе с ожидаемой редакцией. Для создания ключа ожидаемая редакция равна `null`. Для замены возьмите `revisionId()` из подтверждения или `stat`. При потере ответа выясните результат через `status(operationId)`. При конфликте редакций приложение решает, перечитать ли метаданные и начать ли новую операцию. [Повторы загрузки](../../docs/adr/014-повтор-загрузки.md)

Для последовательного чтения откройте `get` в блоке `try-with-resources`. Его поток возвращает исходные байты. Для записи в файл с возможностью докачки используйте `downloadTo`. SDK сверяет представление и контрольную сумму перед публикацией конечного пути. [Большие файлы](../../docs/adr/019-передача-больших-файлов.md)

Сервисный аккаунт с правом выдачи ссылок может вызвать `issueDownloadLink(bucket, key, Duration.ofMinutes(5))`. Поле `url()` содержит ссылку для обычного браузера. Отзыв полномочий автора закрывает уже выданную ссылку. [Временные ссылки](../../docs/adr/017-временные-ссылки.md)
