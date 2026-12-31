# Changelog

## [Unreleased]

### Added

- Spring Boot auto-configuration for blocking `Operator` and `AsyncOperator` beans, named operators, built-in layers, and `OpenDALOperatorCustomizer`.
- `OpenDALResource` and `OpenDALProtocolResolver` integration for `opendal://` and `opendal+<name>://` resources.
- `OpenDALTemplate` with streaming `upload` and lazy `download`, named-operator selection via `forOperator`, and optional Jackson-based JSON `store` and `read` helpers.
- Optional Actuator `OpenDALHealthIndicator` and Spring configuration metadata.
- Maven Central release profile and workflow, plus CI for Linux, Windows, and macOS on JDK 17 and 21.
- `LICENSE` and `NOTICE` files packaged under `META-INF` in the JAR and Javadoc artifacts.
