## ADDED Requirements

### Requirement: Java 21 is the project compilation and runtime target
The Maven multi-module project SHALL compile all Java modules with Java 21 release semantics, and supported test, packaging, CI, and deployment environments MUST run on JDK/JRE 21.

#### Scenario: Maven compilation targets Java 21
- **WHEN** a developer runs the application module compile command with upstream modules
- **THEN** Maven completes successfully and the compiler configuration uses `--release 21` for every Java module

#### Scenario: Deployment starts on Java 21
- **WHEN** the packaged application is started in the supported deployment image or runtime
- **THEN** the process runs on Java 21 and the Spring Boot application starts without a Java-version compatibility error

#### Scenario: Existing Java behavior remains compatible
- **WHEN** the Java 21 build runs the project regression test command
- **THEN** tests that were valid on Java 17 continue to pass without changing public HTTP or SSE contracts

### Requirement: The Java 21 upgrade is independently verifiable
The build configuration SHALL keep the Java 21 toolchain change independently testable from virtual-thread activation, and MUST NOT require a Spring Boot or Spring AI major-version upgrade.

#### Scenario: Virtual threads remain disabled during toolchain migration
- **WHEN** the Java 21 build is executed before virtual-thread activation
- **THEN** the application uses the existing platform-thread fallback and the build/test result isolates Java-version changes from executor behavior changes
