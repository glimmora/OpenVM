# t07_test_hygiene — structural hygiene of the test suites

## What it verifies

1. Every `*Test.kt` under `app/src/test` declares exactly
   `package com.openvm` — the repo-wide convention that keeps JVM test
   discovery, report aggregation and androidTest merging predictable.
2. No duplicate test class (file) names within the unit-test tree or
   within the androidTest tree — duplicate class basenames collide in
   reports and IDE test discovery.
3. `app/src/androidTest` contains at least one `.kt` instrumented test
   file — guards against the connected suite silently disappearing (the
   E2E workflow would boot an emulator and run nothing, green forever).

## Pass criteria

All three checks hold on the current tree. No allowlist entries.
