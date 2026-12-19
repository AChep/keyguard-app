# Shared editor workload

Run `./gradlew :common:editorBenchmark` on a quiet machine. The task runs a single JVM fork and replaces `common/build/reports/editor/benchmark.csv`. For a smoke run, pass `-Dkeyguard.editor.benchmark.warmup=2 -Dkeyguard.editor.benchmark.samples=6`. Use the defaults of 30 warmups and 150 measured operations for percentiles.

* Each row gives nearest-rank p50, p95 and p99 for elapsed nanoseconds and bytes allocated by the driver thread. Allocation columns are empty when the JVM lacks per-thread allocation tracking. Bytes allocated during an operation differ from live heap size.
* For Vault, size counts custom text fields. The fixture drives the shared form, controller, row factories and collectors for one section. The dirty scan reads the page controls directly. The save case builds the request. Only the edit-and-persist case includes a draft store.
* For drafts, size counts ASCII note bytes. Encoding, on-disk JDBC SQLite writes and reopening the form are measured separately. The log also reports how many database changes result from 100 individually processed edits and a burst of 100.
* The retention check keeps update sources alive across 100 editor lifecycles. It requires explicit JVM garbage collection. The log gives the number of controllers, forms and pages still reachable.

The timings include immediate coroutine work drained on the Kotlin test scheduler. Compare runs with the same JDK, machine and sample settings. The scheduler adds allocation and cancellation overhead. These figures exclude native rendering, encrypted database overhead and network synchronization.

Run `./gradlew :common:desktopTest --tests '*EditorStressTest' --tests '*EditorDraftStressTest'` for the regular correctness checks. They exercise rapid edits, background refreshes, randomized list changes, slow storage and cancellation without timing or garbage collection thresholds.
