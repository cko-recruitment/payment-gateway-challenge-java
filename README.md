# Instructions for candidates

This is the Java version of the Payment Gateway challenge. If you haven't already read this [README.md](https://github.com/cko-recruitment/) on the details of this exercise, please do so now.

## Implementation planning

The take-home plan and AI continuation context are documented here:

- [Implementation plan](docs/implementation-plan.md): requirements, implementation slices, and tests.
- [Design decisions](docs/decisions.md): API contract, assumptions, and tradeoffs.
- [Progress and continuation](docs/progress.md): current state, verification, and the next task.
- [AI working instructions](AGENTS.md): context and workflow for future coding sessions.

## Requirements
- JDK 17
- Docker

## Quality and security checks

Run the checked-in wrapper with JDK 17:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'
.\gradlew.bat check --no-daemon
```

On macOS/Linux, use `./gradlew check`. The first run downloads the pinned analysis tools.
No analysis server, token, or running Docker service is needed.

For Git Bash on this Windows machine, select the JDK with Bash syntax:

```bash
export JAVA_HOME='/c/Program Files/Java/jdk-17'
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew check
```

For IntelliJ IDEA, set **Settings > Build, Execution, Deployment > Build Tools > Gradle >
Gradle JVM** to the installed JDK 17, then reload the Gradle project. The project SDK and
Gradle JVM are separate settings. An error saying the consumer needs Java 8 means Gradle
itself is still running on Java 8; `sourceCompatibility = '17'` does not select its JVM.

If IntelliJ reports unresolved plugin imports, run **Sync All Gradle Projects** from its
Gradle window or **Find Action** (`Ctrl+Shift+A`) after selecting JDK 17. If the Checkstyle
XML reports an unregistered DTD or undeclared `module`/`property` elements, put the caret
on its DTD URL and choose **Alt+Enter > Fetch external resource**. This registers the schema
for IDE validation; the Gradle Checkstyle task already resolves its bundled DTD.

`check` runs:

- All automated tests.
- Checkstyle on production and test Java: imports, braces, whitespace, indentation, and
  100-character lines, following the starter's formatting conventions.
- SpotBugs with FindSecBugs on production and test bytecode: bug and security patterns,
  including low-confidence findings. Any reported finding fails verification.

To run only analysis, use
`.\gradlew.bat checkstyleMain checkstyleTest spotbugsMain spotbugsTest`.
Inspect the HTML/XML reports under `build/reports/checkstyle/` and `build/reports/spotbugs/`;
the test report is `build/reports/tests/test/index.html`. `build` also runs these checks.

Checkstyle reports issues; use the IDE's existing `.editorconfig` settings to fix formatting.
Do not change `.editorconfig` or the bank simulator to satisfy a check. Review a potential
false positive before adding a narrowly scoped, explained exclusion.

These are source/bytecode checks; dependency CVE auditing and code review are separate.

The embedded Tomcat modules are constrained to 10.1.63 as a targeted security update to
the starter. A local HTTP regression test covers valid and malformed chunked-request trailers;
normal tests still need no bank simulator or Docker. The shared Jackson mapper also rejects
extra values or garbage after a JSON document. See [the review decisions](docs/decisions.md#d9---fix-the-p1-review-findings)
for the dependency choice and the limits of this verification.

## Template structure

src/ - A skeleton SpringBoot Application

test/ - Some simple JUnit tests

imposters/ - contains the bank simulator configuration. Don't change this

.editorconfig - don't change this. It ensures a consistent set of rules for submissions when reformatting code

docker-compose.yml - configures the bank simulator


## API Documentation
For documentation openAPI is included, and it can be found under the following url: **http://localhost:8090/swagger-ui/index.html**

**Feel free to change the structure of the solution, use a different library etc.**