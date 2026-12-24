# Working on Foundation Client

Clone the team repository using your own GitHub account.

```sh
git clone https://github.com/c0ldon144hz/Foundation-Client-private.git
cd Foundation-Client-private
git fetch origin
git switch -c feature/short-description origin/codex/develop
```

## Build and check the Fabric component

Install JDK 21 and Gradle 9.2.1. Set `JAVA_HOME` to the JDK directory. Run these commands from the repository root. The first build needs network access for dependencies.

On Windows with PowerShell, run the existing build script.

```powershell
.\scripts\build-game.ps1
```

The script runs the game checks and copies the remapped JAR into `dist/`. To run the Gradle tasks directly on other platforms, use the following command.

```sh
gradle -p game-adapter/field-060 remapJar gameChecks
```

The direct build writes to `game-adapter/field-060/build/libs/`. For the separate Windows application, see the [desktop guide](README.md#desktop-diagnostics).

## Review changes

1. Keep each branch focused on one change. Include regression tests for fixes where practical.
2. Inspect `git status` and `git diff --cached` before committing. Keep credentials, local configuration, world saves, logs and compiled packages out of Git.
3. Push your branch with `git push -u origin HEAD`. Open a pull request targeting `codex/develop` and request a teammate's review.
4. Describe what you tested and any gaps. For interface changes include a screenshot without personal information.
5. After integration testing, open a release pull request from `codex/develop` to `main`.

This is the team's suggested workflow. GitHub branch rules do not enforce it automatically.
