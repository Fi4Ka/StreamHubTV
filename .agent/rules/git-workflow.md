# Git & Continuous Push Workflow

1. After every completed phase or verified milestone that passes the Verification Gate, create a clean Conventional Commit (`feat(...)`, `fix(...)`, `chore(...)`) and push directly to `origin main`.
2. Ensure `gradlew` keeps its executable permission (`100755`) so Linux GitHub Actions runners can execute `./gradlew`.
3. After pushing, verify the GitHub Actions `Android TV CI` workflow finishes green.
