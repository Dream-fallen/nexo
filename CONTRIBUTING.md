# Overview
## TL;DR: How to contribute
Thanks for helping build Nexo! Here's how to get started:  
* Check existing issues/PRs before starting
* Fork the repository and create a new branch from branch-master (e.g., `fix/parser-bug`)
* Clone your fork and build your project using Gradle (`./gradlew build` or `gradlew.bat build` on Windows)
* Stick to Nexo's minimal-bloat philosophy; keep PRs focused on a single fix or feature and verify everything works as expected where applicable
* Run `./gradlew test` and test the compiled plugin JAR (found in `build/libs/`) on a local Minecraft server before submitting
* Submit a pull request against branch-master with a clear summary of what you changed and why

> *If you want more detailed setup instructions, read below.*

## Design principles
Before writing code or suggesting features, please keep Nexo's core philosophy in mind:  
* Nexo intentionally leaves behind obscure, redundant, or overly niche Skript expressions and events. Every addition and/or suggestion should provide clear, practical value to server developers.
* Nexo supports both Python and JavaScript modes. Whenever possible, new features, events, etc. should feel natural and work in both modes.
* Addon features belong in importable modules instead of being dumped into the global namespace by default.

### Reporting bugs
If you find a bug, syntax error, or unexpected server behaviour, please open an issue. Make sure to include your Minecraft version, Java version, a minimal snippet showing the issue, and any relevant server logs.

### Proposing new things
If you have an idea for something such as a new module or core language feature:
* Open an issue describing the feature *(and again, make sure it fits within the design principles)*.
* Provide example code snippets showing how the syntax would look.
* Mention any potential conflicts with existing things.

## Setup
### Prerequisites
* Java 21 for 1.21.x or Java 25 for 26.x
* Git
* Local Paper test server *(Note: Gradle is included via the Gradle Wrapper, so no separate installation is required)*

### Building from source
Fork the repository, clone your fork, create a new branch off branch-master, and build the project with Gradle. After that, grab the compiled JAR from `build/libs/` and test it in-game.

```bash
# Step 1
git clone https://github.com/Dream-fallen/nexo.git
cd nexo

# Step 2
git checkout -b feat/your-feature-name

# Step 3 (Linux/macOS)
./gradlew build

# Step 3 (Windows)
gradlew.bat build
```
