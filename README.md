# opendal-spring-boot-starter

[![CI](https://github.com/opendal-contrib/opendal-spring-boot-starter/actions/workflows/ci.yml/badge.svg)](https://github.com/opendal-contrib/opendal-spring-boot-starter/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

Spring Boot Starter and Resource integration for [Apache OpenDAL™](https://opendal.apache.org/) (community-supported).

> **Note:** This project is an independent community project developed, released, and maintained by the `opendal-contrib` community outside the Apache Software Foundation (ASF). It is not an Apache Software Foundation release, and it does not include source code from Apache OpenDAL; it integrates with Apache OpenDAL as an external dependency. The Apache OpenDAL PMC does not maintain, audit, endorse, provide user support, or handle security/CVE reports for this project. Apache, Apache OpenDAL, and OpenDAL are trademarks or registered trademarks of The Apache Software Foundation.

## Features

- **Zero-boilerplate Auto-Configuration** (`AutoConfiguration.imports`) for default `Operator` and `AsyncOperator` beans bound to `@ConfigurationProperties(prefix = "opendal")` with full IDE auto-completion metadata.
- **Native Lifecycle Management**: Automatically closes every managed `Operator`, `AsyncOperator`, and optional `AsyncExecutor` on Spring context shutdown to prevent JNI native handle leaks.
- **Built-in Layers & Customizers**: Declaratively configure `RetryLayer`, `TimeoutLayer`, `ConcurrentLimitLayer`, `ThrottleLayer`, `LoggingLayer`, and `MimeGuessLayer`, or attach custom layers via `OpenDALOperatorCustomizer`.
- **Multi-Backend Support**: Register multiple named storage backends under `opendal.operators.*` and access them via `OpenDALOperatorRegistry` or `opendal+<name>://...` URIs.
- **Spring `Resource` & `ProtocolResolver`**: Inject and stream objects directly with `@Value("opendal://path/to/file") Resource`, `WritableResource`, and `ResourceLoader.getResource(...)`.
- **`OpenDALTemplate`**: Stream raw payloads (`upload` / lazy `download` returning `OpenDALResource`), optionally store and read JSON objects via Spring Boot's `ObjectMapper`, and switch across named backends with `forOperator(name)`.
- **Optional Actuator Health Indicator**: Automatically registers `OpenDALHealthIndicator` when `spring-boot-actuator` is on the classpath.
- **Lightweight Dependency Footprint**: Depends only on the pure-Java `org.apache.opendal:opendal:0.51.0` artifact—does **not** bundle the ~200 MB `all` classifier JAR transitively.

## Requirements

- **Java 17+** (CI verifies JDK 17 and 21)
- **Spring Boot 3.x** (built and tested against Spring Boot `3.5.16`)
- **Apache OpenDAL Java Binding [`0.51.0`](https://central.sonatype.com/artifact/org.apache.opendal/opendal/0.51.0)** ([API docs](https://opendal.apache.org/docs/java/); the `org.apache.opendal:opendal` artifact published on Maven Central; add the matching native classifier at runtime)

## Installation

> **Note:** `0.1.0` has not been published to Maven Central yet. Until it is published, build and install the current local snapshot with `./mvnw install` (version `0.1.0-SNAPSHOT`). The dependency snippets below show the planned `0.1.0` release coordinates.

### Maven

Add the starter **and** the OpenDAL native library for your target platform(s):

```xml
<build>
    <extensions>
        <!-- Detects ${os.detected.classifier} (e.g. linux-x86_64, osx-aarch_64, windows-x86_64) -->
        <extension>
            <groupId>kr.motd.maven</groupId>
            <artifactId>os-maven-plugin</artifactId>
            <version>1.7.1</version>
        </extension>
    </extensions>
</build>

<dependencies>
    <dependency>
        <groupId>io.github.opendal-contrib</groupId>
        <artifactId>opendal-spring-boot-starter</artifactId>
        <version>0.1.0</version>
    </dependency>

    <!-- Option A (Recommended for production): platform-specific native library -->
    <dependency>
        <groupId>org.apache.opendal</groupId>
        <artifactId>opendal</artifactId>
        <version>0.51.0</version>
        <classifier>${os.detected.classifier}</classifier>
    </dependency>
</dependencies>
```

#### OpenDAL Native Classifiers

OpenDAL distributes native JNI bindings separately from its pure-Java API JAR so applications only ship the binaries they need:

| Target Platform | Classifier |
| --- | --- |
| Linux x86_64 (glibc) | `linux-x86_64` |
| Linux x86_64 (musl / Alpine) | `linux-x86_64-musl` |
| Linux ARM64 (glibc) | `linux-aarch_64` |
| Linux ARM64 (musl / Alpine) | `linux-aarch_64-musl` |
| macOS Intel | `osx-x86_64` |
| macOS Apple Silicon | `osx-aarch_64` |
| Windows x86_64 | `windows-x86_64` |
| All platforms bundled (~200 MB) | `all` |

For local prototyping or fat JARs targeting multiple architectures, you may use the `all` classifier instead of `os-maven-plugin`:

```xml
<dependency>
    <groupId>org.apache.opendal</groupId>
    <artifactId>opendal</artifactId>
    <version>0.51.0</version>
    <classifier>all</classifier>
</dependency>
```

### Gradle (Kotlin DSL)

```kotlin
dependencies {
    implementation("io.github.opendal-contrib:opendal-spring-boot-starter:0.1.0")
    // Choose a platform-specific classifier (e.g. "linux-x86_64", "osx-aarch_64") or "all":
    runtimeOnly("org.apache.opendal:opendal:0.51.0:linux-x86_64")
}
```

## Quickstart

### 1. Configure `application.yml`

```yaml
opendal:
  scheme: fs
  options:
    root: /tmp/opendal-data
  layers:
    retry:
      enabled: true
      max-times: 3
      min-delay: 200ms
      max-delay: 5s
      jitter: true
    timeout:
      enabled: true
      timeout: 30s
      io-timeout: 10s
```

Any OpenDAL backend scheme supported by `0.51.0` works out of the box (for example `memory`, `fs`, `s3`, `gcs`, `azblob`, `oss`, `cos`, `webdav`, etc.). For example, Amazon S3:

```yaml
opendal:
  scheme: s3
  options:
    bucket: my-bucket
    region: us-east-1
    root: /app-data
```

### 2. Inject `Operator` or `AsyncOperator`

```java
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import org.apache.opendal.AsyncOperator;
import org.apache.opendal.Operator;
import org.springframework.stereotype.Service;

@Service
public class StorageService {

    private final Operator operator;
    private final AsyncOperator asyncOperator;

    public StorageService(Operator operator, AsyncOperator asyncOperator) {
        this.operator = operator;
        this.asyncOperator = asyncOperator;
    }

    public void save(String path, String content) {
        operator.write(path, content);
    }

    public CompletableFuture<String> loadAsync(String path) {
        return asyncOperator
                .read(path)
                .thenApply(bytes -> new String(bytes, StandardCharsets.UTF_8));
    }
}
```

### 3. Use Spring `Resource` and `@Value("opendal://...")`

`OpenDALProtocolResolver` is automatically registered with the Spring `ApplicationContext`, enabling both `@Value` injection and `ResourceLoader.getResource(...)`:

```java
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.WritableResource;
import org.springframework.stereotype.Component;

@Component
public class ReportRepository {

    private final Resource template;
    private final ResourceLoader resourceLoader;

    public ReportRepository(
            @Value("opendal://templates/report.txt") Resource template,
            ResourceLoader resourceLoader) {
        this.template = template;
        this.resourceLoader = resourceLoader;
    }

    public String readTemplate() throws IOException {
        return template.getContentAsString(StandardCharsets.UTF_8);
    }

    public void writeReport(String name, String body) throws IOException {
        WritableResource target =
                (WritableResource) resourceLoader.getResource("opendal://reports/" + name);
        try (OutputStream out = target.getOutputStream()) {
            out.write(body.getBytes(StandardCharsets.UTF_8));
        }
    }
}
```

### 4. Streaming & JSON Operations with `OpenDALTemplate`

`OpenDALTemplate` provides a flat synchronous helper over the default `Operator` and named backends (`forOperator(name)`). `upload(path, InputStream)` and lazy `download(path)` return `OpenDALResource` and work without Jackson; when `com.fasterxml.jackson.core:jackson-databind` and a Spring `ObjectMapper` bean are present, `store(path, Object)` and `read(path, Class<T>)` handle JSON serialization directly:

```java
import io.github.opendal.spring.boot.core.OpenDALTemplate;
import io.github.opendal.spring.boot.resource.OpenDALResource;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.stereotype.Service;

@Service
public class UserProfileStore {

    public record UserProfile(String id, String displayName) {}

    private final OpenDALTemplate template;

    public UserProfileStore(OpenDALTemplate template) {
        this.template = template;
    }

    public OpenDALResource uploadAvatar(String id, InputStream content) {
        return template.upload("avatars/" + id + ".png", content);
    }

    public InputStream openAvatar(String id) throws IOException {
        return template.download("avatars/" + id + ".png").getInputStream();
    }

    public OpenDALResource saveProfile(UserProfile profile) {
        return template.store("profiles/" + profile.id() + ".json", profile);
    }

    public UserProfile loadProfile(String id) {
        return template.read("profiles/" + id + ".json", UserProfile.class);
    }

    public OpenDALResource archiveProfile(UserProfile profile) {
        return template.forOperator("archive").store("profiles/" + profile.id() + ".json", profile);
    }
}
```

`upload(path, InputStream)` does not close the caller's input stream. If reading or writing fails, it aborts the OpenDAL output stream, but this does not guarantee rollback: with the `fs` backend, bytes already flushed before the interruption can remain at the target path as a partial file. For all-or-nothing behavior, write to a distinct temporary path and replace the target only after a successful upload on a backend that guarantees atomic replacement; on failure, clean up only the temporary object, not the target path.

## Multi-Backend Configuration

Configure multiple named storage backends under `opendal.operators.<name>`. Optionally designate one as the default `Operator` / `AsyncOperator` bean with `opendal.default-operator`:

```yaml
opendal:
  default-operator: primary
  operators:
    primary:
      scheme: s3
      options:
        bucket: app-primary
        region: us-east-1
      layers:
        retry:
          enabled: true
    archive:
      scheme: fs
      options:
        root: /var/lib/app/archive
    cache:
      scheme: memory
```

Access named backends via `OpenDALOperatorRegistry` or the `opendal+<name>://` URI convention:

```java
import io.github.opendal.spring.boot.autoconfigure.OpenDALOperatorRegistry;
import org.apache.opendal.Operator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

@Service
public class MultiBackendService {

    private final Operator archiveOperator;
    private final Resource archiveManifest;

    public MultiBackendService(
            OpenDALOperatorRegistry registry,
            @Value("opendal+archive://manifests/latest.json") Resource archiveManifest) {
        this.archiveOperator = registry.getOperator("archive");
        this.archiveManifest = archiveManifest;
    }
}
```

### URI Routing Summary

| URI Pattern | Target Operator | Object Path |
| --- | --- | --- |
| `opendal://dir/file.txt` | Default `Operator` | `dir/file.txt` |
| `opendal+archive://dir/file.txt` | Named `Operator` `"archive"` | `dir/file.txt` |

Using the `opendal+<name>://` scheme prefix keeps default `opendal://path/to/file` locations unambiguous even when top-level directory names resemble operator names. Named operator keys must start with an ASCII letter or digit and contain only RFC 3986 scheme-safe characters (`[A-Za-z0-9.-]`).

## Built-in Layers & Customization

### Built-in Layer Order

When multiple layers are enabled under `opendal.layers.*` (or `opendal.operators.<name>.layers.*`), they are applied in OpenDAL's recommended inner-to-outer order:

1. `MimeGuessLayer` (`mime-guess.enabled`)
2. `TimeoutLayer` (`timeout.enabled`) — applied inside `RetryLayer` so each attempt gets its own timeout budget
3. `RetryLayer` (`retry.enabled`)
4. `ConcurrentLimitLayer` (`concurrent-limit.enabled`)
5. `ThrottleLayer` (`throttle.enabled`)
6. `LoggingLayer` (`logging.enabled`)
7. User-supplied `OpenDALOperatorCustomizer` beans (ordered via `@Order`)

### Custom Layers via `OpenDALOperatorCustomizer`

Register one or more `OpenDALOperatorCustomizer` beans to attach additional OpenDAL layers or customize specific operators by name (`"default"` for top-level `opendal.scheme`, or the key under `opendal.operators`):

```java
import io.github.opendal.spring.boot.autoconfigure.OpenDALOperatorCustomizer;
import org.apache.opendal.layer.LoggingLayer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenDALCustomizationConfig {

    @Bean
    public OpenDALOperatorCustomizer customLayer() {
        return (name, operator) -> "archive".equals(name)
                ? operator.layer(new LoggingLayer())
                : operator;
    }
}
```

When a customizer returns a new `AsyncOperator` instance, the starter automatically closes the replaced handle to avoid native resource leaks.

### Overriding Default Beans

Both `Operator` and `AsyncOperator` auto-configured beans use `@ConditionalOnMissingBean`:

- Define your own `@Bean(destroyMethod = "close") Operator` to completely replace the default blocking operator. `OpenDALOperatorRegistry`, `opendal://` resources, and `OpenDALHealthIndicator` will automatically use it.
- Define your own `@Bean(destroyMethod = "close") AsyncOperator` and the starter will derive the default blocking `Operator` from it via `blocking()`.

## Actuator Health Indicator

When `org.springframework.boot:spring-boot-starter-actuator` is on the classpath, `OpenDALHealthIndicator` is automatically registered under `opendal`:

- **Default probe**: performs an `O(1)` root `stat("")` probe (treating `NotFound` as reachable, falling back to `list("")` only when `stat` is unsupported) so health checks stay fast without scanning large buckets.
- **Custom sentinel path**: set `opendal.health.path=health/ready` to require a specific object to exist via `stat` (recommended for object stores where you want a guaranteed remote `HEAD` check on a known object).
- **Multi-backend aggregation**: reports `UP` only when all configured operators are healthy and includes per-operator status and metadata (`scheme`, `name`, `root`).
- **Disable**: set `management.health.opendal.enabled=false`.

## Configuration Reference

| Property | Default | Description |
| --- | --- | --- |
| `opendal.enabled` | `true` | Enable or disable OpenDAL auto-configuration. |
| `opendal.scheme` | — | Storage service scheme for the default operator (`memory`, `fs`, `s3`, etc.). |
| `opendal.options.*` | `{}` | Key-value options passed to the default operator. |
| `opendal.default-operator` | — | Name of an entry in `opendal.operators` to expose as the default bean (mutually exclusive with `opendal.scheme`). |
| `opendal.operators.<name>.scheme` | — | Storage service scheme for a named operator. |
| `opendal.operators.<name>.options.*` | `{}` | Key-value options for a named operator. |
| `opendal.operators.<name>.layers.*` | — | Per-operator built-in layer configuration. |
| `opendal.executor.threads` | — | Optional worker thread count for a dedicated Tokio `AsyncExecutor`. |
| `opendal.layers.retry.*` | disabled | `enabled`, `jitter`, `factor`, `min-delay`, `max-delay`, `max-times`. |
| `opendal.layers.timeout.*` | disabled | `enabled`, `timeout`, `io-timeout`, `operation-timeouts.<op>`. |
| `opendal.layers.concurrent-limit.*` | disabled | `enabled`, `permits`, `read-permits`, `write-permits`, `list-permits`, `http-permits`. |
| `opendal.layers.throttle.*` | disabled | `enabled`, `bandwidth` (bytes/s), `burst` (bytes). |
| `opendal.layers.logging.enabled` | `false` | Enable `LoggingLayer`. |
| `opendal.layers.mime-guess.enabled` | `false` | Enable `MimeGuessLayer`. |
| `opendal.health.path` | `""` | Optional object path probed by `OpenDALHealthIndicator`. |

## Building from Source

```bash
# Format code
./mvnw spotless:apply

# Check formatting, compile, run tests, and package JAR
./mvnw spotless:check verify
```

## License

Licensed under the [Apache License, Version 2.0](LICENSE). See [NOTICE](NOTICE) for attribution and independent community maintenance information.
