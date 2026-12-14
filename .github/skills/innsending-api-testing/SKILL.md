---
name: innsending-api-testing
description: Write, change, and review tests in innsending-api. Use when adding or updating Kotlin tests, or reviewing code changes that include tests, especially REST API behaviour, submission and notification side effects, persistence, and concurrency.
---

# Testing innsending-api

Use these principles when writing tests and when reviewing code changes that include tests. Read the changed behaviour and nearby tests first. Existing tests provide fixtures and infrastructure, not an exemption from these principles.

Prioritize readability over reducing duplication in parameterized tests: vary input data for one operation, and split tests when parameters would select different operations or require conditional assertions.

Keep tests focused on main flows and selected edge cases, prioritising business-critical functionality over low-signal tests that are unlikely to catch real defects.

## Check that tests detect defects

Avoid tautological tests: derive expected outcomes from the behaviour contract, not from the implementation's algorithm, the production helper being tested, or configured mock return values. Use targeted mutation testing to verify that tests fail when a condition is reversed or a required side effect is removed. Without a configured tool, make a temporary mutation, run the focused tests, restore only that mutation immediately afterwards even if the run fails, and verify the diff and a passing rerun. Investigate surviving mutations for missing behavioural assertions, distinguish equivalent mutations from coverage gaps, and do not add assertions tied to implementation details just to kill a mutant.

## Choose the test boundary

Choose the test type by the behaviour being verified. The naming conventions below apply to new tests; existing names vary.

| Test type | Choose when | Boundary and naming | Example |
| --- | --- | --- | --- |
| Unit test | Testing a utility, mapping, converter, or isolated calculation. | Call the code directly without Spring or a database. Use `<Subject>Test`. | `SoknadMappingTest` |
| Service unit test | Testing service behaviour that does not require HTTP, persistence, or Spring transaction semantics. | Construct the service with mocked dependencies. Use `<Service>UnitTest`. | `SoknadServiceUnitTest` |
| REST API test | Testing endpoints belonging to one REST API defined in the OpenAPI specification. | Exercise HTTP through the real controller, service, and persistence path. Use `<Api>RestApiTest`, matching the API name. | `FyllutRestApiTest` |
| Feature integration test | Testing a feature or flow across APIs, persistence, and outgoing integrations rather than one API's endpoints. | Exercise the real application through REST where practical. Use `<Feature>IntegrationTest`, not a fictitious API name. These tests may remain in the `rest` package. | `SupplementaryApplicationOwnerIntegrationTest`, `InnsendingApiIntegrationTest` |
| Database-backed repository or service test | Testing queries, constraints, locks, transactions, or persisted state transitions. | Use the real test database. Use `<Subject>Test`. | `RepositoryUtilsTest` |
| Migration test | Testing schema changes, historical rows, migration conflicts, or compatibility between old and new writers. | Run the actual Flyway migration against a real test database. Use `<Feature>MigrationTest`. | `OwnerMigrationTest` |

REST API tests and REST-driven feature integration tests both use `ApplicationTest` and mock external boundaries. Their names distinguish the scope being tested, not different test runners. Both follow the REST workflow below.

- Start with black-box REST tests for API-visible behaviour. Exercise the real controller, service, and persistence path. Mock external boundaries, not internal services or repositories.
- Test utilities and mappings directly with unit tests. Use focused service tests with mocked dependencies for behaviour that does not need the HTTP stack.
- Use repository tests for database-specific behaviour, including queries, constraints, locks, and transactions. Direct database setup and assertions are natural at this boundary. Use the real test database rather than mocking database semantics.
- In REST tests, read changed state through REST GET endpoints instead of repository reads or database assertions. A direct database assertion is an exception: explain what cannot be observed through REST and why the assertion belongs in this test.

Moving SQL into a test helper does not remove this exception requirement. Use `ApplicationTestRepository` only when the state cannot be verified through REST responses, receipts, outgoing calls, or another observable boundary. Do not use it as a shortcut for an available REST GET. Keep assertions and bounded waits in the test, not in the repository.

## Test each behaviour at one level

Before adding a test, find where the behaviour is already covered and add only what is missing.

- Test the variants of a rule, such as accepted and rejected input formats, in a unit test of the code that owns the rule. Cover each rule and boundary, and do not add cases that only repeat a rule already covered.
- In REST tests, verify that the rule is wired into the endpoint. One rejected request per endpoint is enough, with status, error code and the absence of side effects. Do not repeat the unit test's variants through HTTP. Existing success-path tests cover accepted input when their requests already pass through the rule.
- Do not re-test behaviour that has a dedicated test. `AccessMatrixTest` checks access control for every endpoint, so endpoint tests need no 403 cases unless the endpoint has its own access rule.
- When reviewing, flag a new test as redundant when a named existing test would catch the same defects.

## REST test workflow

1. Create the application through REST where practical. Reuse request builders and file fixtures. For states that REST cannot create practically, use existing setup helpers or database builders, keeping setup separate from the action under test.
2. Perform the request under test. Assert the expected HTTP status and meaningful response body fields, including error codes for rejected requests. For a response without a body, assert its absence and any relevant headers.
3. Fetch the affected application or attachments through REST and assert the changed state. For rejected mutations, check that the observable state remains correct.
4. Verify relevant outgoing calls to soknadsmottaker and the notification publisher. Assert payloads and required call counts, including the absence of unwanted or duplicate side effects. Match this test's submission identifier, not unrelated background activity.

