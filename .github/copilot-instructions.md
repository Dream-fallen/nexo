# Copilot Instructions for Nexo

## Project Overview
**Nexo** (`com.dreamfallen.nexo`) is a modern Minecraft server scripting plugin built with **Kotlin** and **Maven**, serving as a ground-up overhaul of Skript. Instead of English-like `.sk` files, Nexo executes `.nx` scripts written in either **Python mode** (`using py`) or **JavaScript mode** (`using js`).

## Tech Stack & Build Configuration
- **Java Version:** 21 (`maven.compiler.release` = `21`)
- **Language:** Kotlin `2.1.0` (`kotlin.compiler.jvmTarget` = `21`)
- **Target Platform:** Paper API `1.21.4-R0.1-SNAPSHOT` (`provided` scope)
- **Source Directories:** `src/main/kotlin` (primary) and `src/main/java`
- **Build & Packaging:** Maven (`mvn` / `mvn clean package`). `maven-shade-plugin` shades `kotlin-stdlib` and relocates `kotlin` to `com.dreamfallen.nexo.libs.kotlin`.

## Core Architecture & Domain Rules
1. **Strict Non-Backwards Compatibility:** Do not write parsers, fallbacks, or syntax adapters for legacy `.sk` files. Nexo strictly supports `.nx`.
2. **Dual Syntax Modes:**
   - Every `.nx` file must declare `using py` or `using js` on line 1.
   - Ensure language features, AST nodes, and runtime bindings work consistently across Python-style (`snake_case`, `@event("...")`, indentation blocks) and JavaScript-style (`camelCase`, `event("...", (e) => {})`, braces) conventions.
3. **Minimal Bloat Philosophy:** Reject overly niche, redundant, or hyper-specific expressions/effects. Keep the standard library clean, fast, and focused on practical server logic.
4. **Modular Addon System:**
   - First-party addons (`skellett`, `skquery`, `skrayfall`, `tuske`, `skbee`) are imported via `require(...)`, never dumped into the global namespace by default.
   - Enforce mutually exclusive import rules: a `require()` statement can use `with alias <name>` OR `with priority <1-5>`, never both.

## Paper 1.21.4 & Kotlin Guidelines
- **Modern Paper API:** Use modern Paper 1.21.4 APIs (e.g., Adventure `Component` for text/chat formatting instead of legacy `ChatColor` where possible, modern `Registry` / `NamespacedKey` lookups, and `Plugin` lifecycle conventions).
- **Thread Safety:** Never block the Minecraft main server thread for file I/O or script parsing/compilation. Ensure runtime script execution respects Bukkit/Paper main-thread API constraints.
- **Shading Awareness:** Because `kotlin.*` is relocated to `com.dreamfallen.nexo.libs.kotlin` during packaging, avoid hardcoding `"kotlin."` package strings in reflection or classloader checks.
- **Idiomatic Kotlin:** Prefer `val` over `var`, avoid `!!` in favor of safe calls (`?.`) or Elvis (`?:`), and model AST nodes, tokens, and parse errors with `sealed interface` / `sealed class`.
