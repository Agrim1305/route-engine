# Decisions

Each entry: what was chosen, what else was considered, and why.

## 1. Compile for Java 21, run on JDK 25
- **Chosen:** `--release 21` on the installed Temurin 25. CI runs Temurin 21.
- **Alternative:** install JDK 21 and use it everywhere.
- **Why:** the code is proven to build and pass on 21 (CI) with nothing extra to install locally.
  All local measurements are JDK 25 numbers and are labelled so; 25 does not pin virtual threads
  inside `synchronized` blocks and 21 does, so they may not carry over.

## 2. Library versions
- **Chosen:** JUnit 5.14.5, Jackson 2.23.1, picocli 4.7.7.
- **Alternative:** JUnit 6 and Jackson 3, both newer.
- **Why:** the brief asks for JUnit 5. Jackson 3 changes package names and nothing here needs it.