Cover the changed success path and relevant rejection or failure paths. For submission changes, check receipt contents, attachment state, and downstream payloads as applicable. Do not accept HTTP 500 as the expected outcome of a normal conflict. Assert the intended API contract instead of preserving an accidental server error.

## Reuse the repository's tools

Paths below are relative to `innsender/src/test/kotlin/no/nav/soknad/innsending/`.

- `ApplicationTest.kt` supplies the Spring Boot random-port test context, `test` profile, `WebTestClient`, WireMock, and MockOAuth2Server.
- `utils/ApiWebClient.kt` provides `createSoknad`, `utfyltSoknad`, `getSoknadSendinn`, upload and submission helpers, plus response assertions. Use `assertHttpStatus` when the exact status matters, and inspect the body. When a request is not covered, extend `utils/ApiWebClient.kt` with the necessary helper instead of calling `webTestClient` or `utils/RestTestClient.kt` directly from a test or introducing local HTTP helpers.
- [`utils/ApplicationTestRepository.kt`](../../../innsender/src/test/kotlin/no/nav/soknad/innsending/utils/ApplicationTestRepository.kt) encapsulates SQL for justified database assertions and historical fixture states that REST cannot create. It returns typed stored state; callers must still explain why each database observation is necessary.
- Reuse `utils/builders/`, `utils/TokenGenerator.kt`, and resources under `innsender/src/test/resources/`. Use synthetic data only. Do not print personal data, tokens, or secrets in test output or failure messages.
- `rest/InnsendingApiIntegrationTest.kt` shows REST-driven submission flows and captured soknadsmottaker payloads. `rest/fyllut/FyllutRestApiTest.kt` shows notification payload assertions at `PublisherInterface`.
- `service/unittest/` contains focused MockK tests. `service/RepositoryUtilsTest.kt` demonstrates database-backed state-transition checks. Reuse JUnit and Kotlin assertions already used nearby rather than adding another framework.

Keep application state and captured calls isolated per test. Prefer the external client or publisher boundary when verifying effects, rather than spying on internal orchestration.

Some external clients also implement `HealthRequestInterface` and have qualifiers required by `HealthCheck`. Preserve those bean contracts when replacing them, for example by mocking the concrete client class. Replacing only the business interface can prevent the test context from starting.

Use `withTransactions(service, transactionManager)` from `utils/TransactionalTestProxy.kt` only for manually constructed, class-proxyable services whose tests need real `@Transactional` behaviour. Use Spring-managed beans directly; tests with mocked repositories normally do not need this helper. It does not apply `@Async`, and `REQUIRED` joins any existing transaction, so avoid a test-wide transaction when verifying commit boundaries.

## Asynchronous and concurrent behaviour

- Use bounded waits, such as MockK `verify(timeout = ...)` for outgoing calls or bounded polling of REST GET results. Do not use fixed sleeps. Match `innsendingsId` or the payload's `innsendingId` to this test's application.
- Await completion of work started by the test. A negative verification before asynchronous work finishes does not prove that no call will arrive.
- Make concurrency tests deterministic with explicit coordination and bounded waits. Cover both relevant operation orderings, such as update before submission and submission before update. Launching two coroutines alone does not prove either ordering.
- Assert response statuses and bodies, the final REST-visible state, and external side effects. Avoid assertions about internal call order or repository invocation counts. Put lock and transaction semantics in database-backed tests; do not force internal-layer mocks into REST tests to control scheduling.

## Run focused tests

Run from the repository root. Follow `AGENTS.md`: run `mise install` and use the Java and Maven versions in `mise.toml`. Database-backed tests need a working Docker-compatible runtime. If its socket is unavailable in a sandbox, ask the user to start Docker or Colima outside the sandbox. Do not start Colima there.

The root reactor contains `external-api`, `api`, and `innsender`. Tests live in `innsender` and use Maven Surefire. These selectors refer to existing test classes:

```sh
# Focused unit test
mise exec -- mvn -pl innsender -am test -Dtest=NotificationServiceUnitTest -Dsurefire.failIfNoSpecifiedTests=false -Dkotlin.compiler.daemon=false

# REST submission integration tests
mise exec -- mvn -pl innsender -am test -Dtest=InnsendingApiIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false -Dkotlin.compiler.daemon=false

# Related REST test classes
mise exec -- mvn -pl innsender -am test -Dtest=FyllutRestApiTest,SoknadRestApiTest -Dsurefire.failIfNoSpecifiedTests=false -Dkotlin.compiler.daemon=false
```

`-am` builds required reactor modules. `-Dsurefire.failIfNoSpecifiedTests=false` lets those modules proceed without the selected tests; check `innsender/target/surefire-reports/` to confirm that the intended tests actually ran. Disabling the Kotlin compiler daemon addresses the macOS generated-source permission issue documented in `AGENTS.md`.

Before delivery, run the full build required by `AGENTS.md` (`mise exec -- mvn clean install`, adding `-Dkotlin.compiler.daemon=false` when needed). Report commands run, failures, and tests not run. When reviewing, distinguish a missing behavioural assertion from a stylistic preference, and identify untested outcomes without broadening the change into unrelated test cleanup.
