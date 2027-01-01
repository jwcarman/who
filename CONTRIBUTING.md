# Contributing to who

Thanks for helping. who is a security library: it signs people in and decides what they may do.
That shapes how changes are made here, so please read this first.

**Found a vulnerability?** Don't open an issue or a pull request. Follow [SECURITY.md](SECURITY.md).

## Before you write code

- **Bugs:** open an issue with a way to reproduce it, ideally a failing test.
- **Features and behavior changes:** open an issue first and describe the problem, not just the
  change. Larger features get a short design document in `docs/superpowers/specs/` before code;
  see [ROADMAP.md](ROADMAP.md) for what is already planned.
- Small fixes to docs and typos can go straight to a pull request.

## Building

You need Java 25 and Docker (the tests start PostgreSQL with Testcontainers).

```bash
./mvnw clean verify          # compile, test, and check formatting
./mvnw spotless:apply        # format the code
./mvnw clean verify -Pci     # with coverage, dependency and license-header checks, as CI runs it
./mvnw test-compile org.pitest:pitest-maven:mutationCoverage    # mutation testing
```

CI runs mutation testing too: on a pull request, for the lines it changes.

### Fuzzing

The code that reads untrusted input (sign-in request bodies, typed codes, the API-key header) has
[Jazzer](https://github.com/CodeIntelligenceTesting/jazzer) fuzz tests, the `*FuzzTest` classes.
In a normal build each one replays its saved inputs as a regular test, which takes seconds. To
generate new inputs, run one fuzz test at a time with `JAZZER_FUZZ=1`:

```bash
./mvnw -q install -DskipTests
JAZZER_FUZZ=1 ./mvnw test -pl who-email-link -Dtest='SignInRequestFuzzTest#login_body_becomes_one_well_formed_proof'
```

It runs for the test's `maxDuration` (set `JAZZER_MAX_DURATION=10m` to change it) or until a
check fails. A failure writes the input to `src/test/resources/<package>/<Class>Inputs/<method>/`
as `crash-<hash>`: fix the bug and commit that file, so the input stays a regression test. The
generated corpus in `.cifuzz-corpus/` is not committed. The [Fuzz workflow](.github/workflows/fuzz.yml)
fuzzes every target for ten minutes each week.

A new fuzz test belongs with any new code that parses input from an unauthenticated caller. Keep
it fast and free of I/O, and assert what must hold for every input, not only that nothing throws.

### Native tests

`who-native-tests/` holds five small apps, one per sign-in method (email link and code, passkey,
provider sign-in, API key, JWT). Each depends only on the who modules its method needs, and its `*IT` drives it over
HTTP against PostgreSQL: sign in, `/who/me`, a permission check, a refused credential, and the
security events each of those publishes. The apps are test code, never published, and only the
`native-tests` profile builds them.

```bash
# on the JVM, in seconds: for writing and debugging the tests
./mvnw -Pnative-tests verify -pl who-native-tests/native-email-link -am -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false
# as a native image, in minutes: needs GraalVM 25 as JAVA_HOME
./mvnw -Pnative-tests -Dnative verify -pl who-native-tests/native-email-link -am -Dtest=none -Dsurefire.failIfNoSpecifiedTests=false
```

A native run writes the app's output to `target/app.log` in the app's module. When an app fails
natively because a who module is missing a hint, fix it in that module (its `RuntimeHints` or its
`reachability-metadata.json`) with a hints test, never in the app: every user's app would need
the same fix. The [Native workflow](.github/workflows/native.yml) builds every app nightly and when
started by hand.

To work on the docs site, run `pip install --require-hashes -r docs/requirements.txt`, then
`mkdocs serve`. CI builds it with `mkdocs build --strict`, so broken links fail the build.

## What a pull request needs

- **Tests** for every behavior change, at the level a user sees it (an HTTP request and its
  response, a service call and its result). A security fix needs a test that fails without it.
- **No new warnings.** Fix the cause instead of suppressing it: no `@SuppressWarnings`,
  `// NOSONAR` or similar.
- **Explicit imports only**, no `import foo.*`, including static imports.
- **No fully qualified type names** in code; import the type.
- **Test names:** new test classes use snake_case method names with
  `@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)` and `@Nested` groups.
  Existing classes keep their own style.
- **Formatting:** `./mvnw spotless:apply` (Google Java Format).
- **Docs:** update the guide under `docs/guides/` that the change affects, and add a line under
  `## [Unreleased]` in [CHANGELOG.md](CHANGELOG.md). A breaking change also needs a section in
  `docs/guides/upgrading.md` with the steps to upgrade.
  The agent skill carries copies of the guides and the changelog in
  `plugins/who/skills/who/references`; a build from the root refreshes them (`./mvnw -N
  generate-resources` is enough), so commit them with the change.
- **Schema changes:** a new Liquibase changeSet in the module's changelog, and nothing else. Never
  edit a released changeSet: Liquibase fails startup when a checksum changes. Never move or rename
  a changelog file: its path is part of each changeSet's identity, and `LiquibaseChangelogTest`
  pins it. Changes only add (new tables, nullable columns, indexes), so an older instance keeps
  working during a rolling deploy; anything else needs steps in the upgrading guide.
- **Commits:** a short, conventional summary such as `feat(email-link): ...`,
  `fix(passkey): ...`, `test: ...`, `docs: ...` or `build: ...`.

Sonar and CodeQL run on every pull request; please address what they find.

## Releases

Releases are cut by the maintainer from `main`. The version in the poms stays at the next
`-SNAPSHOT`; publishing a GitHub Release publishes `@jwcarman/who-client` to npm at the release's
version (trusted publishing, no token), then builds, signs and publishes to Maven Central. Before a
release, the latest Fuzz workflow run should be green; start one by hand if the last is old.
The Native workflow must be green on the release commit: start it by hand on `main` before
cutting the release.

## Governance

Who decides what, and how, is in [GOVERNANCE.md](GOVERNANCE.md).

## Conduct

Everyone taking part follows the [code of conduct](CODE_OF_CONDUCT.md).

## License

By contributing, you agree that your contributions are licensed under the
[Apache License 2.0](LICENSE).
