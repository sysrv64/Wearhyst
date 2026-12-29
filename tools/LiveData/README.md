# LiveData

Apache-2.0 Kotlin/JVM 17 model and fixed-size binary codec for Wearhyst's
opt-in phone data. No Android permission or storage dependency. It validates
clock skew, bounded source expiries, sender binding, replay order and
numerical ranges. The Android phone and watch runtime use the same model.

    ./gradlew :live-data:test

See [live data](../../docs/LIVE-DATA.md).
